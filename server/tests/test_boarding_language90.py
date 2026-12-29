"""Passenger wording can constrain a departure without confirming a purchase."""
import json
import unittest

from travel import itinerary, tickets


class PassengerWording(unittest.TestCase):
    anchor = dict(name="广州南站", time="18:30", reserve=45, purchased=True)

    def test_both_orders_only_when_the_time_is_an_explicit_departure(self):
        for text in ("已购广州南站18:30发车的高铁票", "已购高铁票，18:30从广州南站出发",
                     "已购18：30广州南站发车的返程高铁", "18:30已购广州南站发车的高铁票",
                     "广州南站18:30发车的高铁票已购", "已买好广州南站，18:30出发的车票"):
            with self.subTest(text=text):
                self.assertEqual(itinerary.commitments(text+"，至少提前45分钟到站。"), [self.anchor])

    def test_conditional_statements_and_arrivals_never_make_ticket_claims(self):
        for prefix in ("若", "如", "如您", "没有", "如果", "示例：", "请确认是否", "不清楚是否", "假如我"):
            for wording in ("已购广州南站18:30发车的高铁票", "已购18:30从广州南站出发的高铁票"):
                with self.subTest(text=prefix+wording):
                    self.assertFalse(itinerary.commitments(prefix+wording))
        for text in ("已购广州南站18:30到达的高铁票", "已购18:30抵达广州南站的高铁票",
                     "已购广州南站18:30发车的票吗？", "已购18:30到达广州南站出发层的车票",
                     "已购广州南站18:30发车的车票已退票", "已购25:30从广州南站发车的车票",
                     "之前已购广州南站18:30高铁票，现已退票"):
            with self.subTest(text=text):
                self.assertFalse(itinerary.commitments(text))

    def test_questions_about_a_confirmed_ticket_keep_the_lock(self):
        for question in ("我已购广州南站18:30高铁票应该带什么证件", "我已购广州南站18:30发车的票还能改吗",
                         "周六广州南站18:30发车的高铁票已购", "已购广州南站18:30的票不可退票"):
            with self.subTest(text=question):
                self.assertEqual(itinerary.commitments(question), [dict(self.anchor,reserve=0)])

    def test_separate_fixed_and_paid_and_keep_each_boarding_allowance_local(self):
        fixed = dict(self.anchor, purchased=False, reserve=0)
        self.assertEqual(itinerary.commitments("固定广州南站18:30发车，如已购票请出示证件"), [fixed])
        self.assertEqual(itinerary.commitments("固定广州南站18:30发车，已购票，提前45分钟到站"), [self.anchor])
        result = itinerary.commitments("固定广州南站18:30发车，已买好北京南站20:15发车的火车票，提前45分钟进站")
        self.assertEqual(result, [fixed, dict(name="北京南站", time="20:15", purchased=True, reserve=45)])

    def test_a_paid_screenshot_does_not_make_a_conditional_statement_a_confirmation(self):
        excerpt = "@@TICKET " + json.dumps(dict(kind="rail",date="2030-10-02",service="G123",
            time="18:30",end="19:50",status="paid",**{"from":"广州南站","to":"深圳北站"}))
        for fragment in ("如已购票请出示证件", "请确认是否已购票", "若我已购买就不用提醒", "已购票吗？"):
            with self.subTest(text=fragment):
                row, = tickets.load("按截图保留原票。"+fragment, excerpt)
                self.assertFalse(row["purchased"])
        self.assertTrue(tickets.load("保留截图上的车票。我已购票。", excerpt)[0]["purchased"])

    def test_in_station_meal_never_claims_a_verified_walk(self):
        food = dict(type="FOOD", title="广州南站", notes="候车层就近用餐，全程不出站。")
        ticket = dict(type="BUFFER", title="广州南站", fixedDeparture=True, startTime="18:30", gate=45)
        def note(prev):
            return itinerary.correction_notes({"days":[{"items":[prev,ticket]}]})[0]
        self.assertIn("站内步行", note(food))
        self.assertIn("待核", note(food))
        self.assertNotIn("最晚", note(food))
        for different in (dict(food,title="广州站"),dict(food,notes="在站外用餐"),
                          dict(food,city="佛山",notes="站外用餐后再进候车层")):
            self.assertIn("路上时间未核实", note(different))
