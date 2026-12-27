"""Access compilation and client-facing direction, identity and mode contracts."""
from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import unittest
import zlib

from atlas.common import readonly
from atlas.entries import _approved, _on_graph, access, classify
from atlas.roads import EDGE, MAGIC, STRIDE


class PublicEntrances(unittest.TestCase):
    def test_restricted_and_unclear_gates(self):
        self.assertEqual(classify({"entrance":"main"}), "ENTRANCE")
        self.assertEqual(classify({"entrance":"yes", "name":"游客入口"}), "ENTRANCE")
        self.assertEqual(classify({"entrance":"exit"}), "EXIT")
        self.assertEqual(classify({"barrier":"gate", "foot":"yes"}), "GATE")
        for tags in ({"entrance":"yes"}, {"barrier":"gate"}, {"entrance":"service"},
                     {"entrance":"emergency"}, {"entrance":"main", "name":"出口"},
                     {"entrance":"main", "name":"团体入口（特权入口）"},
                     {"entrance":"main", "name":"居民入口"}, {"entrance":"main", "locked":"yes"},
                     {"entrance":"main", "access":"customers"}, {"entrance":"main", "access":"private"},
                     {"entrance":"main", "public_transport":"stop_position"},
                     {"entrance":"main", "foot:conditional":"no @ dawn"},
                     {"entrance":"yes", "foot":"yes", "access":"no"}):
            self.assertEqual(classify(tags), "", tags)

    def test_exact_perimeter_node_on_public_walk_network(self):
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute("create table road(cell integer primary key, data blob)")
            y,x = 31_000_000,120_000_000
            options = {i:((),y,x,"ENTRANCE") for i in range(1,6)}
            data = bytearray()
            # IDs 2-5 represent drive-only, an unrelated colocated node,
            # a conflicting coordinate and a one-directional node.
            for node, offset, flags in ((1,0,3),(2,0,192),(4,20,3),(5,0,1)):
                data.extend(EDGE.pack(node,y+offset,x,10,y,x+100,flags))
            db.execute("insert into road values(?,?)",
                       (3100*STRIDE+12000, zlib.compress(MAGIC+data, wbits=31)))
            self.assertEqual(_on_graph(db, options), {1})

    def test_identity_and_duplicate_guards(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            row = ("w111111", "示例公园", "甲市", "乙区", "park", 31000000,120000000)
            options = {111119:(row,31000000,120000001,"ENTRANCE")}
            with closing(sqlite3.connect(root/"catalogue.sqlite")) as db, db:
                db.execute("create table poi(id,name,city,district,kind,y,x,parent_id)")
                db.execute("insert into poi values(?,?,?,?,?,?,?,'')", row)
                entries = _approved(db,options,{111119})
                self.assertEqual(len(entries),1)
                db.execute("insert into poi values('n111118','东门','甲市','乙区','entrance',0,0,'w111111')")
                self.assertEqual(_approved(db,options,{111119}), [])
                db.execute("delete from poi where id='n111118'")
                db.execute("insert into poi values('n111119','东门','甲市','乙区','entrance',0,0,'w222222')")
                self.assertEqual(_approved(db,options,{111119}), [])
                db.execute("delete from poi where id='n111119'")
            with closing(sqlite3.connect(root/"entries.sqlite")) as sidecar, sidecar:
                sidecar.execute("pragma user_version=1")
                sidecar.execute("create table entry(parent,id,city,district,label,y,x,role)")
                sidecar.executemany("insert into entry values(?,?,?,?,?,?,?,?)", entries)
            with readonly(root/"catalogue.sqlite") as db:
                self.assertFalse(access(db, "w111111"))
                (root/"entries.json").write_text("{}",encoding="utf8")
                gate, = access(db,"w111111")
                self.assertEqual((gate["role"], gate["parentId"], gate["id"]),
                                 ("ENTRANCE","w111111","n111119"))
                self.assertTrue(gate["pedestrianOnly"])
                self.assertFalse(access(db,"w111118"))
            with closing(sqlite3.connect(root/"entries.sqlite")) as sidecar, sidecar:
                sidecar.execute("update entry set city='丙市'")
            with readonly(root/"catalogue.sqlite") as db:
                self.assertFalse(access(db,"w111111"))

