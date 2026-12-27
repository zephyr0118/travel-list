"""Exact-name discovery and connected pedestrian street components (SI61)."""
from __future__ import annotations

from bisect import bisect_right
from collections import defaultdict
from functools import lru_cache
from hashlib import sha256
import heapq
import math
import struct
import time
from unicodedata import normalize

from .common import coords, metres, OSM_DATE, readonly, reference
from .walk import Reader, BudgetExceeded, position, route_result, unpack


def names(file, name):
    label = normalize("NFKC", name.strip()).lower()
    digest = sha256(label.encode("utf8")).digest()[:12]
    with file.open("rb") as stream:
        magic, count = struct.unpack(">4sI", stream.read(8))
        if magic != b"SK61" or not 1 <= count <= 500_000:
            raise ValueError("Invalid street directory")
        lo, hi = 0, count
        while lo < hi:
            i = (lo+hi)//2
            stream.seek(8+16*i)
            if stream.read(12) < digest:
                lo = i+1
            else:
                hi = i
        refs = set()
        stream.seek(8+16*lo)
        while lo < count and len(refs) <= 1000:
            prefix, way = struct.unpack(">12sI", stream.read(16))
            if digest != prefix:
                break
            refs.add(way)
            lo += 1
        return refs


@lru_cache(maxsize=2)
def index(file):
    with file.open("rb") as stream:
        magic, count = struct.unpack(">4sI", stream.read(8))
        if magic != b"SI61" or not 1 <= count <= 100_000:
            raise ValueError("Invalid street geometry")
        pages = list(struct.iter_unpack(">qii", stream.read(16*count)))
        return [p[0] for p in pages], pages


def runs(file, refs, deadline):
    keys, pages = index(file)
    selected = {bisect_right(keys, way)-1 for way in refs}
    if len(selected) > 100:
        raise BudgetExceeded
    with file.open("rb") as stream:
        for i in sorted(selected):
            if i < 0:
                continue
            if time.monotonic() > deadline:
                raise BudgetExceeded
            first, offset, size = pages[i]
            if not 1 <= size <= 2_000_000:
                raise ValueError("Invalid way index")
            stream.seek(offset)
            reader = Reader(unpack(stream.read(size), b"SW61"))
            way = 0
            for n in range(reader.uint(160)):
                way += reader.uint()
                code = reader.uint()
                flags = code & 15
                if not flags & 3 or code >> 4 > 20_000 or (not n and way != first):
                    raise ValueError("Invalid way direction")
                for _ in range(code >> 4):
                    ref = y = x = 0
                    nodes = []
                    for _ in range(reader.uint(100_000)):
                        ref += reader.signed()
                        y += reader.signed()
                        x += reader.signed()
                        if way in refs:
                            nodes.append((ref, position(y, x)))
                    if len(nodes) > 1:
                        yield way, flags, nodes
            reader.done()


def component(root, marker, deadline, avoid_steps=False):
    folder, xy = root / "walk", coords(marker)
    seed_id = int(marker["id"][1:]) if marker["id"].startswith("w") else None
    refs = names(folder / "streetkeys.bin", marker["name"])
    if seed_id:
        refs.add(seed_id)
    if len(refs) > 100:
        refs = {seed_id} if seed_id else set()
    links, nodes, children, seeds = [], {}, defaultdict(list), []
    for way, flags, run in runs(folder / "streets.bin", refs, deadline):
        if avoid_steps and flags & 4:
            continue
        if not any(metres(xy, p) < 2600 for _, p in run):
            continue
        for ref, p in run:
            nodes[ref] = p
            children[ref].append(len(links))
        nearest = min(metres(xy, p) for _, p in run)
        if (way == seed_id and nearest < 400) or not seed_id and nearest < 65:
            seeds.append((nearest, len(links)))
        links.append((flags, run))
        if len(nodes) > 12_000:
            raise BudgetExceeded
    if not seeds:
        return {}, {}
    queue, selected = [min(seeds)[1]], set()
    connected, adjacency = {}, defaultdict(list)
    while queue:
        i = queue.pop()
        if i in selected:
            continue
        selected.add(i)
        flags, run = links[i]
        for ref, p in run:
            if ref not in connected:
                queue.extend(children[ref])
                connected[ref] = p
        for (a, p), (b, q) in zip(run, run[1:]):
            length = metres(p, q)
            if flags & 1:
                adjacency[a].append((b, length, flags))
            if flags & 2:
                adjacency[b].append((a, length, flags))
    return connected, adjacency


def marker_at(marker, ref, xy):
    ident = "n"+str(ref)
    source, url = reference(ident)
    return dict(id=ident, name=marker["name"]+" · 步行路段", kind="street_point", role="STREET_POINT",
                parentId=marker["id"], lat=xy[0], lon=xy[1], city=marker["city"], district=marker["district"],
                source=source, url=url, snapshotAt=OSM_DATE, confidence="high", crs="WGS84")


# These two short pedestrian links join the ends of 情人桥 to the adjacent roads.
# They must remain routable on foot, including the same road and street IDs.
_BRIDGE_LINKS = {
    "w190203443": (
        ("w190252397", (1036704381, 1036467543, 5260394297)),
        ("w89384440", (1036704462, 2008040420, 10279466885))),
}


