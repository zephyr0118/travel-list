import copy
import json
import unittest

from travel import design, workflow, clarification


def payload():
    days = [dict(dayIndex=d, city="成都", timezoneId="Asia/Shanghai", items=[
        dict(id=f"s{d}-{n}", title=f"样例景区第{d}天第{n}个看点", type="SIGHTSEEING",
             durationMinutes=50, startTime=f"{9+n:02d}:00", locked=d != 4)
        for n in range(7)]) for d in range(1, 11)]
    days[7]["items"][0].update(type="TRANSPORT", title="固定返程", purchased=True, gate=45)
    return dict(intent="revise", date="2026-12-29", question="只改第四天上午", routes=True, search=True,
                base=dict(tripName="测试", timezone="Asia/Shanghai", currency="CNY", days=days, editDay=4))


class EditWindow(unittest.TestCase):
    def test_edit_context_keeps_boundaries_and_tickets_not_all_other_days(self):
        p = payload()
        previous = copy.deepcopy(p)
        spec = design.make_request(p, {}, "compose")
        visible = spec["input"][0]["content"]
        compact = json.loads(visible)["已有安排"]
        self.assertEqual([d["dayIndex"] for d in compact["days"]], [4])
        for required in ("s3-6", "s5-0", "s8-0", "固定返程", "s4-1"):
            self.assertIn(required, visible)
        self.assertNotIn("s3-2", visible)
        self.assertNotIn("s9-3", visible)
        self.assertEqual(p, previous)
        del p["base"]["editDay"]
        full = design.make_request(p, {}, "compose")
        self.assertEqual(full["instructions"], spec["instructions"])
        self.assertEqual(full["tools"], spec["tools"])
        self.assertLess(len(visible.encode()), len(full["input"][0]["content"].encode()) // 2)
        self.assertNotIn("prompt_cache_retention", spec)

    def test_restricted_window_never_erases_another_day_or_spends_on_its_photos(self):
        p = payload()
        window = design.edit_day(p["base"])
        queue = workflow.enrichment_order(p["base"], window)
        self.assertEqual({3}, {d for d, i, s in queue})
        self.assertEqual(6, sum(s == 1 for d, i, s in queue))
        p["base"]["days"][2]["items"][2]["locked"] = False
        self.assertIsNone(design.edit_day(p["base"]))

    def test_common_paragraph_has_one_copy_and_conflicts_keep_their_sources(self):
        common = "入口在东侧。沿河公园的拱桥边是作者推荐的摄影点，周末人多。请在游览前核对现场入口。" * 3
        notes = [dict(title="第一篇", text=common+"\n12月旧体验，周一闭馆"),
                 dict(title="第二篇", text=common+"\n1月新体验，周一开放")]
        body = dict(payload(), notes=notes)
        text = design.make_request(body, {}, "compose")["input"][0]["content"]
        self.assertEqual(text.count(common), 1)
        self.assertIn("周一闭馆", text)
        self.assertIn("周一开放", text)
        self.assertIn("同资料1第1段", text)
        self.assertEqual(notes[1]["text"], common+"\n1月新体验，周一开放")

    def test_decidable_never_drops_a_restricted_paragraph_or_consent(self):
        for raw in ("请补充 喜欢什么早茶？\n是否允许上传定位？",
                    "请补充 喜欢什么早茶？\n提供手机号用于下单",
                    '请补充 {"questions":[["one","餐饮偏好",["早茶","晚茶"],"请填写验证码"]]}'):
            self.assertFalse(clarification.decidable(clarification.parse(raw), "南京两日"), raw)
