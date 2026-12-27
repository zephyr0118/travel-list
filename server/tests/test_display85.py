"""Mixed-mode itinerary through the production broker, using fake HTTP replies.

The same packet is consumable by the disconnected Android UI harness.
No account, scanner, device or model is required to run the server test.
"""
from datetime import datetime, timedelta, timezone
import test_routes80 as fixture
from travel import itinerary
from travel.store import fingerprint


def bus_reply(index):
    answer = fixture.baidu(fixture.taxi(duration=18*60))
    if index == 2:
        return answer
    trip = answer["result"]["routes"][0]
    ride = trip["steps"][1][0]
    ride["vehicle"]["name"] = "109路"
    if index == 4:
        ride["vehicle"].update(type=1, name="地铁4号线")
    elif index == 5:
        ride.update(distance=92)
        trip["steps"].append([dict(type=3, distance=110, duration=380,
            vehicle=dict(type=1, name="地铁8号线", start_name="乙门", end_name="丙门", stop_num=3))])
    trip["duration"] = {3:21, 4:16, 5:40}[index] * 60
    return answer


class MixedJourney(fixture.Journey):
    def exercise(self):
        self.maps.policy["providers"] = {"baidu_map":True}
        date = (datetime.fromtimestamp(self.ts, timezone(timedelta(hours=8)))+timedelta(days=2)).date().isoformat()
        stops = [dict(id="s"+str(i),type="SIGHTSEEING",point=fixture.point(i),title=title,
                      startTime=f"{i+8:02d}:00",durationMinutes=15)
                 for i,title in enumerate(["朝阳园","河畔书屋","云杉广场","古城剧院","梅溪展馆","晚风码头"])]
        for row in stops:
            row["point"].update(name=row["title"], role="SUBJECT", kind="museum", source="离线演练地图")
        day = dict(dayIndex=1,city="南京",items=stops,date=date)
        data = dict(tripName="沿河一日 · 交通演练",timezone="Asia/Shanghai",currency="CNY",days=[day],startDate=date)

        def query(client):
            for n,mode in enumerate(["walk","taxi","transit","transit","transit"],1):
                previous, row = stops[n-1:n+1]
                a,b = previous["point"],row["point"]
                if n == 1:
                    answer = fixture.primary("baidu_map",a,b,seconds=480)
                else:
                    answer = bus_reply(n)
                self.maps.responses["baidu_map", "walk" if n == 1 else "transit"] = answer
                row["approachMode"] = mode
                window = itinerary.window(data,day,previous,row,mode)
                route = self.route(mode,a,b,tools=client,window=window)
                self.assertEqual("routed",route["status"],(n, route.get("code")))
                row["route"] = itinerary.identify(data,day,previous,row,mode,route)

        query(self.tools)
        self.assertEqual(5,len(self.maps.calls))
        self.assertEqual([8,18,21,16,40],[row["route"]["durationMinutes"] for row in stops[1:]])
        before = fingerprint(data)
        self.store.init()
        query(self.client(2))
        self.assertEqual(before,fingerprint(data))
        self.assertEqual(5,len(self.maps.calls))
        # Leave the first packet untouched for Android, then change one
        # intermediate stop while keeping clock, city and sequence.
        import copy
        packet = dict(guide="# 河畔一日\n\n早上在公园散步，沿河走到书屋。午后乘车到展馆，傍晚到码头。", complete=True,
                      version=1,plan=copy.deepcopy(data),digest=before,notes=[],sources=[])
        changed = dict(stops[3]["point"], id="replacement-3", lat=stops[3]["point"]["lat"]+.00003)
        stops[3].update(point=changed)
        query(self.client(3))
        self.assertEqual(7,len(self.maps.calls))
        self.assertEqual(7,sum(s["units"] for s in self.tools.broker.report()["attempts"]))
        self.atlas.route.assert_not_called()
        for n in (1,2,5):
            self.assertEqual(packet["plan"]["days"][0]["items"][n]["route"],stops[n]["route"])
        return packet

    def test_five_mixed_legs_then_zero_then_two(self):
        self.exercise()
