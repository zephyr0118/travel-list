"""Offline transport, credential isolation and account scope checks."""
import base64
from dataclasses import replace
from datetime import datetime, timezone
from email.utils import format_datetime
import gzip
import io
import json
from pathlib import Path
import socket
import ssl
from tempfile import TemporaryDirectory
from threading import BoundedSemaphore
from unittest import TestCase, main
from unittest.mock import Mock, patch

from cryptography.fernet import Fernet
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from travel import capabilities as caps, transport
from travel.discovery import Registry, TravelTools
from travel.quota import Broker, Demand, Failure
from travel.store import Obsolete, Problem, RETENTION, Store


HOST = "maps.example.test"
URL = "https://"+HOST+"/route"
NOW = datetime(2031, 6, 7, 10, tzinfo=timezone.utc).timestamp()


class Reply:
    def __init__(self, payload, status, *, declared=None, headers=None):
        self.file = io.BytesIO(payload)
        self.status = status
        self.length = declared
        self.getheader = (headers or {}).get

    def read1(self, size):
        return self.file.read1(size)


class Transport(TestCase):
    def simulate(self, data=b'{"ok":true}', status=200, *, headers=None, declared=None, **kwargs):
        peer = Mock()
        peer.getresponse.return_value = Reply(data,status,declared=declared,headers=headers)
        peer.sock.fileno.return_value = 1
        self.peer = peer
        with patch.object(transport, "Direct", return_value=peer):
            try:
                return transport.fetch(URL,2.5,hosts={HOST},**kwargs)
            finally:
                peer.close.assert_called_once()

    def test_only_exact_https_origin_and_single_endpoint(self):
        self.assertEqual(HOST, transport.checked(URL,{HOST}).hostname)
        self.assertEqual("https://"+HOST+"/v1/place?city=%E4%BA%AC%E9%83%BD",
                         transport.endpoint("https://"+HOST+"/","/v1/place",dict(city="京都")))
        for link in ("http://"+HOST+"/","https://"+HOST+":88","https://test@"+HOST,
                     "file:///notes","https://127.0.0.1","https://[::1]","https://"+HOST+".other.test/",
                     "https://"+HOST+"\\redirect","https://"+HOST+"#evil",URL+"\r\nInjected","x"*9000):
            with self.assertRaisesRegex(Failure,"untrusted") as exc:
                transport.checked(link,{HOST})
            self.assertFalse(exc.exception.sent)
        for path in ("../secrets","//host/","/path?test", "/a/../b", "/a#next", "/%2Fhop"):
            with self.assertRaisesRegex(Failure,"invalid"):
                transport.endpoint("https://"+HOST,path,{})

    def test_dns_private_reserved_mapped_and_mixed_answers_never_connected(self):
        good = (socket.AF_INET,socket.SOCK_STREAM,6,"",("1.1.1.1",443))
        other = (socket.AF_INET6,socket.SOCK_STREAM,6,"",("2606:4700:4700::1111",443))
        for raw in ("127.0.0.1", "169.254.169.254", "10.0.1.2", "192.168.0.1","172.16.3.2","100.64.0.1",
                    "224.0.0.1","::1", "fe80::1", "fc00::1", "::ffff:127.0.0.1", "::ffff:8.8.8.8",
                    "64:ff9b::a00:1","2002:7f00:1::", "2001:db8::1", "not an address"):
            self.assertFalse(transport.public(raw))
            bad = (socket.AF_INET,socket.SOCK_STREAM,6,"",(raw,443))
            with patch.object(socket,"getaddrinfo",return_value=[good,bad]), patch.object(socket,"socket") as fake:
                with self.assertRaisesRegex(Failure,"untrusted") as exc:
                    transport.Direct(HOST,443,timeout=1,context=transport.CONTEXT).connect()
                self.assertFalse(exc.exception.sent)
                fake.assert_not_called()
        with patch.object(socket,"getaddrinfo",return_value=[other,good]):
            self.assertEqual(good,transport.pin(HOST))
        with patch.object(socket,"getaddrinfo",side_effect=OSError("fixture")), self.assertRaisesRegex(Failure,"offline"):
            transport.pin(HOST)

    def test_wikimedia_media_types_match_compression_and_bounded_payload(self):
        payload = b'{"fixture":true}'
        reply = self.simulate(gzip.compress(payload),headers={"Content-Type":"application/json; charset=UTF-8",
            "Content-Encoding":"gzip"},raw=True,media_type="application/json")
        self.assertEqual(payload,reply)
        self.assertEqual("application/json",self.peer.request.call_args.args[-1]["Accept"])
        jpg = b"\xff\xd8"
        self.assertEqual(jpg,self.simulate(jpg,headers={"Content-Type":"image/jpeg"},
                                           raw=True,media_type="image/jpeg"))
        self.assertEqual("identity",self.peer.request.call_args.args[-1]["Accept-Encoding"])
        for headers in ({"Content-Type":"image/jpeg","Content-Encoding":"gzip"},{"Content-Type":"text/html"},{}):
            with self.assertRaisesRegex(Failure,"untrusted"):
                self.simulate(jpg,headers=headers,raw=True,media_type="image/jpeg")
        with self.assertRaisesRegex(Failure,"untrusted"):
            self.simulate(jpg,headers={"Content-Type":"image/jpeg"},raw=True,media_type="image/jpeg",limit=1)

    def test_tls_certificate_checked_with_original_host_and_single_resolution(self):
        self.assertTrue(transport.CONTEXT.check_hostname)
        self.assertEqual(ssl.CERT_REQUIRED,transport.CONTEXT.verify_mode)
        approved = (socket.AF_INET,socket.SOCK_STREAM,6,"",("1.1.1.1",443))
        with patch.object(socket,"getaddrinfo",return_value=[approved]) as dns,patch.object(socket,"socket") as sock:
            ctx = Mock()
            client = transport.Direct(HOST,443,timeout=1,context=ctx)
            client.connect()
            self.assertEqual(1,dns.call_count)
            sock.return_value.connect.assert_called_once_with(approved[4])
            ctx.wrap_socket.assert_called_once_with(sock.return_value,server_hostname=HOST)
            client.close()

    def test_stalled_resolver_bounded_and_late_dns_never_opens_socket(self):
        # Defer the target deterministically. A wedged getaddrinfo occupies
        # one of the finite slots, and a late completion has no send path.
        approved = (socket.AF_INET,socket.SOCK_STREAM,6,"",("1.1.1.1",443))
        slot = BoundedSemaphore(1)
        with patch.object(transport,"RESOLVERS",slot),patch.object(transport,"Thread") as thread, \
                patch.object(socket,"getaddrinfo",return_value=[approved]) as dns,patch.object(socket,"socket") as sock:
            with self.assertRaisesRegex(Failure,"timeout") as exc:
                transport.Direct(HOST,443,timeout=.005,context=transport.CONTEXT).connect()
            self.assertFalse(exc.exception.sent)
            with self.assertRaisesRegex(Failure,"busy") as exc:
                transport.pin(HOST)
            self.assertFalse(exc.exception.sent)
            self.assertEqual(1,thread.call_count)
            dns.assert_not_called()
            thread.call_args.kwargs["target"]()
            self.assertEqual(1,dns.call_count)
            sock.assert_not_called()
            self.assertTrue(slot.acquire(blocking=False))
            slot.release()
            thread.return_value.start.side_effect = RuntimeError("worker unavailable")
            with self.assertRaisesRegex(Failure,"busy"):
                transport.pin(HOST)
            self.assertTrue(slot.acquire(blocking=False))
            slot.release()

    def test_do_not_follow_any_redirect_even_same_site(self):
        for target,category in (("/new","unsupported"),("https://else.example.test","untrusted"),
                                ("http://"+HOST+"/","untrusted"),("https://[bad","untrusted"),
                                ("//169.254.169.254/latest","untrusted")):
            with self.assertRaisesRegex(Failure,category):
                self.simulate(status=302,headers={"Location":target})
            self.assertEqual(1,self.peer.request.call_count)

    def test_size_on_wire_decompressed_and_incomplete_body(self):
        self.assertTrue(self.simulate(gzip.compress(b'{"ok":1}'),headers={"Content-Encoding":"gzip"})["ok"])
        for data,declared,headers,expected in [
            (b"a"*180,None,{},"untrusted"), (b"{}",180,{},"untrusted"),
            (gzip.compress(b" "*512),None,{"Content-Encoding":"gzip"},"untrusted"),
            (b"{}",None,{"Content-Encoding":"br"},"protocol"),(b"{}",60,{},"protocol"),
            (b"not gzip",None,{"Content-Encoding":"gzip"},"protocol")]:
            with self.subTest(expected=expected, size=len(data)),self.assertRaisesRegex(Failure,expected):
                self.simulate(data,declared=declared,headers=headers,limit=128)

    def test_429_keeps_retry_header_even_for_invalid_or_empty_body(self):
        for data in (b"{}",b"[]",b"",b"invalid", b'{"unexpected":"message"}'):
            with self.assertRaisesRegex(Failure,"limited") as exc:
                self.simulate(data,status=429,headers={"Retry-After":"85"},
                              classify=lambda *args:caps.classify("tavily",*args))
            self.assertEqual(85,exc.exception.after)
            self.assertTrue(exc.exception.shared)
        now = datetime.fromtimestamp(NOW+40,timezone.utc)
        with patch.object(transport.time,"time",return_value=NOW):
            self.assertIn(transport.retry_after(format_datetime(now,usegmt=True)),(40,41))
        self.assertEqual(0,transport.retry_after("later"))

    def test_response_signals_are_distinct_and_do_not_reveal_any_error_details(self):
        for status,kind in [(401,"credentials"),(403,"denied"),(402,"exhausted"),(408,"timeout"),
                            (404,"unsupported"),(422,"invalid"),(429,"limited"),(503,"unavailable"),(504,"timeout")]:
            with self.subTest(status=status),self.assertRaisesRegex(Failure,"^"+kind+"$"):
                self.simulate(b"private provider reply",status=status)
        for who,body,code in [
            ("amap",dict(status="0",infocode="10004"),"limited"),
            ("amap",dict(status="0",infocode="10003"),"exhausted"),
            ("amap",dict(status="0",infocode="10001"),"credentials"),
            ("baidu_map",dict(status=9),"empty"),
            ("baidu_map",dict(status=302),"exhausted"),
            ("tencent_map",dict(status=121),"exhausted"),
            ("tencent_map",dict(status=120),"limited"),
            ("qweather",dict(code="204"),"empty"),
            ("qweather",dict(error=dict(type="https://example.test/invalid-signature")),"credentials"),
            ("aviationstack",dict(error=dict(code="function_access_restricted")),"denied"),
            ("aviationstack",dict(error=dict(code="usage_limit_reached")),"exhausted"),
            ("geoapify",dict(error="private provider message"),"unavailable")]:
            with self.subTest(who=who,code=code),self.assertRaisesRegex(Failure,"^"+code+"$"):
                self.simulate(json.dumps(body).encode(),classify=lambda *args:caps.classify(who,*args))

    def test_before_send_and_after_send_network_failures_distinguished(self):
        for stage,reason,started in (("connect","untrusted",False),("getresponse","unavailable",True)):
            peer = Mock()
            getattr(peer,stage).side_effect = ssl.SSLError("private fixture")
            with patch.object(transport,"Direct",return_value=peer),self.assertRaisesRegex(Failure,reason) as exc:
                transport.fetch(URL,2,hosts={HOST})
            self.assertEqual(started,exc.exception.sent)
            peer.close.assert_called_once()

    def test_no_route_business_codes_are_specific_to_baidu_directionlite_transit(self):
        for value,expected in ((1001,"empty"),(1002,"unsupported"),("1003","empty")):
            data = {"status":value}
            with self.assertRaisesRegex(Failure,expected):
                caps.classify("baidu_map",data,operation="transit")
            for who,endpoint in (("tencent_map","transit"),("baidu_map","walk"),("baidu_map",None)):
                with self.subTest(who=who,endpoint=endpoint),self.assertRaisesRegex(Failure,"invalid"):
                    caps.classify(who,data,operation=endpoint)
            with self.assertRaisesRegex(Failure,"limited"):
                caps.classify("baidu_map",dict(data,result={"taxi":{"distance":100}}),429,5,operation="transit")


