"""Offline forecast and alert fixtures. No request reaches a network transport."""
from datetime import datetime, timezone
from tempfile import TemporaryDirectory
from unittest import TestCase
from unittest.mock import Mock
from urllib.parse import parse_qs, urlsplit
from zoneinfo import ZoneInfo

from cryptography.fernet import Fernet

from travel import advisories as adv
from travel.capabilities import Capabilities
from travel.discovery import TravelTools
from travel.localities import Area
from travel.quota import Failure
from travel.store import Store


NOW = datetime(2031, 6, 7, 9, tzinfo=timezone.utc)
ZONE = ZoneInfo("Asia/Shanghai")
TODAY, TOMORROW = "2031-06-07", "2031-06-08"


def board():
    return {
        "metadata": {"attributions": ["https://developer.qweather.com/attribution.html"]},
        "days": [{
            "forecastStartTime": "2031-06-06T16:00Z",
            "forecastEndTime": "2031-06-07T16:00Z",
            "temperatureMin": {"value": 18.04, "unit": "°C"},
            "temperatureMax": {"value": 23.46, "unit": "°C"},
            "daytime": {"condition": {"text": "小雨"},
                        "precipitation": {"probability": 0.8, "amount": {"value": 2.7, "unit": "mm"}}},
            "nighttime": {"condition": {"text": "阴"},
                          "precipitation": {"probability": 0.1, "amount": {"value": 0, "unit": "mm"}}},
        }],
    }


def backup():
    return {"timezone": "Asia/Shanghai", "utc_offset_seconds": 28800,
            "daily_units": {"temperature_2m_min": "°C", "temperature_2m_max": "°C", "precipitation_sum": "mm"},
            "daily": {"time": [TODAY, TOMORROW], "temperature_2m_min": [18, 19],
                      "temperature_2m_max": [25, 26], "precipitation_sum": [0, 4]}}


def alert_feed():
    return {"alerts": [
        {"id": "1", "headline": "已取代的旧通知"},
        {"id": "2", "messageType": {"code": "update", "supersedes": ["1"]},
         "eventType": {"name": "大风"}, "senderName": "气象台", "expireTime": "2031-06-07T17:04+08:00"},
        {"id": "3", "headline": "已解除"},
        {"id": "4", "headline": "解除通知", "messageType": {"code": "cancel", "supersedes": ["3"]}},
        {"id": "5", "headline": "已过期", "expireTime": "2031-06-07T17:00+08:00"},
        {"id": "6", "headline": "雷电", "effectiveTime": "2031-06-07T17:04+08:00"},
    ]}


