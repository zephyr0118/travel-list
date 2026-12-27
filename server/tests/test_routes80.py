"""Synthetic journey receipts exercised through the real, persisted broker.

Only the HTTP boundary and the Atlas database are replaced. All cache,
reservation, provider selection and geometry code runs as it does on Tokyo.
"""
from dataclasses import replace
from datetime import datetime, timezone, timedelta
from tempfile import TemporaryDirectory
from unittest import TestCase, main
from unittest.mock import Mock
from urllib.parse import parse_qs, urlsplit

from cryptography.fernet import Fernet

from atlas.common import coords, metres
from travel import roads
from travel.capabilities import Capabilities, KEY_PARAM, SPEC
from travel.coordinates import wire
from travel.discovery import TravelTools, Window
from travel.localities import Area
from travel.quota import Failure
from travel.store import Store


CHINA = Area("南京", "CN", "南京", "Asia/Shanghai", (32.04, 118.78))
JAPAN = Area("东京", "INT", "东京", "Asia/Tokyo", (35.69, 139.75))
STAMP = int(datetime(2031, 6, 7, 10, tzinfo=timezone(timedelta(hours=8))).timestamp())
MAPS = ("amap", "baidu_map", "tencent_map", "heigit_ors", "geoapify")


def point(n, area=CHINA):
    y, x = area.center
    return dict(id="p"+str(n), name=f"演练地点{n}", lat=y+.002*n, lon=x,
                city=area.name, market=area.market, role="GATE", confidence="high",
                crs="WGS84", cityCode="025")


def primary(who, a, b, *, distance=236, seconds=178, **extra):
    """Use each provider's actual axis order and time unit."""
    datum = roads.CRS[who]
    line = [wire(p, datum, a["market"], True) for p in (a, b)]
    path = ";".join(line)
    if who == "amap":
        item = dict(distance=str(distance), cost=dict(duration=str(seconds)),
                    steps=[dict(polyline=path)])
        return dict(status="1", route=dict(paths=[item], **extra))
    if who == "baidu_map":
        item = dict(distance=distance, duration=seconds, steps=[dict(path=path)])
        return dict(status=0, result=dict(routes=[item], **extra))
    if who == "tencent_map":
        (x, y), (xx, yy) = [tuple(map(float, v.split(","))) for v in line]
        item = dict(distance=distance, duration=round(seconds/60),
                    polyline=[y, x, round((yy-y)*1e6), round((xx-x)*1e6)])
        return dict(status=0, result=dict(routes=[item], **extra))
    props = (dict(summary=dict(duration=seconds, distance=distance)) if who=="heigit_ors" else
             dict(time=seconds, distance_units="meters", distance=distance))
    return dict(features=[dict(geometry=dict(type="LineString", coordinates=[coords(a)[::-1], coords(b)[::-1]]),
                               properties=props)])


def baidu(taxi=None, *, transit=True):
    items = []
    if transit:
        walk = dict(type=5, distance=55, duration=60)
        bus = dict(type=3, distance=202, duration=120, vehicle=dict(name="2路", start_name="甲门",
                   end_name="乙门", type=0, direct_text="丙门方向", stop_num=2))
        items.append(dict(distance=257, duration=400, steps=[[walk], [bus]]))
    return dict(status=0, result=dict(routes=items, taxi=taxi))


def amap_transit(**kwargs):
    bus = dict(name="1号线(北站--南站)", type="地铁线路", departure_stop=dict(name="甲站"),
               arrival_stop=dict(name="乙站"), via_num="4", duration="234", distance="3800",
               station_start_time="0530", station_end_time="2315")
    ride = dict(walking=dict(distance=170, duration=150), bus=dict(buslines=[bus]),
                entrance={"name":"C东南口"}, exit={"name":"B出口"})
    last = dict(walking=dict(distance=72, duration=60))
    row = dict(distance=4042, duration="539", cost="2", walking_distance=242, segments=[ride, last])
    row.update(kwargs)
    return dict(status="1", route=dict(transits=[row]))


def taxi(**kwargs):
    data = dict(distance=277, duration=181, detail=[dict(desc="白天", total_price=12),
                                                  dict(desc="夜间", total_price="13.50")])
    data.update(kwargs)
    return data


class OfflineMaps(Capabilities):
    """No connection is ever made. The fake receives exactly the outbound parameters."""
    def __init__(self, path):
        super().__init__(path, switches=dict(enabled=True, providers=dict.fromkeys(MAPS, True)))
        self.providers = {p: {"base_url":"https://"+SPEC[p][0], SPEC[p][1]: "fixture"} for p in MAPS}
        self.calls = []
        self.responses = {}
        self.pair = point(0), point(1)

    def call(self, broker, who, operation, *args, **kwargs):
        def offline(url, seconds, *, hosts, headers, body, classify):
            parts = urlsplit(url)
            query = {k:v[0] for k,v in parse_qs(parts.query).items() if k!=KEY_PARAM.get(who)}
            self.calls.append((who, operation, parts.path, query))
            answer = self.responses.get((who, operation))
            if isinstance(answer, Exception):
                raise answer
            if answer is None:
                answer = primary(who, *self.pair)
            classify(answer, 200, 0)
            return answer
        return super().call(broker, who, operation, *args, request=offline, **kwargs)

    @property
    def sends(self):
        return [v[0:2] for v in self.calls]