class Credentials(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.ts = NOW
        self.store = Store(self.root,Fernet.generate_key(),clock=lambda:int(self.ts))
        self.store.init()
        self.file = self.root/"providers.json"
        self.env = self.root/"providers.env"
        self.switches = self.root/"travel-capabilities.json"
        self.switches.write_text(json.dumps(dict(enabled=True,providers={k:True for k in caps.SPEC})),encoding="utf8")
        self.conf = {k:{"base_url":"https://"+v[0],v[1]:"fixture-a"} for k,v in caps.SPEC.items() if k!="qweather"}
        self.save()
        self.client = Broker(self.store,"owner","job",clock=lambda:self.ts,sleep=self.advance)

    def save(self):
        self.file.write_text(json.dumps({"providers":self.conf}),encoding="utf8")

    def advance(self, seconds):
        self.ts += seconds

    def test_conflicts_and_damaged_keys_are_local_not_global(self):
        self.env.write_text("AMAP_API_KEY=fixture-b\nTENCENT_MAP_KEY=fixture-a\n"
                            "TENCENT_MAP_BASE_URL=https://apis.map.qq.com/\n",encoding="utf8")
        self.conf["geoapify"]["base_url"]="http://api.geoapify.com"
        self.save()
        loaded = caps.Capabilities(self.root)
        self.assertEqual("conflict",loaded.errors["amap"])
        self.assertEqual("untrusted",loaded.errors["geoapify"])
        self.assertFalse(loaded.enabled("amap"))
        self.assertTrue(loaded.enabled("tencent_map"))
        self.assertTrue(loaded.enabled("heigit_ors"))
        self.assertFalse(loaded.enabled("qweather"))
        self.assertNotIn("fixture",str(loaded.errors))

    def test_missing_json_and_duplicate_env_no_multiple_authorities(self):
        self.file.write_text("invalid",encoding="utf8")
        self.env.write_text("AMAP_API_KEY=fixture\nAMAP_API_KEY=other\nAMAP_BASE_URL=https://restapi.amap.com\n"
                            "export BAIDU_MAP_AK='fixture-b'\nBAIDU_MAP_BASE_URL=https://api.map.baidu.com",
                            encoding="utf8")
        loaded = caps.Capabilities(self.root)
        self.assertFalse(loaded.enabled("amap"))
        self.assertTrue(loaded.enabled("baidu_map"))
        self.switches.write_text("invalid",encoding="utf8")
        self.assertFalse(caps.Capabilities(self.root).enabled("baidu_map"))

    def test_live_file_change_revokes_positive_cache_and_credentials_rotate_scope(self):
        reg = Registry(self.root)
        source = reg()
        calls = []
        def run(which):
            return which.call(self.client,"amap","walk",dict(pair="selected"),"/v5/direction/walking",
                              {},ttl=120,parse=lambda x:x,request=lambda *a,**k:calls.append(1) or {"ok":True})
        self.assertEqual({"ok":True},run(source))
        self.assertEqual({"ok":True},run(reg()))
        self.conf["amap"]["api_key"] = "rotated-fixture-b"
        self.save()
        with self.assertRaisesRegex(Failure,"disabled"):
            run(source)
        self.assertEqual({"ok":True},run(reg()))
        self.assertEqual(2,len(calls))
        self.assertNotIn("fixture",str(self.client.report()))
        for f in self.root.glob("travel.sqlite3*"):
            self.assertNotIn(b"rotated-fixture-b",f.read_bytes())
            self.assertNotIn(b"selected",f.read_bytes())

    def demand(self, which, endpoint, value, **kw):
        provider = caps.Capabilities(self.root)
        provider.providers[which][caps.SPEC[which][1]] = value
        return provider.demand(self.store, which, endpoint, {"segment":1}, **kw)

    def test_rotation_keeps_daily_pool_across_jobs_with_isolated_caches(self):
        before = self.demand("amap", "walk", "fake-a", ttl=3600)
        after = self.demand("amap", "walk", "fake-b", ttl=3600)
        old, new = self.client.keys(before), self.client.keys(after)
        self.assertEqual(old[0], new[0])
        self.assertNotEqual(old[-1], new[-1])
        self.client.run(before,lambda _: {"minutes":18})
        self.store.init()
        limited = Broker(self.store,"owner","other",limits={"amap":replace(self.client.limits["amap"],day=3)},
                         clock=lambda:self.ts,sleep=self.advance)
        self.assertIsNone(limited.lookup(after))
        with self.assertRaisesRegex(Failure,"budget"):
            limited.run(after,lambda _: self.fail("rotation reset quota"))
        self.advance(86400)
        self.assertEqual(17,limited.run(after,lambda _:17))

    def test_all_eight_providers_lose_cache_access_when_credential_file_is_removed(self):
        key = Ed25519PrivateKey.generate()
        path = self.root/"qweather-private.pem"
        path.write_bytes(key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,
                                           serialization.NoEncryption()))
        host = "prepared.qweatherapi.com"
        self.conf["qweather"] = dict(api_host=host, base_url="https://"+host, credential_id="sample",
            developer_id="offline", project_id="project", private_key_path=str(path))
        self.save()
        registry = Registry(self.root)
        old = registry()
        self.assertEqual(set(caps.SPEC),set(old.providers))
        stub = Mock(return_value={"status":"synthetic"})
        def call(config, name):
            return config.call(self.client,name,"demo",{"id":1},"/demo",{},ttl=300,
                               parse=lambda value:value,request=stub)
        for name in caps.SPEC:
            self.assertEqual("synthetic",call(old,name)["status"])
        self.file.unlink()
        now = registry()
        for config in (old,now):
            for name in caps.SPEC:
                with self.subTest(name=name),self.assertRaisesRegex(Failure,"disabled"):
                    call(config,name)
        self.assertEqual(8,stub.call_count)

    def test_revocation_in_flight_charges_without_storing_reply(self):
        cfg = caps.Capabilities(self.root)
        tools = TravelTools(Mock(),cfg,self.store,"owner","job")
        tools.broker.clock = lambda:self.ts
        def finish(*args,**kwargs):
            self.switches.unlink()
            return {"content":"must be discarded"}
        with self.assertRaises(Obsolete):
            cfg.call(tools.broker,"tavily","notice",{},"/search",{},kind="credit",ttl=300,
                     parse=lambda value:value,request=finish)
        with self.store.db() as db:
            self.assertEqual((1,0),tuple(db.execute(
                "SELECT sum(units),(SELECT count(*) FROM resource) FROM dispatch").fetchone()))

    def test_authentication_breaker_is_per_credential_but_exhaustion_is_per_account(self):
        one = self.demand("amap","walk","fake-a")
        two = self.demand("amap","drive","fake-b")
        three = self.demand("amap","bike","fake-c")
        def fail(code):
            raise Failure(code,shared=True)
        with self.assertRaisesRegex(Failure,"credentials"):
            self.client.run(one,lambda _:fail("credentials"))
        with self.assertRaisesRegex(Failure,"circuit"):
            self.client.run(replace(one,endpoint="drive"),lambda _:self.fail("bad credential"))
        with self.assertRaisesRegex(Failure,"exhausted"):
            self.client.run(two,lambda _:fail("exhausted"))
        with self.assertRaisesRegex(Failure,"circuit"):
            self.client.run(three,lambda _:self.fail("account exhausted"))
        self.assertTrue(self.client.run(self.demand("baidu_map","walk","fake-c"),lambda _:True))

    def test_timeout_and_air_schedule_interval_survive_rotation(self):
        one = self.demand("aviationstack","air_future","fake-a")
        two = self.demand("aviationstack","air_future","fake-b")
        def lose(_):
            raise TimeoutError
        with self.assertRaisesRegex(Failure,"timeout"):
            self.client.run(one,lose)
        with self.assertRaisesRegex(Failure,"uncertain"):
            self.client.run(two,lambda _:self.fail("uncertain attempt replay"))
        self.advance(60)
        with self.assertRaisesRegex(Failure,"limited"):
            self.client.run(replace(two,params={"segment":2}),lambda _:self.fail("minimum interval"))

    def test_legacy_account_migration_rebinds_attempts_once_without_refunding_them(self):
        def previous(req):
            return replace(req, account=req.credential, credential="")
        req = self.demand("amap","walk","first-credential",ttl=3600)
        previous_timeout = self.demand("amap","drive","second-credential")
        previous_limit = self.demand("aviationstack","air_pair","earlier-credential")
        self.client.run(previous(req),lambda _:{"minutes":18})
        for item, code in ((previous_timeout,"timeout"),(previous_limit,"exhausted")):
            with self.assertRaisesRegex(Failure,code):
                self.client.run(previous(item),Mock(side_effect=Failure(code)))
        # Recreate the schema of the early preview inside this disposable fixture.
        with self.store.db(True) as db:
            db.execute("DROP TABLE legacy_pools")
        for _ in range(2):
            self.store.init()
            self.assertEqual({"minutes":18},self.client.run(req,lambda _:self.fail("lost licensed cache")))
            for provider, op, code in (("amap","drive","uncertain"),("aviationstack","air_future","circuit")):
                with self.assertRaisesRegex(Failure,code):
                    self.client.run(self.demand(provider,op,"new-credential"),lambda _:self.fail("replayed"))
            with self.store.db() as db:
                rows=db.execute("SELECT count(DISTINCT pool),sum(units) FROM dispatch WHERE provider='amap'")
                self.assertEqual((1,2),tuple(rows.fetchone()))
        self.assertEqual(3,sum(r["units"] for r in self.client.report()["attempts"]))

    def test_weather_signature_renewal_and_backward_clock(self):
        # Disposable in-memory keypair. Never access a deployed credential.
        key = Ed25519PrivateKey.generate()
        path = self.root/"qweather-private.pem"
        path.write_bytes(key.private_bytes(serialization.Encoding.PEM,serialization.PrivateFormat.PKCS8,
                                           serialization.NoEncryption()))
        domain = "example.qweatherapi.com"
        self.conf["qweather"] = dict(api_host=domain,base_url="https://"+domain,credential_id="fixture",
                                     developer_id="test-client",project_id="test-project",private_key_path=str(path))
        self.save()
        c = caps.Capabilities(self.root)
        self.assertTrue(c.enabled("qweather"))
        with patch.object(caps.time,"time",side_effect=lambda:self.ts):
            original = c.jwt_value()
            self.advance(45)
            self.assertTrue(original==c.jwt_value())
            self.advance(780)
            renewed = c.jwt_value()
            self.assertFalse(original==renewed)
            self.advance(-100)
            self.assertFalse(renewed==c.jwt_value())
        def decode(item):
            return base64.urlsafe_b64decode(item+"="*(-len(item)%4))
        header,payload,sig = original.split(".")
        key.public_key().verify(decode(sig),(header+"."+payload).encode())
        self.assertEqual(dict(alg="EdDSA",kid="fixture"),json.loads(decode(header)))
        claims = json.loads(decode(payload))
        self.assertEqual("test-client",claims["iss"])
        self.assertEqual("test-project",claims["sub"])
        self.assertEqual(900,claims["exp"]-claims["iat"])

    def test_qps_window_applies_across_jobs_and_restarts(self):
        cfg = caps.Capabilities(self.root)
        def call(broker, city):
            req = cfg.demand(self.store,"aviationstack","air_future",dict(airport=city))
            return broker.run(req,lambda _:{"matches":2})
        self.assertEqual(2,call(self.client,"ABC")["matches"])
        self.advance(62)
        self.store.init()
        other = Broker(self.store,"other","another",clock=lambda:self.ts,sleep=self.advance)
        with self.assertRaisesRegex(Failure,"limited"):
            call(other,"XYZ")
        self.advance(4)
        self.assertEqual(2,call(other,"XYZ")["matches"])

    def test_account_credit_exhaustion_blocks_other_operations_until_monthly_reset(self):
        request = Demand("qweather","weather",dict(city="北京"))
        def refused(_):
            caps.classify("qweather",dict(code="402"))
        with self.assertRaisesRegex(Failure,"exhausted"):
            self.client.run(request,refused)
        self.advance(86400)
        other = Demand("qweather","alerts",dict(city="北京"))
        with self.assertRaisesRegex(Failure,"circuit"):
            self.client.run(other,lambda _:{"ok":False})
        self.advance(27*86400)
        self.assertTrue(self.client.run(other,lambda _:{"ok":True})["ok"])

    def test_refresh_cannot_reuse_old_cache_while_same_key_pending(self):
        req = Demand("amap","walk",dict(segment=1),ttl=180)
        self.client.run(req,lambda _:{"distance":150})
        cap, keys = self.client.limits["amap"], self.client.keys(req)
        with self.store.db(True) as db:
            state, first = self.client._claim(db,req,cap,keys,True,False,False)
            self.assertEqual("run",state)
        waits = []
        def settle(seconds):
            self.advance(seconds)
            waits.append(1)
            if len(waits)==2:
                self.client._settle(req,cap,keys,first,{"distance":225},None)
        self.client.sleep = settle
        self.assertEqual(225,self.client.run(req,lambda _:{"distance":10},fresh=True)["distance"])
        self.assertEqual(2,len(waits))

    def test_local_intervals_can_be_reduced_with_valid_independent_caps(self):
        config = dict(enabled=True,providers={"amap":["walk"]},
                      limits={"amap":{"day":4,"month":10,"job":3,"qps":1,"safety":1,"concurrent":0}})
        c = caps.Capabilities(self.root,switches=config)
        self.assertTrue(c.enabled("amap","walk"))
        self.assertFalse(c.enabled("amap","transit"))
        self.assertEqual(2,c.limits["amap"].concurrent)
        one = Broker(self.store,"me","budget",limits=c.limits,clock=lambda:self.ts,sleep=self.advance)
        for i in range(3):
            self.assertTrue(one.run(Demand("amap","walk",dict(i=i)),lambda _:1))
        with self.assertRaisesRegex(Failure,"budget"):
            one.run(Demand("amap","walk",dict(i=4)),lambda _:1)


