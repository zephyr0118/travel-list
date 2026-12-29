"""Offline preflight replay. No client, provider, model or phone is involved."""
from copy import deepcopy
from datetime import datetime
from types import SimpleNamespace
from unittest import TestCase
from unittest.mock import patch

from atlas.guides import NOTICES
from travel import preflight


class AlertMatrix(TestCase):
    def setUp(self):
        self.now = int(datetime.fromisoformat("2026-12-30T08:00:00+08:00").timestamp())
        self.tools = SimpleNamespace(clock=lambda: self.now, active=lambda *_: True)
        self.payload = dict(question="乘航班 CZ123 到东京", routes=True, search=True)
        self.day = "2026-12-30"
        self.zone = "Asia/Shanghai"
        self.row = dict(id="stop", type="TRANSPORT", subtype="flight", title="广州白云国际机场",
                        service="CZ123", boarding="广州白云机场T2航站楼", startTime="10:00")

    def packet(self, *rows):
        day = dict(dayIndex=1, date=self.day, city="广州", items=list(rows or [self.row]))
        return dict(plan=dict(timezone=self.zone, days=[day]))

    def jobs(self, op, *rows):
        jobs = preflight.schedule(self.packet(*rows), self.payload, self.now, self.now+86400)
        return [j for j in jobs if j["kind"] == op]

    def flight(self, row=None, status="scheduled", **changes):
        start = dict(zone=self.zone, iata="CAN", scheduled=self.day+"T10:00+08:00", terminal="T2")
        start.update(changes)
        row = row or self.row
        board = dict(status="matched", source="航空回执", checkedAt=self.now, validUntil=self.now+300,
                     records=[dict(status=status, departure=start, flight="CZ123")])
        with patch("travel.advisories.flight", return_value=board) as check:
            result = preflight.lookup(self.tools, self.packet(row), self.payload, self.jobs("flight", row)[0])
            check.assert_called_once()
            return result

    def test_terminal_label_changes_are_scoped_to_the_departure_airport(self):
        original = deepcopy(self.row)
        for name in ("广州白云机场T2航站楼", "广州白云机场2号航站楼", "CAN Terminal 2", "机场 T2"):
            row = dict(self.row, boarding=name)
            self.assertEqual(self.flight(row, terminal="2")["level"], 1, name)
            moved = self.flight(row, terminal="T1")
            self.assertEqual(moved["level"], 2, name)
            self.assertIn("T1", moved["message"])
        self.assertEqual(self.flight(dict(self.row, boarding="广州白云机场"), terminal="1")["level"], 1)
        self.assertEqual(self.flight(dict(self.row, boarding="广州机场T1/T2"), terminal="1")["level"], 1)
        self.assertEqual(self.flight(dict(self.row, boarding="广州机场T1/T2"), terminal="2")["level"], 1)
        self.assertEqual(self.flight(status="cancelled")["level"], 2)
        self.assertEqual(self.row, original)

    def test_next_day_same_local_clock_is_not_a_match(self):
        moved = self.flight(estimated="2026-12-31T10:00+08:00")
        self.assertEqual(moved["level"], 2)
        self.assertIn("12-31", moved["message"])
        self.assertEqual(self.flight(estimated="2026-12-30T10:00+08:00")["level"], 1)
        self.assertEqual(self.flight(zone="Asia/Tokyo")["level"], 0)
        self.assertEqual(self.flight(scheduled="2026-12-31T10:00+08:00")["level"], 0)

    def test_unknown_or_ambiguous_receipt_cannot_assert_a_terminal_move(self):
        for label in ("TBD", "T1 T2", "Unknown", None):
            self.assertEqual(self.flight(terminal=label)["level"], 1, label)
        self.assertEqual(self.flight(terminal="Terminal 2")["level"], 1)
        self.assertEqual(self.flight(terminal="3A")["level"], 2)

    def test_local_dates_and_explicit_flight_permission_bound_the_schedule(self):
        self.assertEqual(self.jobs("flight")[0]["due"], self.now)
        self.assertEqual(self.jobs("flight", dict(self.row, startTime="07:59")), [])
        self.payload["question"] = "不要查询航班 CZ123 动态"
        self.assertEqual(self.jobs("flight"), [])
        self.payload["question"] = "乘机去东京"
        self.assertEqual(self.jobs("flight"), [])

    def test_old_preferences_cannot_schedule_flights_or_block_other_checks(self):
        self.payload["question"] = "东京两日。\n本会话偏好（本次要求优先） 上次乘航班 CZ123。"
        saved = deepcopy(self.payload)
        self.assertEqual(self.jobs("flight"), [])
        self.assertEqual(len(self.jobs("weather")), 1)
        self.assertEqual(self.payload, saved)

    def test_queued_flight_rechecks_the_legacy_permission_before_dispatch(self):
        stale = self.jobs("flight")[0]
        self.payload["question"] = "这次乘航班 CA1234。\n本会话偏好（本次要求优先） 上次乘航班 CZ123。"
        with patch("travel.advisories.flight", return_value={}) as send:
            result = preflight.lookup(self.tools, self.packet(), self.payload, stale)
            send.assert_not_called()
        self.assertEqual(result["level"], 0)

    def test_legacy_flight_grant_keeps_only_explicit_current_supplements(self):
        self.payload.update(question="东京两日。\n本会话偏好（本次要求优先） 上次乘航班 CA1234。",
                            supplements=["本次乘航班 CZ123。"])
        saved = deepcopy(self.payload)
        row = dict(self.row, id="prior", service="CA1234")
        jobs = self.jobs("flight", row, self.row)
        self.assertEqual([task["row"] for task in jobs], ["stop"])
        with patch("travel.advisories.flight", return_value={}) as send:
            preflight.lookup(self.tools, self.packet(self.row, row), self.payload, jobs[0])
            send.assert_called_once_with(self.tools, "CZ123", self.day, ["CZ123"])
        self.assertEqual(self.payload, saved)

    def test_legacy_flight_never_widens_a_denial_or_disabled_provider(self):
        task = self.jobs("flight")[0]
        for question in ("不要查询航班 CZ123。\n本会话偏好（本次要求优先） 乘航班 CZ123。",
                         "乘航班 CZ123。\n本会话偏好（本次要求优先） 不要查询航班状态。"):
            self.payload["question"] = question
            self.assertEqual(self.jobs("flight"), [])
        self.payload["question"] = "乘航班 CZ123。"
        with patch("travel.advisories.flight", return_value={}) as send:
            for op in ("search", "routes"):
                disabled = dict(self.payload, **{op: False})
                self.assertEqual(preflight.lookup(self.tools, self.packet(), disabled, task)["level"], 0)
            self.tools.active = lambda *_: False
            self.assertEqual(preflight.lookup(self.tools, self.packet(), self.payload, task)["level"], 0)
            send.assert_not_called()

    def ferry(self, **changes):
        row = dict(self.row, subtype="ferry", title="厦门邮轮中心厦鼓码头", service="B1",
                   city="厦门", boarding="厦门邮轮中心厦鼓码头",
                   point=dict(id="n6855784035", name="厦门邮轮中心厦鼓码头", confidence="high"))
        row.update(changes)
        return row

    def test_ferry_and_last_service_do_not_require_the_marker_in_the_title(self):
        vessel = self.ferry()
        another = self.ferry(id="other", startTime="11:20")
        jobs = self.jobs("notice", vessel, another)
        self.assertEqual([v["subject"] for v in jobs], ["临时公告"])
        bus = self.ferry(subtype="bus", service="末班接驳", city="厦门", title="轮船公司站",
                         point=dict(name="轮船公司站", confidence="high"))
        self.assertEqual([v["subject"] for v in self.jobs("notice", bus)], ["运营时间"])
        self.assertEqual(self.jobs("notice", dict(vessel, point=dict(vessel["point"], confidence="low"))), [])

    def test_unrelated_verified_topics_cannot_suppress_a_current_operator_check(self):
        old = dict(status="verified", applicableDate=self.day, checkedAt=self.now-100, expiresAt=self.now+800,
                   verifiedTopics=[dict(topic="fee")], operatorHosts=["m.xmferry.com"])
        row = self.ferry(title="末班轮渡", facts=old)
        task = self.jobs("notice", row)[0]
        report = dict(checkedAt=self.now, validUntil=self.now+200, documents=[
            dict(url="https://blog.example/page", excerpt="停航"),
            dict(url="https://m.xmferry.com/page", excerpt="天气变化请关注运营公告")])
        with patch("travel.advisories.notice", return_value=report) as check:
            fact = preflight.lookup(self.tools, self.packet(row), self.payload, task)
            check.assert_called_once()
            self.assertEqual(fact["level"], 1)
            self.assertNotIn("停航", fact["message"])
            self.assertIn("适用日期待核", fact["message"])
            check.reset_mock()
            old["verifiedTopics"] = [dict(topic="closure")]
            self.assertEqual(preflight.lookup(self.tools, self.packet(row), self.payload, task)["level"], 1)
            check.assert_not_called()

    def test_no_operator_anchor_never_spends_a_discarded_query(self):
        row = self.ferry(title="末班轮渡")
        with patch("travel.advisories.notice", return_value=dict(documents=[])) as check:
            fact = preflight.lookup(self.tools, self.packet(row), self.payload, self.jobs("notice", row)[0])
            self.assertEqual(fact["level"], 0)
            check.assert_not_called()

    def test_dated_closure_retains_its_exact_scope_and_rejects_a_forged_copy(self):
        trusted = dict(NOTICES["Q321242"][0])
        row = dict(id="visit", title="大阪城天守阁", type="SIGHTSEEING", startTime="13:00",
                   point=dict(id="Q321242", name="大阪城天守阁", confidence="high"),
                   city="大阪", timezoneId="Asia/Tokyo", facts=dict(notices=[trusted], checkedAt=self.now-30,
                   operatorHosts=["www.osakacastle.net"], applicableDate=self.day, timezone="Asia/Tokyo"))
        with patch("travel.advisories.notice", return_value=dict(documents=[])) as check:
            jobs = self.jobs("notice", row)
            self.assertEqual(len(jobs), 1)
            result = preflight.lookup(self.tools, self.packet(row), self.payload, jobs[0])
            self.assertEqual(result["level"], 2)
            self.assertIn(trusted["scope"], result["message"])
            self.assertIn(trusted["fact"], result["message"])
            self.assertEqual(result["url"], trusted["sourceUrl"])
            check.assert_not_called()
            trusted["fact"] = "公园全部关闭"
            self.assertNotEqual(preflight.lookup(self.tools, self.packet(row), self.payload, jobs[0])["level"], 2)
            self.day = "2027-01-02"
            self.now += 3*86400
            self.assertEqual(self.jobs("notice", row), [])

    def forecast(self, warnings=None, **day):
        board = dict(city="广州", location="广州", zone=self.zone, checkedAt=self.now-20,
                     validUntil=self.now+3600, source="和风天气", attributions=["和风天气"],
                     days=[dict(date=self.day, lowC=15, highC=20, **day)])
        if warnings is not None:
            board["currentAlerts"] = dict(warnings=warnings, checkedAt=self.now-15, validUntil=self.now+200,
                                          source="和风天气", attributions=["和风天气"])
        with patch("travel.advisories.forecast") as provider:
            result = preflight.weather(self.tools, dict(weather=[board]), self.jobs("weather")[0])
            provider.assert_not_called()
            return result

    def test_only_an_active_warning_can_override_the_forecast(self):
        warnings = [dict(title="已解除", expiresAt=self.now), dict(title="尚未生效", effectiveAt=self.now+1),
                    dict(title="台风预警", expiresAt=self.now+70)]
        fact = self.forecast(warnings, day="晴")
        self.assertEqual(fact["level"], 2)
        self.assertIn("台风预警", fact["message"])
        self.assertNotIn("已解除", fact["message"])
        self.assertEqual(fact["validUntil"], self.now+70)
        self.assertEqual(self.forecast(warnings[:2], day="晴")["level"], 1)

    def test_night_rain_is_a_warning_not_a_closure(self):
        fact = self.forecast(day="晴", night="暴雨")
        self.assertEqual(fact["level"], 2)
        self.assertIn("夜间", fact["message"])
        self.assertIn("暴雨", fact["message"])
        self.assertNotIn("闭园", fact["message"])
        wet = self.forecast(day="阴", nightPrecipMm=29)
        self.assertEqual(wet["level"], 2)
        self.assertIn("29", wet["message"])
        self.assertEqual(self.forecast(day="小雨", night="阴", precipMm=5)["level"], 1)

    def test_today_only_warning_cannot_hide_tomorrows_daily_forecast(self):
        self.day = "2026-12-31"
        brief = [dict(title="今日大风", expiresAt=self.now+70)]
        self.assertEqual(self.forecast(brief, day="晴")["level"], 1)
        self.assertIn("夜间暴雨", self.forecast(brief, day="晴", night="暴雨")["message"])
        continuing = [dict(title="跨日台风", expiresAt=self.now+24*3600)]
        self.assertIn("跨日台风", self.forecast(continuing, day="晴")["message"])
