"""Validate packaged WA61 records and sample parent-to-child routes.

The sampling unit is a populated 1-degree cell with at least one named
contained feature 20–700 m from its parent. Each cell contributes one pair,
even when its graph is disconnected. A second, separate sample covers more
distant children in the expanded view. This tests internal walks only. It is
not a statistical estimate of full city or pedestrian navigation coverage.

    python tools/verify_walk_atlas.py --result WORK/walk-coverage.json
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import hashlib
import heapq
import json
from math import cos, hypot, radians
from pathlib import Path
from time import perf_counter

from walk_atlas import GATE, HELP, LIFT, LOOKOUT, SITE, STATION, TARGET, TILE, WHARF, decode
from map_labels import label_issue

SCALE = .111195
PREVIEW_MARGIN = 9_000
EXPANDED_MARGIN = 16_000

def in_window(a, b, margin):
    """The app loads every intersecting 0.01-degree cell."""
    return all((u - margin) // TILE <= v // TILE <= (u + margin) // TILE
               for u, v in ((a.lat, b.lat), (a.lon, b.lon)))


def children_in_view(sites, parents):
    stats = Counter()
    for child, parent in parents.items():
        if parent not in sites:
            continue
        a, b = sites[parent], sites[child]
        metres = distance(a, b)
        if metres < 8 or a.name == b.name:
            continue
        stats["children"] += 1
        old = in_window(a, b, PREVIEW_MARGIN)
        if old and metres < 700:
            stats["nearby"] += 1
        if old:
            stats["preview"] += 1
        if in_window(a, b, EXPANDED_MARGIN):
            stats["expanded"] += 1
            if b.name and not (old and metres < 700):
                stats["additionalNamed"] += 1
    return stats


def distance(a, b):
    return SCALE * hypot(b[1] - a[1], (b[2] - a[2]) * cos(radians(a[1] / 1e6)))


def closest(site, graph):
    factor = cos(radians(site.lat / 1e6))
    best = None
    limit = 45.
    for row, (a, b, flags) in enumerate(graph):
        x = (site.lon - a[2]) * factor
        y = site.lat - a[1]
        dx = (b[2] - a[2]) * factor
        dy = b[1] - a[1]
        norm = dx * dx + dy * dy
        if not norm:
            continue
        t = min(1., max(0., (x * dx + y * dy) / norm))
        gap = hypot(x - t * dx, y - t * dy) * SCALE
        if gap <= limit:
            limit = gap
            best = row, t, gap
            if not gap:
                break
    return best


def connections(graph, snapped, departing):
    i, t, _ = snapped
    a, b, flags = graph[i]
    if t == 0:
        return {a[0]: 0.}
    if t == 1:
        return {b[0]: 0.}
    d = distance(a, b)
    candidates = {}
    if flags & (2 if departing else 1):
        candidates[a[0]] = d * t
    if flags & (1 if departing else 2):
        candidates[b[0]] = d * (1 - t)
    return candidates


def journey(a, b, graph, cache=None):
    cache = {} if cache is None else cache
    for site in (a, b):
        if site.ref not in cache:
            cache[site.ref] = closest(site, graph)
    start = cache[a.ref]
    end = cache[b.ref]
    if start is None or end is None:
        return "outside_snap_range", None
    if start[2] + end[2] > max(12., distance(a, b) * .35):
        return "too_much_offset", None
    best = connections(graph, start, True)
    finish = connections(graph, end, False)
    if start[0] == end[0]:
        u, v, flags = graph[start[0]]
        if flags & (1 if start[1] < end[1] else 2):
            length = distance(u, v) * abs(end[1] - start[1])
            if length < 1:
                return "coincident", None
            return "connected", (round(length), round(start[2]), round(end[2]))
    if "adj" not in cache:
        adj = defaultdict(list)
        for u, v, flags in graph:
            d = distance(u, v)
            if flags & 1:
                adj[u[0]].append((v[0], d))
            if flags & 2:
                adj[v[0]].append((u[0], d))
        cache["adj"] = adj
    adj = cache["adj"]
    queue = [(d, i) for i, d in best.items()]
    heapq.heapify(queue)
    total = float("inf")
    while queue:
        d, i = heapq.heappop(queue)
        if d != best[i]:
            continue
        if d >= total:
            break
        if i in finish:
            total = min(total, d + finish[i])
        for j, cost in adj[i]:
            v = d + cost
            if v < best.get(j, float("inf")):
                best[j] = v
                heapq.heappush(queue, (v, j))
    if total == float("inf"):
        return "disconnected", None
    if total < 1:
        return "coincident", None
    return "connected", (round(total), round(start[2]), round(end[2]))


def alternative(a, b, graph, names, cache):
    # Same bounded neighbourhood and type filter as SiteWalk. This is not a
    # second attempt at a → b. A successful alternative always changes at
    # least one of the original endpoints and requires a separate user action.
    interests = {SITE, GATE, LOOKOUT, HELP, LIFT, STATION, WHARF}
    options = [(point, owner) for point, owner in names.values()
               if point.name and point.name != a.name and point.ref not in (a.ref, b.ref)
               and point.kind in interests and distance(a, point) >= 8
               and (owner == a.ref or distance(a, point) < 700)]
    options.sort(key=lambda p: (p[1] != a.ref, p[0].kind not in (SITE, LOOKOUT, GATE), distance(a, p[0])))
    available = []
    for point, _ in options:
        _, walk = journey(a, point, graph, cache)
        if walk:
            return "same_start", (a, point, walk)
        if cache[point.ref]:
            available.append(point)
    ordered = sorted(available, key=lambda p: p.kind != GATE)
    for point in ordered:
        _, walk = journey(point, b, graph, cache)
        if walk:
            return "same_end", (point, b, walk)
    for start in ordered:
        for end in available:
            if start.ref != end.ref and start.name != end.name:
                _, walk = journey(start, end, graph, cache)
                if walk:
                    return "two_other_points", (start, end, walk)
    return "unavailable", None


def covered(a, blocks, streams, margin=EXPANDED_MARGIN):
    graph = []
    names = {}
    for y in range((a.lat - margin) // TILE, (a.lat + margin) // TILE + 1):
        for x in range((a.lon - margin) // TILE, (a.lon + margin) // TILE + 1):
            for region, offset, length in blocks.get((y, x), ()):
                f = streams[region]
                f.seek(offset)
                edges, sites = decode(f.read(length))
                graph.extend(edges)
                for site, owner in sites:
                    names.setdefault(site.ref, (site, owner))
    return graph, names


def survey(root, supplement):
    streams = {}
    blocks = defaultdict(list)
    totals = defaultdict(Counter)
    sites = {}
    where = {}
    parents = {}
    started = perf_counter()
    index = supplement / "index.tsv" if supplement else root / "index.tsv"
    with index.open(encoding="utf8") as src:
        for row in src:
            y, x, label, start, size = row.rstrip().split("\t")
            y, x, start, size = map(int, (y, x, start, size))
            if not label.isascii() or not label.isalnum():
                raise ValueError("Invalid region name")
            if label not in streams:
                folder = supplement if supplement and label == "mainland" else root
                streams[label] = (folder / (label + ".bin")).open("rb")
            stream = streams[label]
            if stream.tell() != start or size <= 0 or size > 2_000_000:
                raise ValueError("Bad byte range")
            raw = stream.read(size)
            if len(raw) != size:
                raise ValueError("Short read")
            links, places = decode(raw)
            if not links and not places or max(len(links), len(places)) > 120_000:
                raise ValueError("Invalid tile size")
            if label == "mainland" and blocks.get((y, x)):
                raise ValueError("Duplicate legacy cell in supplement")
            blocks[y, x].append((label, start, size))
            totals[label].update(tiles=1, bytes=len(raw), edges=len(links), sites=len(places),
                                 edgeTiles=int(bool(links)), placeTiles=int(bool(places)))
            for a, b, flags in links:
                if (a[1] + b[1]) // (2*TILE) != y or (a[2] + b[2]) // (2*TILE) != x:
                    raise ValueError("Edge outside tile")
                if not 0 < flags < 16 or not flags & 3 or a[0] == b[0]:
                    raise ValueError("Invalid direction or identity")
            for place, parent in places:
                if place.ref == parent or place.lat // TILE != y or place.lon // TILE != x:
                    raise ValueError("Invalid place position or parent")
                if label_issue(place.name):
                    raise ValueError("Invalid public walk label")
                if not 0 <= place.kind <= 9 or len(place.name.encode("utf8")) > 1024:
                    raise ValueError("Invalid place record")
                sites[place.ref] = place
                where[place.ref] = label
                if parent:
                    parents[place.ref] = parent
                    totals[label]["withParent"] += 1
    for f in streams.values():
        if f.read(1):
            raise ValueError("Unindexed bytes at end of file")
    print("all tiles verified", sum(totals.values(), Counter()), round(perf_counter() - started), "s", flush=True)

    # Deterministic per-cell selection. It does not use graph connectivity,
    # distance to the nearest vertex, city, or destination popularity.
    sample = {}
    distant = {}
    for child, parent in parents.items():
        if parent not in sites:
            continue
        a, b = sites[parent], sites[child]
        metres = distance(a, b)
        if not (a.name and b.name and metres >= 20):
            continue
        if metres > 700 and (a.name == b.name or not in_window(a, b, EXPANDED_MARGIN)):
            continue
        key = a.lat // 1_000_000, a.lon // 1_000_000
        position = ((child * 1_000_003) ^ (parent * 1_000_033)) % 2**32
        candidate = position, a, b
        bucket = sample if metres <= 700 else distant
        if key not in bucket or candidate < bucket[key]:
            bucket[key] = candidate
    results = Counter()
    alternatives = Counter()
    examples = []
    for _, a, b in sample.values():
        graph, names = covered(a, blocks, streams)
        cache = {}
        status, answer = journey(a, b, graph, cache)
        results[status] += 1
        option = None
        if not answer:
            state, option = alternative(a, b, graph, names, cache)
            alternatives[state] += 1
        examples.append(dict(region=where[a.ref], parent=a, child=b, status=status, walk=answer, alternative=option))
    extended = Counter()
    extra_examples = []
    for _, a, b in distant.values():
        graph, _ = covered(a, blocks, streams)
        status, answer = journey(a, b, graph)
        extended[status] += 1
        extra_examples.append(dict(region=where[a.ref], parent=a, child=b, status=status, walk=answer))
    availability = children_in_view(sites, parents)
    for f in streams.values():
        f.close()
    print("eligible parent links within loaded tiles", availability, flush=True)
    print("more distant walks", extended, flush=True)
    print("sample", results, "s", round(perf_counter() - started), flush=True)
    print("alternatives among failed pairs only", alternatives, flush=True)
    return dict(regions=totals, total=sum(totals.values(), Counter()), sampled=results,
                alternatives=alternatives, examples=examples, childrenInView=availability,
                distantSampled=extended, distantExamples=extra_examples,
                indexSha256=hashlib.sha256(index.read_bytes()).hexdigest())


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--base", type=Path, default=TARGET)
    args.add_argument("--supplement", type=Path)
    args.add_argument("--result", type=Path, required=True)
    opt = args.parse_args()
    report = survey(opt.base, opt.supplement)
    opt.result.write_text(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
                          encoding="utf8", newline="\n")
