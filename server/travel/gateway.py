"""The separate executor streams Responses from the existing loopback gateway.

Only completed protocol items are retained. The ledger never stores reasoning,
raw events, request headers, browser state or any upstream error body.
"""
import base64
import http.client
import json
import os
import re
import secrets
import socket
import threading
import time
from collections import defaultdict
from urllib.parse import urlsplit, urlunsplit

from .ledger import confirmed_charge, total_charge
from .store import LIMIT, Problem, encode, require

ASTRA = "gpt-6.3-astra"
SOL = "gpt-6.2-sol"
LITE = "gpt-6.1-sol"
MODELS = (ASTRA, SOL, LITE)
LEVELS = {"low", "medium", "high", "xhigh", "max"}
URL = re.compile(r"https?://[^\s\"<>）】\]]+", re.I)


def public_link(url):
    try:
        u = urlsplit(url)
        return (isinstance(url, str) and len(url) <= 1536 and u.scheme == "https"
                and not u.username and not u.password and u.port in (None, 443)
                and bool(re.fullmatch(r"(?:[a-zA-Z0-9-]+\.)+[a-zA-Z]{2,24}", u.hostname or ""))
                and not (u.hostname or "").lower().endswith((".internal", ".local", ".localhost", ".test"))
                and not re.search(r"[\s\\@]|token|auth|session|signature|api[_-]?key|password|(?:^|[?&])key=", url, re.I))
    except (TypeError, ValueError, AttributeError):
        return False


def public_source(raw):
    if not isinstance(raw, dict) or not public_link(raw.get("url")):
        return None
    u = urlsplit(raw["url"])
    query = "&".join(v for v in u.query.split("&")
                     if not v.lower().startswith(("utm_", "gclid=", "fbclid=")))
    url = urlunsplit((u.scheme, u.netloc, u.path, query, ""))
    title = raw.get("title")
    title = " ".join(title.split())[:180] if isinstance(title, str) else ""
    return {"url": url, "title": title or u.hostname}


def usage(data):
    raw = data if isinstance(data, dict) else {}
    res = {}
    for key, options in {
        "input": ("input_tokens", "prompt_tokens"),
        "output": ("output_tokens", "completion_tokens"),
        "total": ("total_tokens",)
    }.items():
        res[key] = next((raw[n] for n in options if type(raw.get(n)) is int and raw[n] >= 0), None)
    for key, field, names in [
        ("cached", "cached_tokens", ("input_tokens_details", "prompt_tokens_details")),
        ("reasoning", "reasoning_tokens", ("output_tokens_details", "completion_tokens_details")),
    ]:
        res[key] = next((raw[n][field] for n in names if isinstance(raw.get(n), dict)
                         and type(raw[n].get(field)) is int and raw[n][field] >= 0), None)
    if res["input"] is not None and (res["cached"] or 0) > res["input"]:
        res["cached"] = None
    if res["output"] is not None and (res["reasoning"] or 0) > res["output"]:
        res["reasoning"] = None
    charge = confirmed_charge(raw.get("charge"))
    if charge is not None:
        res["charge"] = charge
    if res["total"] is None and res["input"] is not None and res["output"] is not None:
        res["total"] = res["input"] + res["output"]
    return res


def events(stream):
    total = 0
    lines = []
    for raw in stream:
        total += len(raw)
        require(total <= 64 * 1024**2, 502, "response_too_large")
        raw = raw.rstrip(b"\r\n")
        if raw.startswith(b"data:"):
            data = raw[5:].lstrip()
            if data == b"[DONE]":
                break
            # Some compatible gateways omit the empty delimiter.
            if lines:
                try:
                    prev = json.loads(b"\n".join(lines))
                except ValueError:
                    pass
                else:
                    yield prev
                    lines = []
            lines.append(data)
        elif not raw and lines:
            yield json.loads(b"\n".join(lines))
            lines = []
    if lines:
        yield json.loads(b"\n".join(lines))


def answer_item(item):
    return (item.get("type") == "message" and item.get("role") == "assistant"
            and item.get("phase") in (None, "final_answer") and item.get("channel") in (None, "final"))