class Formats(TestCase):
    def test_period_amounts_are_neither_probability_nor_midnight_totals(self):
        raw = board()
        summary = adv.daily("qweather", raw, ZONE, NOW)
        self.assertEqual(summary["days"], [{"date": TODAY, "lowC": 18.0, "highC": 23.5, "day": "小雨",
                                            "night": "阴", "dayPrecipMm": 2.7, "nightPrecipMm": 0.0}])
        self.assertIn("次日", summary["precipitationWindow"])
        self.assertEqual(summary["attributions"], ["和风天气"] + raw["metadata"]["attributions"])
        raw["days"][0]["daytime"]["precipitation"]["amount"]["unit"] = "inch"
        del raw["days"][0]["nighttime"]["precipitation"]["amount"]
        item = adv.daily("qweather", raw, ZONE, NOW)["days"][0]
        self.assertFalse(any("precip" in name.lower() for name in item))

    def test_legacy_weather_and_backup_keep_independent_units(self):
        old = {"daily": [{"fxDate": TODAY, "tempMin": "17", "tempMax": "23", "precip": "2.4"}]}
        self.assertEqual(adv.daily("qweather", old, ZONE, NOW)["days"][0]["precipMm"], 2.4)
        item = adv.daily("open_meteo", backup(), ZONE, NOW)
        self.assertIn("CC BY 4.0", item["attributions"])
        self.assertEqual(item["days"][1], {"date": TOMORROW, "lowC": 19.0, "highC": 26.0, "precipMm": 4.0})

    def test_bad_units_calendar_and_offsets_do_not_become_precise_evidence(self):
        for path, value in [
            (("daily_units", "temperature_2m_min"), "°F"),
            (("daily_units", "precipitation_sum"), "inch"),
            (("timezone",), "Europe/London"),
            (("utc_offset_seconds",), -28800),
            (("daily", "temperature_2m_min"), [28, 40]),
            (("daily", "precipitation_sum"), [0, -1]),
            (("daily", "temperature_2m_max"), [float("nan"), 18]),
            (("daily", "time"), [TODAY, "2031-06-09"]),
            (("daily", "time"), [TODAY, TODAY]),
            (("daily", "time"), ["2031-06-01", "2031-06-02"]),
        ]:
            data = backup()
            (data[path[0]] if len(path) == 2 else data)[path[-1]] = value
            with self.subTest(path=path, value=value), self.assertRaises(Failure):
                adv.daily("open_meteo", data, ZONE, NOW)
        data = board()
        data["days"][0]["forecastEndTime"] = "2031-06-06T16:00Z"
        with self.assertRaises(Failure):
            adv.daily("qweather", data, ZONE, NOW)

    def test_daily_buckets_cross_dst_in_destination_timezone(self):
        zone = ZoneInfo("America/New_York")
        now = datetime(2031, 3, 9, 6, tzinfo=timezone.utc)
        row = board()
        row["days"][0].update(forecastStartTime="2031-03-09T00:00-05:00", forecastEndTime="2031-03-10T00:00-04:00")
        self.assertEqual(adv.daily("qweather", row, zone, now)["days"][0]["date"], "2031-03-09")
        alt = backup()
        alt.update(timezone="America/New_York", utc_offset_seconds=-18000)
        alt["daily"]["time"] = ["2031-03-09", "2031-03-10"]
        self.assertEqual(len(adv.daily("open_meteo", alt, zone, now)["days"]), 2)

    def test_overlapping_receipts_keep_only_latest_day_and_its_source(self):
        ctx = {}
        old = dict(adv.daily("open_meteo", backup(), ZONE, NOW), location="南京")
        new = dict(adv.daily("qweather", board(), ZONE, NOW.replace(minute=1)), location="南京")
        for record in [old, new, old]:
            adv.keep_weather(ctx, record)
        self.assertEqual({r["source"]: [d["date"] for d in r["days"]] for r in ctx["weather"]},
                         {"和风天气": [TODAY], "Open-Meteo": [TOMORROW]})
        adv.keep_weather(ctx, dict(new, warningNote="无法核对"))
        adv.keep_weather(ctx, dict(new, currentAlerts={"warnings": []}))
        saved = adv.trip_weather(ctx, {"days": [{"date": TODAY}]})[0]
        self.assertNotIn("warningNote", saved)
        self.assertIn("currentAlerts", saved)
        adv.keep_weather(ctx, dict(new, warningNote="无法核对"))
        self.assertNotIn("currentAlerts", adv.trip_weather(ctx, {"days": [{"date": TODAY}]})[0])
        self.assertEqual(len(old["days"]), 2)

    def test_zero_warnings_is_different_from_invalid_or_unknown(self):
        self.assertEqual(adv.hazards({"metadata": {"zeroResult": True}}, NOW)["warnings"], [])
        for invalid in [{}, {"alerts": None}, {"alerts": [{"headline": "风", "expireTime": "bad"}]},
                        {"alerts": [{"headline": "风", "messageType": {"code": "unknown"}}]}]:
            with self.subTest(invalid=invalid), self.assertRaises(Failure):
                adv.hazards(invalid, NOW)


class Offline(Capabilities):
    def __init__(self, path):
        super().__init__(path, switches={"enabled": True, "providers": {"qweather": True, "open_meteo": True}})
        self.providers["qweather"] = {"base_url": "https://example.qweatherapi.com", "credential_id": "synthetic"}
        self.jwt_value = lambda: "offline"
        self.calls = []
        self.fixtures = {"qweather": board(), "open_meteo": backup(), "alerts": alert_feed()}

    def call(self, broker, who, op, *args, **kwargs):
        def request(url, *_, **kw):
            name = op if op == "alerts" else who
            parsed = urlsplit(url)
            self.calls.append((name, parsed.path, parse_qs(parsed.query)))
            answer = self.fixtures[name]
            if isinstance(answer, Failure):
                raise answer
            kw["classify"](answer, 200, 0)
            return answer
        return super().call(broker, who, op, *args, request=request, **kwargs)


