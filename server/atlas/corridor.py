"""One surveyed pedestrian segment with mode-specific access.

The default road compiler remains conservative about general prohibitions.
A single reviewed public foot route on a shared path is usable only when
the pinned way, every node and the restriction check agree. Never simulate
a hotel exit, a crossing or the continuation of this path on another road.
"""
from __future__ import annotations

import hashlib
import json
import sqlite3

from .common import OSM, OSM_DATE, metres, readonly, reference

WAY = 302424120
PROMENADE = "r22578412"
HOTEL = "w743812645"
PUBLIC_GUIDE = "https://english.sanya.gov.cn/syen/routes/202308/0d88df641cbb439d9ba7e06f2b2013d9.shtml"
HOTEL_GUIDE = "https://www.marriott.com.cn/hotels/syxfp-four-points-hainan-sanya/overview/"
_FIRST, _LAST = 3066813758, 3066813804
_NODES = 50
_DIGEST = "767853a5c479985f0ebd148465ab1f78d92d70b0f24778c212ed0772fc2a5e5d"
_TAGS = {
    "name": "三亚湾绿道", "addr:city": "三亚", "addr:street": "三亚湾路",
    "highway": "cycleway", "access": "no", "motor_vehicle": "no",
    "foot": "yes", "bicycle": "designated", "oneway": "no", "lit": "yes",
    "maxspeed": "30", "surface": "paved", "width": "2",
}


def valid(rows):
    payload = json.dumps(rows, separators=(",", ":")).encode("ascii")
    return len(rows) == _NODES and hashlib.sha256(payload).hexdigest() == _DIGEST


def collect(source):
    """Exact tags also reject any access condition, barrier, new name or closure."""
    import osmium as osm
    ids = []
    for way in osm.FileProcessor(str(source), osm.osm.WAY).with_filter(osm.filter.IdFilter([WAY])):
        if dict(way.tags) != _TAGS:
            return []
        path = [n.ref for n in way.nodes]
        if path.count(_FIRST) != 1 or path.count(_LAST) != 1:
            return []
        ids = path[path.index(_FIRST):path.index(_LAST)+1]
    if len(ids) != _NODES or len(set(ids)) != len(ids):
        return []
    points = {}
    for node in osm.FileProcessor(str(source), osm.osm.NODE).with_filter(osm.filter.IdFilter(sorted(ids))):
        if not node.location.valid() or len(node.tags):
            return []
        points[node.id] = round(node.location.lat*1e6), round(node.location.lon*1e6)
    if len(points) != len(ids):
        return []
    rows = [(n, *points[n]) for n in ids]
    if not valid(rows):
        return []
    for rel in osm.FileProcessor(str(source), osm.osm.RELATION):
        tags = dict(rel.tags)
        if (not tags.get("type", "").startswith("restriction") and
                not any(k.startswith(("restriction", "access", "foot", "oneway")) or
                        "conditional" in k or k == "opening_hours" for k in tags)):
            continue
        if any((m.type == "w" and m.ref == WAY) or (m.type == "n" and m.ref in points)
               for m in rel.members):
            return []
    return rows


def load(root):
    if not (root/"entries.json").is_file():
        return []
    try:
        with readonly(root/"entries.sqlite") as db:
            rows = [tuple(row) for row in db.execute(
                "select node,y,x from corridor where way=? order by seq limit 51", (WAY,))]
        return rows if valid(rows) else []
    except (OSError, ValueError, TypeError, sqlite3.Error):
        return []


def route(root, *, reverse=False, inside=False):
    """A delineated section on the seaward side only, in either direction."""
    from .walk import route_result
    rows = load(root)
    if not rows:
        return None

    def marker(index, name, parent, anchor):
        node, y, x = rows[index]
        ident = "n"+str(node)
        return dict(id=ident, name=name, lat=y/1e6, lon=x/1e6, crs="WGS84", confidence="high",
                    kind="street_point", role="STREET_POINT", city="三亚市", district="天涯区",
                    anchorFor=anchor, parentId=parent, pedestrianOnly=True, precision="street_frontage",
                    source=OSM, url=reference(ident)[1], parentUrl=reference(parent)[1],
                    guideUrl=PUBLIC_GUIDE, anchorSourceUrl=HOTEL_GUIDE if parent == HOTEL else PUBLIC_GUIDE,
                    snapshotAt=OSM_DATE, reason="海侧绿道上的步行参考点，请按现场开放情况通行")

    west = marker(0, "椰梦长廊 · 海侧绿道西段", PROMENADE, "椰梦长廊")
    east = marker(-1, "三亚湾绿道 · 福朋酒店对面", PROMENADE if inside else HOTEL,
                  "椰梦长廊" if inside else "三亚福朋喜来登酒店")
    if reverse:
        rows.reverse()
        west, east = east, west
    points = [(y/1e6, x/1e6) for _, y, x in rows]
    length = sum(metres(p, q) for p, q in zip(points, points[1:]))
    result = route_result(points, length, "walk", 0, 0)
    note = ("沿三亚湾绿道海侧步行，留意骑行者。未含过街与停留" if inside else
            "只核算酒店对面海侧绿道至椰梦长廊标记之间的路程，未含酒店出入和过街。请按现场指引安全过街")
    result.update(airDistanceM=round(metres(points[0], points[-1])), network="OSM",
                  fromPoint=west, toPoint=east, assumption=note, reason=note,
                  wayUrl=reference("w"+str(WAY))[1], guideUrl=PUBLIC_GUIDE)
    return result

