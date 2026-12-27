"""Short, leased planning steps. A checkpoint never waits on an HTTP connection.

Model requests have a separate durable outbox. Local read-only tools are
replayable by argument fingerprint. Neither mobile state nor a desktop login is
consulted by a worker after Store.new commits.
"""
from collections import Counter
from copy import deepcopy
from datetime import datetime, timezone
import logging
import re
import secrets
import sqlite3
import time

from . import design, plan
from .gateway import public_source
from .ledger import totals
from .store import LIMIT, Obsolete, Problem, encode, fingerprint, require

LOG = logging.getLogger("travel")
NAMES = {"compose": "正在研究路线和行程取舍", "extract": "正在整理已授权的截图",
         "repair": "正在修正时间或日程格式", "place": "核对地点", "route": "查站间路网",
         "inside": "核对园内走法", "photos": "查实景与署名", "facts": "核对日期与出处"}
PREPARE = ("place", "route", "inside", "facts", "photos")
HUB = re.compile(r"(?:站|駅|空港|客[运運]港|[轮輪]渡港|口岸|[边邊旅][检檢]大[楼樓]|"
                 r"公共[运運][输輸]交[汇匯][处處]|客[运運]大[楼樓])$|"
                 r"[码碼][头頭]|[机機][场場]|航站[楼樓]|客[运運]中心|候[车車][厅廳]|"
                 r"^(?:Gare (?:de |du |des |d['’])|Estaci[oó]n? (?:de |del |d['’]))|"
                 r"\b(?:train station|railway station|airport|bahnhof|ferry terminal)$", re.I)
TRANSIT = re.compile(r"地[铁鐵]|[铁鐵]路|高[铁鐵]|[机機][场場]大巴|公交|[轮輪]渡|缆车|[轻輕][轨軌]|"
                     r"近[鉄铁]|急行|[電电]車|[鉄铁]道|新[幹干][線线]|バス|(?:乘|搭|坐)(?:船|车|巴士|大巴)|"
                     r"\b(?:JR|MTR|metro|bus|train|ferry|tram)\b", re.I)


def station_kind(row, label):
    """Use the service itself, not transfer directions in prose, to disambiguate a station."""
    if row["type"] in ("FOOD", "HOTEL", "SHOPPING"):
        return row["type"]
    if re.search(r"地[铁鐵]站|地下[铁鐵鉄]", label):
        return "METRO"
    if re.search(r"公交[车車]?站|巴士[总總]?站", label):
        return "BUS"
    if row["type"] not in ("TRANSPORT", "TRANSIT"):
        return "TRANSIT" if HUB.search(label) else row["type"]
    service = " ".join(str(row.get(k) or "") for k in ("subtype", "service")).strip()
    forms = {
        "METRO": r"地[铁鐵]|地下[铁鐵鉄]|捷[運运]|\b(?:subway|metro|mtr)\b",
        "RAIL": r"高[铁鐵]|[动動][车車]|新[幹干][線线]|\b(?:rail|train|jr|[DGCKTZ]\d{1,5})\b",
        "AIR": r"航班|[飞飛][机機]|\b(?:flight|air)\b",
        "FERRY": r"[轮輪]渡|渡[轮輪]|\bferry\b",
        "BUS": r"公交|巴士|大巴|\bbus\b",
    }
    hits = [kind for kind, pattern in forms.items() if re.search(pattern, service, re.I)]
    return hits[0] if len(hits) == 1 else "TRANSIT"


def stop_context(data, city, title):
    """Type a buffer by matching a public stop already named in that city.

    Some stations are bare names. Never turn an activity, a hotel in another
    city, or an unverified destination in a note into a navigation point.
    """
    if not city:
        return None
    kinds = set()
    for day in data["days"]:
        for item in day["items"]:
            kind = item.get("type")
            if kind not in ("TRANSPORT", "TRANSIT", "HOTEL"):
                continue
            if (item.get("city") or day.get("city")) == city and title in (item["title"], item.get("boarding")):
                kinds.add(station_kind(item, title))
            if kind != "HOTEL" and item.get("arrivalCity") == city and item.get("dropoff") == title:
                kinds.add(station_kind(item, title))
    if len(kinds) > 1 and "HOTEL" not in kinds:
        return "TRANSIT"
    return next(iter(kinds)) if len(kinds) == 1 else None


def metro_line(row, kind):
    """Only an explicit service, never free-form visit notes, can refine a platform."""
    if kind != "METRO":
        return ""
    lines = set(re.findall(r"(?<![A-Z0-9])L[1-9]\d?[NS]?(?![A-Z0-9])", str(row.get("service") or "").upper()))
    return next(iter(lines)) if len(lines) == 1 else ""


