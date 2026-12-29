"""An edit may keep a possible commitment without claiming it was bought."""
import unittest

from travel import plan, timing


class Commitment(unittest.TestCase):
    row = dict(id="special", type="SIGHTSEEING", title="河畔展厅",
               startTime="12:30", durationMinutes=60)

    def apply(self, original, **day):
        base = dict(timezone="Asia/Shanghai", days=[dict(dayIndex=1, date="2027-03-03", items=[original])])
        revision = dict(timezone="Europe/London", days=[dict(dayIndex=1, items=[
            dict(self.row, startTime="16:00")], **day)])
        return plan.project(revision, base)[0]["days"][0]

    def test_purchase_words_protect_without_setting_purchase_flags(self):
        for text in ("已购票", "门票已购买", "购票成功", "出票成功", "我已预订。", "已预定",
                     "需预约，未预约成功", "请确认是否已预约", "购票后不可更改", "如已购票请出示证件"):
            with self.subTest(text=text):
                original = dict(self.row, bookingNote=text)
                self.assertFalse(timing.movable(original))
                kept = self.apply(original)["items"][0]
                self.assertEqual(kept["startTime"], "12:30")
                self.assertTrue(kept["locked"])
                self.assertFalse(kept.get("purchased"))

    def test_anchor_keeps_its_effective_zone_and_date(self):
        row = dict(self.row, purchased=True)
        for overrides in ({}, dict(date="2027-03-05", timezoneId="Europe/London")):
            day = self.apply(row, **overrides)
            kept = day["items"][0]
            self.assertEqual(day.get("date"), "2027-03-03")
            self.assertEqual(str(plan.local_start(day, kept, "Europe/London").tzinfo), "Asia/Shanghai")
            self.assertTrue(kept.get("purchased"))

    def test_ordinary_question_about_cost_can_still_move(self):
        row = dict(self.row, bookingNote="是否需要提前购票？")
        self.assertTrue(timing.movable(row))
        self.assertEqual(self.apply(row)["items"][0]["startTime"], "16:00")
