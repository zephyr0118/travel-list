"""Optional road tile format. No pyosmium dependency at service runtime."""
import math
import struct
import time

from .common import readonly
from .walk import Graph, BudgetExceeded, position, unpack

EDGE = struct.Struct("<QiiQiiB")
STRIDE = 40_000
TILE = 10_000
MAGIC = b"RD70"


class RoadGraph(Graph):
    """Load every incident edge before expanding a vertex.

    The compiler limits coordinate deltas to one cell. Since edges live in
    their midpoint tile, a half-cell margin includes every outgoing edge.
    """
    def __init__(self, db, deadline, mode, avoid_steps):
        super().__init__(deadline, mode, avoid_steps)
        self.db = db
        self.seen = set()
        self.shift = {"walk": 0, "bike": 4, "drive": 6}[mode]

    def load(self, cell):
        if cell in self.seen:
            return
        if time.monotonic() >= self.deadline or len(self.seen) > 2000:
            raise BudgetExceeded
        self.seen.add(cell)
        row = self.db.execute("select data from road where cell=?", (cell,)).fetchone()
        if not row:
            return
        data = unpack(row[0], MAGIC)
        nodes, edges = {}, []
        for u, lat, lon, v, y, x, mask in EDGE.iter_unpack(memoryview(data)[4:]):
            flags = (mask >> self.shift) & (15 if not self.shift else 3)
            if not flags & 3:
                continue
            if u not in self.nodes and u not in nodes:
                nodes[u] = position(lat, lon)
            if v not in self.nodes and v not in nodes:
                nodes[v] = position(y, x)
            edges.append((u, v, flags))
        self.add(nodes, edges)

    def around(self, xy, endpoint=False):
        y, x = round(xy[0]*1e6), round(xy[1]*1e6)
        dy = dx = TILE // 2
        if endpoint:
            dy += 1000
            dx += math.ceil(1000/max(.08, math.cos(math.radians(xy[0]))))
        for yy in range((y-dy)//TILE, (y+dy)//TILE+1):
            base = yy * STRIDE
            for xx in range((x-dx)//TILE, (x+dx)//TILE+1):
                self.load(base+xx)

    def prepare(self, node):
        self.around(self.nodes[node])


def route_optional(root, a, b, mode, deadline, avoid_steps):
    from .regions import local_pack
    first = local_pack(root, a)
    if first != local_pack(root, b):
        return False, None
    root = first
    if not (root / "roads.json").is_file():
        return False, None
    with readonly(root / "roads.sqlite") as db:
        if db.execute("pragma user_version").fetchone()[0] != 1:
            raise ValueError("Incompatible road grid")
        graph = RoadGraph(db, deadline, mode, avoid_steps)
        graph.around(a, True)
        graph.around(b, True)
        path = graph.search(a, b, alternatives=True) if graph.edges else None
        if path:
            path["network"] = "RD70"
        return bool(graph.edges), path

