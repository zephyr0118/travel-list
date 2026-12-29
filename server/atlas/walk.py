"""Read-only WA61 and optional OSM network router.

Never join polylines by coordinate. At a flyover a pair of OSM nodes can have
the same lat/lon but no connection. Offsets are reported separately, and no
straight line to a POI is added to the measured route.
"""
from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
from functools import lru_cache
import heapq
import math
from pathlib import Path
import re
import time
import zlib

from .common import OSM, OSM_DATE, COPYRIGHT, coords, metres, reference
from .places import access, canonical, reviewed_walkway

XY = tuple[float, float]
KINDS = ("SIGHT", "GATE", "WC", "REST", "WHARF", "LIFT", "STATION", "LOOKOUT", "HELP", "WATER")
NAMES = ("看点", "门或闸口", "卫生间", "休息点", "码头", "索道站", "交通站点", "观景点", "游客咨询", "饮水点")
_MODES = {"walk": "walk", "walking": "walk", "foot": "walk", "步行": "walk", "徒步": "walk",
          "bike": "bike", "cycle": "bike", "cycling": "bike", "骑行": "bike", "自行车": "bike",
          "drive": "drive", "driving": "drive", "taxi": "drive", "car": "drive",
          "打车": "drive", "驾车": "drive", "自驾": "drive", "出租车": "drive",
          "transit": "transit", "metro": "transit", "地铁": "transit", "bus": "transit", "公交": "transit",
          "rail": "rail", "train": "rail", "火车": "rail", "高铁": "rail",
          "ferry": "ferry", "轮渡": "ferry", "flight": "flight", "飞机": "flight"}
_LIMITS = {"walk": 45, "drive": 100, "bike": 70}
_METRES_PER_MINUTE = {"walk": 60, "bike": 200, "drive": 350}
_MAX_EDGES = 115_000


class BudgetExceeded(Exception):
    """A large search is an incomplete result, never a guessed route."""


def mode_key(mode):
    return _MODES.get(mode.strip().casefold(), "unknown") if isinstance(mode, str) and len(mode) <= 24 else "unknown"


def unpack(blob, magic):
    dec = zlib.decompressobj(wbits=31)
    data = dec.decompress(blob, 4_000_000)
    if not dec.eof or dec.unused_data or not data.startswith(magic):
        raise ValueError("Invalid compressed graph data")
    return data


class Reader:
    def __init__(self, data):
        self.data = data
        self.i = 4

    def uint(self, limit=2**63-1):
        value = 0
        for shift in range(0, 63, 7):
            n = self.data[self.i]
            self.i += 1
            value |= (n & 127) << shift
            if n < 128:
                if value > limit:
                    break
                return value
        raise ValueError("Invalid path data")

    def signed(self):
        n = self.uint()
        return (n >> 1) ^ -(n & 1)

    def done(self):
        if self.i != len(self.data):
            raise ValueError("Unexpected end of map")


def position(y, x):
    if abs(y) > 85_000_000 or abs(x) > 180_000_000:
        raise ValueError("Invalid public OSM coordinate")
    return y / 1e6, x / 1e6


@dataclass(frozen=True, slots=True)
class Site:
    ref: int
    parent: int
    xy: XY
    kind: int
    name: str

    def to_point(self, poi):
        ident = ("w" if self.ref < 0 else "n") + str(abs(self.ref))
        source, url = reference(ident)
        result = dict(id=ident, name=self.name or NAMES[self.kind], kind=KINDS[self.kind],
                      role=KINDS[self.kind], lat=self.xy[0], lon=self.xy[1], crs="WGS84",
                      city=poi["city"], district=poi["district"], source=source, url=url,
                      snapshotAt=OSM_DATE, confidence="high")
        if self.parent:
            result["parentId"] = ("w" if self.parent < 0 else "n") + str(abs(self.parent))
        return result