class Journey(TestCase):
    def setUp(self):
        root = TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.ts = STAMP
        self.store = Store(root.name, Fernet.generate_key(), clock=lambda: int(self.ts))
        self.store.init()
        self.maps = OfflineMaps(root.name)
        self.atlas = Mock()
        self.atlas.route.side_effect = lambda a,b,m,**kw: dict(status="schematic", mode=m)
        self.tools = self.client()

    def advance(self, seconds):
        self.ts += seconds

    def client(self, revision=1, **kwargs):
        tools = TravelTools(self.atlas, self.maps, self.store, "owner", "job", revision, **kwargs)
        tools.area = lambda city: {"南京":CHINA, "东京":JAPAN}.get(city,Area(""))
        tools.broker.clock = lambda: self.ts
        tools.broker.sleep = self.advance
        return tools

    def route(self, mode="walk", a=None, b=None, *, tools=None, **kwargs):
        self.maps.pair = a or point(0), b or point(1)
        return (tools or self.tools).route(*self.maps.pair, mode, **kwargs)


class Routing(Journey):
    def test_city_order_deduplicates_and_fallback_ignores_withdrawn_cached_vendor(self):
        self.maps.policy["order"] = {"*":{"walk":["tencent_map","baidu_map","amap"]},
            "南京":{"walk":["baidu_map","unknown","baidu_map","tencent_map","amap"]}}
        self.maps.responses[("baidu_map","walk")] = Failure("credentials")
        self.assertEqual("tencent_map",self.route()["provider"])
        self.assertEqual([("baidu_map","walk"),("tencent_map","walk")],self.maps.sends)
        self.maps.policy["providers"]["tencent_map"] = ["drive"]
        self.assertEqual("amap",self.route()["provider"])
        self.assertEqual([("baidu_map","walk"),("tencent_map","walk"),("amap","walk")],self.maps.sends)
        self.maps.responses[("heigit_ors","walk")] = Failure("timeout")
        self.assertEqual("geoapify",self.route(a=point(0,JAPAN),b=point(1,JAPAN))["provider"])
        self.assertEqual([("heigit_ors","walk"),("geoapify","walk")],self.maps.sends[3:])

    def test_six_stops_five_primary_no_permutations_and_rename_is_free(self):
        points = list(map(point, range(6)))
        def visit(tools):
            return [self.route("walk", x, y, tools=tools) for x,y in zip(points,points[1:])]
        before = visit(self.tools)
        self.assertEqual([("amap","walk")]*5, self.maps.sends)
        self.assertEqual([f"p{i}" for i in range(5)], [r["fromPointId"] for r in before])
        # Renaming does not affect route identity, including across restarts and revisions.
        points[1]["name"] = "另一个昵称"
        self.store.init()
        self.assertEqual(before, visit(self.client(2)))
        self.assertEqual(5, len(self.maps.calls))
        # Replacing stop B changes only A→B and B→C.
        points[1] = point(1.1)
        after = visit(self.client(3))
        self.assertEqual(7, len(self.maps.calls))
        self.assertEqual(after[2:], before[2:])
        self.assertEqual(7, sum(v["units"] for v in self.tools.broker.report()["attempts"]))
        self.atlas.route.assert_not_called()

    def test_repair_only_missing_pairs_and_reuse_valid_backup_across_revisions(self):
        for n in range(5):
            if n in (1, 3):
                self.maps.responses["amap", "walk"] = Failure("empty")
            else:
                self.maps.responses.clear()
            leg = self.route("walk", point(n), point(n+1))
            self.assertEqual("baidu_map" if n in (1,3) else "amap",leg["provider"])
        self.assertEqual(5,self.maps.sends.count(("amap","walk")))
        self.assertEqual(2,self.maps.sends.count(("baidu_map","walk")))
        self.maps.responses.clear()
        self.advance(46)
        self.assertEqual("baidu_map",self.route("walk",point(1),point(2),tools=self.client(2))["provider"])
        self.assertEqual(7,len(self.maps.calls))

    def test_two_failed_maps_then_third_once_keep_qq_minutes(self):
        self.maps.responses.update({("amap","walk"):Failure("timeout"),("baidu_map","walk"):Failure("invalid")})
        leg = self.route()
        self.assertEqual([(p,"walk") for p in MAPS[:3]], self.maps.sends)
        self.assertEqual((180,3,236), (leg["durationSeconds"],leg["durationMinutes"],leg["distanceM"]))
        self.assertEqual("tencent_map",leg["provider"])
        self.assertEqual(1,sum(r["units"] for r in self.tools.broker.report()["attempts"] if r["outcome"]=="timeout"))
        self.assertEqual(leg,self.route())
        self.assertEqual(3,len(self.maps.calls))

    def test_three_misses_use_atlas_without_inventing_departures(self):
        self.maps.responses.update({(p,"walk"): Failure("empty") for p in MAPS[:3]})
        self.assertEqual("unverified",self.route()["evidence"])
        self.atlas.route.assert_called_once()
        self.assertEqual(3,len(self.maps.calls))
        self.maps.responses.update({(p,"transit"): Failure("empty") for p in MAPS[:3]})
        missing = self.route("transit")
        self.assertEqual("schematic", missing["status"])
        self.assertEqual("unverified", missing["evidence"])
        self.assertNotIn("durationMinutes", missing)
        self.atlas.route.assert_called_once()
        self.assertEqual(6,len(self.maps.calls))

    def test_transit_failure_is_local_and_does_not_poison_other_modes(self):
        self.maps.responses.update({(p,"transit"): Failure("denied") for p in MAPS[:3]})
        self.route("transit")
        self.route("transit",point(2),point(3))
        self.assertEqual(3, len(self.maps.calls))
        self.assertEqual("amap",self.route("walk")["provider"])
        self.advance(1801)
        self.maps.responses["baidu_map","transit"] = baidu()
        self.assertEqual("baidu_map",self.route("transit")["provider"])
        self.assertEqual(5,len(self.maps.calls))

    def test_global_off_and_revoked_route_permission_block_stored_and_new_external_calls(self):
        self.assertEqual("routed",self.route()["status"])
        self.maps.policy["enabled"] = False
        self.assertEqual("unverified",self.route()["evidence"])
        self.maps.policy["enabled"] = True
        for mode in ("walk","drive","transit","taxi","bike"):
            r = self.route(mode, tools=self.client(routes=False))
            self.assertEqual("unverified",r["evidence"])
        self.assertEqual(1,len(self.maps.calls))

    def test_unresolved_gate_wrong_datum_and_same_point_never_sent(self):
        a = point(0)
        for bad in (dict(a,crs="GCJ02"),dict(a,role="AREA"),dict(a,lat=105),dict(a,market="MO"),point(1)):
            self.assertNotEqual("routed",self.route("transit",bad)["status"])
        self.assertFalse(self.maps.calls)
        self.atlas.route.assert_not_called()

    def test_cache_windows_timezone_direction_mode_and_expiry(self):
        now = "2031-06-07T10:10+08:00"
        q = Window(now, "Asia/Shanghai")
        self.route("drive", window=q)
        self.route("drive", window=Window(now.replace("10:10","10:14"),q.zone))
        self.assertEqual(1,len(self.maps.calls))
        for w in (Window(now.replace("10:10","10:15"),q.zone),Window(now,"UTC"),
                  Window(now,q.zone,preferences="slow")):
            self.route("drive",window=w)
        self.route("drive",point(1),point(0),window=q)
        self.route("bike",window=q)
        self.assertEqual(6,len(self.maps.calls))
        self.advance(901)
        self.route("drive",window=q)
        self.assertEqual(7,len(self.maps.calls))

    def test_dated_night_transit_preserves_provider_total_and_gates(self):
        self.maps.responses["amap","transit"] = amap_transit()
        at = Window("2031-06-11T22:35+08:00","Asia/Shanghai")
        r = self.route("transit",point(0),point(17),window=at)
        self.assertEqual([("amap","transit")],self.maps.sends)
        _,_,path,query = self.maps.calls[0]
        self.assertEqual("/v3/direction/transit/integrated",path)
        self.assertEqual(("2031-06-11","22:35","1"),tuple(query[k] for k in ("date","time","nightflag")))
        self.assertEqual(at.when,r["requestedDeparture"])
        self.assertEqual("departure_filter",r["timeBasis"])
        self.assertEqual(r["transitFare"],dict(currency="CNY",minor=200))
        self.assertEqual((4042,539,9,242,0),tuple(r[k] for k in (
            "distanceM","durationSeconds","durationMinutes","walkingDistanceM","transfers")))
        walk,metro,last = r["segments"]
        self.assertEqual(("walk","metro","walk"), (walk["mode"],metro["mode"],last["mode"]))
        self.assertEqual(("甲站","乙站","南站",5,"C东南口","B出口","05:30","23:15"),
                         tuple(metro[k] for k in ("boarding","alighting","direction","stops","entrance","exit",
                                                  "firstAtStop","lastAtStop")))
        self.assertLess(sum(v["durationSeconds"] for v in r["segments"]),r["durationSeconds"])

    def test_one_transit_response_is_ranked_again_locally_when_the_connection_tightens(self):
        first = amap_transit(missed=1)
        cheap = amap_transit(cost="3", duration=600, walking_distance=242)
        quick = amap_transit(cost="9", duration=500, walking_distance=830)
        first["route"]["transits"].extend([{}, quick["route"]["transits"][0], cheap["route"]["transits"][0]])
        self.maps.responses["amap","transit"] = first
        at = Window("2031-06-11T12:00+08:00","Asia/Shanghai", available=11)
        for budget, seconds, fare in [(11,600,300), (9,500,900), (7,500,900), (11,600,300)]:
            r = self.route("transit",point(0),point(17),window=replace(at, available=budget))
            self.assertEqual((seconds, fare), (r["durationSeconds"], r["transitFare"]["minor"]))
            self.assertNotIn("_alternatives", r)
        self.assertEqual([("amap","transit")], self.maps.sends)

    def test_midnight_wait_is_not_a_future_daytime_eta_and_taxi_quote_is_independent(self):
        self.maps.policy["providers"] = dict(baidu_map=True)
        self.ts += 14*3600
        answer = baidu(taxi())
        answer["result"]["routes"][0]["duration"] = 430*60
        self.maps.responses["baidu_map","transit"] = answer
        at = Window("2031-06-11T11:00+08:00","Asia/Shanghai")
        r = self.route("transit", window=at)
        self.assertEqual("unverified", r["evidence"])
        self.assertNotIn("durationMinutes", r)
        self.assertEqual(181, self.route("taxi", window=at)["durationSeconds"])
        self.assertEqual([("baidu_map","transit")], self.maps.sends)
        # Same provider can return one option with an irrelevant overnight
        # wait and another with an actual usable connection in the same body.
        answer["result"]["routes"] += baidu()["result"]["routes"]
        valid = self.route("transit", window=replace(at, when="2031-06-11T11:30+08:00"))
        self.assertEqual(400, valid["durationSeconds"])
        self.assertEqual(2,len(self.maps.sends))

    def test_filtered_total_may_legitimately_include_a_long_wait(self):
        self.maps.responses["amap","transit"] = amap_transit(duration=15700)
        at = Window("2031-06-11T11:00+08:00","Asia/Shanghai")
        self.assertEqual(15700, self.route("transit",point(0),point(17),window=at)["durationSeconds"])

    def test_no_future_claim_if_outside_filter_or_provider_reports_missed(self):
        self.maps.policy["providers"] = dict(amap=True)
        self.maps.responses["amap","transit"] = amap_transit(missed=1)
        r = self.route("transit",point(0),point(17),window=Window("2031-06-07T22:00+08:00"))
        self.assertEqual("unverified",r["evidence"])
        self.maps.responses["amap","transit"] = amap_transit()
        later = self.route("transit",point(0),point(17),window=Window("2031-06-22T22:00+08:00"))
        self.assertNotIn("requestedDeparture", later)
        self.assertEqual("query_time",later["timeBasis"])
        self.assertNotIn("transitFare",later)
        self.assertNotIn("date",self.maps.calls[-1][3])

    def test_foreign_provider_post_lonlat_and_no_transit_substitution(self):
        a, b = point(0,JAPAN),point(1,JAPAN)
        r = self.route("walk",a,b,avoid_steps=True)
        self.assertEqual("heigit_ors",r["provider"])
        _, _, data = roads.request_spec("heigit_ors",a,b,"walk","INT",avoid=True)
        self.assertEqual([139.75,35.69], data["coordinates"][0])
        self.assertEqual(["steps"], data["options"]["avoid_features"])
        self.assertEqual("unverified",self.route("transit",a,b)["evidence"])
        self.assertEqual("unverified",self.route("transit",point(0),b)["evidence"])
        self.assertEqual(1,len(self.maps.calls))


    def test_no_dated_board_claim_after_last_service(self):
        self.maps.policy["providers"] = dict(amap=True)
        self.maps.responses["amap","transit"] = amap_transit()
        # Last train 23:15, 150 s walk. The provider's reply has no missed flag.
        r = self.route("transit",point(0),point(17),window=Window("2031-06-07T23:14+08:00"))
        self.assertEqual("unverified",r["evidence"])
        self.assertNotIn("requestedDeparture", r)

    def test_night_service_with_next_day_last_train_remains_a_candidate(self):
        self.maps.policy["providers"] = dict(amap=True)
        data = amap_transit()
        line = data["route"]["transits"][0]["segments"][0]["bus"]["buslines"][0]
        line["station_end_time"] = "0025"
        self.maps.responses["amap","transit"] = data
        for at in ("2031-06-08T23:57+08:00", "2031-06-09T00:18+08:00"):
            route = self.route("transit",point(0),point(17),window=Window(at))
            self.assertEqual("routed",route["status"])
            self.assertEqual(at,route["requestedDeparture"])

    def test_fresh_request_after_qps_wait_must_not_return_preexisting_cache(self):
        a, b = point(0),point(1)
        self.route()
        self.route("walk",point(1),point(2))
        self.route("walk",point(2),point(3))
        self.maps.responses["amap","walk"] = primary("amap",a,b,seconds=241)
        self.assertEqual(241,self.route(fresh=True)["durationSeconds"])
        self.assertEqual(4,len(self.maps.calls))
        self.assertGreaterEqual(self.ts,STAMP+1)


