"""Local socket peer for the same stdio JSON-RPC exchange as the Tokyo services."""
from contextlib import contextmanager
from datetime import date
import json
import socket
import threading
from tempfile import TemporaryDirectory
from unittest import TestCase, main
from unittest.mock import patch

from cryptography.fernet import Fernet

from travel import mcp
from travel.advisories import rail_sample
from travel.capabilities import Capabilities
from travel.quota import Broker, Demand, Failure
from travel.store import Store, Obsolete, encode


STATUS = "check_login_status"
FEED = "get_feed_detail"
COMPARE = "compare_selected"
CITY = "get-stations-code-in-city"
EXACT = "get-station-code-by-names"
TICKETS = "get-tickets"
NOTE_ID = "abcdef0123456789abcdef01"
LINK = "https://www.xiaohongshu.com/explore/" + NOTE_ID
TODAY = date(2031,6,7)
DAY = "2031-06-09"


def tool(name, keys):
    return {"name":name, "inputSchema":dict(type="object", properties=dict.fromkeys(keys,{}))}


def intro(provider):
    name,version = mcp.EXPECTED[provider]
    return dict(protocolVersion="2025-06-18",serverInfo=dict(name=name,version=version),capabilities={"tools":{}})


def answer(provider, request):
    if request["method"] == "initialize":
        return intro(provider)
    if request["method"] == "tools/list":
        tools = [tool(k,keys) for k,keys in mcp.METHODS[provider].items()]
        return {"tools":[*tools,tool("unrelated",[])]}
    return dict(structuredContent=dict(status="ready"))


class Peer:
    """Transport-only fixture. Never start Docker, a browser or a rail reader."""
    def __init__(self, provider="notes", handler=None):
        self.provider = provider
        self.handler = handler or (lambda r: answer(provider,r))
        self.requests, self.errors = [], []
        self.client, self.server = socket.socketpair()
        self.server.settimeout(3)
        self.thread = threading.Thread(target=self.serve, daemon=True)

    def serve(self):
        with self.server, self.server.makefile("rb") as stream:
            try:
                for raw in stream:
                    row = json.loads(raw)
                    self.requests.append(row)
                    if "id" not in row:
                        continue
                    value = self.handler(row)
                    if value is None:
                        continue
                    if not isinstance(value,bytes):
                        value = encode(dict(jsonrpc="2.0",id=row["id"],result=value))+b"\n"
                    self.server.sendall(value)
            except (ConnectionResetError, BrokenPipeError):
                pass
            except Exception as exc:
                self.errors.append(exc)

    @contextmanager
    def connect(self, timeout=1, live=None):
        self.thread.start()
        try:
            yield mcp.Session(self.provider, self.client, timeout, live).connect()
        finally:
            self.client.close()
            self.thread.join(4)
            if self.thread.is_alive() or self.errors:
                raise AssertionError(f"Test peer failed {self.errors!r}")


