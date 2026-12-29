"""Source attribution under missing links, restarts and conflicting trip reports."""
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import patch

from cryptography.fernet import Fernet

from test_reading90 import outing
from test_workflow import FakeGateway, LocalAtlas, call, fixture, itinerary, reply
from travel.discovery import Registry
from travel.executor import Executor
from travel.input import selected_notes, validate_request
from travel.quota import Failure
from travel.reading import reading_index
from travel.store import Store
from travel.workflow import Planner


def garden(*lines):
    data = outing()
    original = deepcopy(data)
    selected = selected_notes([{"text": text} for text in lines])
    found = {g["id"]: g for g in reading_index(data, selected)}
    assert original == data
    return found["garden"]


class DocumentConflicts(TestCase):
    def test_distinct_claims_in_the_same_paragraph_do_not_erase_each_other(self):
        row = garden("清晖园博物馆适合摄影。清晖园博物馆2026年12月闭馆。",
                     "2027-01-02 清晖园博物馆开放，清晨光线好。")
        self.assertTrue(row["conflict"])
        self.assertIn("摄影", row["refs"][0]["topics"])
        self.assertTrue(any(r["n"] == 1 and r["paragraph"] == 1 and r.get("date") == "2026年12月"
                            and r.get("signal") == "closed" for r in row["refs"]))
        self.assertEqual(row["refs"][-1]["date"], "2027-01-02")

    def test_transport_closures_and_negations_are_not_venue_closures(self):
        row = garden("清晖园博物馆附近公交临时停运。", "清晖园博物馆节假日不闭馆。",
                     "清晖园博物馆本周没有闭园。", "清晖园博物馆正常开放。")
        self.assertFalse(row["conflict"])
        self.assertIn("交通", row["refs"][0]["topics"])
        self.assertFalse(any(ref.get("signal") == "closed" for ref in row["refs"]))

    def test_negated_or_uncertain_opening_is_not_positive_evidence(self):
        row = garden("清晖园博物馆还未开放。", "清晖园博物馆周一是否开放？", "清晖园博物馆闭园。")
        self.assertFalse(row["conflict"])
        self.assertFalse(any(ref.get("signal") == "open" for ref in row["refs"]))

    def test_date_must_exist_in_the_calendar_and_come_from_its_own_sentence(self):
        row = garden("清晖园博物馆2026-02-29开放。", "清晖园博物馆2024年2月29日闭馆。")
        self.assertNotIn("date", row["refs"][0])
        self.assertEqual(row["refs"][1]["date"], "2024年2月29日")

    def test_one_long_report_must_not_bury_other_documents_under_the_display_limit(self):
        long_note = "\n".join(f"清晖园博物馆第{i}次打卡，开馆时适合摄影。" for i in range(13))
        row = garden(long_note, "清晖园博物馆周一开放。", "清晖园博物馆周一闭馆。")
        self.assertLessEqual(len(row["refs"]), 12)
        self.assertTrue(row["conflict"])
        self.assertEqual({r["n"] for r in row["refs"]}, {1, 2, 3})

    def test_unselected_or_private_sources_do_not_appear_in_the_index(self):
        row = garden("清晖园博物馆2026年12月开放。", "清晖园博物馆订单 123456789，已经闭园。")
        self.assertFalse(row["conflict"])
        self.assertEqual([r["n"] for r in row["refs"]], [1])
        self.assertNotIn("123456789", str(row))


class LinkReceipt(TestCase):
    def plan(self, failure=False):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        (root / "travel-capabilities.json").write_text(
            '{"enabled":true,"providers":{"notes":["get_feed_detail"]}}', encoding="utf-8")
        store = Store(root, Fernet.generate_key(), lambda: 1798549000)
        store.init()
        owner = store.enroll("Bearer fixture", "fusion90")["accountId"]
        body = validate_request(dict(fixture(), question="请阅读笔记链接，整合南京首日游览资料。",
                                     notes=[dict(text="2026年12月朝天宫周一闭馆。"),
                                            dict(url="https://xhslink.com/a/SelectedNote")]))
        _, ticket = store.new(owner, "Bearer fixture", "reading-once", body)
        atlas, gateway = LocalAtlas(), FakeGateway()
        atlas.tools_registry = Registry(root)
        plan = itinerary()
        plan["days"] = plan["days"][:1]
        plan["days"][0]["items"] = plan["days"][0]["items"][:1]
        gateway.replies = [reply(text="", calls=[call("selected_one", "read_note", {"index": 2})]),
                           reply(plan)]
        planner, executor = Planner(store, atlas), Executor(store, gateway)
        note = dict(items=[dict(published="2026-11-01", title="游览", text="朝天宫周一正常开放。保留原文只供模型。")])
        with patch("travel.mcp.note", return_value=note,
                   side_effect=Failure("login_required", sent=False) if failure else None) as reader:
            restarted = False
            for _ in range(80):
                if not planner.step() and not executor.step():
                    break
                if reader.called and not restarted:
                    planner, executor = Planner(store, atlas), Executor(store, gateway)
                    executor.recover()
                    planner.recover()
                    restarted = True
            reader.assert_called_once()
        self.assertTrue(restarted)
        self.assertEqual(len(gateway.sent), 2)
        result = store.read(owner, ticket["id"], "result")
        self.assertTrue(result["complete"])
        self.assertNotIn("保留原文只供模型", str(result))
        return result

    def test_selected_link_uses_the_already_read_excerpt_with_the_original_number(self):
        row = self.plan()["readingIndex"][0]
        self.assertTrue(row["conflict"])
        self.assertEqual([v["n"] for v in row["refs"]], [1, 2])
        self.assertNotIn("date", row["refs"][1])  # publication date is not the visit date

    def test_login_failure_skips_the_unread_link_without_blocking_the_local_note(self):
        result = self.plan(failure=True)
        row = result["readingIndex"][0]
        self.assertFalse(row["conflict"])
        self.assertEqual([v["n"] for v in row["refs"]], [1])
        self.assertTrue(any("第2条只有分享链接，未取得正文" in text for text in result["notes"]))
