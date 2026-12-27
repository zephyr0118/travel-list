from copy import deepcopy
import unittest
from travel import anchors, approaches, itinerary


def pin(name, **kw):
    return dict(dict(name=name, confidence="high", role="SUBJECT", kind="attraction", city="新原市",
                     district="明州区", source="城市公共地图", lat=32.0, lon=118.0, crs="WGS84",
                     id="public-site", provider="atlas"), **kw)


class Places(unittest.TestCase):
    def test_airport_arrival_can_use_exact_terminal_resolved_in_the_next_step(self):
        flight = dict(type="TRANSPORT",dropoff="新原星湖机场 T2",arrivalCity="新原",point=pin("东江机场",id="hub"))
        terminal = dict(type="BUFFER", title="新原星湖国际机场T2航站楼", point=pin("新原星湖国际机场-二号航站楼"))
        source = [flight,terminal]
        for delta in [dict(city="东江"),dict(name="新原星湖机场"),dict(name="新原星湖机场T1"),
                      dict(name="新原南港机场T2"),dict(name="新原星湖机场T2停车场"),
                      dict(kind="hotel"),dict(role="AREA"),dict(confidence="low"),dict(crs="GCJ02"),
                      dict(precision="building"),dict(id="hub")]:
            rows = deepcopy(source)
            rows[1]["point"].update(delta)
            anchors.bind_stops(dict(days=[dict(items=rows)]))
            self.assertNotIn("arrivalPoint",rows[0])
        anchors.bind_stops(dict(days=[dict(items=source)]))
        self.assertEqual(flight["arrivalPoint"],dict(terminal["point"],kind="terminal",role="STATION"))
        self.assertEqual(terminal["point"]["role"],"SUBJECT")
        self.assertEqual(flight["dropoff"],"新原星湖机场 T2")
        self.assertEqual(flight["point"]["id"],"hub")

    def test_use_only_an_adjacent_previously_confirmed_same_station_as_meeting_point(self):
        lunch=dict(type="FOOD", title="新原东站", city="明州区",location=dict(status="suggested"))
        rail=dict(type="NOTE",title="新原东站",point=pin("新原东站",role="STATION",kind="station"))
        def bind(lunch, rail, *, city="新原", extra=()):
            anchors.bind_stops(dict(days=[dict(city=city,items=[*extra,lunch,rail])]))
            return lunch
        for bad in (dict(title="新原东站餐厅"), dict(city="东岭区"),dict(entryName="站外东门"),
                    dict(location=dict(status="ambiguous")),dict(address="广场东侧")):
            self.assertNotIn("point",bind(dict(lunch,**bad),rail))
        self.assertNotIn("point",bind(dict(lunch),rail,city="上原"))
        self.assertNotIn("point",bind(dict(lunch),rail,extra=[dict(rail,point=dict(rail["point"],id="other"))]))
        self.assertNotIn("point",bind(dict(lunch),dict(rail,point=dict(rail["point"],role="EXIT"))))
        result=bind(lunch,rail)
        self.assertEqual(result["point"]["precision"],"station_meeting")
        self.assertIn("尚未选定餐厅",result["locationNote"])
        self.assertNotIn("location",result)
        self.assertNotIn("precision",rail["point"])

    def test_named_public_square_is_a_meeting_point_and_never_an_inferred_entrance(self):
        core=pin("明州古街",role="AREA")
        square=pin("明州古街-东广场",id="sq",lat=32.002)
        class Mock:
            def place(self,*args,**kwargs):return {"status":"matched","point":square}
        found=itinerary.gate_point(Mock(),"明州古街东广场",core,"新原","entry",[])
        self.assertEqual((found["role"],found["precision"]),("VISITOR","forecourt"))
        row={}
        approaches.meeting_note(row,found)
        self.assertIn("不代表正式出入口",row["locationNote"])
        for diff in [dict(city="新县"),dict(district="公清区"),dict(crs="BD09"),dict(lat=32.01),
                     dict(kind="parking"),dict(role="BRANCH"),dict(parentId="other"),dict(confidence="low")]:
            self.assertIsNone(approaches.forecourt(core,square["name"],dict(square,**diff)))
        for bad in ("明州古街商业广场","明州古街口东广场","明州古街东广场酒店","东广场","明州西广场"):
            self.assertIsNone(approaches.forecourt(core,bad,dict(square,name=bad)))
        self.assertIsNone(approaches.forecourt(core,"明州古街西广场",square))

    def test_short_gate_needs_same_parent_or_public_qualified_name(self):
        core=pin("明州(地铁站)",role="STATION")
        gate=pin("明州地铁站2号口",id="door",kind="entrance",role="ENTRANCE")
        class Mock:
            def __init__(self): self.seen=[]
            def place(self,label,*args,**kwargs):
                self.seen.append(label)
                return {"status":"matched","point":gate}
        q=Mock()
        self.assertEqual(itinerary.gate_point(q,"2号口",core,"新原","exit",[]),gate)
        self.assertEqual(q.seen,["明州地铁站2号口"])
        self.assertIsNone(itinerary.gate_point(q,"3号口",core,"新原","exit",[]))
        gate.update(name="2号口")
        self.assertIsNone(itinerary.gate_point(q,"2号口",core,"新原","exit",[]))
        gate.update(parentId=core["id"])
        self.assertEqual(itinerary.gate_point(q,"2号口",core,"新原","exit",[gate]),gate)
        gate.update(lat=33.)
        self.assertIsNone(itinerary.gate_point(q,"2号口",core,"新原","exit",[gate]))

    def test_stop_named_for_a_gate_does_not_locate_the_gate(self):
        core=pin("明州古街",role="AREA")
        class Mock:
            def place(self,label,*args,**kwargs):
                return {"status":"matched","point":pin(label,id="bus",role="STATION",kind="bus_stop")}
        self.assertIsNone(itinerary.gate_point(Mock(),"明州古街5号门",core,"新原","exit",[]))

    def test_only_the_same_gate_in_a_matched_parent_access_list_is_reused(self):
        from travel.discovery import TravelTools
        parent=pin("清江公园",role="AREA")
        child=pin("西门",id="gate",kind="entrance")
        door=dict(child,parentId=parent["id"],role="ENTRANCE")
        class Catalogue:
            def __init__(self):
                self.result={"status":"matched","point":parent,"access":[door]}
            def _catalogue(self,label,city,near,kind,district):
                assert label=="清江公园"
                return self.result
        engine=Catalogue()
        def gate(who=child,kind=""):
            return TravelTools._named_gate(engine,who,"清江公园西门","新原","","" if not kind else kind)
        self.assertIs(gate(),door)
        for changes in [dict(kind="bus_stop"),dict(name="北门"),dict(city="东江"),dict(crs="BD09"),dict(role="STATION"),
                        dict(parentId="other"),dict(id="other"),dict(lat=32.001)]:
            self.assertIsNone(gate(dict(child,**changes)))
        self.assertIsNone(gate(kind="FOOD"))
        engine.result.update(access=[door,dict(door,id="other")])
        self.assertIsNone(gate())
        engine.result.update(status="suggested",access=[door])
        self.assertIsNone(gate())

    def test_local_place_cache_key_retains_administrative_suffixes(self):
        from travel.discovery import TravelTools
        class Signature:
            def local(self,op,args,fn):return args
        city=TravelTools._catalogue(Signature(),"城东","新原市",None,"","")
        district=TravelTools._catalogue(Signature(),"城东","新原区",None,"","")
        self.assertNotEqual(city,district)
