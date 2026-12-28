"""Suggestions are travel text and have no effect on the timing/route engine."""
from copy import deepcopy
import unittest

from travel import design, itinerary, plan


class VisitTextTests(unittest.TestCase):
    def setUp(self):
        self.stops = [["月门", "从门洞看水面"], ["长廊", "转弯处看窗上的花纹"]]
        self.venue = dict(id="site_001", title="试验园", type="SIGHTSEEING",
                          startTime="09:30", durationMinutes=60, address="测试街一号",
                          entryName="南门", exitName="东门", notes="下雨走廊下", visitSteps=self.stops)
        self.raw = dict(days=[dict(dayIndex=1, city="甲城", items=[self.venue])])

    def test_untimed_suggestions_survive_but_not_in_model_feedback(self):
        ready, issues, _ = plan.project(self.raw)
        self.assertFalse(issues)
        item = plan.readings(ready)[0]
        self.assertEqual(item["visitSteps"], self.stops)
        self.assertEqual(item["durationMinutes"], 60)
        self.assertNotIn("visitSteps", plan.readings(design.compact(ready))[0])
        for kind in ("FOOD", "NOTE", "TRANSPORT", "TRANSIT", "HOTEL", "BUFFER", "unknown"):
            self.assertNotIn("visitSteps", plan.item(dict(item, type=kind), 1, 1))
        self.assertEqual(plan.item(dict(item, type="ACTIVITY"), 1, 1)["visitSteps"], self.stops)
        self.assertNotIn("visitSteps", plan.item({"title":"测试园"}, 1, 1))

    def test_do_not_join_past_an_invalid_middle_tip(self):
        for part in (None, (), [], ["展馆"], ["展馆", "展馆"], ["一", "二", "三"],
                     {"name":"外部", "x":1}, ["错误", True], [2, "楼"], ["站", " "],
                     ["别处", "定位 36.10001, 110.00001"], ["09：10", "不要捏造时刻"],
                     ["坏链接", "https://example.org/"], ["工具", "tool_calls"],
                     ["标点", "\u202e链接"], ["备注", "请\n停"], ["长" * 49, "楼"], ["长", "阁" * 121]):
            with self.subTest(part=part):
                raw = dict(self.venue, visitSteps=[self.stops[0], part, self.stops[1]])
                result = plan.item(raw, 1, 0)
                self.assertNotIn("visitSteps", result)
                self.assertEqual(result["title"], self.venue["title"])
                self.assertEqual(result["notes"], self.venue["notes"])
        for shape in ([self.stops[0]], self.stops*5, self.stops[:1]*2, None, "南门", [1]):
            self.assertIsNone(plan.visit_steps(shape))

    def test_only_text_can_enter_a_tip(self):
        value = plan.item(dict(self.venue, point={"latitude":1}, nodes=self.stops,
                               inside={"status":"routed"}, route={"durationMinutes":8}), 1, 1)
        self.assertEqual(value, self.venue)
        value["visitSteps"][0][1] = "已经改过"
        self.assertEqual(self.stops[0][1], "从门洞看水面")

    def test_retime_recovers_matching_original_only(self):
        original = plan.project(self.raw)[0]
        before = deepcopy(original)
        for patch in (dict(startTime="09:40"), dict(city="另一城"), dict(title="另一园"),
                      dict(entryName="西门"), dict(address="别处"), dict(notes="新安排"),
                      dict(durationMinutes=20), dict(type="FOOD"), dict(id="site_003")):
            with self.subTest(patch=patch):
                raw = design.compact(original)
                plan.readings(raw)[0].update(patch)
                data = plan.project(raw, original, check_times=False)[0]
                itinerary.inherit_details(original, data)
                row = plan.readings(data)[0]
                self.assertEqual(row.get("visitSteps"), self.stops if "startTime" in patch else None)
        self.assertEqual(original, before)

    def test_matching_id_day_preserved_with_or_without_new_tips(self):
        original = plan.project(self.raw)[0]
        raw = deepcopy(original)
        row = plan.readings(raw)[0]
        row.pop("visitSteps")
        row.update(startTime="09:45")
        result = plan.project(raw, original)[0]
        self.assertEqual(plan.readings(result)[0]["visitSteps"], self.stops)
        row.update(visitSteps=self.stops[::-1])
        result = plan.project(raw, original)[0]
        self.assertEqual(plan.readings(result)[0]["visitSteps"], self.stops[::-1])
        row.pop("visitSteps")
        raw["days"][0]["city"] = "乙城"
        self.assertNotIn("visitSteps", plan.readings(plan.project(raw, original)[0])[0])