@lru_cache(maxsize=20)
def tile(file: Path, offset: int, size: int):
    if not (0 < size <= 2_000_000 and offset >= 0):
        raise ValueError("Invalid path index")
    with file.open("rb") as f:
        f.seek(offset)
        reader = Reader(unpack(f.read(size), b"WA61"))
    nodes, edges, sites = {}, [], []
    ref = y = x = 0
    for _ in range(reader.uint(120_000)):
        ref += reader.uint()
        y += reader.signed()
        x += reader.signed()
        nodes[ref] = position(y, x)
    ids = list(nodes)
    a = 0
    for _ in range(reader.uint(120_000)):
        code = reader.uint(2_000_000)
        a += code >> 4
        b = a + reader.signed()
        if min(a, b) < 0 or not code & 3:
            raise ValueError("Invalid directed edge")
        edges.append((ids[a], ids[b], code & 15))
    for _ in range(reader.uint(120_000)):
        ident, parent = reader.signed(), reader.signed()
        xy = position(reader.signed(), reader.signed())
        kind = reader.uint(len(KINDS)-1)
        length = reader.uint(1024)
        label = reader.data[reader.i:reader.i+length].decode()
        reader.i += length
        sites.append(Site(ident, parent, xy, kind, label))
    reader.done()
    return nodes, edges, sites


def bounds(a: XY, b: XY, margin=650):
    y = margin / 111195
    x = y / max(.09, math.cos(math.radians((a[0]+b[0])/2)))
    return (math.floor((min(a[0], b[0])-y) * 100), math.floor((max(a[0], b[0])+y) * 100),
            math.floor((min(a[1], b[1])-x) * 100), math.floor((max(a[1], b[1])+x) * 100))


def neighbourhood(db, root, area, deadline):
    y0, y1, x0, x1 = area
    if (y1-y0+1) * (x1-x0+1) > 450:
        raise BudgetExceeded
    rows = db.execute("select region,offset,size from tile where y between ? and ? and x between ? and ?", area)
    for region, offset, size in rows:
        if time.monotonic() >= deadline:
            raise BudgetExceeded
        if not re.fullmatch(r"[a-z]{2,20}", region):
            raise ValueError("Invalid region")
        yield tile(root / "walk" / (region+".bin"), offset, size)


@dataclass(frozen=True, slots=True)
class Snap:
    edge: tuple[int, int, float, int]
    t: float
    xy: XY
    offset: float

    def links(self, departure):
        a, b, length, flags = self.edge
        if self.t == 0 or self.t == 1:
            yield a if self.t == 0 else b, 0.0, 0
            return
        if flags & (2 if departure else 1):
            yield a, length * self.t, flags
        if flags & (1 if departure else 2):
            yield b, length * (1 - self.t), flags