def resolve_stop(atlas, title, city, kind, line, near=None):
    where = atlas.place(title, city, kind=kind, near=near)
    if (not line or not city or where.get("status") not in ("ambiguous", "suggested", "missing")
            or title.upper().endswith(" "+line)):
        return where
    exact = atlas.place(title+" "+line, city, kind=kind, near=near)
    point = exact.get("point") or {}
    if exact.get("status") == "matched" and point.get("confidence") == "high" and point.get("crs") == "WGS84":
        return exact
    return where


def route_mode(row, question, previous):
    """Never label a train or a ferry as a street walk just because no road mode was named."""
    if row.get("approachMode") in ("walk", "bike", "drive", "transit"):
        return row["approachMode"]
    text = " ".join(str(row.get(k) or "") for k in ("notes", "service", "subtype"))
    if row["type"] in ("TRANSPORT", "TRANSIT"):
        text += " " + row["title"]
    moving = re.search(r"^(?:从.{1,28}?)?(?:全程步行|步行前往|步行至|步行到|步行约|徒歩)", text.strip())
    if moving and re.search(r"(乘(?:坐|搭)?|坐|转(?:乘)?|换乘|搭(?:乘)?)\s*(?:地铁|公交|高铁|轮渡|巴士|[0-9一二三四五六七八九十]+[号路])", text):
        return "transit"
    if not moving and (TRANSIT.search(text) or row.get("boarding") or row.get("dropoff")):
        return "transit"
    if moving or re.search(r"全程步行|步行前往|步行到达", text):
        return "walk"
    if re.search(r"骑行|骑车|单车|自行車", text):
        return "bike"
    driving = "自驾" in question and not re.search(r"(?:不|无|免|避免|放弃|不要|不用|不想)自驾", question)
    if driving or re.search(r"自驾|开车|驾车|打车|出租车|的士|タクシー", text):
        return "drive"
    origin = previous.get("arrivalCity") or previous.get("city")
    if (origin and row.get("city") and origin != row["city"]
            or row["type"] == "TRANSPORT" and not re.search(r"步行|徒步|徒歩", text)):
        return "transit"
    return "walk"


class Planner:
    def __init__(self, store, atlas):
        self.store, self.atlas = store, atlas
        self.instance = secrets.token_hex(12)

    def recover(self):
        with self.store.db(True) as db:
            db.execute("UPDATE plans SET lease=NULL,expires=NULL,due=0 WHERE lease IS NOT NULL")
        self.store.cleanup()

    def claim(self):
        store = self.store
        with store.db(True) as db:
            stamp = store.clock()
            r = db.execute("""SELECT p.* FROM plans p JOIN accounts a ON p.owner=a.id
                  WHERE p.state IN ('queued','running') AND p.auth IS NOT NULL AND a.revoked IS NULL
                    AND (lease IS NULL OR expires<?) AND due<=?
                    AND NOT EXISTS(SELECT 1 FROM turns t WHERE t.plan=p.id AND t.version=p.version
                                   AND t.state IN ('queued','sending','running'))
                  ORDER BY p.due,p.updated,p.rowid LIMIT 1""", (stamp, stamp)).fetchone()
            if not r:
                return None
            lease = secrets.token_hex(16)
            db.execute("""UPDATE plans SET state='running',lease=?,expires=?,attempt=attempt+1
                          WHERE id=?""", (lease, stamp+180, r["id"]))
        return Step(store, self.atlas, r, lease)

    def step(self):
        job = self.claim()
        if not job:
            return False
        try:
            job.run()
        except Obsolete:
            pass
        except (sqlite3.Error, OSError):
            # Let the process supervisor restart and reacquire the lease. No
            # remote action is repeated without consulting the outbox.
            raise
        except Exception as e:
            LOG.error("step_error task=%s version=%s step=%s error=%s",
                      job.pid[-8:], job.version, job.ctx.get("phase"), type(e).__name__)
            try:
                job.halt("workflow_error", "这一步未能完成，已保留可读的内容", resume=False)
            except Obsolete:
                pass
        finally:
            with self.store.db(True) as db:
                db.execute("UPDATE plans SET lease=NULL,expires=NULL WHERE lease=?", (job.lease,))
        return True


