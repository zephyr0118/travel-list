from copy import deepcopy
import unittest

from travel import itinerary, plan, timing
from travel.workflow import route_mode


def route(minutes, mode="walk"):
    return dict(status="routed", mode=mode, durationMinutes=minutes, durationSeconds=minutes*60,
                checkedAt=1800000000, provider="atlas", distanceM=550, geometry=["stable"])


def draft(short=20, *, first="walk", second="transit"):
    # Equivalent to the device fixture: the delay is part of the actual
    # preceding duration, leaving exactly 15 min net before tea.
    rows=[
        dict(id="a",title="水乡",type="SIGHTSEEING",startTime="09:00",durationMinutes=60+15+short,locked=True),
        dict(id="b",title="下午茶",type="FOOD",startTime="10:30",durationMinutes=50,minDurationMinutes=30,
             extraMinutes=5,route=route(10, first)),
        dict(id="c",title="返程高铁",type="TRANSPORT",startTime="12:25",durationMinutes=75,
             purchased=True,locked=True,gate=45,route=route(20,second))]
    day=dict(dayIndex=1,city="广州",date="2027-01-10",items=rows)
    data=dict(days=[day],timezone="Asia/Shanghai")
    for prior,item in zip(rows,rows[1:]):
        r=item["route"]
        itinerary.identify(data,day,prior,item,r["mode"],r)
        r.update(plan.connection(data,day,prior,item,r))
    return data


class LocalTiming(unittest.TestCase):
    def test_walk_through_counts_walking_once_and_keeps_the_sunset_entry(self):
        data=draft(7,second="walk")
        day=data["days"][0]
        a,b,c=day["items"]
        b.update(title="河畔街区",type="ACTIVITY",durationMinutes=15,notes="沿河岸向塔的方向散步")
        b.pop("minDurationMinutes")
        c.update(startTime="11:49")
        # Planned 64 min after departure: 20 travel + 45 gate, already
        # one minute short before the preceding seven-minute slip.
        for left,right in ((a,b),(b,c)):
            r=right["route"]
            itinerary.identify(data,day,left,right,r["mode"],r)
            r.update(plan.connection(data,day,left,right,r))
        result,_=timing.propose(data)
        self.assertEqual("10:37",result["days"][0]["items"][1]["startTime"])
        self.assertEqual(7,result["days"][0]["items"][1]["durationMinutes"])
        self.assertEqual("11:49",result["days"][0]["items"][2]["startTime"])
        for field in (dict(minDurationMinutes=10),dict(type="FOOD"),dict(notes="沿河岸散步拍照"),
                      dict(bookingNote="有预约"),dict(locked=True),dict(inside={"nodes":[]})):
            altered=deepcopy(data)
            altered["days"][0]["items"][1].update(**field)
            self.assertIsNone(timing.propose(altered))

    def test_same_fifteen_and_thirty_five_minute_fixture_as_android(self):
        self.assertIsNone(timing.propose(draft(-5)))
        data=draft()
        original=deepcopy(data)
        changed,notes=timing.propose(data)
        self.assertEqual(data,original)
        self.assertEqual(len(notes),1)
        a,b,c=changed["days"][0]["items"]
        self.assertEqual((b["startTime"],b["durationMinutes"]),("10:50",30))
        self.assertEqual(c["startTime"],"12:25")
        self.assertTrue(c["purchased"])
        self.assertEqual(c["route"],original["days"][0]["items"][2]["route"])
        self.assertEqual(b["route"]["checkedAt"],1800000000)
        self.assertEqual(b["route"]["geometry"],["stable"])
        self.assertNotIn("shortByMinutes",b["route"])
        self.assertEqual([],itinerary.timing_problems(changed))
        self.assertIsNone(timing.propose(changed))

    def test_never_claim_to_make_an_unreachable_booking(self):
        for fields in [dict(locked=True),dict(purchased=True),dict(priority="MUST_GO"),
                       dict(bookingNote="已预约"),dict(lastEntry="10:35"),dict(actualCostMinor=0),
                       dict(arrivedAt="now"),dict(status="ACTIVE"),dict(notes="等 10:45 的换班"),
                       dict(title="取行李")]:
            d=draft()
            d["days"][0]["items"][1].update(**fields)
            self.assertIsNone(timing.propose(d),fields)
        self.assertIsNone(timing.propose(draft(35)))

    def test_transit_and_next_morning_constraints_are_not_silently_shifted(self):
        d=draft(15,second="walk")
        d["days"][0]["items"][2]["startTime"]="14:10"
        revised,_=timing.propose(d)
        b,c=revised["days"][0]["items"][1:]
        self.assertEqual((b["startTime"],b["durationMinutes"]),("10:45",50))
        self.assertEqual("2027-01-10T11:35+08:00",c["route"]["departureAt"])
        d["days"].append(dict(dayIndex=2,date="2027-01-11",items=[
            dict(id="other",title="凌晨航班",type="TRANSPORT",locked=True,startTime="00:10")]))
        d["days"][0]["items"][2]["durationMinutes"]=620
        self.assertIsNone(timing.propose(d))

    def test_moving_toward_a_ferry_requires_a_valid_new_departure(self):
        data=draft(second="walk")
        b,c=data["days"][0]["items"][1:]
        b.update(type="ACTIVITY",locked=True,title="已预约的展览")
        a=data["days"][0]["items"][0]
        a.update(locked=False,durationMinutes=95,minDurationMinutes=65)
        b["route"]["mode"]="transit"
        self.assertIsNone(timing.propose(data))
        b["route"]["mode"]="walk"
        updated,_=timing.propose(data)
        self.assertEqual(75,updated["days"][0]["items"][0]["durationMinutes"])
        self.assertEqual(c["startTime"],updated["days"][0]["items"][2]["startTime"])

    def test_railway_view_is_not_a_boarding_instruction(self):
        row=dict(type="ACTIVITY",title="桥边",notes="过桥后沿北十间川及东武铁路高架下街区向晴空塔方向散步，沿途看河岸与列车。")
        self.assertEqual("walk",route_mode(row,"",{}))
        self.assertEqual("transit",route_mode(dict(row,approachMode="transit"),"",{}))
        self.assertEqual("transit",route_mode(dict(row,notes="乘坐地铁2号线，到站之后沿河散步"),"",{}))
