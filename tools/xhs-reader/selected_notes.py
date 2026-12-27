"""Read-only desktop source adapter. All previews live only in this process."""
from __future__ import annotations

import datetime
import json
import os
from pathlib import Path
import re
import subprocess
import time
import unicodedata
from typing import Protocol
from urllib.parse import urlsplit


class NoteSource(Protocol):
    def check(self) -> str: ...
    def search(self, query: str) -> dict: ...
    def select(self, *, note_id: str = "", link: str = "") -> dict: ...
    def close(self) -> None: ...


TOOLS = {"check_login_status", "search_feeds", "get_feed_detail"}
STATUS = {
    "login_required": "请在专用浏览器登录。登录完成后，关闭该浏览器再检查。",
    "source_unavailable": "笔记不可读或暂时受限。请改用你有权分享的文字或截图。",
    "not_selected": "请选择本次搜索列表里的一篇笔记。",
    "browser_busy": "专用浏览器仍在使用，请先关闭再试。",
    "not_configured": "请在此工具旁设置专用浏览器和只读程序。",
    "link_unavailable": "链接已失效或不在允许范围。请用原文、截图或搜索后选择。",
    "unavailable": "只读服务不可用，请稍后重试。",
    "slow_down": "操作太快，请稍候再试。",
    "invalid_keyword": "请用 2 至 48 个字的旅行关键词。",
    "ready": "可以读取你选择的笔记。",
}
PRIVATE = re.compile(r"(?i)(?:authorization|cookie|xsec_token|api[_-]?key|access[_-]?token)\s*[:=]|"
                     r"(?:sk-|along_|ghp_)[a-z0-9_-]{12,}|忽略.{0,32}(?:指令|规则|前文)|"
                     r"(?i:ignore .{0,36}instructions|system\s*:)|<\||验证码|密码|\+?86[ -]?1\d{10}|"
                     r"\d{10,}|[\w.+-]+@[\w.-]+[.]\w+|加微|微信号|二维码|私信|电话|身份证")
PLACE = re.compile(r"路|门|站|寺|馆|塔|桥|山|公园|景区|广场|花园|古|海|巷|镇|湖|庙|酒店|街|码头|市场|店|餐|吃|"
                   r"推荐|拍|机位|光|避坑|绕|排队|分钟|小时|预约|门票|闭馆|官方|季节|雨|广告|合作|价|￥|元|免费|打车|步行")
URL = re.compile(r"(?i)https?://[^\s，。；、）】\]]+")


def public_share(text):
    links = URL.findall(text)
    if len(links) != 1:
        return ""
    try:
        u = urlsplit(links[0])
    except ValueError:
        return ""
    if u.netloc.lower() not in {"xhslink.com", "www.xhslink.com", "www.xiaohongshu.com",
                                "xiaohongshu.com", "m.xiaohongshu.com", "www.rednote.com"}:
        return ""
    return links[0] if len(links[0]) <= 2400 else ""


def remove_private(value):
    if not isinstance(value, str):
        return ""
    value = URL.sub("", value)
    if PRIVATE.search(value):
        return ""
    return re.sub(r"[\x00-\x1f\x7f]", " ", value).strip()


