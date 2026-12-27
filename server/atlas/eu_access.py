"""Compile optional public entrances for the two European OSM extracts.

An entrance must belong to exactly one indexed perimeter or a named
stop_area of the exact station, and share a node and coordinates with
the installed foot graph. No nearest-address join is used.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
from contextlib import closing
import json
from pathlib import Path
import re
import sqlite3

from .common import OSM, OSM_DATE, digest, key, metres, public_label, readonly, reference
from .entries import _on_graph, _SITES
from .europe import CATALUNYA, EUROPE, LANGUEDOC, sign
from .regions import REGIONS, local_pack, pack_hint
from .survey import allowed, verify

_ROLES = {"GATE", "ENTRANCE", "EXIT"}
_ACCESS = {"yes", "limited", "no"}
# Public concourses occupying mixed-use buildings. These exact ground-floor
# doors also have to touch the checked exterior pedestrian way. Never infer
# the street-level door from a platform, rail line or upper car park.
_PUBLIC_DOORS = {
    CATALUNYA: (2158044594, 7857675, 134565983, 12201080702, 886763986, "Plaça de Joan Peiró"),
    LANGUEDOC: (448465221, 20126903, 81673802, 9293688326, 1469725347, "Hall Saint Assiscle"),
}
_CLOSED = re.compile(
    "staff|service|emergency|private|loading|vehicles?|special|delivery|staffonly|sorties?desecours|"
    "personnel|privad|privat|privé|livraison|secours|interdi|chantier|salidad[e]?emerg|"
    "personal|emergència|obres|obras|aparcament|aparcamiento|parking|garatge|garaje|garage", re.I)


def _usable(tags):
    return (allowed(tags) & 3 == 3 and tags.get("access") in (None, "yes", "public", "permissive")
            and tags.get("foot") in (None, "yes", "designated", "permissive")
            and not any(tags.get(k) for k in ("access:conditional", "foot:conditional", "wheelchair:conditional",
                    "entrance:conditional", "door:conditional", "private", "emergency", "military",
                    "construction", "conveying", "disused", "abandoned", "oneway:foot", "access:customers"))
            and tags.get("locked") in (None, "no") and not _CLOSED.search(key(tags.get("name", ""))))


def classify(tags, stop):
    if (not _usable(tags) or tags.get("barrier") not in (None, "entrance", "gate") or
            any(tags.get(k) for k in ("shop", "amenity", "office", "tourism", "indoor"))):
        return ""
    if stop and tags.get("highway") == "elevator":
        if "0" in tags.get("level", "").split(";") and tags.get("wheelchair") == "yes":
            return "lift"
        return ""
    if tags.get("level") not in (None, "0") or tags.get("highway"):
        return ""
    entrance = tags.get("entrance")
    if entrance not in (None, "yes", "main", "entrance", "exit"):
        return ""
    if entrance in ("entrance", "exit"):
        return entrance
    if stop:
        if tags.get("railway") == "train_station_entrance" and entrance == "main":
            return "rail"
        return "portal" if tags.get("railway") == "subway_entrance" else ""
    if tags.get("railway") or tags.get("public_transport"):
        return ""
    if entrance == "main" or (entrance == "yes" and (
            tags.get("access") in ("yes", "public") or tags.get("foot") in ("yes", "designated"))):
        return "gate"
    return ""


def _collect(db, source, region):
    import osmium as osm

    sites, stations = {}, {}
    records = db.execute("select id,name,city,district,kind,y,x from poi "
                         "where y between 40450000 and 45050000 and x between 100000 and 4950000")
    for obj in records:
        ident, label, city, district, kind, y, x = obj
        if pack_hint((y/1e6, x/1e6)) != region:
            continue
        if ident.startswith(("w", "r")) and kind in _SITES | {"cinema", "cathedral", "church", "hotel"}:
            sites[ident] = tuple(obj)
        if ident.startswith("n") and kind in {"station", "metro", "halt"}:
            stations[int(ident[1:])] = tuple(obj)
    outlines = defaultdict(set)
    options = defaultdict(set)
    station_walls = defaultdict(set)
    terminal, expected_area, building, gate, footway, title = _PUBLIC_DOORS[region]
    reviewed_area = reviewed_wall = reviewed_way = False
    rels = osm.FileProcessor(str(source), osm.osm.RELATION).with_filter(
        osm.filter.TagFilter(("public_transport", "stop_area"), ("type", "multipolygon")))
    for rel in rels:
        tags = dict(rel.tags)
        rid = "r"+str(rel.id)
        if not _usable(tags):
            continue
        if tags.get("public_transport") == "stop_area":
            refs = {m.ref for m in rel.members if m.type == "n" and m.ref in stations}
            if len(refs) != 1:
                continue
            station = stations[refs.pop()]
            if rel.id == expected_area and station[0] == "n"+str(terminal):
                reviewed_area = True
            if key(sign(tags.get("name", ""))) != key(station[1]):
                continue
            for member in rel.members:
                if member.type == "n" and member.role in ("", "entrance") and member.ref not in stations:
                    options[member.ref].add((station, rid, True))
                elif member.type == "w" and member.role == "":
                    station_walls[member.ref].add((station, rid, True))
        elif rid in sites:
            for member in rel.members:
                if member.type == "w" and member.role == "outer":
                    outlines[member.ref].add(rid)

    targets = set(outlines) | {int(k[1:]) for k in sites if k.startswith("w")} | set(station_walls) | {building, footway}
    if targets:
        ways = osm.FileProcessor(str(source), osm.osm.WAY).with_filter(osm.filter.IdFilter(sorted(targets)))
        for way in ways:
            tags = dict(way.tags)
            if way.id == building and way.is_closed() and any(n.ref == gate for n in way.nodes):
                reviewed_wall = (_usable(tags) and
                                 (tags.get("public_transport") == "station" and region == CATALUNYA or
                                  tags.get("building") == "retail" and tags.get("level") == "0" and region == LANGUEDOC))
            if way.id == footway and any(n.ref == gate for n in way.nodes):
                reviewed_way = (_usable(tags) and tags.get("highway") == "footway"
                                and (region != CATALUNYA or tags.get("name") == title))
            if not _usable(tags) or tags.get("highway") or tags.get("amenity") in ("parking", "parking_entrance"):
                continue
            if way.id in station_walls and way.is_closed() and tags.get("building") == "train_station":
                for ref in way.nodes:
                    options[ref.ref].update(station_walls[way.id])
            wid = "w"+str(way.id)
            parents = set(outlines[way.id])
            if wid in sites and way.is_closed():
                parents.add(wid)
            for parent in parents:
                for ref in way.nodes:
                    options[ref.ref].add((sites[parent], wid, False))

    if reviewed_area and reviewed_wall and reviewed_way:
        options[gate].add((stations[terminal], "w"+str(footway), True))
    usable, info = {}, {}
    nodes = osm.FileProcessor(str(source), osm.osm.NODE).with_filter(
        osm.filter.KeyFilter("entrance", "railway", "highway"))
    for node in nodes:
        if node.id not in options or len(options[node.id]) != 1 or not node.location.valid():
            continue
        parent, source_id, stop = next(iter(options[node.id]))
        tags = dict(node.tags)
        category = classify(tags, stop)
        direct = node.id == gate and source_id == "w"+str(footway)
        if direct and region == CATALUNYA and tags.get("level") == "0" and classify(tags, False) == "gate":
            category = "rail"
        if not category:
            continue
        y, x = round(node.location.lat*1e6), round(node.location.lon*1e6)
        if metres((y/1e6, x/1e6), (parent[5]/1e6, parent[6]/1e6)) > (450 if stop else 1200):
            continue
        role = category.upper() if category in ("entrance", "exit") else "GATE"
        name = tags.get("name", "") if stop else ""
        if direct:
            name = title
        chair = tags.get("wheelchair", "")
        usable[node.id] = (parent, y, x, role)
        info[node.id] = (source_id, category, chair if chair in _ACCESS else "",
                         name if public_label(name) and len(name) <= 50 else "")
    return usable, info


def compile_access(root, source, region):
    verify(source, region)
    pack = root / region
    output = pack / "entries.sqlite"
    meta = pack / "entries.json"
    if output.exists() or meta.exists():
        raise ValueError("Use a fresh regional staging area")
    spec = json.loads((pack / "roads.json").read_text(encoding="utf8"))
    if (spec["source"] != REGIONS[region][0] or spec["snapshotAt"] != OSM_DATE or
            digest(pack / "roads.sqlite") != spec["sha256"]):
        raise ValueError("Unexpected routing graph")
    with readonly(root / "catalogue.sqlite") as db:
        options, info = _collect(db, source, region)
    print("public entrances", len(options), flush=True)
    with readonly(pack / "roads.sqlite") as roads:
        found = _on_graph(roads, options)
    entries = []
    for node in sorted(found):
        parent, y, x, role = options[node]
        ident, label, city, district = parent[:4]
        entries.append((ident, "n"+str(node), city, district, label, y, x, role, *info[node]))
    with output.open("xb"):
        pass
    with closing(sqlite3.connect(output)) as conn, conn:
        conn.execute("pragma user_version=1")
        conn.execute("create table entry(parent text,id text,city text,district text,label text,y integer,"
                     "x integer,role text,relation_id text,category text,chair text,sign text,"
                     "primary key(parent,id)) without rowid")
        conn.executemany("insert into entry values(?,?,?,?,?,?,?,?,?,?,?,?)", entries)
    result = dict(snapshotAt=OSM_DATE, source=REGIONS[region][0], sha256=digest(output),
                  graphSha256=spec["sha256"], entries=len(entries), locations=len({i[0] for i in entries}),
                  wheelchairYes=sum(i[10] == "yes" for i in entries), bytes=output.stat().st_size)
    meta.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf8")
    return result


# In this stop_area the line suffix differentiates two namesakes. The generic
# compiler requires an exact sign match and consequently does not import it.
# These four r7646611 members were verified separately against the compiled
# graph and retain their own accessibility tags. The L5 doors (r7646625)
# connect to indoor stairs and have no equivalent verified outdoor link.
_SANTS_L3 = (
    (191785584, 41380926, 2141684, "portal", "yes", "Pl. Països Catalans / Numància / Ambulatori"),
    (191786230, 41382409, 2140159, "portal", "no", "Numància"),
    (2657766266, 41381093, 2141998, "portal", "yes", "Av. Josep Tarradellas"),
    (4332551986, 41380814, 2141727, "lift", "yes", ""),
)


def access(db, p):
    xy = (p["lat"], p["lon"])
    if pack_hint(xy) not in EUROPE:
        return []
    file = db.execute("pragma database_list").fetchone()[2]
    if not file:
        return []
    directory = local_pack(Path(file).parent, xy)
    result = []
    try:
        if (directory/"services.json").is_file():
            with readonly(directory/"services.sqlite") as info:
                row = info.execute("select fields from service where id=?", (p["id"],)).fetchone()
                if row and (v := json.loads(row[0]).get("wheelchair")) in _ACCESS:
                    p["wheelchair"] = v
        if not (directory/"entries.json").is_file():
            return []
        with readonly(directory/"entries.sqlite") as data:
            rows = list(data.execute("select * from entry where parent=? order by id limit 18", (p["id"],)))
            if (not rows and p["id"] == "n5312707122" and p.get("line") == "L3" and
                    p["city"] == "巴塞罗那" and p["name"] == "Sants Estació · L3"):
                rows = [(p["id"], "n"+str(n), p["city"], "", p["name"], y, x, "GATE", "r7646611",
                         category, chair, label) for n, y, x, category, chair, label in _SANTS_L3]
            for row in rows:
                parent, ident, city, district, label, y, x, role, relation, kind, chair, sign_name = row
                if (role not in _ROLES or (city, district, label) != (p["city"], p["district"], p["name"])):
                    continue
                marker = {"lift": "地面电梯", "portal": "地铁出入口", "rail": "铁路站房门点", "entrance": "步行入口",
                          "exit": "步行出口", "gate": "步行门点"}[kind]
                point = dict(id=ident, name=(sign_name or label)+" · "+marker, city=city, district=district,
                             lat=y/1e6, lon=x/1e6, crs="WGS84", role=role, kind=role.lower(),
                             confidence="high", pedestrianOnly=True, parentId=parent,
                             source=OSM, url=reference(ident)[1], parentUrl=reference(parent)[1],
                             snapshotAt=OSM_DATE, anchorSourceUrl=reference(relation)[1],
                             reason="门点与步行路网使用同一节点。无障碍情况仅限该点，设施运行与全程通行需另核")
                if chair in _ACCESS:
                    point["wheelchair"] = chair
                result.append(point)
        return result
    except (OSError, ValueError, KeyError, sqlite3.Error, TypeError):
        return []


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("data", type=Path)
    args.add_argument("source", type=Path)
    args.add_argument("--region", required=True, choices=EUROPE)
    cfg = args.parse_args()
    print(json.dumps(compile_access(cfg.data, cfg.source, cfg.region), ensure_ascii=False))

