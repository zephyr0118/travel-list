"""Recovery, source provenance, data minimization and ambiguous transit."""
import base64
from copy import deepcopy
import io
import json
import os
import sqlite3
import tempfile
from threading import Thread
import time
import unittest

from cryptography.fernet import Fernet
from PIL import Image

from travel.gateway import assemble, public_source
from travel.workflow import route_mode, HUB
from travel.plan import project
from travel.input import validate_request
from travel.store import encode, Problem
import test_workflow as f


def jpeg():
    b = io.BytesIO()
    Image.new("RGB", (96, 400)).save(b, "JPEG")
    return "data:image/jpeg;base64,"+base64.b64encode(b.getvalue()).decode()


class Boundary(unittest.TestCase):
    def test_text_diagram_is_not_a_json_boundary(self):
        from travel.plan import parse_reply
        fence = chr(96) * 3
        prose = "第1天\n" + fence + "text\n汽车站 → 西街\n" + fence + "\n第2天看寺庙。"
        doc, data, _ = parse_reply(prose + "\n@@ALONG\n" + encode(f.itinerary()).decode())
        self.assertIn("汽车站 → 西街", doc)
        self.assertIn("第2天看寺庙", doc)
        self.assertNotIn(fence, doc)
        self.assertNotIn("dayIndex", doc)
        self.assertEqual(len(data["days"]), 2)

    def test_hub_and_walk(self):
        for title in ("近鉄奈良駅", "大阪難波駅", "澳門外港客運碼頭", "香港國際機場", "関西国際空港", "仁川航站樓"):
            self.assertTrue(HUB.search(title))
        for note in ("搭近鉄急行", "JR 関西空港", "新幹線", "乘船到碼頭", "乘地鐵", "MTR", "搭巴士"):
            self.assertEqual(route_mode({"type":"BUFFER","notes":note}, "", {}), "transit")
        self.assertEqual(route_mode({"type":"FOOD","notes":"步行前往，地铁站附近"}, "自驾", {}), "walk")
        self.assertEqual(route_mode({"type":"FOOD","city":"泉州"}, "不自驾", {"city":"厦门"}), "transit")
        self.assertEqual(route_mode({"type":"FOOD","notes":"往北骑行"}, "", {}), "bike")

    def test_validation_id(self):
        p = project(f.itinerary())[0]
        validate_request(dict(f.fixture(), base=p))
        for change in [dict(id="bad id"), dict(id=None), dict(locked="true"), dict(title="")]:
            data = deepcopy(p)
            data["days"][0]["items"][0].update(change)
            with self.assertRaises(Problem):
                validate_request(dict(f.fixture(), base=data))
        for change in ({'dayIndex':0}, {'dayIndex':2}, {'dayIndex':True}, {'dayIndex':40000}):
            data=deepcopy(p)
            data["days"][0].update(change)
            with self.assertRaises(Problem):
                validate_request(dict(f.fixture(), base=data))
        with self.assertRaises(Problem):
            validate_request(dict(f.fixture(), images={}))

    def test_discovered_is_not_cited(self):
        keys = [{"url":"https://museum.org/visit?a=1&utm_source=web#x"},
                {"url":"https://museum.org/visit?a=1"}, {"url":"https://museum.org/p?token=test"},
                {"url":"https://site.local/"}, {"url":"http://museum.org/"}]
        search = dict(type="web_search_call", status="completed", id="web-1", action=dict(sources=keys))
        final = dict(type="response.completed",response=dict(status="completed", output=[search]))
        raw = [dict(type="response.output_item.done", item=search),
               dict(type="response.output_text.delta", delta="具体安排"), final]
        output=assemble(io.BytesIO(b"".join(b"data: "+encode(i)+b"\n\n" for i in raw)), lambda *_:None)
        self.assertEqual(output["checked"],[dict(title="museum.org", url="https://museum.org/visit?a=1")])
        self.assertEqual(output["citations"],[])
        self.assertEqual(output["searches"], 1)
        self.assertEqual(output["text"],"具体安排")