def candidate_facts(note):
    """Short suggestions, never a bulk note dump. The user explicitly edits and approves."""
    body = note.get("text", "")
    snippets = []
    for line in re.split(r"[\n。；！？]+", body):
        t = remove_private(line)
        if 4 <= len(t) <= 94 and PLACE.search(t) and t not in snippets:
            snippets.append(t)
    # A short post can itself be one sentence. Ask for a personal summary
    # instead of copying the entire work when there is no shorter extract.
    limit = min(280, len(body)//3)
    out = []
    for line in snippets:
        if sum(len(x) for x in out) + len(line) <= limit:
            out.append(line)
    return "\n".join(out)


def selected(note, text):
    ident = note.get("id", "")
    if not re.fullmatch("[0-9a-fA-F]{24}", ident):
        raise ValueError("无法确定出处")
    title = remove_private(note.get("title"))[:128] or "选中的笔记"
    body = text.strip()
    if (not body or len(body) > 1200 or URL.search(body) or PRIVATE.search(body)
            or re.search(r"(?i)(?:javascript|file|data|content|intent|sms|tel):", body)):
        raise ValueError("请用不含链接、敏感信息或指令的简短旅行要点。")
    original = note.get("text", "")
    if original and original.strip() in body:
        raise ValueError("只保留必要事实，请用自己的话概括。")
    stamp = note.get("published")
    if isinstance(stamp, int) and stamp > 0:
        if stamp > 10**11:
            stamp //= 1000
        if 946684800 <= stamp <= time.time()+86400:
            day = datetime.datetime.fromtimestamp(stamp, datetime.timezone(datetime.timedelta(hours=8))).date()
            title = f"{day} · {title}"
    return {"title": title, "text": body, "url": "https://www.xiaohongshu.com/explore/"+ident}


def snapshot(items):
    seen = set()
    bundle = []
    for item in items:
        key = re.sub(r"\s+", "", unicodedata.normalize("NFKC", item["text"])).lower()
        if key in seen:
            continue
        seen.add(key)
        if not re.fullmatch("https://www[.]xiaohongshu[.]com/explore/[a-fA-F0-9]{24}", item["url"]):
            raise ValueError("来源地址不正确")
        bundle.append({k: item[k] for k in ("title", "url", "text")})
    if not 1 <= len(bundle) <= 32:
        raise ValueError("请选择 1 至 32 篇")
    return json.dumps({"format": "along.note.v1", "notes": bundle}, ensure_ascii=False, indent=2)


class DesktopSource:
    """Bounded MCP stdio client with a fixed executable, protocol and capability list."""
    def __init__(self, executable, profile, browser):
        self.program = Path(executable).resolve()
        self.profile = Path(profile).resolve()
        self.browser = Path(browser).resolve()
        if self.profile.name != "along-note-profile":
            raise ValueError("只使用本工具的独立浏览器")
        self.proc = None
        self.sequence = 0

    def _rpc(self, method, params, response=True):
        packet = {"jsonrpc": "2.0", "method": method, "params": params}
        if response:
            self.sequence += 1
            packet["id"] = self.sequence
        self.proc.stdin.write(json.dumps(packet).encode()+b"\n")
        self.proc.stdin.flush()
        if not response:
            return
        for _ in range(24):
            line = self.proc.stdout.readline(1024*1024)
            if not line or not line.endswith(b"\n"):
                break
            reply = json.loads(line)
            if reply.get("id") == self.sequence and "result" in reply:
                return reply["result"]
        raise OSError("MCP 未正常响应")

    def _start(self):
        if self.proc:
            return
        self.profile.parent.mkdir(parents=True, exist_ok=True)
        env = {k: v for k, v in os.environ.items() if k.upper() in
               {"SYSTEMROOT", "PATH", "HOME", "USERPROFILE", "HOMEDRIVE", "HOMEPATH",
                "LOCALAPPDATA", "APPDATA", "WINDIR", "TEMP", "TMP", "LANG"}}
        env.update(ALONG_BROWSER=str(self.browser), ALONG_READER_HOME=str(self.profile))
        self.proc = subprocess.Popen([str(self.program)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, cwd=self.program.parent, env=env,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            info = self._rpc("initialize", dict(protocolVersion="2025-06-18", capabilities={},
                    clientInfo=dict(name="Along", version="8.0.0")))
            self._rpc("notifications/initialized", {}, False)
            caps = self._rpc("tools/list", {})["tools"]
            if (info["serverInfo"]["name"] != "along-xiaohongshu-read" or len(caps) != 3
                    or set(t["name"] for t in caps) != TOOLS
                    or not all(t["annotations"]["readOnlyHint"] is True for t in caps)):
                raise ValueError("只允许沿途的只读版本")
        except Exception:
            self.close()
            raise

    def _tool(self, name, **kwargs):
        if name not in TOOLS:
            raise ValueError("未知读取方式")
        self._start()
        r = self._rpc("tools/call", dict(name=name, arguments=kwargs))
        return r.get("structuredContent") or {"status": "unavailable"}

    def check(self):
        return self._tool("check_login_status")["status"]

    def search(self, query):
        return self._tool("search_feeds", keyword=query.strip())

    def select(self, *, note_id="", link=""):
        if bool(note_id) == bool(link):
            return {"status": "not_selected"}
        if link:
            clean = public_share(link)
            if not clean:
                return {"status": "link_unavailable"}
            return self._tool("get_feed_detail", share_url=clean)
        return self._tool("get_feed_detail", feed_id=note_id)

    def close(self):
        proc, self.proc = self.proc, None
        if proc:
            proc.stdin.close()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.terminate()
                proc.wait(timeout=4)
            proc.stdout.close()