class Graph:
    """A bounded, task-local graph, with A* over directed OSM edges."""
    def __init__(self, deadline, mode="walk", avoid_steps=False):
        self.deadline = deadline
        self.mode = mode
        self.avoid_steps = avoid_steps
        self.nodes = {}
        self.neighbors = defaultdict(list)
        self.sites = {}
        self.buckets = defaultdict(list)
        self.edges = 0
        self.snaps = {}

    def add(self, nodes, edges, sites=()):
        if (self.edges + len(edges) > _MAX_EDGES or len(self.nodes) + len(nodes) > _MAX_EDGES * 1.4 or
                time.monotonic() >= self.deadline):
            raise BudgetExceeded
        self.nodes.update(nodes)
        self.sites.update((s.ref, s) for s in sites)
        for a, b, flags in edges:
            if not flags & 3 or self.avoid_steps and flags & 4:
                continue
            start, end = self.nodes[a], self.nodes[b]
            if a == b or start == end:
                continue
            length = metres(start, end)
            if length > 1800:
                continue
            if flags & 1:
                self.neighbors[a].append((b, length, flags))
            if flags & 2:
                self.neighbors[b].append((a, length, flags))
            self.edges += 1
            self.buckets[(math.floor((start[0]+end[0])*50), math.floor((start[1]+end[1])*50))].append(
                (a, b, length, flags))

    def candidates(self, xy):
        if xy in self.snaps:
            return self.snaps[xy]
        scale = math.cos(math.radians(xy[0]))
        matches = {}
        threshold = (_LIMITS[self.mode] / 111195) ** 2
        y0, y1, x0, x1 = bounds(xy, xy, 1020)
        for yy in range(y0, y1+1):
            for xx in range(x0, x1+1):
                if time.monotonic() >= self.deadline:
                    raise BudgetExceeded
                for edge in self.buckets.get((yy, xx), ()):
                    a, b = self.nodes[edge[0]], self.nodes[edge[1]]
                    dy, dx = b[0]-a[0], (b[1]-a[1])*scale
                    y, x = xy[0]-a[0], (xy[1]-a[1])*scale
                    denom = dx*dx + dy*dy
                    if not denom:
                        continue
                    t = min(1.0, max(0.0, (x*dx+y*dy) / denom))
                    off = (x-dx*t)**2 + (y-dy*t)**2
                    if off > threshold:
                        continue
                    projected = (a if t == 0 else b if t == 1 else (a[0]+dy*t, a[1]+(b[1]-a[1])*t))
                    ref = edge[0] if t == 0 else edge[1] if t == 1 else edge
                    matches[ref] = Snap(edge, t, projected, math.sqrt(off)*111195)
        options = sorted(matches.values(), key=lambda s: s.offset)[:8]
        # A point lying exactly on a mapped edge, including a one-way path
        # or a gate, must not be moved across a barrier to find another road.
        if options:
            first = options[0].offset
            slack = {"walk": 12, "bike": 18, "drive": 25}[self.mode]
            options = options[:1] if first <= 1 else [s for s in options if s.offset <= first + slack]
        self.snaps[xy] = options
        return options

    def snap(self, xy):
        options = self.candidates(xy)
        return options[0] if options else None

    def prepare(self, node):
        """Optional country-scale graphs bring in incident roads on demand."""

    def search(self, a, b, *, alternatives=False):
        if time.monotonic() >= self.deadline:
            raise BudgetExceeded
        starts, ends = self.candidates(a), self.candidates(b)
        if not starts or not ends:
            return None
        if not alternatives:
            starts, ends = starts[:1], ends[:1]
        air = metres(a, b)
        max_offsets = max(12.0, .35 * air)
        if starts[0].offset + ends[0].offset > max_offsets:
            return None
        if starts[0].xy == ends[0].xy:
            return None
        # Bound absurd detours when the local graph has gaps. This can
        # intentionally return a schematic instead of a real but impractical
        # detour, e.g. crossing a valley without a verified footbridge.
        detour = {"walk": 4.0*air+200, "bike": 4.0*air+500, "drive": 5.0*air+700}[self.mode]
        weight = 5.0
        def result(points, length, flags, start, end):
            if length < 1 or len(points) > 4000 or length > detour:
                return None
            route = route_result(points, length, self.mode, start.offset, end.offset, flags)
            if start != starts[0] or end != ends[0]:
                route.update(alternativeSnap=True, reason="采用附近可连通路段，首尾偏移已列出，未计入路程和用时")
            return route

        # Minimise network length plus a penalty for a more distant snap.
        # The penalty is never reported as distance or time.
        goals = defaultdict(list)
        best_direct, total = None, math.inf
        for end in ends:
            for ref, cost, flags in end.links(False):
                goals[ref].append((end, cost, flags))
            for start in starts:
                if start.offset+end.offset > max_offsets or start.edge != end.edge or start.xy == end.xy:
                    continue
                if start.edge[3] & (1 if start.t < end.t else 2):
                    length = abs(start.t-end.t)*start.edge[2]
                    objective = length + weight*(start.offset + end.offset)
                    if 1 <= length <= detour and objective < total:
                        total = objective
                        best_direct = result([start.xy, end.xy], length, start.edge[3], start, end)
        queue, best, previous = [], {}, {}
        def visit(node, cost, prev, flags, index):
            if cost >= best.get(node, math.inf):
                return
            best[node], previous[node] = cost, (prev, flags)
            heapq.heappush(queue, (cost + metres(self.nodes[node], b), cost, node, index))

        for i, start in enumerate(starts):
            for node, cost, flags in start.links(True):
                visit(node, cost+weight*start.offset, None, flags, i)
        target, count = None, 0
        while queue:
            count += 1
            if count % 256 == 0 and (time.monotonic() >= self.deadline or count > 160_000):
                raise BudgetExceeded
            lower, cost, node, index = heapq.heappop(queue)
            if lower >= total or lower > detour+weight*max_offsets:
                break
            if cost != best[node]:
                continue
            start = starts[index]
            for end, tail, flags in goals.get(node, ()):
                objective = cost + tail + weight*end.offset
                length = objective - weight*(start.offset+end.offset)
                if (1 <= length <= detour and start.offset+end.offset <= max_offsets and
                        objective < total and start.xy != end.xy):
                    total, target = objective, (node, start, end, length, flags)
            self.prepare(node)
            for neighbor, length, flags in self.neighbors.get(node, ()):
                visit(neighbor, cost + length, node, flags, index)
        if target is None:
            return best_direct
        node, start, end, length, combined = target
        points = [end.xy]
        while node is not None:
            if points[-1] != self.nodes[node]:
                points.append(self.nodes[node])
            node, flags = previous[node]
            combined |= flags
        if points[-1] != start.xy:
            points.append(start.xy)
        return result(list(reversed(points)), length, combined, start, end)