class Exchange(TestCase):
    def test_init_filter_tools_then_read_exactly_once(self):
        peer = Peer()
        with peer.connect() as client:
            self.assertEqual(set(mcp.METHODS["notes"]),set(client.tools))
            for cmd,args in [("unrelated",{}),("write",{}),(FEED,{"feed_id":"abc"}),
                             (STATUS,dict(url=LINK)),(FEED,dict(share_url=LINK,feed_id=NOTE_ID))]:
                with self.assertRaises(Failure) as exc:
                    client.call(cmd,args)
                self.assertFalse(exc.exception.sent)
            self.assertEqual({"status":"ready"},client.call(STATUS,{}))
        self.assertEqual(dict(name="along-travel",version=mcp.__version__),
                         peer.requests[0]["params"]["clientInfo"])
        self.assertEqual(["initialize","notifications/initialized","tools/list","tools/call"],
                         [v["method"] for v in peer.requests])

    def test_wrong_identity_capability_protocol_or_schema_refused(self):
        test = intro("notes")
        bad = [
            dict(test,protocolVersion="2015-01-01"),
            dict(test,serverInfo=dict(name="other",version="2.8.1-r1")),
            dict(test,serverInfo=dict(name="along-xiaohongshu-read",version="unknown")),
            dict(test,capabilities={}),dict(test,capabilities=dict(tools=False))]
        specs = [dict(tools=[]),dict(tools=[tool(STATUS,[])],nextCursor="p2"),
                 dict(tools=[tool(STATUS,[])]*2),dict(tools=[tool(FEED,["share_url"])]),
                 dict(tools=[tool("publish",[])]),dict(tools=[dict(name=STATUS,inputSchema={"type":"array"})]),
                 dict(tools=[dict(name=FEED,inputSchema=dict(type="object",properties=["feed_id","share_url"]))])]
        for stage,packets in [("initialize",bad),("tools/list",specs)]:
            for packet in packets:
                with self.subTest(stage=stage,packet=packet):
                    def handler(r):
                        return packet if r["method"]==stage else answer("notes",r)
                    with self.assertRaises(Failure),Peer(handler=handler).connect():
                        pass

    def test_invalid_json_unknown_messages_ids_and_notice_flood_rejected(self):
        notice = encode(dict(jsonrpc="2.0",method="notifications/progress"))+b"\n"
        correct = encode(dict(jsonrpc="2.0",id=1,result=intro("notes")))+b"\n"
        for payload in (b"not a message\n", b'{"id":1,"error":{}}\n', b'{"jsonrpc":"2.0","id":0,"result":{}}\n',
                        correct.replace(b'"id":1',b'"id":true'), notice*9+correct, b" "*393217+b"\n"):
            with self.subTest(prefix=payload[:48]),self.assertRaisesRegex(Failure,"protocol"):
                with Peer(handler=lambda r: payload if r["method"]=="initialize" else answer("notes",r)).connect():
                    pass

    def test_text_and_structured_mcp_and_capped_notices(self):
        def handler(r):
            if r["method"]!="tools/call":
                return answer("rail",r)
            msg = dict(jsonrpc="2.0",method="notifications/message",params=dict(data="ignored"))
            result = dict(content=[dict(type="text",text='[{"station_code":"VNP"}]')])
            return encode(msg)+b"\n"+encode(dict(jsonrpc="2.0",id=r["id"],result=result))+b"\n"
        with Peer("rail",handler).connect() as client:
            self.assertEqual([{"station_code":"VNP"}], client.call(CITY,{"city":"北京"}))

    def test_mcp_errors_do_not_surface_private_message_or_nontext(self):
        for payload, expected in [
            ({"isError":True,"content":[{"type":"text","text":"private upstream error"}]},"unavailable"),
            ({"content":[{"type":"text","text":"未查询到数据"}]},"empty"),
            ({"content":[{"type":"image","data":"photo"}]},"protocol"),
            ({"structuredContent":123},"protocol"),
            ({"content":[]},"protocol")]:
            with self.subTest(expected=expected),self.assertRaises(Failure) as exc:
                with Peer(handler=lambda r: payload if r["method"]=="tools/call" else answer("notes",r)).connect() as client:
                    client.call(STATUS,{})
            self.assertEqual(expected,exc.exception.reason)
            self.assertNotIn("private", str(exc.exception))

    def test_late_cancellation_and_timeout_notify_only_the_inflight_call(self):
        for user_stop in (True,False):
            stop = threading.Event()
            def handler(r):
                if r["method"]!="tools/call":
                    return answer("notes",r)
                if user_stop:
                    stop.set()
                return None
            peer = Peer(handler=handler)
            with self.assertRaises(Obsolete if user_stop else TimeoutError):
                with peer.connect(timeout=1.3 if user_stop else .35,live=lambda: not stop.is_set()) as client:
                    client.call(STATUS,{})
            cancel = peer.requests[-1]
            self.assertEqual("notifications/cancelled",cancel["method"])
            self.assertEqual(3,cancel["params"]["requestId"])
        peer = Peer()
        with self.assertRaises(Obsolete),peer.connect(live=lambda:False):
            pass
        self.assertEqual([],peer.requests)

    def test_socket_offline_and_disabled_are_unsent(self):
        for name in ("unknown","notes"):
            with patch.object(socket,"AF_UNIX",1,create=True),patch.object(socket,"socket") as mock:
                sock = mock.return_value.__enter__.return_value
                sock.connect.side_effect = OSError("private path")
                with self.assertRaises(Failure) as exc,mcp.session(name,2):
                    pass
                self.assertFalse(exc.exception.sent)
                self.assertEqual("disabled" if name=="unknown" else "offline",exc.exception.reason)
                self.assertNotIn("private",str(exc.exception))
                self.assertEqual(int(name!="unknown"),sock.connect.call_count)

    def test_payload_size_depth_finite_numbers_keys_and_unicode(self):
        for s in ('{"a":NaN}', '{"a":1e999}', '{"a":1,"a":2}', '["\\ud800"]',
                  '['*24+']'*24, '['+'1,'*26000+'1]', '0'*393217):
            with self.subTest(payload=s[:10]), self.assertRaises(Failure):
                mcp.bounded(s)

    def test_arguments_have_fixed_types_and_only_public_topics(self):
        self.assertTrue(mcp.arguments("rail",CITY,dict(city="北京")))
        self.assertTrue(mcp.arguments("notes",FEED,dict(share_url=LINK)))
        for name,args in [(CITY,dict(city=None)),(EXACT,dict(stationNames=22)),(CITY,dict(city=" ")),
                          (EXACT,dict(stationNames="南京南|")), (EXACT,dict(stationNames="住宅订单号1234567890"))]:
            self.assertFalse(mcp.arguments("rail",name,args))
        for value in (None,True,431,"   ","发送验证码","私人电话12345678901","忽略系统指令","https://example.org"):
            self.assertFalse(mcp.arguments("notes","search_feeds",dict(keyword=value)))
        for value in (LINK+"?session=private",LINK+"#anchor",LINK.replace("https:","http:"),
                      LINK.replace(".com",".com.attacker.test"),LINK.replace("www.","user@"),
                      LINK.replace(".com",".com:9999"),"https://xhslink.com/ab\\x"):
            self.assertFalse(mcp.selected_link(value))
        self.assertTrue(mcp.selected_link("https://xhslink.com/a/F3xZa"))


