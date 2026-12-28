"""Regression tests for binding specific, verified route endpoints."""
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

from travel import approaches, itinerary
from test_anchors import pin


class AreaAccess(unittest.TestCase):
    def setUp(self):
        self.site = pin("明州古街", role="STREET", kind="street")
        self.other = pin("新原南站", id="stop", lat=32.010)
        self.main = pin("明州古街正门", id="main", lat=32.001, role="GATE", kind="gate")
        self.side = dict(self.main, id="side", lat=32.006, name="明州古街北门")
        self.tools = SimpleNamespace(enhanced=True, area=lambda city: SimpleNamespace(market="CN"),
                                     place=Mock(return_value={"status":"missing"}))

    def pick(self, access, leave=False, avoid=False, paired=None):
        return approaches.boundary(self.tools,self.site,access,self.other,leave,"walk",avoid,paired=paired)

    def test_keep_explicit_gate_and_reuse_bidirectional_approach(self):
        self.assertEqual(self.pick([self.main,self.side]),self.main)
        previous=dict(type="ATTRACTION", point=self.site, entryName=self.side["name"],
                      entryPoint=self.side, access=[self.main,self.side])
        approaches.bind(self.tools,previous,dict(point=self.other),"walk",False)
        self.assertEqual(previous["exitPoint"],self.side)
        self.assertTrue(previous["exitReference"])
        previous.update(exitName="指定集合点",exitPoint=self.main)
        approaches.bind(self.tools,previous,dict(point=self.other),"walk",False)
        self.assertEqual(previous["exitName"],"指定集合点")
        self.tools.place.assert_not_called()

    def test_respect_direction_accessibility_and_ownership(self):
        self.assertEqual(self.pick([self.main],True,paired=dict(self.side,role="ENTRANCE")),self.main)
        self.assertEqual(self.pick([self.main],paired=dict(self.side,name="明州古街出口")),self.main)
        accessible = dict(self.main,wheelchair="yes")
        self.assertEqual(self.pick([accessible],avoid=True,paired=self.side),accessible)
        for delta in (dict(wheelchair="no"),dict(name="员工正门"),dict(lat=32.),dict(confidence="low"),
                      dict(parentId="foreign"),dict(district="其他区"),dict(source="")):
            self.assertEqual(self.pick([dict(self.main,**delta),self.side],avoid=True),self.side)
        self.tools.place.assert_not_called()

    def test_use_verified_meeting_point_without_repeating_lookup(self):
        for suffix, precision in (("游客中心","visitor_centre"),("东广场","forecourt")):
            place = pin(self.site["name"]+suffix,id="sq",lat=32.002)
            row = dict(type="ATTRACTION",point=self.site,access=[place])
            approaches.bind(self.tools,dict(point=self.other),row,"walk",False)
            self.assertEqual(row["entryPoint"]["precision"],precision)
            self.assertIn("接驳",row["locationNote"])
            row["access"]=[]
            approaches.bind(self.tools,row,dict(point=self.other),"walk",False)
            self.assertEqual(row["exitPoint"],row["entryPoint"])
        self.tools.place.assert_not_called()

    def test_exact_local_gate_index_before_paid_discovery(self):
        gate=pin("新原明州古街旅游区南门",id="n1",lat=32.002)
        unrelated=dict(gate,id="n2",name="明州古街大学北门")
        self.tools.atlas=SimpleNamespace(db_file=Path("mock.db"))
        self.tools.local=Mock(side_effect=lambda op,params,lookup:lookup(2))
        with patch("travel.approaches.readonly"), patch("atlas.places.point",side_effect=lambda p:p), \
             patch("atlas.places._query",return_value=[gate,unrelated]), \
             patch("atlas.places.lookup",return_value=dict(status="matched",point=gate)) as lookup:
            self.assertEqual(self.pick([]),gate)
            self.assertEqual(self.pick([],leave=True,paired=gate),gate)
            lookup.assert_called_once()
        self.tools.place.assert_not_called()

    def test_bound_search_and_scope_short_names(self):
        self.assertIsNone(self.pick([]))
        self.tools.place.assert_called_once_with("明州古街游客服务中心","新原市",near=self.site)
        self.tools.place.reset_mock()
        self.assertIsNone(itinerary.gate_point(self.tools,"主入口",self.site,"新原","entry",[]))
        self.tools.place.assert_called_once_with("明州古街主入口","新原",near=self.site)
        self.assertEqual(itinerary.gate_point(self.tools,"正门",self.site,"新原","entry",[self.main]),self.main)