def route_result(points, length, mode, start_offset, end_offset, flags=0):
    speed = _METRES_PER_MINUTE[mode]
    caution = ("已按地图步道连通，未计接驳和停留时间，通行以现场为准" if mode == "walk" else
               "离线道路参考，不含实时路况、临时管制、等候和停车")
    return dict(status="routed", code="osm_graph", geometry=[[round(y, 7), round(x, 7)] for y, x in points],
                distanceM=round(length), durationMinutes=max(1, math.ceil(length/speed)),
                durationEstimated=True, assumedMetresPerMinute=speed, mode=mode, crs="WGS84",
                startOffsetM=round(start_offset), endOffsetM=round(end_offset), stairs=bool(flags & 4),
                slopes=bool(flags & 8), source=OSM, sourceUrl=COPYRIGHT, snapshotAt=OSM_DATE,
                reason=caution, checkedAt=int(time.time()))


def fallback(a, b, mode, code, reason):
    have = bool(a and b and a != b)
    return dict(status="schematic" if have else "missing", code=code, mode=mode, crs="WGS84",
                geometry=[list(a), list(b)] if have else [], distanceM=None, durationMinutes=None,
                durationEstimated=False, source="计划点位示意" if have else "无路线",
                airDistanceM=round(metres(a, b)) if have else None,
                checkedAt=int(time.time()), reason=reason)