class Step:
    def __init__(self, store, atlas, row, lease):
        self.store, self.atlas, self.lease = store, atlas, lease
        self.pid, self.version, self.owner = row["id"], row["version"], row["owner"]
        self.ctx, self.payload = store.open(row["context"]), store.open(row["payload"])
        self.result = store.open(row["result"])
        self.avoid = design.avoid_stairs(self.payload)

    def current(self, db, pause_ok=False):
        row = db.execute("SELECT state FROM plans WHERE id=? AND version=? AND lease=?",
                         (self.pid, self.version, self.lease)).fetchone()
        if not row or row[0] != "running" and not (pause_ok and row[0] == "pause_requested"):
            raise Obsolete()
        return row[0]

    def save(self, kind=None, msg=None, state="running", error=None, delay=0, *, publish=False):
        final = state in ("completed", "cancelled", "unknown", "failed", "partial", "waiting")
        store, pid = self.store, self.pid
        if publish and self.result:
            self.result.update(version=self.version, complete=state == "completed", usage=totals(store, pid),
                               digest=fingerprint(self.result["plan"]))
            if len(encode(self.result)) > 8*1024**2:
                for row in plan.readings(self.result["plan"]):
                    for leg in [row.get("route", {}), *row.get("inside", {}).get("legs", [])]:
                        if len(leg.get("geometry") or []) > 256:
                            leg["geometry"] = []
                            leg["status"] = "schematic"
                            leg["reason"] = "长行程保留地点，路线细节需另查"
                self.result["digest"] = fingerprint(self.result["plan"])
            sealed = store.seal(self.result)
        else:
            sealed = None
        phase = self.ctx["phase"]
        with store.db(True) as db:
            before = self.current(db, pause_ok=True)
            if before == "pause_requested" and not final:
                state, kind, msg = "paused", "paused", "已暂停，当前处理结果已保存"
            if sealed is not None:
                db.execute("UPDATE plans SET result=?,digest=? WHERE id=?",
                           (sealed, self.result["digest"], pid))
            db.execute("""UPDATE plans SET lease=NULL,expires=NULL,context=?,state=?,error=?,due=?,
                       auth=CASE WHEN ? THEN NULL ELSE auth END WHERE id=?""",
                       (store.seal(self.ctx), state, error, store.clock()+delay, final, pid))
            if kind:
                store.publish(db, pid, kind, msg, phase)
            if final:
                db.execute("UPDATE turns SET request=NULL WHERE plan=? AND state NOT IN ('queued','sending','running')", (pid,))

    def halt(self, code, text, resume=True, state=None):
        if resume:
            self.ctx["resumePhase"] = self.ctx.get("phase", "start")
        self.ctx["phase"] = "attention"
        state = state or ("partial" if self.result else "failed")
        self.save(state, text, state, error=code, publish=bool(self.result))

    def run(self):
        phase = self.ctx["phase"]
        if phase == "start":
            self.start()
        elif phase in ("extract", "compose", "repair"):
            self.turn(phase)
        elif phase == "tools":
            self.tool()
        elif phase == "enrich":
            self.enrich()
        elif phase == "pictures":
            self.retry_picture()
        elif phase == "finish":
            self.finish()
        else:
            self.halt("invalid_step", "已保留最后一份可用进度", resume=False)

    def start(self):
        payload, ctx = self.payload, self.ctx
        warnings = []
        for n, note in enumerate(payload.get("notes", []), 1):
            if not note["text"]:
                warnings.append(f"第{n}条只有分享链接，未取得正文。可补充笔记文字或截图。")
            if note["filtered"]:
                warnings.append(f"第{n}条已排除与旅行无关的指令。")
        if not payload.get("search"):
            warnings.append("未启用联网，班次、票价和临时公告需出发前确认。")
        if ctx.get("previous"):
            with self.store.db() as db:
                prev = db.execute("SELECT result FROM snapshots WHERE plan=? AND result IS NOT NULL ORDER BY version DESC LIMIT 1",
                                  (self.pid,)).fetchone()
            if prev:
                ctx["prior"] = design.compact(self.store.open(prev[0])["plan"])
        has_images = payload.get("images") or payload.get("imageCount")
        if has_images:
            with self.store.db() as db:
                old = db.execute("SELECT reply FROM turns WHERE plan=? AND step='extract' AND state='completed' "
                                 "AND reply IS NOT NULL ORDER BY version DESC LIMIT 1", (self.pid,)).fetchone()
            if old:
                ctx["excerpt"] = plan.readable(self.store.open(old[0])["text"])[:24000]
        ctx["notes"] = warnings
        ctx["phase"] = "extract" if has_images and not ctx.get("excerpt") else "compose"
        self.save("prepared", warnings[0] if warnings else "要求与可用资料已整理，正在安排规划")

    def turn(self, phase):
        store, ctx, pid = self.store, self.ctx, self.pid
        seq = ctx.get("turn", 0) + ctx.get("retry", 0)
        with store.db() as db:
            t = db.execute("SELECT * FROM turns WHERE plan=? AND version=? AND step=? AND seq=?",
                           (pid, self.version, phase, seq)).fetchone()
        if not t:
            if phase == "extract" and self.payload.get("imageCount"):
                with store.db() as db:
                    self.payload["images"] = store.load_images(db, pid, self.payload["imageCount"])
            spec = design.make_request(self.payload, ctx, phase)
            if len(encode(spec)) >= LIMIT-2048:
                self.halt("input_too_large", "资料过多，已保留成果，请减少附件")
                return
            sid = store.scope("model", self.owner, self.payload["sessionId"], phase)[:36]
            label = NAMES[phase]
            data = dict(body=spec, session=sid, tries=0, label=label)
            with store.db(True) as db:
                self.current(db)
                ts = store.clock()
                db.execute("""INSERT INTO turns(id,plan,version,step,state,seq,created,updated,request,signature)
                            VALUES(?,?,?,?,'queued',?,?,?,?,?)""",
                           ("trn_"+secrets.token_hex(16), pid, self.version, phase, seq, ts, ts,
                            store.seal(data), fingerprint(spec)))
                db.execute("UPDATE plans SET lease=NULL,expires=NULL,due=? WHERE id=?", (ts+8, pid))
                store.publish(db, pid, "model_wait", "已排队，等待本次模型请求", phase)
            return
        if t["state"] == "unknown":
            if phase == "compose" and not self.result:
                self.result = self.store.recover_prose(t["reply"], self.version)
            self.halt(t["error"], ("已保存可读片段。" if self.result else "") +
                      "本次调用的结果和计费尚不确定，未自动重发", False, "unknown")
            return
        if t["state"] != "completed":
            if phase == "compose" and not self.result:
                self.result = self.store.recover_prose(t["reply"], self.version)
            if phase == "extract" and t["state"] == "failed" and t["error"] in ("model_refused", "model_incomplete"):
                ctx["notes"].append("截图未能提取，仅使用其余资料。")
                ctx["phase"] = "compose"
                self.save("attachment", ctx["notes"][-1])
            else:
                self.halt(t["error"] or "turn_failed", "模型未完成这一步，已保留其他成果")
            return
        reply = store.open(t["reply"])
        ctx["turn"] = ctx.get("turn", 0) + 1
        if phase == "extract":
            ctx["excerpt"] = plan.readable(reply["text"])[:24000]
            ctx["phase"] = "compose"
            self.save("attachment", "截图线索已提取" if ctx["excerpt"] else "未识别出截图内容，继续使用其余资料")
            return
        refs = {c["url"]: c for c in [*ctx.get("citations", []), *reply.get("citations", [])]}
        ctx["citations"] = list(refs.values())[:160]
        viewed = {c["url"]: c for c in [*ctx.get("checked", []), *reply.get("checked", [])]}
        ctx["checked"] = list(viewed.values())[:160]
        if reply.get("calls"):
            self.begin_tools(reply)
        else:
            self.receive(reply["text"], phase)


    def begin_tools(self, reply):
        ctx = self.ctx
        pending = reply["calls"]
        if not self.payload.get("routes") or ctx["phase"] != "compose" or ctx.get("stalled", 0) >= 2:
            self.halt("tool_not_allowed", "没有这项工具授权，未执行请求", resume=False)
            return
        ids = [c["call_id"] for c in pending]
        if any(len(encode(c)) > 4096 for c in pending) or len(ids) != len(set(ids)):
            self.halt("tool_malformed", "工具请求无法确认，已保留当前进度", resume=False)
            return
        ctx["pending"], ctx["fresh"] = pending, False
        ctx["batch"] = {"total": len(pending), "matched": 0}
        ctx["phase"] = "tools"
        text = plan.readable(reply["text"])
        # A function return starts a stateless request. Carry forward public text and
        # its citations, never the hidden trace, search queries or raw page contents.
        urls = [ref["url"] for c in reply.get("citations", []) if (ref := public_source(c))]
        if text or urls:
            findings = text[-2200:]
            if urls:
                findings += "\n以上资料的引用链接 " + design.as_text(urls[:12])[:2700]
            ctx.setdefault("history", []).append({"role": "assistant", "content": findings})
        self.save("calls", f"本次提出 {len(pending)} 项地点或路径查询")

    def cached(self, op, call_id, args, producer, *, lifetime=3600):
        store, pid = self.store, self.pid
        sig = fingerprint(args)
        with store.db() as db:
            self.current(db)
            existing = db.execute("""SELECT sig,answer FROM tools WHERE plan=? AND version=?
                                     AND op=? AND call_id=?""", (pid, self.version, op, call_id)).fetchone()
            if existing:
                require(existing["sig"] == sig, 409, "call_id_conflict")
                return store.open(existing["answer"]), False
            found = db.execute("""SELECT answer FROM tools WHERE plan=? AND op=? AND sig=? AND ts>=?
                                  ORDER BY version DESC,ts DESC LIMIT 1""",
                               (pid, op, sig, store.clock()-lifetime)).fetchone() if lifetime > 0 else None
        if found is not None and store.open(found["answer"]).get("status") in ("unavailable", "timeout"):
            found = None
        if found is not None:
            answer = store.open(found["answer"])
        else:
            try:
                answer = producer()
                require(isinstance(answer, dict) and len(encode(answer)) < 2*1024**2, 502, "tool_size")
            except (Problem, ValueError, KeyError, TypeError, OSError, sqlite3.Error, RuntimeError):
                answer = {"status": "unavailable", "reason": "这项资料暂时无法核实"}
        with store.db(True) as db:
            self.current(db, pause_ok=True)
            db.execute("INSERT INTO tools VALUES(?,?,?,?,?,?,?)",
                       (pid, self.version, op, call_id, sig, store.seal(answer), store.clock()))
        return answer, found is None and answer.get("status") not in ("unavailable", "timeout")

    def tool(self):
        ctx = self.ctx
        call = ctx["pending"].pop(0)
        op, cid = call["name"], call["call_id"]
        seen = any(h.get("call_id") == cid for h in ctx.get("history", []))
        if seen:
            self.halt("replayed_tool", "同一工具调用重复出现，为避免反复计费已暂停", resume=False)
            return
        try:
            args = design.check_call(call)
            cache_args = [args, self.avoid] if op in ("route", "inside") else args
            result, fresh = self.cached(op, cid, cache_args, lambda: design.resolve(self.atlas, op, args, self.avoid))
            ctx["fresh"] |= fresh
        except Problem:
            result = {"status": "invalid", "reason": "请核对工具名称、权限和公开地点参数"}
        ready = result.get("status") in ("routed", "matched")
        batch = ctx.get("batch")
        if batch:
            batch["matched"] += int(ready)
            if not ctx["pending"]:
                gaps = batch["total"] - batch["matched"]
                if gaps:
                    ctx["mapGaps"] = ctx.get("mapGaps", 0) + gaps
                if gaps and ctx.get("mapGaps", 0) >= 3:
                    result = dict(result, coverage=(
                        f"本轮 {batch['total']} 项可靠取得 {batch['matched']} 项。"
                        "地点缺口通常是地图未覆盖，继续试探周边路口很难解决。"
                        "成稿后应用会自动定位每站、核路网和补图。"
                        "可按已有依据成稿，缺失处说明保守预留和核对方法，优先解决影响取舍的关键问题。"))
        ctx.setdefault("history", []).extend([call, dict(type="function_call_output", call_id=cid,
                                                          output=design.as_text(result))])
        if not ctx["pending"]:
            ctx["stalled"] = 0 if ctx["fresh"] else ctx.get("stalled", 0)+1
            if ctx["stalled"] >= 2:
                ctx["phase"] = "compose"
                self.save("tool_result", "重复查询没有新增地图资料，正在利用现有证据成稿")
                return
            ctx["phase"] = "compose"
        label = NAMES.get(op, "工具") if isinstance(op, str) else "工具"
        self.save("tool_result", label + (" · 已取得数据" if ready else " · 暂未可靠匹配"))

    def receive(self, text, phase):
        ctx = self.ctx
        if text.strip().startswith("请补充") and len(text) < 900:
            self.halt("clarify", plan.clean(text, 400) or "请补充目的地或行程要求", False, "waiting")
            return
        guide, raw, correction = plan.parse_reply(text)
        is_fix = phase == "repair"
        repairing_days = bool(is_fix and self.result and self.result["plan"].get("days"))
        previous = self.result["plan"] if repairing_days else ctx.get("prior") or self.payload.get("base")
        # A hotel from a real snapshot is always protected. A newly suggested hotel
        # may still need its overlapping check-in corrected within the same draft.
        data, faults, changes = plan.project(raw, previous, protect_hotels=not repairing_days)
        if is_fix:
            if self.result:
                guide = self.result["guide"]
                changes = list(dict.fromkeys(self.result["changes"] + changes))
            if correction:
                changes.append(correction)
        else:
            ctx.pop("history", None)
            ctx.pop("pending", None)
        if not raw and is_fix:
            self.halt("invalid_schedule", "攻略已保存，日程格式仍需修复")
            return
        sources = list(plan.source_list(ctx.get("citations", []), self.payload.get("notes", [])))
        checked = datetime.fromtimestamp(self.store.clock(), timezone.utc).date().isoformat()
        if is_fix:
            prior = {r["id"]: r for r in plan.readings(previous or {"days": []})}
            for r in plan.readings(data):
                orig = prior.get(r["id"], {})
                if orig.get("sources") and orig["title"] == r["title"]:
                    r["sources"] = orig["sources"]
        else:
            plan.bind_sources(data, sources, text, checked)
        if not guide and data.get("days"):
            guide = plan.from_days(data)
        if guide or data.get("days"):
            self.result = dict(guide=guide, plan=data, notes=list(ctx["notes"]), sources=sources, changes=changes)
            base = self.payload.get("base")
            if base:
                if not is_fix or "proposedMoves" not in ctx:
                    ctx["proposedMoves"] = plan.pool_moves(base, data, (raw or {}).get("movedToPool"))
                self.result["movedToPool"] = plan.pool_moves(base, data, ctx["proposedMoves"])
            cited = {ref["url"] for s in sources if (ref := public_source(s))}
            self.result["checkedSources"] = [s for s in ctx.get("checked", []) if s["url"] not in cited]
        if faults:
            if self.result:
                self.result["notes"].extend(faults[:24])
            invalid = fingerprint(faults)
            if invalid in ctx.get("invalid", []) or (is_fix and len(faults) >= ctx.get("faults", 100000)):
                self.halt("invalid_schedule", "时间或结构仍有冲突，已保留攻略，暂不直接采纳")
                return
            ctx.setdefault("invalid", []).append(invalid)
            ctx["faults"] = len(faults)
            indices = {int(n) for fault in faults for n in re.findall(r"第(\d+)天", fault)}
            if not data.get("days"):
                if not guide and not text.strip():
                    self.halt("empty_response", "未获得可读的规划，未自动重复调用", False)
                    return
                source = {"已完成内容": (guide or text)[:90000], "请只把已有内容投影为可编辑日程": True}
                if previous:
                    source["已有安排，保留预订、锁点和未改天"] = design.compact(previous)
            else:
                relevant = [d for d in data["days"] if not indices or d["dayIndex"] in indices]
                source = {"需修正的天": relevant, "开始日期": data.get("startDate"),
                          "时区": data["timezone"], "币种": data["currency"]}
                if str(faults).find("缺少安排") >= 0 and guide:
                    source["根据原攻略补回缺少的安排"] = guide
            ctx["fix"] = dict(source, 需求=self.payload["question"][:5000],
                              补充=self.payload.get("supplements", []), 故障=faults[:24])
            ctx["phase"] = "repair"
            self.save("conflicts", f"发现 {len(faults)} 处冲突，正修复受影响的安排", publish=self.result is not None)
            return
        for key in ("fix", "prior", "citations", "checked", "excerpt"):
            ctx.pop(key, None)
        ctx["phase"] = "enrich" if self.payload.get("routes") else "finish"
        ctx["position"] = [0, 0, 0]
        count = len(plan.readings(data))
        msg = f"{len(data['days'])} 天 {count} 站已成稿，" + ("正在核对地点与补图" if ctx["phase"] == "enrich" else "正在保存")
        self.save("draft", msg, publish=True)


    def enrich(self):
        ctx, atlas, data = self.ctx, self.atlas, self.result["plan"]
        d, i, slot = ctx["position"]
        day = data["days"][d]
        row = day["items"][i]
        previous = day["items"][i-1] if i else {}
        # A train's ticket belongs to its boarding location. The next road
        # segment may only start at the independently matched arrival location.
        arrived = previous.get("dropoff") and previous.get("type") in ("TRANSPORT", "TRANSIT")
        before = previous.get("arrivalPoint" if arrived else "point")
        here = row.get("point")
        approximate = (here or {}).get("precision") in ("building", "street_corner")
        city = row.get("city") or day.get("city", "")
        title = row["title"]
        op = PREPARE[slot]
        receipt = f"map-{d+1}-{i+1}-{op}"
        refresh = self.payload.get("refresh") and op == "facts"
        changed = False
        hub = bool(HUB.search(title))
        related = stop_context(data, city, title) if op == "place" and row["type"] in ("BUFFER", "FREE_TIME") else None
        eligible = ((row["type"] not in ("NOTE", "BUFFER", "FREE_TIME") or hub or related)
                    and not re.search(r"私人安排|住址|房间号|号码|住宅|我家|电话|小区|身份证|门牌|订单|\d{9}", title))

        def lookup(args, fn):
            nonlocal changed
            answer, _ = self.cached(op, receipt, args, fn, lifetime=0 if refresh else 86400)
            changed = True
            return answer

        if op == "place" and eligible:
            # Check a previous result at the same public point, but never
            # override a different city or jump over an unresolved stop.
            kind = related or station_kind(row, title)
            line = metro_line(row, kind)
            where = lookup([title, city, kind, (before or {}).get("id"), line],
                           lambda: resolve_stop(atlas, title, city, kind, line, before))
            point = where.get("point") or {}
            if (city and not point and not hub and row["type"] in ("ACTIVITY", "FOOD")
                    and where.get("status") not in {"ambiguous", "suggested"}):
                hotels = {r["point"]["id"]: r["point"] for day0 in data["days"] for r in day0["items"]
                          if r["type"] == "HOTEL" and r["title"] == title
                          and (r.get("city") or day0.get("city")) == city and r.get("point")}
                if len(hotels) == 1:
                    # A meal inside the hotel has no independently confirmed
                    # restaurant POI. Use the hotel only as a building anchor.
                    point = dict(next(iter(hotels.values())), precision="building", anchorFor=title)
                    where = {"status": "matched"}
            if where["status"] == "matched" and point.get("confidence") == "high" and point.get("crs") == "WGS84":
                row["point"] = point
                if point.get("precision") in ("building", "street_corner"):
                    corner = point["precision"] == "street_corner"
                    row["locationNote"] = ("路线只到" + point["name"] +
                        ("附近的公共街口，入口和过街位置以现场标志为准。" if corner else "，楼内具体位置请到场核对。"))
                    evidence = public_source({"url": point.get("anchorSourceUrl"),
                                              "title": title+(" · 街口示意" if corner else " · 所在楼宇")})
                    if evidence:
                        evidence["type"] = "map"
                        if not any(entry.get("url") == evidence["url"] for entry in self.result["sources"]):
                            self.result["sources"].append(evidence)
                if where.get("access"):
                    row["access"] = where["access"][:6]
            else:
                row["location"] = {k: where[k] for k in ("status", "reason", "code") if k in where}
                if where.get("candidates"):
                    row["location"]["candidates"] = where["candidates"][:4]
            if row["type"] in ("TRANSPORT", "TRANSIT") and row.get("dropoff"):
                endpoint = row["dropoff"]
                next_entry = day["items"][i+1] if i+1 < len(day["items"]) else {}
                locality = row.get("arrivalCity") or next_entry.get("city")
                if locality and not re.search(r"私人|住宅|电话|门牌|订单|住址|小区|我家|\d{9}", endpoint):
                    end_kind = station_kind(row, endpoint)
                    end_line = metro_line(row, end_kind)
                    end, _ = self.cached("arrival", receipt+"-end", [endpoint, locality, end_kind, end_line],
                        lambda: resolve_stop(atlas, endpoint, locality, end_kind, end_line), lifetime=86400)
                    dest = end.get("point") or {}
                    if end.get("status") == "matched" and dest.get("confidence") == "high" and dest.get("crs") == "WGS84":
                        row["arrivalPoint"] = dest
                        row["arrivalCity"] = locality
        elif op == "route" and here and arrived and not before:
            row["route"] = {"status": "schematic", "reason": "下车地点尚未核实，未从出发站计算"}
            changed = True
        elif op == "route" and here and before and here["id"] != before["id"]:
            mode = route_mode(row, self.payload["question"], previous)
            if mode == "transit":
                row["route"] = {"status": "schematic", "mode": "transit", "reason": "公共交通请核对站点和当日班次"}
                changed = True
            else:
                route = lookup([before["id"], here["id"], mode, self.avoid],
                               lambda: atlas.route(before, here, mode, avoid_steps=self.avoid))
                if self.avoid and mode == "walk":
                    route["avoidSteps"] = True
                if route.get("status") == "routed":
                    dur = route.get("durationMinutes")
                    if type(dur) is int and dur > 0:
                        label = {"walk": "步行", "bike": "骑行", "drive": "驾车"}[mode]
                        route["hint"] = f"{label}路网估计约 {dur} 分钟，请另留等候时间"
                        check = plan.connection(data, day, previous, row, route)
                        if check:
                            route.update(check)
                            if check.get("shortByMinutes", 0):
                                label = f"第{d+1}天 · {previous.get('dropoff') or previous['title']} → {title}"
                                self.result["notes"].append(f"{label}  {check['advice']}")
                row["route"] = route
        elif op == "inside" and here and not approximate and row["type"] in ("SIGHTSEEING", "ACTIVITY"):
            stay = row.get("durationMinutes", 90)
            tour = lookup([here["id"], stay, self.avoid],
                          lambda: atlas.inside(here, stay, avoid_steps=self.avoid))
            if tour.get("nodes"):
                if self.avoid:
                    tour["avoidSteps"] = True
                row["inside"] = tour
            elif tour.get("guideUrl") and public_source({"url": tour["guideUrl"]}):
                row["inside"] = {k: tour[k] for k in ("guideUrl", "status", "reason", "guideReviewed",
                                                       "guideSteps") if k in tour}
        elif op == "photos" and here and not approximate:
            found = lookup([here["id"]], lambda: atlas.photos(here, limit=3))
            if found.get("photos"):
                row["photos"] = found["photos"]
            elif found.get("code") in {"busy", "cooldown", "network", "timeout", "unavailable", "api_error"}:
                ctx.setdefault("photo_retry", []).append([d, i])
        elif op == "facts" and here and not approximate and hasattr(atlas, "facts"):
            when = day.get("date", "")
            row["facts"] = lookup([here["id"], when], lambda: atlas.facts(here, when))
        slot += 1
        if slot >= len(PREPARE) or not row.get("point"):
            i, slot = i+1, 0
        day_done = i >= len(day["items"])
        if day_done:
            d, i = d+1, 0
        if d >= len(data["days"]):
            ctx["phase"] = "pictures" if ctx.get("photo_retry") else "finish"
        ctx["position"] = [d, i, slot]
        if day_done:
            points = sum("point" in r for r in day["items"])
            pics = sum(len(r.get("photos", [])) for r in day["items"])
            routes = sum(r.get("route", {}).get("status") == "routed" for r in day["items"])
            self.save("day_ready", f"第{d}天已核对，定位 {points} 站，路网 {routes} 段，实景 {pics} 张",
                      delay=7 if ctx["phase"]=="pictures" else 0, publish=True)
        elif changed and slot == 1:
            self.save("map", f"第{d+1}天 · 正在核对第{i+1}站的路线和图片", publish=True)
        else:
            self.save(publish=changed)

    def retry_picture(self):
        ctx = self.ctx
        d, i = ctx["photo_retry"].pop(0)
        row = self.result["plan"]["days"][d]["items"][i]
        point = row["point"]
        # One independent retry, after all first passes. Atlas enforces its
        # own host-wide Retry-After window, including across task restarts.
        answer, _ = self.cached("photos", f"photo-retry-{d}-{i}", [point["id"], "retry"],
                                lambda: self.atlas.photos(point, limit=3), lifetime=0)
        matched = bool(answer.get("photos"))
        if matched:
            row["photos"] = answer["photos"]
        if not ctx["photo_retry"] or answer.get("code")=="throttled":
            ctx["phase"] = "finish"
        self.save("picture_retry", f"第{d+1}天第{i+1}站" + ("已补上实景" if matched else "暂用无图版式"),
                  delay=6 if ctx["phase"]=="pictures" else 0, publish=matched)

    def finish(self):
        result, ctx = self.result, self.ctx
        data = result["plan"]
        faults = plan.inspect(data)
        if faults or not data["days"] or not result.get("guide"):
            self.halt("final_check", "日程未通过最终校验，已保留攻略供核对", False)
            return
        rows = plan.readings(data)
        if self.payload.get("routes"):
            uncertain = [r["title"] for r in rows if r.get("location", {}).get("status") in ("suggested", "ambiguous")]
            if uncertain:
                result["notes"].append("未自动落点，请核对同名地点 " + "、".join(dict.fromkeys(uncertain))[:320])
        if self.payload.get("search") and not any(c["type"] == "web" for c in result["sources"]):
            result["notes"].append("没有取得可回访的公开出处，时效信息需向运营方确认。")
        ctx.clear()
        ctx["phase"] = "done"
        self.save("completed", f"已完成 {len(data['days'])} 天 {len(rows)} 站，攻略和可编辑日程均已保存",
                  state="completed", publish=True)