class GeoPricing(Journey):
    def setUp(self):
        super().setUp()
        self.maps.policy["providers"] = {"geoapify":True}
        self.a, self.b = (point(n,JAPAN) for n in (0,1))

    def credits(self):
        return sum(row["units"] for row in self.tools.broker.report()["attempts"]
                   if row["provider"]=="geoapify" and row["outcome"]!="unsent")

    def test_bicycle_mode_and_one_actual_credit_per_short_pair_after_settlement(self):
        first = self.route("bike",self.a,self.b)
        self.assertEqual("geoapify",first["provider"])
        self.assertEqual("bicycle",self.maps.calls[0][3]["mode"])
        self.assertEqual(1,self.credits())
        self.assertEqual(first,self.route("bike",self.a,self.b))
        self.assertEqual(1,len(self.maps.calls))
        self.assertEqual(1,self.credits())

    def test_preflight_blocks_oversell_and_cache_read_works_with_no_remaining_hold(self):
        cap = self.maps.limits["geoapify"]
        # Seven spendable credits, enough for two local queries after
        # settling each at one. A third full hold must be rejected.
        self.maps.limits["geoapify"] = replace(cap,day=7+cap.safety)
        for n in range(3):
            r = self.route("walk",point(n,JAPAN),point(n+1,JAPAN))
            self.assertEqual("routed" if n<2 else "schematic",r["status"])
        self.assertEqual(2,len(self.maps.calls))
        self.assertEqual(2,self.credits())
        self.assertEqual("routed",self.route("walk",self.a,self.b)["status"])
        self.assertEqual(2,len(self.maps.calls))

    def test_second_dispatch_sees_the_whole_inflight_hold_until_atomic_settlement(self):
        broker = self.tools.broker
        old = self.maps.limits["geoapify"]
        cap = replace(old,day=7+old.safety)
        self.maps.limits["geoapify"] = cap
        pending = self.maps.demand(self.store,"geoapify","drive",{"path":"another route"},
                                   kind="credit",units=6,billed=lambda:1)
        keys = broker.keys(pending)
        with self.store.db(True) as db:
            state,token = broker._claim(db,pending,cap,keys,False,False,False)
        self.assertEqual("run",state)
        self.assertEqual(6,self.credits())
        other = self.client(2)
        self.assertEqual("schematic",self.route("walk",self.a,self.b,tools=other)["status"])
        self.assertFalse(self.maps.calls)
        self.assertTrue(broker._settle(pending,cap,keys,token,{"ok":True},None))
        self.assertEqual(1,self.credits())
        self.assertEqual("routed",self.route("walk",self.a,self.b,tools=other)["status"])
        self.assertEqual(2,self.credits())

    def test_hidden_road_detour_uses_returned_raw_distance_not_airline_or_rounded_length(self):
        b = dict(self.b,lat=36.15)
        actual = primary("geoapify",self.a,b,distance=599990,seconds=32300)
        shape = actual["features"][0]["geometry"]["coordinates"]
        shape.insert(1,[139.75,38.63])
        self.maps.responses["geoapify","drive"] = actual
        route = self.route("drive",self.a,b)
        self.assertEqual(599990,route["distanceM"])
        self.assertLess(metres(coords(self.a),coords(b)),55000)
        self.assertEqual(2,self.credits())
        actual["features"][0]["properties"]["distance"] = 499999.9
        again = self.route("drive",self.a,b,fresh=True)
        self.assertEqual(500000,again["distanceM"])
        self.assertEqual(3,self.credits())

    def test_unusable_geometry_still_settles_verified_length_and_unknown_timeout_keeps_hold(self):
        self.maps.responses["geoapify","drive"] = primary("geoapify",self.a,self.b,
                                                          distance=1000000,seconds=40000)
        self.assertEqual("schematic",self.route("drive",self.a,self.b)["status"])
        self.assertEqual(3,self.credits())
        self.maps.responses["geoapify","walk"] = TimeoutError()
        self.assertEqual("schematic",self.route("walk",self.a,self.b)["status"])
        self.assertEqual(9,self.credits())
        self.assertEqual(2,len(self.maps.calls))

    def test_long_leg_uses_flat_rate_router_or_atlas_without_geoapify_charge(self):
        b = dict(self.b,lat=37.47)
        for mode in ("walk","bike","drive"):
            self.assertEqual("schematic",self.route(mode,self.a,b)["status"])
        self.assertFalse(self.maps.calls)
        self.maps.policy["providers"]["heigit_ors"] = True
        self.maps.responses["heigit_ors","drive"] = primary("heigit_ors",self.a,b,
                                                           distance=218000,seconds=9400)
        self.assertEqual("heigit_ors",self.route("drive",self.a,b)["provider"])
        self.assertEqual([("heigit_ors","drive")],self.maps.sends)
        self.assertEqual(0,self.credits())

    def test_price_boundaries_and_unpriced_features_are_rejected_before_send(self):
        params = {"waypoints":"35,139|35.1,139.2","mode":"drive"}
        hold,price = roads.geoapify_pricing(params)
        self.assertEqual(6,hold)
        for distance,cost in ((5,1),(499999.9,1),(500000,2),(999999,2),(1000000,3),(2500000,6)):
            self.assertEqual(cost,price(primary("geoapify",self.a,self.b,distance=distance)))
        for extra in ({"waypoints":"35,139|35.1,139.2|35.5,139.2"},{"avoid":"tolls"},
                      {"details":"elevation"},{"optimize_stops":"true"},{"mode":"bike"}):
            with self.subTest(extra=extra), self.assertRaises(Failure) as exc:
                roads.geoapify_pricing(dict(params,**extra))
            self.assertFalse(exc.exception.sent)
        for value in (True,-1,None,2500001,"infinite"):
            with self.assertRaises(Failure):
                price(primary("geoapify",self.a,self.b,distance=value))
        with self.assertRaises(Failure):
            price(dict(features=[{},{}]))