def endpoint(db, root, supplied, other, departure, mode, deadline, avoid_steps):
    if (avoid_steps and supplied.get("wheelchair") == "no" and
            supplied.get("role") in {"GATE", "EXIT", "ENTRANCE"}):
        return None
    current = canonical(db, supplied)
    if not current:
        if mode == "walk" and supplied.get("role") == "STREET":
            # The older receipt must retain its original coordinates.
            # Use an actual node of the reviewed way for the walk only.
            way = reviewed_walkway(db, supplied)
            if way:
                from .streets import component, marker_at
                nodes, edges = component(root, way, deadline, avoid_steps)
                xy = coords(supplied)
                if edges:
                    ref = min(nodes, key=lambda n: (metres(nodes[n], xy),n))
                    if 0 < metres(nodes[ref], xy) <= 35 and metres(nodes[ref], other) >= 25:
                        return dict(marker_at(supplied, ref, nodes[ref]),pedestrianOnly=True,
                                    anchorFor=supplied["name"],anchorSourceUrl=way["url"],
                                    precision="street_frontage")
        return None if (supplied.get("role") in {"AREA", "STREET", "PEAK"} or
                        supplied.get("precision") == "street") else supplied
    if (mode == "walk" and departure and current["id"] == "w195061277" and current["name"] == "清晖园"
            and current["city"] == "佛山市" and current["district"] == "顺德区"):
        # Wall 1312414999 and footway 1489129222 intersect at the mapped
        # exit. Not the emergency door or an entrance in the opposite direction.
        node = "n12147674447"
        return dict(id=node, name="清晖园 · 出口旁步道",city=current["city"],district=current["district"],
                    kind="street_point",role="STREET_POINT",precision="street_frontage",pedestrianOnly=True,
                    anchorFor=current["name"],anchorSourceUrl=reference("w1489129222")[1],parentId=current["id"],
                    lat=22.838456,lon=113.250508,crs="WGS84",source=OSM,url=reference(node)[1],
                    snapshotAt=OSM_DATE,confidence="high")
    if mode == "drive" and (current["kind"] == "street" or current["id"] == "w190203443"):
        from .streets import road_endpoint
        return road_endpoint(root, current, other, departure, deadline)
    if mode == "drive" and current["id"] == "n5683003447":
        from .transfer import ferry_road
        return ferry_road(root, current, departure, deadline, avoid_steps)
    if current["role"] == "STREET" and mode == "walk":
        if current["kind"] == "walkway":
            # Midpoint of a short, named, bidirectional pedestrian OSM
            # way. It has to lie directly on this graph, see offset guard.
            return current
        from .streets import endpoint as street_endpoint
        return street_endpoint(root, current, other, deadline, avoid_steps)
    if current["role"] == "STATION":
        if current["id"] == "n5313865123":
            # The L5 stop-area gates lead into the indoor circulation level.
            # An adjacent roof-level driveway is not a public entrance.
            return None
        doors = access(db, current["id"], known=current)
        # Pick-up stands are directional. A taxi arrival must not use a
        # taxi boarding queue as if it were an authorised drop-off point.
        if mode == "drive" and departure:
            pickup = [p for p in doors if p["role"] == "PICKUP"]
            if pickup:
                return min(pickup, key=lambda p: metres(coords(p), other))
        gates = [p for p in doors if p["role"] == "GATE" and (mode == "walk" or not p.get("pedestrianOnly"))]
        if (current["id"] == "n448465221" and supplied.get("precision") == "building" and
                supplied.get("arrivalGate") == "n9293688326"):
            # The opposite concourse is not interchangeable with this shop.
            return next((p for p in gates if p["id"] == "n9293688326"), None)
        if gates and current["kind"] in {"station", "train_station", "metro"}:
            if avoid_steps:
                gates = [p for p in gates if p.get("wheelchair") != "no"]
                if not gates:
                    return None
            return min(gates, key=lambda p: (avoid_steps and p.get("wheelchair") != "yes", metres(coords(p), other)))
    if current["role"] in {"AREA", "STREET", "PEAK", "SUBJECT"} or (
            current["kind"] in {"mall", "restaurant", "hotel"} and mode == "walk"):
        doors = access(db, current["id"], known=current)
        roles = ("EXIT", "GATE") if departure else ("ENTRANCE", "GATE")
        eligible = [p for p in doors if p["role"] in roles and
                    (mode == "walk" or not p.get("pedestrianOnly"))]
        if eligible:
            if avoid_steps:
                eligible = [p for p in eligible if p.get("wheelchair") != "no"]
                if not eligible:
                    return None
            return min(eligible, key=lambda p: (avoid_steps and p.get("wheelchair") != "yes", metres(coords(p), other)))
        if mode == "walk" and not any(p["role"] in {"GATE", "ENTRANCE", "EXIT"} for p in doors):
            from .waypoints import walk_frontage
            frontage = walk_frontage(current)
            if frontage:
                return frontage
        if current["role"] not in {"SUBJECT", "BRANCH"}:
            return None
    return current