def assemble(stream, progress):
    fragments = defaultdict(list)
    messages, calls, args, citations, searches = {}, {}, {}, {}, set()
    viewed = {}
    seen = set()
    call_order = {}
    created = time.monotonic()
    first = None
    last = 0
    chars = 0
    # Only an explicitly public assistant answer is eligible as a recovery
    # draft. Reasoning, tool arguments and commentary are never checkpointed.
    save = getattr(progress, "checkpoint", None)
    public = set()
    excluded = set()
    last_save = 0

    def cite(a, index):
        if isinstance(a, dict) and a.get("type") == "url_citation":
            ref = public_source(a)
            if ref:
                citations.setdefault((index, ref["url"]), ref)

    def references(checkpoint=False):
        refs = {}
        for (index, url), ref in citations.items():
            if index not in excluded and (not checkpoint or index in public):
                refs.setdefault(url, ref)
        return list(refs.values())[:128]

    def record(item, index, definitive=False):
        kind = item.get("type")
        if not definitive and (kind == "reasoning" or kind == "message" and not answer_item(item)):
            excluded.add(index)
            public.discard(index)
        if answer_item(item) and (definitive or index not in excluded):
            for j, c in enumerate(item.get("content") or []):
                if c.get("type") == "refusal":
                    raise Problem(422, "model_refused")
                if c.get("type") == "output_text" and c.get("text"):
                    messages[index, j] = c["text"]
                for a in c.get("annotations", []):
                    cite(a, index)
        if kind == "function_call":
            call_id = item.get("call_id")
            require(isinstance(call_id, str) and re.fullmatch(r"[a-zA-Z0-9_-]{1,160}", call_id),
                    422, "malformed_function")
            call_order[index] = call_id
            calls[call_id] = {"call_id": call_id, "type": "function_call", "name": item.get("name"),
                              "arguments": item.get("arguments") or args.get(index, "")}
        if kind == "web_search_call" and item.get("status") == "completed":
            # A search result is evidence of retrieval only. It is not a citation.
            for raw in (item.get("action") or {}).get("sources") or []:
                if len(viewed) >= 128:
                    break
                ref = public_source(raw)
                if ref:
                    viewed.setdefault(ref["url"], ref)
            key = item.get("id", index)
            if key not in searches:
                searches.add(key)
                progress("search", f"已完成 {len(searches)} 次公开资料查询")

    for e in events(stream):
        seq = e.get("sequence_number")
        if seq is not None:
            if seq in seen:
                continue
            seen.add(seq)
        t = e.get("type") or ""
        i = e.get("output_index", 0)
        k = (i, e.get("content_index", 0))
        if t in ("response.failed", "response.incomplete", "error"):
            raise Problem(422, "model_incomplete")
        if t.startswith("response.output_text.") and i in excluded:
            continue
        if t == "response.output_text.delta":
            delta = e.get("delta", "")
            fragments[k].append(delta)
            chars += len(delta)
            if not first and delta:
                first = time.monotonic() - created
            # Deliberately do not expose internal prose, partial JSON or arguments.
            if time.monotonic() - last > 5 and delta:
                last = time.monotonic()
                progress("writing", f"正在编排行程，已收到 {chars:,} 个字符")
            if save and i in public and chars >= 180 and time.monotonic() - last_save > 8:
                last_save = time.monotonic()
                save("".join("".join(fragments[x]) for x in sorted(fragments) if x[0] in public),
                     references(checkpoint=True))
        elif t == "response.output_text.done" and e.get("text"):
            messages[k] = e["text"]
            if save and i in public:
                save("".join(messages[x] for x in sorted(messages) if x[0] in public),
                     references(checkpoint=True))
        elif t == "response.output_text.annotation.added":
            cite(e.get("annotation", {}), i)
        elif t == "response.web_search_call.searching":
            progress("searching", "正在检索公开资料")
        elif t == "response.function_call_arguments.delta":
            args[i] = args.get(i, "") + e.get("delta", "")
        elif t == "response.function_call_arguments.done":
            args[i] = e.get("arguments", args.get(i, ""))
        elif t == "response.output_item.added":
            item = e.get("item", {})
            if item.get("type") == "function_call":
                record(item, i)
            elif answer_item(item) and i not in excluded:
                public.add(i)
            elif item.get("type") in ("reasoning", "message"):
                excluded.add(i)
                public.discard(i)
        elif t == "response.output_item.done":
            record(e.get("item", {}), i)
        elif t == "response.completed":
            response = e["response"]
            require(response.get("status") == "completed" and not response.get("error"), 422, "incomplete")
            definitive = [item for item in response.get("output") or [] if isinstance(item, dict)]
            # A final list may omit preceding search/reasoning items, shifting indices.
            has_answer = any(answer_item(o) and any(c.get("type") == "output_text" and c.get("text")
                             for c in o.get("content") or []) for o in definitive)
            # The terminal list can renumber the assistant item. Do not reuse
            # a rejected stream index for a new answer or lose its citations.
            if has_answer:
                messages.clear()
                fragments.clear()
                for key in list(citations):
                    if key[0] in excluded or public and key[0] not in public:
                        del citations[key]
                excluded.clear()
            elif any(o.get("type") == "message" and not answer_item(o) for o in definitive):
                # A commentary-only terminal message cannot promote an
                # unlabelled text delta into a finished itinerary.
                excluded.update(x[0] for x in set(messages) | set(fragments) if x[0] not in public)
            for n, item in enumerate(definitive):
                record(item, n, definitive=True)
            for ix, key in call_order.items():
                if not calls[key]["arguments"]:
                    calls[key]["arguments"] = args.get(ix, "")
            text = "".join(messages.get(x) or "".join(fragments[x])
                           for x in sorted(set(messages) | set(fragments)) if x[0] not in excluded)
            return dict(text=text, calls=list(calls.values()), citations=references(),
                        checked=list(viewed.values()), searches=len(searches),
                        usage=usage(response.get("usage")), first=first)
    # A lost terminal event has unknown billing, even with an apparently valid JSON prefix.
    raise Problem(502, "stream_interrupted")