class TransitFares(TestCase):
    def test_selected_only_complete_baidu_total_and_directions(self):
        raw=baidu(taxi())
        routes=raw["result"]["routes"]
        routes.append(dict(routes[0],price="1.00"))
        routes[0].update(price="3.05",line_price=[dict(line_price=900)])
        routes[0]["steps"][1][0]["vehicle"]["direction_text"]="东门方向"
        trip=roads.decode("baidu_map",raw,"transit",point(0),point(1),"CN",now=STAMP)
        self.assertEqual(trip["transitFare"],dict(currency="CNY",minor=305))
        self.assertEqual(trip["validUntil"],STAMP+roads.AGE["transit"])
        self.assertEqual(trip["segments"][1]["direction"],"东门")
        cab=roads.taxi_route(trip,point(0),point(1))
        self.assertNotIn("transitFare",cab)
        self.assertEqual(cab["taxiEstimate"]["fares"][0]["minor"],1200)

    def test_amount_ranges_tolls_partial_and_secondary_fares_are_excluded(self):
        raw=baidu(taxi())
        routes=raw["result"]["routes"]
        routes.append(dict(routes[0],price=20))
        row=routes[0]
        row.update(tolls=19,price_min=22,total_price="80",line_price=[dict(line_price=1.5)])
        for value in (None,"",[],True,{},0,-1,"2-4","2元起","0.001",50000.01,"1e2",float("inf")):
            row["price"]=value
            with self.subTest(value=value):
                self.assertNotIn("transitFare",roads.decode("baidu_map",raw,"transit",point(0),point(1),"CN"))
        row.update(price=2,currency="USD")
        self.assertNotIn("transitFare",roads.decode("baidu_map",raw,"transit",point(0),point(1),"CN"))

    def test_only_confirmed_documented_units_and_complete_routes(self):
        for who,basis,source,market in (
            ("amap","departure_filter",{"cost":{"transit_fee":"4","taxi_fee":"33"}},"CN"),
            ("amap","query_time",{"cost":"2"},"CN"),
            ("tencent_map","query_time",{"price":300},"CN"),
            ("baidu_map","query_time",{"price":300},"HK"),
        ):
            r=dict(provider=who,status="routed",mode="transit",timeBasis=basis,evidence="transit_reference")
            roads.transit_fare(r,source,market)
            self.assertNotIn("transitFare",r)
        for mode in ("taxi","drive","bike","walk"):
            r=dict(provider="baidu_map",status="routed",mode=mode,timeBasis="query_time",evidence="transit_reference")
            roads.transit_fare(r,{"price":3},"CN")
            self.assertNotIn("transitFare",r)