class Checkpoints(unittest.TestCase):
    setUp = f.Workflow.setUp
    tearDown = f.Workflow.tearDown
    start = f.Workflow.start
    run_queue = f.Workflow.run_queue
    result = f.Workflow.result
    state = f.Workflow.state
    cmd = f.Workflow.cmd

    def new(self):
        self.body = validate_request(dict(f.fixture(), images=[jpeg(),jpeg()]))
        self.pid = self.s.new(self.who, self.a, "media-001", self.body)[1]["id"]

    def test_encrypted_images_and_summary(self):
        with self.s.db() as db:
            lean = self.s.open(self.s.fetch(db,self.who,self.pid)["payload"])
            self.assertEqual(lean["imageCount"],1)
            self.assertEqual(lean["images"],[])
            self.assertEqual(self.s.load_images(db,self.pid,1), self.body["images"])
            self.assertNotIn("payload", self.s.fetch(db,self.who,self.pid,summary=True).keys())
            self.assertNotIn(b"data:image",db.execute("SELECT images FROM attachments").fetchone()[0])
        self.gateway.replies = [f.reply(text="1. 明天先到朝天宫。"),f.reply()]
        self.p.step()
        self.p.step()
        self.start()
        self.p.recover()
        self.e.recover()
        self.run_queue()
        self.assertEqual(self.state(),"completed")
        self.assertEqual(len(self.gateway.sent),2)
        self.assertIn(b"data:image",encode(self.gateway.sent[0]))
        self.assertNotIn(b"data:image",encode(self.gateway.sent[1]))
        self.assertTrue(self.s.read(self.who)["plans"][0]["hasResult"])
        self.cmd("supplement",text="下雨带伞")
        self.run_queue()
        self.assertEqual(len(self.gateway.sent),3)
        self.assertNotIn(b"data:image",encode(self.gateway.sent[-1]))
        self.assertIn("明天先到",str(self.gateway.sent[-1]))
        self.s.delete(self.who,self.pid)
        with self.s.db() as db:
            for name in ("attachments","snapshots","turns","commands","events","tools"):
                self.assertFalse(db.execute("SELECT count(*) FROM "+name).fetchone()[0])

    def test_downgrade_preserves_images(self):
        self.s.inline_images()
        self.s.inline_images()
        with self.s.db() as db:
            self.assertEqual(self.s.open(self.s.fetch(db,self.who,self.pid)["payload"]), self.body)
            self.assertFalse(db.execute("SELECT * FROM attachments").fetchone())
        self.gateway.replies = [f.reply(text="照片中有江南建筑"), f.reply()]
        self.run_queue()
        self.assertEqual(self.state(),"completed")
        self.assertIn(b"data:image",encode(self.gateway.sent[0]))

    def test_repair_keeps_original_locks_and_citations(self):
        p = project(f.itinerary())[0]
        booked = p["days"][1]["items"][0]
        booked["locked"] = True
        update = f.itinerary()
        update["days"] = update["days"][:1]
        self.cmd("cancel")
        self.pid = self.s.new(self.who,self.a,"with-base-001",dict(f.fixture(),base=p))[1]["id"]
        prose = f.reply(text="好的，建议上午先看朝天宫。")
        prose["checked"]=[dict(url="https://museum.org/checked", title="查过"),
                          dict(url="https://museum.org/visit", title="引用")]
        prose["citations"]=[dict(url="https://museum.org/visit?utm_source=web", title="引用")]
        self.gateway.replies=[prose, f.reply(update)]
        self.run_queue()
        self.assertEqual(self.state(),"completed")
        final = self.result()
        self.assertEqual(final["plan"]["days"][1]["items"][0]["id"],booked["id"])
        self.assertTrue(final["plan"]["days"][1]["items"][0]["locked"])
        self.assertEqual(len(final["sources"]),1)
        self.assertEqual(final["checkedSources"],prose["checked"][:1])
        self.assertIn(booked["id"],str(self.gateway.sent[1]))

    def test_raw_repair_without_prose(self):
        self.gateway.replies=[f.reply(text="朝天宫"), f.reply(text='{"days": [baddata]}'), f.reply()]
        self.run_queue()
        self.assertEqual(self.state(),"completed")
        self.assertTrue(self.result()["guide"])