class ResourceRemoval(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.now = NOW
        self.store = Store(tmp.name,Fernet.generate_key(),clock=lambda:int(self.now))
        self.store.init()
        self.first = self.store.enroll("test","device-one")["accountId"]
        self.second = self.store.enroll("test","device-two")["accountId"]
        self.body = dict(question="合成行程",sessionId="offline",routes=True,search=True)
        self.req = Demand("notes","get_feed_detail",{"sample":"local"},ttl=180)

    def create(self, owner, key):
        plan = self.store.new(owner,"test",key,self.body)[1]["id"]
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET state='completed',auth=NULL WHERE id=?", (plan,))
        def guard(db):
            if not db.execute("SELECT 1 FROM plans WHERE id=? AND owner=?", (plan,owner)).fetchone():
                raise Obsolete()
        return Broker(self.store,owner,plan,guard=guard,clock=lambda:self.now)

    def counts(self):
        with self.store.db() as db:
            self.assertFalse(db.execute("PRAGMA foreign_key_check").fetchone())
            return tuple(db.execute("SELECT count(*) FROM "+table).fetchone()[0]
                         for table in ("resource","resource_plans","dispatch"))

    def test_delete_erases_private_cache_preserves_billing_and_idempotency(self):
        first = self.create(self.first,"original-receipt")
        second = self.create(self.second,"separate-receipt")
        first.run(self.req,lambda _:{"text":"first"})
        self.now += 4
        second.run(self.req,lambda _:{"text":"second"})
        self.assertEqual((2,2,2),self.counts())
        with self.assertRaises(Problem):
            self.store.delete(self.first,second.plan)
        self.assertEqual((2,2,2),self.counts())
        self.store.delete(self.first,first.plan)
        self.assertEqual((1,1,2),self.counts())
        self.assertEqual({"text":"second"},second.lookup(self.req))
        with self.assertRaises(Obsolete):
            first.lookup(self.req)
        with self.assertRaises(Problem) as err:
            self.store.new(self.first,"test","original-receipt",self.body)
        self.assertEqual(410,err.exception.status)
        self.store.revoke(self.second)
        self.assertEqual((0,0,2),self.counts())

    def test_both_cache_paths_and_refresh_preserve_other_receipt(self):
        a,b,c = (self.create(self.first,"other-receipt-"+key) for key in "abc")
        req = Demand("amap","poi",{"place":"public"},ttl=3600)
        self.assertTrue(a.run(req,lambda _:{"old":True}))
        self.assertTrue(b.lookup(req))
        self.assertTrue(c.run(req,lambda _:self.fail("duplicate request")))
        b.run(req,lambda _:{"fresh":True},fresh=True)
        self.store.init()
        self.assertEqual((1,3,2),self.counts())
        self.store.delete(self.first,b.plan)
        self.assertEqual((1,2,2),self.counts())
        self.assertEqual({"fresh":True},c.lookup(req))
        self.store.revoke(self.first)
        self.assertEqual((0,0,2),self.counts())

    def test_expiry_removes_only_private_use_not_unknown_reservations(self):
        current = self.create(self.first,"expiry-receipt")
        current.run(replace(self.req,ttl=RETENTION+100),lambda _:{"title":"fixture"})
        self.now += 4
        with self.assertRaisesRegex(Failure,"timeout"):
            current.run(replace(self.req,params={"sample":"other"}),Mock(side_effect=TimeoutError))
        self.assertEqual((2,2,2),self.counts())
        self.now += 10
        self.store.cleanup()
        self.assertEqual((1,1,2),self.counts())
        self.now += RETENTION
        self.store.cleanup()
        self.assertEqual((0,0,2),self.counts())
        self.assertEqual({"ok","timeout"},{v["outcome"] for v in current.report()["attempts"]})

    def test_delete_during_remote_attempt_keeps_charge_without_recreating_association(self):
        one = self.create(self.first,"late-receipt")
        def complete(_):
            self.store.delete(self.first,one.plan)
            return {"note":"late"}
        with self.assertRaises(Obsolete):
            one.run(self.req,complete)
        self.assertEqual((0,0,1),self.counts())


if __name__ == "__main__":
    main()