def road_endpoint(root, marker, towards, departure, deadline):
    """Use an actual street terminal also present on a directional road.

    Proximity to a carriageway or visually crossing another road is not enough.
    Never use an interior sample or imply the junction permits stopping.
    """
    from .roads import RoadGraph
    if (marker["kind"] != "street" and marker["id"] not in _BRIDGE_LINKS or
            not (root/"roads.json").is_file()):
        return None
    nodes, edges = component(root, marker, deadline)
    if not edges:
        return None
    peers = defaultdict(set)
    for v, links in edges.items():
        for n, *_ in links:
            peers[v].add(n)
            peers[n].add(v)
    endpoints = [v for v in nodes if len(peers[v]) == 1 and metres(coords(marker), nodes[v]) < 1800]
    if not 1 <= len(endpoints) <= 6:
        return None
    with readonly(root/"roads.sqlite") as db:
        if db.execute("pragma user_version").fetchone()[0] != 1:
            return None
        roads = RoadGraph(db, deadline, "drive", False)
        paths = RoadGraph(db, deadline, "walk", False)
        candidates = []
        for v in endpoints:
            paths.around(nodes[v], True)
            trail = (v,)
            via = ""
            if marker["id"] in _BRIDGE_LINKS:
                match = next((b for b in _BRIDGE_LINKS[marker["id"]] if b[1][0] == v), None)
                if not match:
                    continue
                via, trail = match
            if (v not in paths.nodes or metres(paths.nodes[v], nodes[v]) > 1 or
                    not any(n in peers[v] and flags & 3 == 3 for n, _, flags in paths.neighbors.get(v, ()))):
                continue
            if not all(any(n == b and flags & 3 == 3 for n, _, flags in paths.neighbors.get(a, ()))
                       for a,b in zip(trail, trail[1:])):
                continue
            ref = trail[-1]
            xy = paths.nodes[ref]
            roads.around(xy, True)
            if ref not in roads.nodes or metres(roads.nodes[ref], xy) > 1:
                continue
            if departure:
                connected = any(n not in nodes for n, *_ in roads.neighbors.get(ref, ()))
            else:
                connected = any(n == ref for j, links in roads.neighbors.items() if j not in nodes
                                for n, *_ in links)
            if not connected:
                continue
            label = marker["name"] + (" · 桥边道路" if via else " · 街口附近道路")
            result = dict(marker_at(marker, ref, xy), precision="road_connection", name=label,
                          anchorFor=marker["name"], parentUrl=marker["url"],
                          reason="仅核算道路里程，停车和上下客位置需另核")
            if via:
                result["footAccessUrl"] = reference(via)[1]
            candidates.append((metres(towards, xy), ref, result))
        return min(candidates)[2] if candidates else None


def endpoint(root, marker, towards, deadline, avoid_steps):
    nodes, graph = component(root, marker, deadline, avoid_steps)
    if not graph:
        return None
    ref = min(nodes, key=lambda n: metres(towards, nodes[n]))
    # At a junction the nearest street node may already be the destination.
    # A genuine node on the named street near its recorded midpoint makes the
    # approach explicit. Never add an arbitrary offset or draw a connector.
    if metres(towards, nodes[ref]) < 25:
        marker_xy = coords(marker)
        inner = min(nodes, key=lambda n: metres(marker_xy, nodes[n]))
        if metres(marker_xy, nodes[inner]) < 120 and 25 < metres(towards, nodes[inner]) < 600:
            return dict(marker_at(marker, inner, nodes[inner]), interior=True)
    return marker_at(marker, ref, nodes[ref])


def preview(root, marker, minutes, deadline, avoid_steps):
    nodes, graph = component(root, marker, deadline, avoid_steps)
    if not graph:
        return None
    ends = [v for v in nodes if len(graph.get(v, ())) <= 1]
    origin = coords(marker)
    if len(ends) < 2:
        ends = sorted(nodes, key=lambda v: metres(origin, nodes[v]), reverse=True)
    def longest(start):
        prev, best, queue = {}, {start: 0}, [(0, start)]
        while queue:
            length, v = heapq.heappop(queue)
            if length > best[v]:
                continue
            for nxt, cost, mask in graph.get(v, ()):
                distance = length + cost
                if distance + .001 < min(minutes*60, 3200, best.get(nxt, math.inf)):
                    best[nxt], prev[nxt] = distance, (v, mask)
                    heapq.heappush(queue, (distance, nxt))
        target = max(best, key=best.get)
        return best[target], target, prev
    selected = None
    for start in ends[:12]:
        if time.monotonic() > deadline:
            raise BudgetExceeded
        distance, target, prev = longest(start)
        if distance > 35 and (not selected or distance > selected[0]):
            selected = distance, target, start, prev
    if not selected:
        return None
    distance, target, start, prev = selected
    refs, terrain = [target], 0
    while refs[-1] != start:
        parent, flags = prev[refs[-1]]
        refs.append(parent)
        terrain |= flags
    if len(refs) > 2000:
        return None
    route = route_result([nodes[v] for v in reversed(refs)], distance, "walk", 0, 0, terrain)
    route["network"] = "SI61"
    return [marker_at(marker, ref, nodes[ref]) for ref in (start, target)], [route]

