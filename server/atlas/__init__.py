"""Independent travel-service geography facade. Inputs/outputs are JSON values."""
from __future__ import annotations

import json
from pathlib import Path
import sqlite3
import struct
import time
import zlib

from . import inside as scenic
from . import media, places, walk
from .common import VERSION, coords, readonly

__all__ = ["Atlas"]

_DATA_ERROR = (OSError, sqlite3.Error, struct.error, zlib.error, ValueError, IndexError, KeyError, UnicodeError, OverflowError)


class Atlas:
    """Uses immutable public data, with a separate optional public-asset cache.

    Construct per request or share the instance. SQLite readers have no mutable
    connection state across calls. No personal itinerary is written to disk.
    """
    def __init__(self, data_dir, cache_dir=None, *, online=False, media_url=""):
        self.root = Path(data_dir).resolve()
        self.db_file = self.root / "catalogue.sqlite"
        self.cache = Path(cache_dir).resolve() if cache_dir is not None else None
        self.media_url = media_url.rstrip("/")
        if self.media_url and not media.valid_base(self.media_url):
            raise ValueError("The public media base must be an HTTPS URL without a query or credentials")
        self.online = online is True

    def health(self):
        try:
            meta = json.loads((self.root / "manifest.json").read_text(encoding="utf8"))
            with readonly(self.db_file) as db:
                version = db.execute("pragma user_version").fetchone()[0]
                if version != VERSION or meta["version"] != VERSION:
                    raise ValueError("Incompatible catalogue")
                db.execute("select id from poi limit 1").fetchone()
            report = dict(status="ready", **{k: meta[k] for k in ("points", "labels", "tiles", "photos", "osmAt", "version")})
            if meta.get("regions"):
                report["regions"] = {k: v["points"] for k, v in meta["regions"].items()}
            return report
        except _DATA_ERROR:
            return {"status": "unavailable"}

    def place(self, name, city="", *, near=None, kind="", district=""):
        try:
            with readonly(self.db_file) as db:
                result = places.lookup(db, name, city, near=near, kind=kind, district=district)
        except _DATA_ERROR:
            result = places._out("missing", "公共地点索引暂不可用，保留行程文字", code="unavailable")
        return dict(result, checkedAt=int(time.time()))

    def scoped_hall(self, site, feature, district=""):
        try:
            with readonly(self.db_file) as db:
                result = places.scoped_hall(db, site, feature, district)
        except _DATA_ERROR:
            result = places._out("missing", "未能核对景点内的建筑", code="unavailable")
        return dict(result, checkedAt=int(time.time()))

    def route(self, origin, destination, mode="walk", *, avoid_steps=False, deadline=None):
        try:
            with readonly(self.db_file) as db:
                return walk.route(db, self.root, origin, destination, mode,
                                  avoid_steps=avoid_steps is True, deadline=deadline)
        except _DATA_ERROR:
            return walk.fallback(coords(origin), coords(destination), walk.mode_key(mode), "unavailable",
                                 "本地路网暂不可用，未估计路长或时间")

    def photos(self, point, limit=3, *, local_only=False):
        if isinstance(point, dict) and point.get("precision") == "street_corner":
            return media.missing("仅确认街口，未将街口照片用作建筑实景", "street_corner")
        if isinstance(point, dict) and point.get("precision") == "building":
            return media.missing("仅定位到所在楼宇，未使用楼宇照片代替室内实景", "building")
        try:
            with readonly(self.db_file) as db:
                return media.photos(db, self.root, self.cache, self.media_url, self.online and not local_only, point, limit)
        except _DATA_ERROR:
            return media.missing("实景来源暂不可用，保留其他行程内容", "unavailable")

    def facts(self, point, visit_date="", *, evidence=None):
        from .freshness import facts
        if isinstance(point, dict) and point.get("precision") == "street_corner":
            return {"status": "missing", "recheck": True, "checkedAt": int(time.time()),
                    "reason": "仅确认街口，内部开放和进入方式请另行核实"}
        if isinstance(point, dict) and point.get("precision") == "building":
            return {"status": "missing", "recheck": True, "checkedAt": int(time.time()),
                    "reason": "仅定位到所在楼宇，营业与预约请另行核实"}
        try:
            with readonly(self.db_file) as db:
                return facts(db, self.root, point, visit_date, evidence=evidence)
        except _DATA_ERROR:
            return {"status": "missing", "recheck": True, "reason": "时效资料暂不可用",
                    "checkedAt": int(time.time())}

    def inside(self, point, minutes=90, *, avoid_steps=False, deadline=None):
        if isinstance(point, dict) and point.get("precision") in ("street_corner", "building"):
            return scenic.response(reason="只定位到外部接驳点，尚未核实内部路线", code="exterior")
        try:
            with readonly(self.db_file) as db:
                return scenic.inside(db, self.root, point, minutes, avoid_steps=avoid_steps is True, deadline=deadline)
        except _DATA_ERROR:
            return scenic.response(reason="园内导览暂不可用，保留其他行程内容", code="unavailable")

    def matrix(self, points, mode="walk", *, avoid_steps=False, deadline=None):
        """Directed costs. A missing/diagonal cell never implies a zero-minute trip."""
        if not isinstance(points, (tuple, list)) or not 2 <= len(points) <= 8:
            return {"status": "missing", "code": "size", "cells": [], "reason": "每组需提供 2 至 8 个地点"}
        end = min(deadline, time.monotonic()+6) if deadline is not None else time.monotonic()+6
        cells, routed = [], 0
        for i, origin in enumerate(points):
            row = []
            for j, destination in enumerate(points):
                if i == j:
                    row.append(None)
                    continue
                if time.monotonic() >= end:
                    row.append({"status": "missing", "code": "budget", "distanceM": None, "durationMinutes": None})
                    continue
                r = self.route(origin, destination, mode, avoid_steps=avoid_steps, deadline=end)
                routed += r["status"] == "routed"
                row.append({k: r[k] for k in ("status", "code", "distanceM", "durationMinutes",
                                             "durationEstimated", "source", "checkedAt")})
            cells.append(row)
        count = len(points)*(len(points)-1)
        return dict(status="complete" if count == routed else "partial" if routed else "missing",
                    mode=walk.mode_key(mode), cells=cells, routed=routed, count=count, checkedAt=int(time.time()))

    def enrich(self, plan, *, checkpoint=None, deadline=None):
        """Non-mutating batch convenience for legacy days/items.

        The caller owns durable checkpointing. Raising from the callback stops
        immediately. The default soft limit is 45 s for one batch.
        """
        deadline = time.monotonic()+45 if deadline is None else deadline
        raw = plan.get("days") if isinstance(plan, dict) else None
        if not isinstance(raw, list) or len(raw) > 60:
            return dict(status="missing", code="days", days=[])
        days, summary = [], dict(total=0, matched=0, pictures=0, inside=0, routed=0)
        for d, day in enumerate(raw):
            if not isinstance(day, dict) or not isinstance(day.get("items"), list):
                continue
            items = []
            days.append({"dayIndex": d, "items": items})
            previous = None
            for i, item in enumerate(day["items"]):
                if summary["total"] >= 300 or time.monotonic() >= deadline:
                    return dict(status="partial", days=days, summary=summary)
                if not isinstance(item, dict):
                    continue
                where = self.place(item.get("placeName") or item.get("title"),
                                   item.get("city") or day.get("city") or plan.get("city") or "",
                                   kind=item.get("type") or "", near=previous, district=item.get("district") or "")
                p = where["point"]
                details = {"index": i, "place": where}
                if p:
                    details["photos"] = self.photos(p)
                    summary["pictures"] += len(details["photos"]["photos"])
                    details["inside"] = self.inside(p, item.get("durationMinutes", 90), deadline=deadline)
                    summary["inside"] += details["inside"]["status"] == "routed"
                    if previous:
                        details["route"] = self.route(previous, p, item.get("mode", "walk"), deadline=deadline)
                        summary["routed"] += details["route"]["status"] == "routed"
                    summary["matched"] += 1
                previous = p
                summary["total"] += 1
                items.append(details)
                if checkpoint:
                    checkpoint({"dayIndex": d, "item": details})
        return dict(status="complete", days=days, summary=summary)