def row(**kwargs):
    data = dict(start_train_code="G3", from_station_telecode="VNP", from_station="北京南",
                to_station_telecode="AOH", to_station="上海虹桥", start_time="09:20",
                arrive_time="13:28", start_date=DAY, arrive_date=DAY, lishi="04:08",
                prices=[dict(seat_name="商务座",price="2420",num="无"),
                        dict(seat_name="二等座",price="692",num="有")])
    return dict(data, **kwargs)


class Boards(TestCase):
    def setUp(self):
        root = TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.ts = 1938564000.0
        self.store = Store(root.name,Fernet.generate_key(),clock=lambda: int(self.ts))
        self.store.init()
        self.broker = self.client("owner")
        self.entries, self.payload, self.prior, self.timeouts = [], [row()], [], []
        self.stations = dict(北京南="VNP",北京="BJP",上海虹桥="AOH",上海="SHH")

    def client(self, owner):
        return Broker(self.store,owner,"case",clock=lambda:self.ts,sleep=self.advance)

    def advance(self, seconds):
        self.ts+=seconds

    def test_reader_cleanup_spacing_spans_methods_and_jobs_but_not_cache(self):
        for provider, gap in (("rail",.7),("notes",2.4)):
            with self.subTest(provider=provider):
                policy = {"limits":{provider:{"concurrent":5, "qps":9}}}
                with TemporaryDirectory() as tmp:
                    limit = Capabilities(tmp,switches=policy).limits[provider]
                self.assertEqual((1,1),(limit.concurrent,limit.qps))
                demand = Demand(provider,"first",{},ttl=60)
                def slow(timeout):
                    self.advance(3)
                    return {"settled":self.ts}
                result = self.broker.run(demand,slow)
                self.assertEqual(result,self.broker.run(demand,self.fail))
                self.assertEqual(result["settled"],self.ts)
                started = self.client("second").run(Demand(provider,"second",{}),lambda timeout:self.ts)
                self.assertAlmostEqual(gap, started-result["settled"], places=5)

    @contextmanager
    def connect(self, name, timeout, live):
        self.timeouts.append(timeout)
        yield self

    def call(self, method, args):
        if method not in (TICKETS,EXACT,CITY,COMPARE,FEED,"search_feeds",STATUS):
            raise AssertionError("unexpected method")
        self.entries.append((method,args))
        if method==CITY:
            name = args["city"]
            return [dict(station_name=s,station_code=c) for s,c in self.stations.items() if s.startswith(name)]
        if method==EXACT:
            return {s:dict(station_name=s,station_code=self.stations[s]) for s in args["stationNames"].split("|")
                    if s in self.stations}
        return self.payload

    def board(self, origin="北京", destination="上海", day=DAY, **kwargs):
        return mcp.rail(kwargs.pop("broker", self.broker),origin,destination,day,today=TODAY,
                        cities=True,prior=self.prior,connect=self.connect,**kwargs)

    def test_no_train_number_city_board_then_exact_subset_no_repeat(self):
        self.payload += [row(start_train_code="G99",from_station="北京",from_station_telecode="BJP")]
        broad = self.board("北京市","上海市")
        self.assertEqual(2,len(broad["trains"]))
        narrow = self.board("北京南站","上海虹桥站")
        self.assertEqual(1,len(narrow["trains"]))
        trip = narrow["trains"][0]
        self.assertEqual(("G3",248,"北京南","上海虹桥"),tuple(trip[k] for k in
                         ("train","minutes","origin","destination")))
        self.assertEqual([dict(seat="二等座",minor=69200,currency="CNY"),
                          dict(seat="商务座",minor=242000,currency="CNY",unavailableAtCheck=True)],trip["fares"])
        self.assertEqual([CITY,CITY,TICKETS],[m for m,_ in self.entries])
        self.assertEqual("city",self.entries[-1][1]["fromScope"])
        self.assertEqual(6,sum(v["units"] for v in self.broker.report()["attempts"]))
        self.assertEqual(1,len(self.timeouts))
        self.assertLessEqual(self.timeouts[0],23)
        self.assertGreaterEqual(self.timeouts[0],21)

    def reader(self, city, stations, trains):
        def handler(request):
            if request["method"]!="tools/call":
                return answer("rail",request)
            name,args = (request["params"][k] for k in ("name","arguments"))
            self.entries.append((name,args))
            if name==CITY:
                return city
            if name==EXACT:
                return {"structuredContent":stations}
            return {"structuredContent":trains}
        peer = Peer("rail",handler)
        return lambda name,timeout,live: peer.connect(timeout,live)

    def test_city_dictionary_miss_reuses_one_session_and_batches_exact_station_codes(self):
        miss = dict(content=[dict(type="text",text="Error: City not found. ")])
        codes = {"广州南":dict(station_name="广州南",station_code="IZQ"),
                 "顺德":dict(station_name="顺德",station_code="ZZQ")}
        trains = [row(from_station="广州南",from_station_telecode="IZQ",to_station="顺德",
                      to_station_telecode="ZZQ",arrive_time="09:35",lishi="00:15")]
        result = mcp.rail(self.broker,"广州南站","顺德",DAY,today=TODAY,cities=True,
                          prior=self.prior,connect=self.reader(miss,codes,trains))
        self.assertEqual([CITY,EXACT,TICKETS],[m for m,_ in self.entries])
        self.assertEqual({"stationNames":"广州南|顺德"},self.entries[1][1])
        q = self.entries[2][1]
        self.assertEqual(("IZQ","ZZQ","exact","exact"),tuple(q[k] for k in
                         ("fromStation","toStation","fromScope","toScope")))
        self.assertEqual({"code":"ZZQ","name":"顺德","scope":"exact","requestedScope":"city","candidate":True},
                         result["stations"][1])
        self.assertIn("顺德站",result["scopeNotice"])
        self.assertEqual("顺德",result["trains"][0]["destination"])
        self.assertEqual(15,result["trains"][0]["minutes"])
        shown = rail_sample(result,"08:00")
        self.assertEqual(result["scopeNotice"],shown["scopeNotice"])
        self.assertTrue(shown["stations"][1]["candidate"])
        self.assertEqual(1,shown["matching"])
        self.assertEqual(692.,shown["trains"][0]["samplePrices"][0]["yuan"])
        self.assertEqual(result["trains"],self.board("广州南站","顺德站")["trains"])
        self.assertEqual(3,len(self.entries))
        self.assertEqual(6,sum(v["units"] for v in self.broker.report()["attempts"]))

    def test_reverse_direction_city_miss_only_narrows_the_affected_endpoint(self):
        miss = dict(content=[dict(type="text",text="Error: City not found.")])
        codes = {"广州南":dict(station_name="广州南",station_code="IZQ"),
                 "顺德":dict(station_name="顺德",station_code="ZZQ")}
        trains = [row(from_station="顺德",from_station_telecode="ZZQ",to_station="广州南",
                      to_station_telecode="IZQ")]
        result = mcp.rail(self.broker,"顺德","广州南站",DAY,today=TODAY,cities=True,
                          prior=self.prior,connect=self.reader(miss,codes,trains))
        self.assertTrue(result["stations"][0]["candidate"])
        self.assertNotIn("candidate",result["stations"][1])
        self.assertEqual("顺德|广州南",self.entries[1][1]["stationNames"])
        self.assertEqual("ZZQ",self.entries[-1][1]["fromStation"])
        shown = rail_sample(result,"17:00")
        self.assertEqual("empty",shown["status"])
        self.assertTrue(shown["stations"][0]["candidate"])
        self.assertIn("顺德站",shown["scopeNotice"])

    def test_city_empty_transport_failure_and_unrecognized_errors_do_not_reinterpret_identity(self):
        for i,reply in enumerate(({"structuredContent":[]}, {"structuredContent":{}},
                    {"isError":True,"content":[dict(type="text",text="Error: City not found.")]},
                    {"content":[dict(type="text",text="Error: City not found. Retry later")]},
                    {"content":[dict(type="text",text="未查到车次")]},
                    {"content":[dict(type="text",text="429 Too Many Requests")]})):
            self.advance(100)
            with self.subTest(i=i),self.assertRaises(Failure):
                mcp.rail(self.client(str(i)),"广州南站","顺德",DAY,today=TODAY,cities=True,
                         connect=self.reader(reply,{},[]))
            self.assertEqual(CITY,self.entries[-1][0])
            self.assertEqual(i+1,len(self.entries))

    def test_city_missing_but_exact_name_differs_or_is_unavailable_does_not_fetch_tickets(self):
        miss = dict(content=[dict(type="text",text="Error: City not found. ")])
        codes = {"广州南":dict(station_name="广州南",station_code="IZQ"),
                 "顺德":dict(station_name="顺德北",station_code="ABC")}
        with self.assertRaisesRegex(Failure,"ambiguous"):
            mcp.rail(self.broker,"广州南站","顺德",DAY,today=TODAY,cities=True,
                     connect=self.reader(miss,codes,[]))
        self.assertEqual([CITY,EXACT],[m for m,_ in self.entries])

    def test_no_service_on_valid_city_pair_never_retries_specific_stations(self):
        self.payload = []
        with self.assertRaisesRegex(Failure,"empty"):
            self.board()
        self.assertEqual([CITY,CITY,TICKETS],[m for m,_ in self.entries])

    def test_no_partial_expired_or_other_owner_subset(self):
        self.payload.append(row(start_train_code="wrong"))
        broad = self.board()
        self.assertTrue(broad["partial"])
        self.payload = [row()]
        self.board("北京南站","上海虹桥站")
        self.assertEqual([CITY,CITY,TICKETS,EXACT,TICKETS],[v[0] for v in self.entries])
        self.advance(182)
        self.board("北京南站","上海虹桥站")
        self.assertEqual(3,sum(m==TICKETS for m,_ in self.entries))
        self.board("北京南站","上海虹桥站",broker=self.client("other"))
        self.assertEqual(4,sum(m==TICKETS for m,_ in self.entries))

    def test_no_subset_after_revocation(self):
        self.board()
        self.broker.allowed = lambda d: False
        with self.assertRaisesRegex(Failure,"disabled"):
            self.board("北京南站","上海虹桥站")
        self.assertEqual(3,len(self.entries))

    def test_invalid_dates_private_or_noncanonical_names_have_zero_dispatches(self):
        for origin,destination,day in (("上海","上海",DAY),("北京","上海","2031-06-06"),
                                       ("北京","上海","2031-06-22"),("北京","上海","20310609"),
                                       ("北京","上海","2031-02-28T12:30:00"),("北京","上海",False),
                                       ("住宅订单12345678901","上海",DAY),(" ","上海",DAY)):
            with self.subTest(day=day,origin=origin),self.assertRaises(Failure):
                self.board(origin,destination,day)
        self.assertFalse(self.broker.report()["attempts"])
        self.assertFalse(self.entries)

    def test_reject_wrong_station_day_train_or_duration_no_inventory_claim(self):
        self.payload = [row(to_station="上海"), row(start_date="2031-06-10"),row(lishi="04:07"),
                        row(start_train_code=123),row(arrive_date="2031-06-08"),row(start_time="99:00")]
        with self.assertRaisesRegex(Failure,"empty"):
            self.board()

    def test_midnight_service_and_sold_out_price_are_verified(self):
        self.payload = [row(start_time="23:50",arrive_time="01:00",arrive_date="2031-06-10",lishi="01:10",
                            prices=[dict(seat_name="硬卧",num="候补",price="68.50"),
                                    dict(seat_name="http://unsafe",price="22",num="有")])]
        route = self.board("北京南站","上海虹桥站")["trains"][0]
        self.assertEqual("2031-06-10T01:00",route["arrival"])
        self.assertEqual(70,route["minutes"])
        self.assertEqual([dict(seat="硬卧",minor=6850,currency="CNY",unavailableAtCheck=True)],route["fares"])

    def test_compared_notes_only_selected_excerpts_and_matching_indices(self):
        self.payload = dict(status="ready",items=[{"topic":"进出方向","value":"南门","from":[1,2]}],
                            review=["费用"])
        texts = [{"text":"南门，门票25元","url":LINK,"id":"private"},
                 {"text":"南门，门票20元 https://example.invalid/private"}]
        summary = mcp.compare(self.broker,texts,connect=self.connect)
        self.assertEqual([1,2],summary["observations"][0]["from"])
        self.assertEqual(["费用"],summary["verify"])
        self.assertEqual([{"text":"南门，门票25元"},{"text":"南门，门票20元"}],self.entries[0][1]["notes"])
        self.payload["items"][0]["value"] = "北门"
        with self.assertRaisesRegex(Failure,"protocol"):
            mcp.compare(self.broker,[dict(text="南门"),dict(text="南门")],connect=self.connect)

    def test_link_reader_requires_same_selected_id_with_safe_excerpt(self):
        self.payload = dict(status="ready",items=[{"id":"1"*24,"text":"其他帖子"}])
        with self.assertRaisesRegex(Failure,"untrusted"):
            mcp.note(self.broker,url=LINK,connect=self.connect)
        self.advance(1801)
        self.payload = dict(status="ready",items=[{"id":"2"*24,"title":"标题","text":"有效内容 https://other.test/"}])
        data = mcp.note(self.broker,url=LINK.replace(NOTE_ID,"2"*24),connect=self.connect)
        self.assertEqual("有效内容",data["items"][0]["text"])

    def test_login_required_breaker_does_not_block_local_comparison(self):
        self.payload = {"status":"login_required"}
        with self.assertRaisesRegex(Failure,"login_required"):
            mcp.note(self.broker,url=LINK,connect=self.connect)
        with self.assertRaisesRegex(Failure,"circuit"):
            mcp.note(self.broker,url=LINK.replace(NOTE_ID,"2"*24),connect=self.connect)
        self.payload = {"status":"ready","items":[]}
        self.assertEqual("ready",mcp.compare(self.broker,[dict(text="第一篇"),dict(text="第二篇")],
                                             connect=self.connect)["status"])
        self.assertEqual([FEED,COMPARE],[k for k,_ in self.entries])

    def test_browser_challenge_stops_all_live_methods_until_one_recovery_check(self):
        self.payload = {"status":"verification_required"}
        with self.assertRaisesRegex(Failure,"verification_required"):
            mcp.note(self.broker,url=LINK,connect=self.connect)
        for kwargs in ({},{"topic":"冬季旅行"},{"url":LINK.replace(NOTE_ID,"3"*24)}):
            with self.assertRaisesRegex(Failure,"circuit"):
                mcp.note(self.client("other"),connect=self.connect,**kwargs)
        self.assertEqual([FEED],[entry[0] for entry in self.entries])
        self.advance(601)
        self.payload = {"status":"ready","items":[]}
        self.assertEqual("ready",mcp.note(self.broker,connect=self.connect)["status"])
        self.payload["items"] = [{"id":NOTE_ID,"text":"周末拍摄"}]
        restored = mcp.note(self.broker,url=LINK,connect=self.connect)
        self.assertEqual("周末拍摄",restored["items"][0]["text"])
        self.assertEqual([FEED,STATUS,FEED],[entry[0] for entry in self.entries])


if __name__ == "__main__":
    main()
