from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import time
import unittest
import zlib

from atlas import Atlas
from atlas.benchmark import check_path
from atlas.build_roads import flags
from atlas.common import coords, metres
from atlas.roads import EDGE, MAGIC, STRIDE, RoadGraph
from atlas.survey import allowed
from atlas.walk import Graph, BudgetExceeded, Reader, unpack


def graph(points, edges, avoid=False):
    result = Graph(time.monotonic()+5, avoid_steps=avoid)
    result.add(points, edges)
    return result


class DirectedRoutes(unittest.TestCase):
    def test_mid_edge_direction_distance_and_steps(self):
        p = {1:(31.,120.), 2:(31.,120.004)}
        start, end = (31.,120.001), (31.,120.003)
        g = graph(p, [(1,2,1|4|8)])
        route = g.search(start,end)
        self.assertTrue(check_path(route))
        self.assertEqual(route["distanceM"],round(metres(start,end)))
        self.assertTrue(route["stairs"] and route["slopes"])
        self.assertIsNone(g.search(end,start))
        self.assertIsNone(graph(p, [(1,2,7)], True).search(start,end))

    def test_reverse_only_and_junction(self):
        p = {1:(31.,120.),2:(31.,120.001),3:(31.001,120.001)}
        g = graph(p, [(2,1,2), (2,3,1)])
        self.assertTrue(check_path(g.search(p[1],p[3])))
        self.assertIsNone(g.search(p[3],p[1],alternatives=True))

    def test_no_coordinate_join_or_shortcut(self):
        p = {1:(31.,120.),2:(31.,120.002),3:(31.,120.002),4:(31.002,120.002)}
        g = graph(p,[(1,2,3),(3,4,3)])
        self.assertIsNone(g.search(p[1],p[4],alternatives=True))

    def test_offsets_are_not_distance(self):
        nodes = {1:(31.,120.),2:(31.,120.003)}
        g = graph(nodes,[(1,2,3)])
        self.assertIsNone(g.search((31.002,120.),nodes[2]))
        self.assertIsNone(g.search((31.0003,120.), (31.0003,120.0005)))
        r = g.search((31.0001,120.), (31.0001,120.003))
        self.assertEqual(r["startOffsetM"],11)
        self.assertEqual(r["distanceM"],round(metres(nodes[1],nodes[2])))

    def test_avoid_misleading_detour(self):
        p = {1:(31.,120.),2:(31.,120.01),3:(31.001,120.01),4:(31.001,120.)}
        g = graph(p,[(1,2,3),(2,3,3),(3,4,3)])
        self.assertIsNone(g.search(p[1],p[4],alternatives=True))

    def test_budget(self):
        with self.assertRaises(BudgetExceeded):
            Graph(0).add({},[])

    def test_optional_graph_loads_only_adjacent_cells(self):
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute("create table road(cell integer primary key, data blob)")
            nodes = [(i,31_000_000,120_000_000+9_000*i) for i in range(1,10)]
            groups = {}
            for a,b in zip(nodes,nodes[1:]):
                cell = 3100*STRIDE + ((a[2]+b[2])//20_000)
                groups.setdefault(cell,bytearray()).extend(EDGE.pack(*a,*b,1|48|192))
            for cell, data in groups.items():
                blob = zlib.compress(MAGIC+data, wbits=31)
                db.execute("insert into road values(?,?)",(cell,blob))
            g = RoadGraph(db, time.monotonic()+2, "walk", False)
            a,b = (31.,120.009),(31.,120.081)
            g.around(a,True)
            g.around(b,True)
            before = g.edges
            self.assertTrue(check_path(g.search(a,b)))
            self.assertLess(before,g.edges)
            self.assertEqual(g.edges,8)
            self.assertIsNone(g.search(b,a))

    def test_reject_bad_graph(self):
        with self.assertRaises(ValueError):
            unpack(zlib.compress(b"BAD",wbits=31),b"WA61")
        with self.assertRaises(ValueError):
            Reader(b"WA61"+b"\x80"*10).uint()

    def test_access_policy(self):
        self.assertEqual(flags({"highway":"residential","access":"private"}),0)
        self.assertEqual(flags({"highway":"footway","foot:conditional":"no @ dawn"}),0)
        self.assertEqual(flags({"highway":"service","service":"driveway"}),0)
        self.assertEqual(allowed({"barrier":"wall"}),0)
        self.assertTrue(flags({"highway":"steps"}) & 4)
        self.assertFalse(flags({"highway":"motorway"}) & 3)
        self.assertEqual(flags({"highway":"residential","oneway":"yes"}) & 3,3)
        self.assertEqual(flags({"highway":"residential","oneway":"yes"}) >> 6,1)
        self.assertEqual(flags({"highway":"cycleway","oneway:bicycle":"-1"}) & 48,32)
        self.assertFalse(flags({"highway":"primary","foot":"private"}) & 3)

    def test_fallback_without_catalogue(self):
        with tempfile.TemporaryDirectory() as directory:
            a = Atlas(directory)
            start = dict(lat=31.0, lon=120., crs="WGS84")
            end = dict(lat=31.2, lon=120.1, crs="WGS84")
            self.assertIsNone(coords(dict(start,crs="GCJ-02")))
            self.assertIsNone(coords(dict(start,lat=float("nan"))))
            self.assertIsNone(coords(dict(start,lat=True)))
            x = a.route(start,end)
            self.assertEqual(x["status"],"schematic")
            self.assertTrue(check_path(x))
            self.assertGreater(x["airDistanceM"],0)
            self.assertEqual(a.place("开元寺","泉州")["status"],"missing")
            self.assertEqual(a.inside(start)["status"],"missing")
            self.assertEqual(a.photos(start)["status"],"missing")
            self.assertEqual(a.health()["status"],"unavailable")
            self.assertEqual(list(Path(directory).iterdir()),[])