class Gateway:
    def __init__(self, port=18781, *, external=False):
        self.port = port
        self.external = external

    def connect(self, timeout):
        if self.external:
            return http.client.HTTPSConnection("140.83.39.23", 443, timeout=timeout)
        return http.client.HTTPConnection("127.0.0.1", self.port, timeout=timeout)

    def path(self, route):
        return ("/along-ai" if self.external else "") + "/v1/" + route

    def authorize(self, auth):
        require(re.fullmatch(r"Bearer [!-~]{1,512}", auth), 401, "unauthorized")
        c = self.connect(6)
        try:
            c.request("GET", self.path("models"), headers={"Authorization": auth})
            with c.getresponse() as r:
                require(r.status == 200, 401 if r.status in (401, 403) else 503, "gateway_auth")
        finally:
            c.close()

    def artwork(self, auth, body, gate):
        # Only the private loopback gateway. A disconnect is an unknown charge,
        # not permission to send another images/generations request.
        require(not self.external and body["model"] == ASTRA and body["n"] == 1)
        c = self.connect(8)
        try:
            c.connect()
            c.sock.settimeout(240)
            gate(c.sock)
            c.request("POST", self.path("images/generations"), encode(body),
                      {"Authorization": auth, "Content-Type": "application/json"})
            with c.getresponse() as response:
                require(response.status == 200, 502, "art_gateway")
                data = response.read(14_000_001)
                require(len(data) <= 14_000_000, 502, "art_size")
                raw = json.loads(data)
                require(raw.get("model") == body["model"] and len(raw.get("data") or []) == 1,
                        502, "art_protocol")
                return base64.b64decode(raw["data"][0]["b64_json"], validate=True), usage(raw.get("usage"))
        except (http.client.HTTPException, KeyError, AttributeError, IndexError, RecursionError):
            raise Problem(502, "art_protocol") from None
        finally:
            c.close()

    def invoke(self, auth, session, body, progress, gate):
        require(body["model"] in MODELS and body["reasoning"]["effort"] in LEVELS)
        data = encode(dict(body, stream=True))
        require(len(data) <= LIMIT, 413, "input_too_large")
        c = self.connect(10)
        try:
            try:
                c.connect()
            except (OSError, http.client.HTTPException):
                raise Problem(503, "not_sent") from None
            c.sock.settimeout(900)
            gate(c.sock)
            c.request("POST", self.path("responses"), data, {"Authorization": auth, "session-id": session,
                      "Content-Type": "application/json", "Accept": "text/event-stream"})
            with c.getresponse() as r:
                if r.status != 200:
                    code = "gateway_" + str(r.status)
                    if r.status == 429:
                        exc = Problem(429, code)
                        retry = r.getheader("Retry-After", "")
                        exc.retry = max(1, int(retry)) if retry.isdigit() else 30
                        raise exc
                    raise Problem(r.status, code)
                return assemble(r, progress)
        finally:
            c.close()