class BrokerForecast(TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.cfg = Offline(tmp.name)
        self.store = Store(tmp.name, Fernet.generate_key())
        self.store.init()
        self.at = NOW.timestamp()

    def advance(self, seconds):
        self.at += seconds

    def tools(self, job="plan"):
        tools = TravelTools(None, self.cfg, self.store, "same", job)
        tools.area = lambda city: Area(city, "CN", "南京", "Asia/Shanghai", (32.04, 118.78))
        tools.broker.clock = lambda: self.at
        tools.broker.sleep = self.advance
        return tools

    def names(self):
        return [row[0] for row in self.cfg.calls]

    def test_hot_backup_avoids_failed_primary_until_expiry(self):
        self.cfg.fixtures["qweather"] = Failure("unavailable")
        first = adv.forecast(self.tools(), "南京", TODAY)
        self.assertEqual(first["source"], "Open-Meteo")
        self.cfg.fixtures["qweather"] = board()
        self.advance(10)
        tomorrow = adv.forecast(self.tools("other"), "南京", TOMORROW)
        self.assertEqual(tomorrow["checkedAt"], first["checkedAt"])
        self.assertEqual(self.names(), ["qweather", "open_meteo"])
        self.assertEqual(self.cfg.calls[0][1:], ("/weather/v1/daily/32.04/118.78",
            {"localTime": ["true"], "days": ["7"], "lang": ["zh"]}))
        self.assertEqual(self.cfg.calls[1][2]["timezone"], ["Asia/Shanghai"])
        self.at = first["validUntil"]
        self.assertEqual(adv.forecast(self.tools("later"), "南京", TODAY)["source"], "和风天气")
        self.assertEqual(self.names(), ["qweather", "open_meteo", "qweather"])

    def test_partial_board_is_not_refetched_to_fill_end_date(self):
        self.assertEqual(adv.forecast(self.tools(), "南京", TOMORROW)["source"], "Open-Meteo")
        self.assertEqual(adv.forecast(self.tools(), "南京", TOMORROW)["source"], "Open-Meteo")
        self.assertEqual(adv.forecast(self.tools(), "南京", TODAY)["source"], "和风天气")
        self.assertEqual(self.names(), ["qweather", "open_meteo"])
        self.advance(2)
        adv.forecast(self.tools(), "南京", TODAY, fresh=True)
        self.assertEqual(self.names(), ["qweather", "open_meteo", "qweather"])

    def test_provider_revocation_and_business_error(self):
        self.cfg.fixtures["qweather"] = {"code": "204"}
        self.assertEqual(adv.forecast(self.tools(), "南京", TODAY)["source"], "Open-Meteo")
        self.cfg.policy["providers"]["open_meteo"] = False
        self.advance(180)
        self.cfg.fixtures["qweather"] = {"error": {"code": "invalid-token"}}
        with self.assertRaises(Failure):
            adv.forecast(self.tools("after-disable"), "南京", TODAY)
        self.assertEqual(self.names(), ["qweather", "open_meteo", "qweather"])

    def test_alerts_recheck_effective_and_expiry_without_extra_request(self):
        tools = self.tools()
        first = adv.forecast(tools, "南京", TODAY, warn=True)
        warnings = first["currentAlerts"]
        self.assertEqual([w["title"] for w in warnings["warnings"]], ["大风"])
        self.assertEqual(warnings["warnings"][0]["agency"], "气象台")
        self.at = warnings["warnings"][0]["expiresAt"]
        second = adv.forecast(tools, "南京", TODAY, warn=True)
        self.assertEqual([w["title"] for w in second["currentAlerts"]["warnings"]], ["雷电"])
        self.assertEqual(self.names(), ["qweather", "alerts"])
        self.assertEqual(self.cfg.calls[1][1], "/weatheralert/v1/current/32.04/118.78")
        self.cfg.fixtures["alerts"] = Failure("timeout")
        self.at = warnings["validUntil"]
        stale = adv.forecast(tools, "南京", TODAY, warn=True)
        self.assertIn("warningNote", stale)
        self.assertNotIn("currentAlerts", stale)
        self.assertEqual(stale["days"], first["days"])
        self.assertEqual(self.names(), ["qweather", "alerts", "alerts"])

    def test_unsupported_days_disabled_and_ambiguous_sites_cost_nothing(self):
        tools = self.tools()
        tools.place = Mock()
        for day in ["2031-06-06", "2031-06-14"]:
            self.assertEqual(adv.forecast(tools, "南京", day, "紫金山")["status"], "unsupported")
        self.cfg.policy["providers"].update(qweather=False, open_meteo=False)
        with self.assertRaises(Failure):
            adv.forecast(tools, "南京", TODAY, "紫金山")
        tools.place.assert_not_called()
        self.cfg.policy["providers"]["qweather"] = True
        for confidence, lat in [("low", 32.05), ("high", 39.91)]:
            tools.place.return_value = {"status": "matched", "point": {
                "lat": lat, "lon": 118.78, "crs": "WGS84", "confidence": confidence}}
            with self.assertRaises(Failure):
                adv.forecast(tools, "南京", TODAY, "紫金山")
        self.assertEqual(self.names(), [])

    def test_sites_share_only_matching_grids_and_never_send_their_name(self):
        tools = self.tools()
        point = {"lat": 32.0401, "lon": 118.779, "crs": "WGS84", "confidence": "high"}
        tools.place = Mock(return_value={"status": "matched", "point": point})
        adv.forecast(tools, "南京", TODAY)
        self.assertEqual(adv.forecast(tools, "南京", TODAY, "公园")["location"], "公园")
        point["lat"] = 32.0901
        adv.forecast(tools, "南京", TODAY, "紫金山")
        self.assertEqual(self.names(), ["qweather", "qweather"])
        self.assertEqual(self.cfg.calls[-1][1], "/weather/v1/daily/32.09/118.78")
        self.assertNotIn("紫金山", repr(self.cfg.calls))
