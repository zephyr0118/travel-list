"""Optional public pedestrian access index. Create once in a new staging area.

    python3 -m atlas.entries STAGED_DATA china-261225.osm.pbf

Do not match by proximity. Require an explicitly marked public entrance or
exit on the attraction's closed OSM way, also present as the very same node
in the pinned walkable road network. No unlabelled gap or building centroid
is turned into an access point. Requires pyosmium only while compiling.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3

from .common import OSM_DATE, OSM, digest, key, metres, readonly, reference
from . import corridor
from .regions import REGIONS
from .roads import EDGE, MAGIC, STRIDE, TILE
from .survey import allowed, verify
from .walk import unpack

_SITES = frozenset({"park", "garden", "museum", "theme_park", "zoo", "aquarium", "attraction",
                    "site", "monument", "memorial", "temple", "place_of_worship", "shrine",
                    "theatre", "gallery", "mall", "library", "water_park", "castle"})
_UNSUITABLE = re.compile(
    r"施工|停用|预留|封闭|禁|货|后勤|专用|车辆|停车|通勤|维护|办公|居民|酒店|宿舍|侧门|后门|"
    r"海事|码头|公安|机场|机关|车库|海关|部队|内部|维修|避难|消防|车行|机动|派出所|口岸|"
    r"学院|学校|大学|校园|校区|中学|小学|公寓|住宅|宿舍|小区|写字楼|办公楼|"
    r"备用|夜间|仅限|单向|地铁|员工|职工|工作|服务|贵宾|团体|团队|特权|团客|出口.*入口|入口.*出口|"
    r"temporary|group|staff|loading|service|emergency|private|vehicle|vip|restricted|delivery",
    re.IGNORECASE)
_FIELDS = ("id", "name", "city", "district", "kind", "y", "x")


def _public(tags):
    return (allowed(tags) & 3 == 3 and tags.get("access") in (None, "yes", "public", "permissive") and
            tags.get("foot") in (None, "yes", "designated", "permissive") and
            not any(tags.get(k) for k in ("emergency", "indoor", "oneway:foot", "door:conditional",
                                          "access:customers", "private", "level:ref", "entrance:conditional")) and
            tags.get("locked") in (None, "no") and tags.get("level") in (None, "0"))


def classify(tags):
    """Keep direction separate from whether the gate ever opens on a given day."""
    if (not _public(tags) or tags.get("barrier") not in (None, "gate", "entrance") or
            tags.get("railway") or tags.get("public_transport") or tags.get("highway") or
            tags.get("entrance") not in (None, "entrance", "main", "exit", "yes")):
        return ""
    label = key(tags.get("name", ""))
    if _UNSUITABLE.search(label) or len(label) > 28:
        return ""
    if not tags.get("entrance") and not tags.get("barrier"):
        return ""
    if tags.get("entrance") == "exit" or label.endswith(("出口", "exit")):
        if tags.get("entrance") in {"entrance", "main"} or "入口" in label:
            return ""
        return "EXIT"
    if tags.get("entrance") in {"main", "entrance"} or label.endswith(("入口", "正门", "entrance")):
        if "出口" not in label:
            return "ENTRANCE"
    if (tags.get("entrance") == "yes" or tags.get("barrier") == "gate") and (
            tags.get("access") in ("yes", "public") or tags.get("foot") in ("yes", "designated")):
        if "出口" not in label and "入口" not in label:
            return "GATE"
    return ""


def _gate_nodes(source):
    import osmium as osm
    rows = osm.FileProcessor(str(source), osm.osm.NODE).with_filter(
        osm.filter.KeyFilter("entrance", "barrier"))
    found = {}
    for obj in rows:
        role = classify(dict(obj.tags))
        if role and obj.location.valid():
            found[obj.id] = (round(obj.location.lat*1e6), round(obj.location.lon*1e6), role)
    return found


def _candidates(root, source, nodes):
    import osmium as osm
    from .guides import DOORS
    from .regions import pack_hint

    sites, conflicts = {}, set()
    with readonly(root/"catalogue.sqlite") as db:
        clause = ",".join("?" for _ in _SITES)
        query = ("select "+",".join(_FIELDS)+" from poi where id glob 'w[0-9]*' "
                 f"and kind in ({clause}) and parent_id=''")
        for row in db.execute(query, tuple(_SITES)):
            ident, label, city, district, kind, y, x = row
            if (ident in DOORS or not city or not label or _UNSUITABLE.search(key(label)) or
                    re.fullmatch(r"[A-Za-z0-9]+馆", key(label)) or
                    pack_hint((y/1e6,x/1e6)) != "china"):
                continue
            wid = int(ident[1:])
            if wid in sites:
                conflicts.add(wid)
            else:
                sites[wid] = tuple(row)
    for wid in conflicts:
        sites.pop(wid)
    print("eligible closed-site IDs", len(sites), flush=True)
    options, multiple = {}, set()
    rows = osm.FileProcessor(str(source), osm.osm.WAY).with_filter(osm.filter.IdFilter(sorted(sites)))
    for way in rows:
        if not way.is_closed() or not 4 <= len(way.nodes) <= 5000:
            continue
        tags = dict(way.tags)
        row = sites[way.id]
        if (not _public(tags) or tags.get("highway") or tags.get("military") or
                key(row[1]) not in {key(tags[k]) for k in ("name", "name:zh", "name:zh-Hans") if tags.get(k)}):
            continue
        for node in {ref.ref for ref in way.nodes if ref.ref in nodes}:
            y, x, role = nodes[node]
            if metres((row[5]/1e6,row[6]/1e6), (y/1e6,x/1e6)) > 1600:
                continue
            if node in options:
                multiple.add(node)
            else:
                options[node] = (row, y, x, role)
    for node in multiple:
        del options[node]
    return options


def _on_graph(roads, options):
    """Require the exact public node with both pedestrian directions, never a nearby road."""
    by_cell = defaultdict(set)
    for node, (_, y, x, _) in options.items():
        for a in range((y-TILE//2)//TILE, (y+TILE//2)//TILE+1):
            for b in range((x-TILE//2)//TILE, (x+TILE//2)//TILE+1):
                by_cell[a*STRIDE+b].add(node)
    matched = set()
    for cell, wanted in sorted(by_cell.items()):
        if wanted <= matched:
            continue
        row = roads.execute("select data from road where cell=?", (cell,)).fetchone()
        if not row:
            continue
        data = unpack(row[0], MAGIC)
        for u, y, x, v, yy, xx, mask in EDGE.iter_unpack(memoryview(data)[4:]):
            if mask & 3 != 3 or u == v:
                continue
            if u in wanted and options[u][1:3] == (y, x):
                matched.add(u)
            if v in wanted and options[v][1:3] == (yy, xx):
                matched.add(v)
    return matched


def _approved(db, options, matched):
    entries = []
    for node in sorted(matched):
        row, y, x, role = options[node]
        ident, label, city, district = row[:4]
        # Never contradict the primary catalogue or add a second set of
        # competing directions when it already has a researched entrance.
        if db.execute("select 1 from poi where parent_id=? and parent_id!='' "
                      "and kind in ('entrance','exit','gate') limit 1", (ident,)).fetchone():
            continue
        marker = "n"+str(node)
        existing = list(db.execute("select kind,parent_id from poi where id=? limit 3", (marker,)))
        if any(k not in (role.lower(), "gate") or parent and parent != ident for k, parent in existing):
            continue
        entries.append((ident, marker, city, district, label, y, x, role))
    return entries


def compile_entries(root: Path, source: Path, *, out=None):
    root = root.resolve(strict=True)
    out = (out if out is not None else root).resolve()
    out.mkdir(parents=True, exist_ok=True)
    package = out/"entries.sqlite"
    receipt = out/"entries.json"
    if package.exists() or receipt.exists():
        raise ValueError("Use a fresh staging area")
    verify(source, "china")
    spec = json.loads((root/"roads.json").read_text(encoding="utf8"))
    if (spec["source"] != REGIONS["china"][0] or spec["snapshotAt"] != OSM_DATE or
            digest(root/"roads.sqlite") != spec["sha256"]):
        raise ValueError("Wrong road graph")
    nodes = _gate_nodes(source)
    print("tagged gates", len(nodes), flush=True)
    options = _candidates(root, source, nodes)
    print("on site perimeter", len(options), flush=True)
    with readonly(root/"roads.sqlite") as roads:
        matched = _on_graph(roads, options)
    print("on pedestrian graph", len(matched), flush=True)
    with readonly(root/"catalogue.sqlite") as db:
        entries = _approved(db, options, matched)
    segment = corridor.collect(source)
    print("reviewed promenade nodes", len(segment), flush=True)
    with package.open("xb"):
        pass
    with closing(sqlite3.connect(package)) as conn, conn:
        conn.execute("pragma user_version=1")
        conn.execute("create table entry(parent text, id text, city text, district text, label text,"
                     "y integer,x integer,role text, primary key(parent,id)) without rowid")
        conn.executemany("insert into entry values(?,?,?,?,?,?,?,?)", entries)
        conn.execute("create table corridor(way integer,seq integer,node integer,y integer,x integer,"
                     "primary key(way,seq)) without rowid")
        conn.executemany("insert into corridor values(?,?,?,?,?)",
                         [(corridor.WAY, i, *row) for i, row in enumerate(segment)])
    report = dict(snapshotAt=OSM_DATE, source=REGIONS["china"][0], sha256=digest(package),
                  graphSha256=spec["sha256"], entries=len(entries),
                  corridorNodes=len(segment),
                  locations=len(set(t[0] for t in entries)), bytes=package.stat().st_size)
    receipt.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf8")
    return report


def access(db, ident):
    """Read supplemental public gates by exact site identity. Never mutate the core."""
    if not ident.startswith("w"):
        return []
    try:
        filename = db.execute("pragma database_list").fetchone()[2]
        if not filename:
            return []
        root = Path(filename).parent
        if not (root/"entries.json").is_file():
            return []
        with readonly(root/"entries.sqlite") as extra:
            if extra.execute("pragma user_version").fetchone()[0] != 1:
                return []
            rows = list(extra.execute("select * from entry where parent=? order by id limit 16", (ident,)))
        if not rows:
            return []
        verified = db.execute("select city,district,name from poi where id=? limit 1", (ident,)).fetchone()
        results = []
        for parent, node, city, district, label, y, x, role in rows:
            if role not in ("ENTRANCE", "EXIT", "GATE") or not verified or tuple(verified) != (city,district,label):
                continue
            marker = {"ENTRANCE": "步行入口", "EXIT": "步行出口", "GATE": "步行门点"}[role]
            results.append(dict(id=node, name=label+" · "+marker, city=city, district=district,
                                kind=role.lower(), lat=y/1e6, lon=x/1e6, role=role, parentId=parent,
                                crs="WGS84", source=OSM, url=reference(node)[1], snapshotAt=OSM_DATE,
                                confidence="high", pedestrianOnly=True, parentUrl=reference(parent)[1],
                                reason="设施轮廓与步行路网共用的门点，通行方向和开放状态需现场确认"))
        return results
    except (OSError, ValueError, sqlite3.Error, IndexError, TypeError):
        return []


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("source", type=Path)
    parser.add_argument("--out", type=Path, help="Optional separate output directory for offline verification")
    args = parser.parse_args()
    print(json.dumps(compile_entries(args.data, args.source, out=args.out), ensure_ascii=False))

