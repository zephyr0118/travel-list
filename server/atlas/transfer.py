"""Directional reference points for exceptional large terminals."""
from __future__ import annotations

import time

from .common import OSM, OSM_DATE, coords, reference

SYX = "w92742740"
NOTICE = "https://gaj.sanya.gov.cn/gajsite/tpxw/202612/35ec8319fbd24fd8a18fb9885ffbe3b8.shtml"
# Each reference is amenity=taxi. These are sides of the airport, never a
# flight assignment, private-car drop-off or a verified ride-hailing stand.
_STANDS = (("n12246404902", "T1", 18.3091677, 109.4041771),
           ("n13987586393", "T3", 18.3087882, 109.3979641))


def airport(db, root, known, destination, deadline):
    from .walk import route
    options = []
    for ident, terminal, lat, lon in _STANDS:
        if time.monotonic() >= deadline:
            break
        point = dict(id=ident, lat=lat, lon=lon, crs="WGS84", confidence="high", source=OSM,
                     url=reference(ident)[1], snapshotAt=OSM_DATE, city=known["city"],
                     district=known["district"], parentId=SYX, kind="pickup", role="PICKUP",
                     name=f"凤凰机场 · {terminal} 侧出租车候车点", precision="pickup_reference",
                     anchorFor=known["name"], guideUrl=NOTICE,
                     reason="仅用于估算离开机场的车程，请核对航站楼和现场标识")
        leg = route(db, root, point, destination, "drive", deadline=deadline)
        if leg["status"] != "routed" or leg["startOffsetM"] > 20:
            continue
        leg["fromPoint"] = point
        options.append((terminal, leg))
    if not options:
        return None
    side, result = options[0]
    note = f"以 {side} 侧出租车候车点附近道路估算，未含排队。请核对航站楼和现场乘车区"
    if len(options) > 1:
        result["distanceRangeM"] = sorted(leg["distanceM"] for _, leg in options)
        result["durationRangeMinutes"] = sorted(leg["durationMinutes"] for _, leg in options)
        result["alternatives"] = [
            {field: leg[field] for field in ("fromPoint", "distanceM", "durationMinutes", "startOffsetM")}
            for _, leg in options[1:]
        ]
    if result.get("toPoint", {}).get("precision") == "road_connection":
        note += "。" + result["assumption"]
    result["assumption"] = note
    return result


def ferry_road(root, known, departure, deadline, avoid_steps):
    """An exact junction of two access roads and the public passenger footway.

    Guard the on-foot transfer with its own road search. It is explicitly
    excluded from the car leg. Do not send cars to the pier or freight quay.
    """
    from .roads import route_optional
    if known["id"] != "n5683003447":
        return None
    junction = (18.293856, 109.365706)
    a, b = (coords(known), junction) if departure else (junction, coords(known))
    _, path = route_optional(root, a, b, "walk", deadline, avoid_steps)
    if (not path or path["startOffsetM"] > 1 or path["endOffsetM"] > 1 or
            not 210 <= path["distanceM"] <= 240):
        return None
    node = "n13124568404"
    return dict(id=node, lat=junction[0], lon=junction[1], crs="WGS84", confidence="high", source=OSM,
                url=reference(node)[1], snapshotAt=OSM_DATE, city=known["city"], district=known["district"],
                parentId=known["id"], kind="street_point", role="STREET_POINT",
                name="肖旗港码头 · 接驳道路", precision="road_connection",
                anchorFor=known["name"], parentUrl=known["url"], footAccessUrl=reference("w1571491424")[1],
                footDistanceM=path["distanceM"], footDurationMinutes=path["durationMinutes"],
                reason="码头步道接入道路的位置，不能据此确认可以停车或上下客")

