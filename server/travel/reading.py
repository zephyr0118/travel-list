"""Non-authoritative, local cross-reference for the selected travel documents."""
from collections import defaultdict
from datetime import date
import re

from .input import INJECTION, PRIVATE
from .localities import alias_key, public

# Only publish a document pointer and a small vocabulary. No verbatim
# paragraphs, links, order numbers, instructions, addresses or authors.
EXCLUDE = re.compile(r"订单|票号|房号|证件|身份证|电话|微信|本人住址|验证码|@|\d{7}")
DATE = re.compile(r"(?<!\d)(?:20\d\d(?:年|[-./])(?:1[0-2]|0?[1-9])(?:月|[-./])(?:3[01]|[12]\d|0?[1-9])日?"
                  r"|20\d\d年(?:1[0-2]|0?[1-9])月)(?!\d)")
ALIAS = re.compile(r"[\s（(，,]{0,6}(?:也叫|又名|别名|简称|通称|当地叫|原名)[是为：: ]*[“「]?([\w·]{3,32})")
# A bus suspension next to a museum says nothing about the museum's hours.
VENUE = re.compile(r"(?P<closed>闭馆|闭园|休馆|歇业|不开放|暂停开放|停止营业|暂停营业)"
                   r"|(?P<open>开放|正常营业|正常开馆)")
UNCERTAIN = re.compile(r"(?:不|未|没|没有|并非|取消|不再|不会|是否|能否|会不会|有没有)(?:正常|临时|暂时|对外)?\s*$")
TOPICS = (
    ("开放", re.compile(r"闭馆|闭园|休馆|歇业|开放|开馆|营业|关门|入园")),
    ("预约", re.compile(r"预约|门票|限流|订票|售罄")),
    ("交通", re.compile(r"地铁|公交|换乘|出租车|打车|巴士|轮渡|步行|航班|高铁|停运|班车")),
    ("餐饮", re.compile(r"茶楼|早餐|午餐|晚餐|饭店|小吃|招牌菜|早茶|美食|排队|点菜|餐厅")),
    ("摄影", re.compile(r"光线|逆光|顺光|拍照|摄影|机位|日落|日出")),
    ("时段", re.compile(r"清晨|中午|下午|午后|傍晚|晚上|周[一二三四五六日末]|上午|[0-9]{1,2}[:：][0-9]{2}")),
)


def _date_in(text):
    match = DATE.search(text)
    if match:
        parts = [int(v) for v in re.findall(r"\d+", match[0])]
        try:
            date(parts[0], parts[1], parts[2] if len(parts) == 3 else 1)
        except ValueError:
            return None
        return match[0]


def _signal(text):
    signals = {m.lastgroup for m in VENUE.finditer(text)
               if not UNCERTAIN.search(text[max(0, m.start()-10):m.start()])
               and not text[m.end():m.end()+8].lstrip().startswith(("吗", "么", "呢"))}
    return signals.pop() if len(signals) == 1 else None


def _display_refs(refs):
    """Keep the conflict visible, then one pointer per document before extras."""
    if len(refs) <= 12:
        return refs
    first, signals = {}, defaultdict(dict)
    for i, ref in enumerate(refs):
        first.setdefault(ref["n"], i)
        if "signal" in ref:
            signals[ref["signal"]].setdefault(ref["n"], i)
    pair = next(((a, b) for n, a in signals["open"].items()
                 for m, b in signals["closed"].items() if n != m), ())
    ranked = dict.fromkeys((*pair, *first.values(), *range(12)))
    return [refs[i] for i in sorted(list(ranked)[:12])]


def _paragraphs(notes, excerpt):
    docs = [(i, note.get("text") or "") for i, note in enumerate(notes, 1)]
    if excerpt:
        docs.append((0, excerpt))
    for n, text in docs:
        for paragraph, line in enumerate(text.splitlines(), 1):
            if not line or EXCLUDE.search(line) or INJECTION.search(line) or PRIVATE.search(line):
                continue
            # Each match must belong to the same sentence as the advice.
            for piece in re.split(r"[。！？；!?;]", line):
                if len(piece) >= 3:
                    yield n, paragraph, piece


def reading_index(plan, notes, excerpt=""):
    """Never modify a plan, select an entrance or override a firm reservation.
    Group only exact public subjects and explicit, unambiguous aliases."""
    if len(notes) + bool(excerpt) < 2:
        return []
    rows, owners = {}, defaultdict(set)
    for day in plan.get("days", []):
        for row in day["items"]:
            if (not row.get("id") or row.get("type") not in ("SIGHTSEEING", "FOOD", "ACTIVITY", "SHOPPING")
                    or not public(row.get("title"))):
                continue
            name = alias_key(row["title"])
            if len(name) >= 3:
                rows[row["id"]] = name
                owners[name].add(row["id"])
            if len(rows) >= 256:
                break
        if len(rows) >= 256:
            break
    if not rows:
        return []
    sources = list(_paragraphs(notes, excerpt))
    # The text preceding an alias must end with an exact scheduled subject.
    titles = set(rows.values())
    for _, _, text in sources:
        for m in ALIAS.finditer(text):
            if not public(m[1]) or len(owners) >= 512:
                continue
            alias = alias_key(m[1])
            prior = alias_key(text[max(0, m.start()-100):m.start()])
            if len(alias) < 3:
                continue
            for token in titles:
                if prior.endswith(token):
                    owners[alias].update(owners[token])
    terms = sorted(owners, key=lambda word: (-len(word), word))
    matcher = re.compile("|".join(map(re.escape, terms)))
    output, seen, counts = defaultdict(list), set(), defaultdict(int)
    for n, paragraph, text in sources:
        matches = {m[0] for m in matcher.finditer(alias_key(ALIAS.sub("", text)))}
        if not matches or any(len(owners[token]) != 1 for token in matches):
            continue
        ids = {next(iter(owners[token])) for token in matches}
        if len(ids) != 1:
            continue
        item = ids.pop()
        topics = [topic for topic, rule in TOPICS if rule.search(text)]
        date_in_text = _date_in(text)
        status = _signal(text)
        # A paragraph may describe several dates and aspects of the same visit.
        # Bound work per document and signal without losing a later correction.
        identity = (item, n, paragraph, tuple(topics), date_in_text, status)
        slot = (item, n, status)
        if identity in seen or counts[slot] >= 12:
            continue
        seen.add(identity)
        counts[slot] += 1
        entry = {"n": n, "paragraph": paragraph, "topics": topics or ["体验"]}
        if date_in_text:
            entry["date"] = date_in_text
        if status:
            entry["signal"] = status
        output[item].append(entry)
    index = []
    for item in rows:
        refs = output.get(item)
        if not refs:
            continue
        refs = _display_refs(refs)
        yes = {ref["n"] for ref in refs if ref.get("signal") == "open"}
        no = {ref["n"] for ref in refs if ref.get("signal") == "closed"}
        index.append({"id": item, "refs": refs, "conflict": bool(yes and no and len(yes | no) > 1)})
    return index[:96]