class Taxi(Journey):
    def test_dedicated_taxi_takes_priority_and_transit_shares_the_same_call(self):
        self.maps.responses["baidu_map","transit"] = baidu(taxi())
        self.maps.responses["baidu_map","transit"]["result"]["routes"][0]["price"] = 3
        cab = self.route("taxi")
        transit = self.route("transit")
        self.assertNotIn("transitFare",cab)
        self.assertEqual(transit["transitFare"],dict(currency="CNY",minor=300))
        self.assertEqual(("taxi","taxi_estimate",277,181,4,[]),tuple(cab[k] for k in
            ("mode","evidence","distanceM","durationSeconds","durationMinutes","geometry")))
        self.assertEqual((257,400,2), (transit["distanceM"],transit["durationSeconds"],len(transit["segments"])))
        self.assertEqual(1,len(cab["segments"]))
        self.assertNotIn("basedOn",cab)
        quote = cab["taxiEstimate"]
        self.assertEqual("baidu_map",quote["provider"])
        self.assertEqual("CNY",quote["currency"])
        self.assertEqual([dict(period="白天",minor=1200),dict(period="夜间",minor=1350)],quote["fares"])
        self.assertEqual(STAMP+900,quote["validUntil"])
        self.assertEqual([("baidu_map","transit")],self.maps.sends)

    def test_empty_transit_and_taxi_quote_share_a_charge_but_not_a_route(self):
        self.maps.policy["providers"] = dict(baidu_map=True)
        self.maps.responses["baidu_map","transit"] = baidu(taxi(),transit=False)
        self.assertEqual("schematic",self.route("transit")["status"])
        self.assertEqual("taxi_estimate", self.route("taxi")["evidence"])
        self.assertEqual("schematic",self.route("transit")["status"])
        self.assertEqual(1,len(self.maps.calls))

    def test_fare_only_when_transit_empty_combines_with_independent_drive(self):
        self.maps.responses["baidu_map","transit"] = baidu(taxi(duration=None),transit=False)
        self.maps.responses["amap","drive"] = primary("amap",point(0),point(1),taxi_cost="14.70")
        cab = self.route("taxi")
        self.assertEqual("driving_estimate",cab["evidence"])
        self.assertEqual(("drive","amap",178),tuple(cab[k] for k in ("basedOn","provider","durationSeconds")))
        self.assertEqual("baidu_map",cab["taxiEstimate"]["provider"])
        self.assertEqual(1200,cab["taxiEstimate"]["fares"][0]["minor"])
        self.assertIn("驾车",cab["hint"])
        drive = self.route("drive")
        self.assertEqual("amap",drive["taxiEstimate"]["provider"])
        self.assertEqual(1470,drive["taxiEstimate"]["fares"][0]["minor"])
        self.assertEqual([("baidu_map","transit"),("amap","drive")],self.maps.sends)

    def test_directionlite_no_service_status_can_still_carry_a_valid_independent_quote(self):
        self.maps.policy["providers"] = {"baidu_map":True}
        for n,code in enumerate((1001,"1003")):
            with self.subTest(code=code):
                # Even a stale, otherwise valid transit list must be ignored.
                self.maps.responses["baidu_map","transit"] = dict(baidu(taxi()),status=code)
                a,b = point(n),point(n+1)
                self.assertEqual("schematic",self.route("transit",a,b)["status"])
                cab = self.route("taxi",a,b)
                self.assertEqual(("taxi_estimate",181),(cab["evidence"],cab["durationSeconds"]))
                self.assertEqual(1200,cab["taxiEstimate"]["fares"][0]["minor"])
        self.assertEqual([("baidu_map","transit")]*2,self.maps.sends)

    def test_no_quote_on_unsupported_region_denied_or_malformed_taxi(self):
        for n,(code,quote) in enumerate(((1002,taxi()),(1001,taxi(distance=1)),(1003,{}),(4,taxi()))):
            with self.subTest(code=code):
                self.maps.responses["baidu_map","transit"] = dict(baidu(quote),status=code)
                cab = self.route("taxi",point(n),point(n+1))
                self.assertEqual("driving_estimate",cab["evidence"])
                self.assertNotIn("taxiEstimate",cab)

    def test_no_quote_never_uses_toll_or_transport_fare(self):
        self.maps.responses["baidu_map","transit"] = baidu(taxi(distance=1, duration=1))
        self.maps.responses["amap","drive"] = primary("amap",point(0),point(1),
                                                       tolls=100, toll_distance=100, cost=12.8)
        cab = self.route("taxi")
        self.assertEqual("driving_estimate",cab["evidence"])
        self.assertNotIn("taxiEstimate",cab)
        self.assertEqual(self.route("drive")["durationSeconds"],cab["durationSeconds"])
        self.assertEqual(2,len(self.maps.calls))

    def test_expired_taxi_quote_is_revalidated_inside_longer_transit_lifetime(self):
        self.maps.responses["baidu_map","transit"] = baidu(taxi())
        self.route("transit")
        self.advance(902)
        self.maps.responses["baidu_map","transit"] = baidu(taxi(duration=303))
        new = self.route("taxi")
        self.assertEqual("taxi_estimate",new["evidence"])
        self.assertEqual(303,new["durationSeconds"])
        self.assertEqual([("baidu_map","transit")]*2,self.maps.sends)

    def test_impossible_distance_not_an_independent_price_even_if_duration_invalid(self):
        for t in ("-", None, 0):
            bad = baidu(taxi(distance=1, duration=t))
            self.assertIsNone(roads.taxi_snapshot("baidu_map",bad,"transit",point(0),point(1),"CN",STAMP))

    def test_no_taxi_reuse_when_scope_revoked(self):
        self.maps.responses["baidu_map","transit"] = baidu(taxi())
        self.route("transit")
        self.maps.policy["providers"]["baidu_map"] = ["transit"]
        self.maps.policy["providers"]["amap"] = ["drive"]
        self.maps.responses["amap","drive"] = primary("amap",point(0),point(1),taxi_cost="20")
        self.assertNotIn("taxiEstimate",self.route("transit"))
        self.assertNotIn("taxiEstimate",self.route("taxi"))
        self.assertEqual([("baidu_map","transit"),("amap","drive")],self.maps.sends)

    def test_only_amap_estimate_preserves_price_and_time_sources(self):
        self.maps.responses["baidu_map","transit"] = Failure("empty")
        self.maps.responses["amap","drive"] = primary("amap",point(0),point(1),taxi_cost="20.20")
        cab = self.route("taxi")
        self.assertEqual(["drive","driving_estimate"],[cab["basedOn"],cab["evidence"]])
        self.assertEqual([dict(minor=2020)],cab["taxiEstimate"]["fares"])

    def test_taxi_duration_without_a_fare_is_useful(self):
        self.maps.responses["baidu_map","transit"] = baidu(taxi(detail=[]))
        r = self.route("taxi")
        self.assertEqual("taxi_estimate",r["evidence"])
        self.assertEqual([],r["taxiEstimate"]["fares"])
        self.assertEqual(1,len(self.maps.calls))

    def test_no_route_no_fictitious_time_or_zero_price(self):
        for p in MAPS:
            for m in ("drive","transit"):
                self.maps.responses[p,m] = Failure("unavailable")
        missing = self.route("taxi")
        self.assertEqual("unverified",missing["evidence"])
        self.assertNotIn("durationSeconds",missing)
        self.assertNotIn("taxiEstimate",missing)
        self.assertEqual(4,len(self.maps.calls))