def route(db, root, origin, destination, mode="walk", *, avoid_steps=False, deadline=None):
    start, end = coords(origin), coords(destination)
    mode = mode_key(mode)
    if not start or not end or start == end:
        return fallback(start, end, mode, "coordinates", "缺少两个不同的 WGS84 地点，未转换或推算坐标")
    if mode not in _LIMITS:
        return fallback(start, end, mode, "provider", "缺少该方式的运营路线或班次，连线仅表示顺序")
    from .common import locality
    cities = [locality(p["city"]) if isinstance(p.get("city"), str) else "" for p in (origin, destination)]
    if (set(cities) == {"新加坡", "新山"} or
            all(cities) and cities[0] != cities[1] and set(cities) & {"香港", "澳门"}):
        return fallback(start, end, mode, "border", "跨境需单独核对通关、换乘和口岸情况，未按普通街道路程测算")
    if any(p.get("kind") == "border_terminal" or p.get("id") == "w581117553" for p in (origin, destination)):
        return fallback(start, end, mode, "border", "仅确认口岸建筑或换乘区，未核实进出方向和开放通道")
    corner = any(p.get("precision") in ("street_corner", "street_frontage") for p in (origin, destination))
    if (corner or origin.get("pedestrianOnly") or destination.get("pedestrianOnly")) and mode != "walk":
        return fallback(start, end, mode, "pedestrian", "仅核实街口步行接驳，未确认可停车或骑行")
    from .guides import ORDERED
    palace = frozenset(ORDERED["r9511883"] + ("w40343947", "r9511883", "n3884441391"))
    island = {"r10994474", "r9964491", "w164669129", "w1243692708", "w905761398",
              "w164687749", "w641097234", "w1526681210"}
    one, two = origin.get("id"), destination.get("id")
    if not isinstance(one, str) or not isinstance(two, str):
        one = two = ""
    if mode != "walk" and ((one in palace and two in palace) or one in island or two in island):
        return fallback(start, end, mode, "pedestrian", "景区内按步行方式核对，未采用穿越景区的车辆路线")
    if (one in palace and two in palace and one in {"w638741722", "w40343947"} and
            two not in {"r9511883", "n3884441391"}):
        return fallback(start, end, mode, "gate_direction", "此门为参观出口，需经院外道路另行前往入口")
    if metres(start, end) > {"walk": 14_000, "drive": 85_000, "bike": 30_000}[mode]:
        return fallback(start, end, mode, "range", "超出当前路网查询范围，连线仅表示顺序")
    if deadline is None:
        deadline = time.monotonic() + 2.1
    try:
        if time.monotonic() >= deadline:
            raise BudgetExceeded
        if "n5313865123" in {one, two}:
            metro = canonical(db, origin if one == "n5313865123" else destination)
            if metro and metro.get("line") == "L5":
                message = (metro["reason"] if "n2158044594" in {one, two} and mode == "walk" else
                           "L5 站厅位于铁路站内，未核实通往室外道路的完整换乘路径")
                return dict(fallback(start, end, mode, "station_transfer", message),
                            sourceUrl=metro["guideUrl"])
        if mode == "walk" and {one, two} == {"r22578412", "w743812645"}:
            from . import corridor
            if canonical(db, origin) and canonical(db, destination):
                path = corridor.route(root, reverse=one == corridor.HOTEL)
                if path:
                    return path
        if mode == "drive" and one == "w92742740":
            from .transfer import airport
            known = canonical(db, origin)
            if known:
                return (airport(db, root, known, destination, deadline) or
                        fallback(start, end, mode, "pickup", "未找到可核算的机场候车点，请核对航站楼和乘车区"))
        first = endpoint(db, root, origin, end, True, mode, deadline, avoid_steps)
        last = endpoint(db, root, destination, start, False, mode, deadline, avoid_steps)
        if not first or not last:
            return fallback(start, end, mode, "area", "景区范围或街道中心不能用作出入口，未绘制导航路径")
        a, b = coords(first), coords(last)
        from .roads import route_optional
        covered, path = route_optional(root, a, b, mode, deadline, avoid_steps)
        if not covered and mode == "walk":
            area = bounds(a, b, min(1850, max(650, metres(a, b)*.32)))
            graph = Graph(deadline, mode, avoid_steps)
            for chunk in neighbourhood(db, root, area, deadline):
                graph.add(*chunk)
            path = graph.search(a, b, alternatives=True) if graph.edges else None
            covered = bool(graph.edges)
        if path:
            walkway = any(p.get("kind") == "walkway" for p in (first,last))
            if walkway and any(p.get("kind") == "walkway" and path[side] > 1 for p, side in (
                    (first, "startOffsetM"), (last, "endOffsetM"))):
                return fallback(start, end, mode, "street", "步行路段未接入当地路网，未绘制通行路径")
            connections = [(p, side) for p, side in ((first, "startOffsetM"), (last, "endOffsetM"))
                           if p.get("precision") == "road_connection"]
            if any(path[side] > 1 for p, side in connections):
                return fallback(start, end, mode, "street", "未连通实际街口，未绘制车辆路线")
            path["airDistanceM"] = round(metres(a, b))
            if a != start:
                path["fromPoint"] = first
            if b != end:
                path["toPoint"] = last
            if mode == "walk" and (first.get("role") == "STREET_POINT" or last.get("role") == "STREET_POINT"):
                path["assumption"] = ("相邻地点就在街口，从街内一处已标注路段核算步行，未含逛街停留"
                                      if first.get("interior") or last.get("interior") else
                                      "以靠近相邻地点的已定位步行街节点接驳，未含逛街路程")
            if walkway:
                path["assumption"] = "步行至已标注的步道位置，未含逛街和停留时间"
            if corner:
                path["assumption"] = "仅按公开街口核算步行，未到建筑入口。请沿人行道通行，按现场指引过街"
            if any(p.get("precision") == "street_frontage" for p in (first, last)):
                if any(p.get("precision") == "street_frontage" and path[side] > 1 for p, side in (
                        (first, "startOffsetM"), (last, "endOffsetM"))):
                    return fallback(start, end, mode, "street", "临街点未接入步行路网，未绘制通行路径")
                path["assumption"] = ("步行只核算到附近临街路段，未含前往实际入口的路程。"
                                      "进出、逛街请另留时间，沿人行道通行，按现场指引过街")
            if mode == "drive" and (first.get("role") in {"GATE", "PICKUP"} or last.get("role") == "GATE"):
                path["assumption"] = ("以标注出租车候车点附近道路为起点，按现场指引上车"
                                      if first.get("role") == "PICKUP" else
                                      "核算至站房或景点门外的可通行路段，停车和上下客位置以现场标识为准")
            if connections:
                pier = next((p for p, _ in connections if p.get("footDistanceM")), None)
                where = "桥边" if any(p.get("footAccessUrl") for p, _ in connections) else "街口"
                prefix = (f"仅核算肖旗港接驳道路的车程，未含码头步道约 {pier['footDistanceM']} 米。"
                          if pier else f"仅核算{where}附近可通行道路的车程。")
                path["assumption"] = prefix + "未确认可停车或上下客，请按现场指引步行和过街"
            if avoid_steps and mode == "walk":
                warning = "仅避开地图已标注台阶，坡度、路缘与电梯状态未经现场核实"
                if any(p.get("wheelchair") == "no" and p.get("id") == "w81671139"
                       for p in (origin, destination)):
                    warning = "城门博物馆标注轮椅无法通行，仅核算室外步道。" + warning
                path["avoidSteps"] = True
                path["assumption"] = "。".join(filter(None, (path.get("assumption"), warning)))
            return path
        if covered:
            return fallback(start, end, mode, "disconnected", "端点离路较远或地图未连通，连线仅表示顺序")
        return fallback(start, end, mode, "coverage", "当地缺少可用的该方式路网，连线仅表示顺序")
    except BudgetExceeded:
        return fallback(start, end, mode, "range", "查询范围过大，未完成路径核对")