class Geometry(TestCase):
    def test_all_three_sources_restore_near_origin_wgs_and_correct_orientation(self):
        a,b = point(0),point(1)
        for who in MAPS[:3]:
            with self.subTest(who=who):
                route = roads.decode(who,primary(who,a,b),"walk",a,b,"CN")
                self.assertEqual(roads.CRS[who],route["sourceCrs"])
                self.assertEqual("WGS84",route["crs"])
                self.assertLess(metres(coords(a),route["geometry"][0]),1)
                self.assertLess(metres(coords(b),route["geometry"][-1]),1)
                with self.assertRaises(Failure):
                    roads.decode(who,primary(who,b,a),"walk",a,b,"CN")

    def test_bad_units_geometry_and_axis_order_do_not_make_real_distances(self):
        a,b = point(0),point(1)
        wrong = primary("amap",a,b)
        wrong["route"]["paths"][0]["steps"][0]["polyline"] = "32,118;32.1,118"
        hole = primary("amap",a,b)
        hole["route"]["paths"][0]["steps"] = [{"polyline":"118.780,32.040"},{"polyline":"118.780,32.042"}]
        for item in (primary("amap",a,b,seconds=1),primary("amap",a,b,distance=10),
                     primary("amap",a,b,distance=3200,seconds=1200),wrong,hole):
            with self.assertRaises(Failure):
                roads.decode("amap",item,"walk",a,b,"CN")

    def test_malformed_walk_steps_never_converted_to_transit_directions(self):
        for step in (dict(type=5,distance=222),dict(type=0,distance=222),dict(type=3,distance=222,
                    vehicle=dict(name="公交",start_name="",end_name="乙站"))):
            item = baidu()
            item["result"]["routes"][0]["steps"] = [[step]]
            with self.assertRaises(Failure):
                roads.decode("baidu_map",item,"transit",point(0),point(1),"CN")

    def test_empty_gaps_are_not_drawn_as_through_routes(self):
        self.assertEqual([],roads.combine([[(32.0,118),(32.01,118)],[(32.03,118),(32.04,118)]]))
        for raw in ([1,2,3],[1,2,None,None],[True,2,3,4]):
            with self.assertRaises(Failure):
                roads.delta(raw)


if __name__ == "__main__":
    main()
