"""Extra search names for public Wikidata places, not a source of new pins.

Use only labels from the same item as an existing unique public venue.
Raw snapshots and rejected names must stay outside the application.
"""
from collections import defaultdict
import json
import re
from unicodedata import normalize

from map_labels import label_issue

QUERIES = {
    "public_aliases.json": """SELECT DISTINCT ?site ?name WHERE {
 VALUES ?kind { wd:Q33506 wd:Q17431399 wd:Q570116 wd:Q22698 wd:Q9259 wd:Q5393308 wd:Q44613 }
 ?site wdt:P31 ?kind ; wdt:P17 wd:Q148 ; wdt:P625 ?point ; wdt:P131 ?parent .
 FILTER NOT EXISTS { VALUES ?excluded { wd:Q5 wd:Q3947 wd:Q11755880 } ?site wdt:P31 ?excluded . }
 ?site skos:altLabel ?name .
 FILTER(LANG(?name) IN ("zh","zh-hans","zh-hant","en"))
 FILTER(STRLEN(STR(?name)) >= 3 && STRLEN(STR(?name)) <= 58)
 FILTER(!REGEX(STR(?name), "(住宅|民居|宅邸|故居|公寓|私人|宿舍|[0-9]{5}|[@]|residen[ct]|private|apartment|house of)", "i"))
}""",
    "public_labels.json": """SELECT DISTINCT ?site ?name WHERE {
 { VALUES ?kind { wd:Q33506 wd:Q17431399 wd:Q570116 wd:Q22698 wd:Q9259 wd:Q5393308 wd:Q44613 }
   ?site wdt:P31 ?kind . }
 UNION
 { ?site wdt:P1435 wd:Q1188574 . }
 ?site wdt:P17 wd:Q148 ; wdt:P625 ?point ; wdt:P131 ?parent .
 FILTER NOT EXISTS { VALUES ?excluded { wd:Q5 wd:Q3947 wd:Q11755880 } ?site wdt:P31 ?excluded . }
 ?site rdfs:label ?name .
 FILTER(LANG(?name) IN ("zh","zh-hans","zh-hant"))
 FILTER(STRLEN(STR(?name)) >= 2 && STRLEN(STR(?name)) <= 50)
 FILTER(!REGEX(STR(?name), "(住所|住宅|民居|宅|故居|公寓|私人|宿舍|[0-9]{5}|[@]|邸|[别別]墅|民宅|居所|居住|私邸|公館|公馆|家族|家祠|[陵墓]|[庄莊]园|宅院|居委会|小[区區]|旧居|舊居|residen[ct]|private|apartment|house of)", "i"))
}""",
}

# Extra public labels are more constrained than ordinary published place names.
# No institutional branches, former sites, households or residential labels.
_EXCLUDE = re.compile(
    r"馆区|館區|新馆|新館|老馆|老館|旧馆|舊館|分[館馆店院]|分校|馆舍|校[区區]|"
    r"[东西南北東西]館$|[东西南北]馆$|[一二三四五六七八九十][館馆]|駅|站$|"
    r"旧址|舊址|原址|曾用|故居|住宅|宅|[舊旧]居|公寓|[別别]墅|住址|[個个]人|"
    r"私人|私邸|故里|公馆|公館|[家族]祠|宗祠|[陵墓]|屋|宿舍|居民|[小社][區区]|"
    r"家族|私立|牌坊|牌楼|牌樓|售票|入口|出口|游客|遊客|停车|停車|公交|地[铁鐵]|"
    r"仪式|遺物|文物保護單位|文物保护单位|遗物|商店|酒店|飯店|饭店|餐[厅廳]|"
    r"公路|步道|附[屬属]|附近|周[围圍]|文物群|建筑群|建築群|遗址群|遺址群|"
    r"[\d@]|(?i:\b(?:private|residence|house|apartments?|branch|ticket|entrance|station|hotel|former)\b)")
_ZH = re.compile("[一-龥·]{2,42}")
_EN = re.compile("[A-Za-z][A-Za-z' -]{5,56}[A-Za-z]")
_INSTITUTION = re.compile("(博物馆|博物院|美术馆|艺术馆|纪念馆|展览馆|图书馆|陈列馆|文化馆|科技馆|公园|寺|庙|祠|景区)$")
# Script pairs manually checked against Chinese labels on the same
# Wikidata items (CC0). Compare two attested names only. Do not create
# aliases by transliterating a query, or by guessing a venue suffix.
_PAIRS = (
    "亞亚個个倫伦偽伪內内剎刹劃划動动務务勝胜卻却嚴严國国園园圓圆圖图團团報报壇坛壽寿孫孙學学宮宫寶宝岡冈島岛嶺岭嶽岳"
    "帥帅師师庫库廟庙廣广廳厅彌弥悅悦慶庆應应懸悬戰战戲戏揚扬撫抚曇昙書书會会東东柵栅棲栖榮荣樂乐樓楼橋桥橫横欄栏"
    "涼凉滬沪滿满漢汉濕湿濟济濱滨無无燈灯爾尔牆墙現现瑪玛產产畫画當当監监盤盘穌稣窯窑紀纪紅红經经總总羅罗聖圣聶聂"
    "臨临興兴莊庄華华萊莱蓮莲薦荐薩萨蘇苏蘭兰處处術术規规親亲覺觉覽览觀观詔诏證证議议貢贡賈贾達达遺遗遼辽鄭郑釋释"
    "釣钓銀银鋒锋錢钱鎮镇鐘钟長长門门開开閣阁關关陳陈陽阳際际隸隶雲云靈灵靜静順顺須须領领頤颐頭头飛飞餘余館馆饒饶"
    "馬马髮发魚鱼鵬鹏鶴鹤麗丽黨党齊齐龍龙龕龛區区臺台鄉乡縣县風风遊游")
_NORMAL = str.maketrans(_PAIRS[::2], _PAIRS[1::2])


def key(name):
    return re.sub(r"[\s.·'’\-()]", "", normalize("NFKC", name).casefold().translate(_NORMAL))


def public(name):
    return bool(name and name == name.strip() and not _EXCLUDE.search(name)
                and not label_issue(name) and (_ZH.fullmatch(name) or _EN.fullmatch(name)))


def read_names(path):
    rows = defaultdict(set)
    for row in json.loads(path.read_text("utf8"))["results"]["bindings"]:
        ref = row.get("site", {}).get("value", "")
        value = row.get("name", {})
        if not re.fullmatch("https?://www[.]wikidata[.]org/entity/Q[1-9][0-9]*", ref):
            continue
        text = value.get("value", "")
        lang = value.get("xml:lang")
        if not public(text):
            continue
        if lang == "en" and not _EN.fullmatch(text):
            continue
        if lang not in ("zh", "zh-hans", "zh-hant", "en"):
            continue
        if lang != "en" and not _ZH.fullmatch(text):
            continue
        rows[ref.split("/")[-1]].add((lang, text))
    return rows


def variant(primary, candidate):
    # A title in another language may represent a different wing, period
    # or object. Only compare parallel Chinese forms character for character.
    return bool(len(primary) >= 3 and _ZH.fullmatch(primary) and _ZH.fullmatch(candidate)
                and primary.translate(_NORMAL) == candidate.translate(_NORMAL))


def tokens(text):
    return sorted(token for token in re.findall("[a-z]+", text.lower())
                  if token not in ("the", "of", "in", "at", "and"))


def alternate(primary, candidate, kind, town, area, originals):
    if _EN.fullmatch(candidate):
        words = tokens(candidate)
        generic = {"museum", "gallery", "park", "temple", "church", "monastery", "national", "town", "city"}
        return (key(candidate) not in {key(label) for label in originals} and len(words) >= 2
                and any(len(word) >= 4 and word not in generic for word in words)
                and any(_EN.fullmatch(label) and words == tokens(label) for label in originals))
    if not _ZH.fullmatch(primary) or not _ZH.fullmatch(candidate):
        return False
    p, n = key(primary), key(candidate)
    suffix = _INSTITUTION.search(n)
    if not suffix or len(n) < 3 or n == p:
        return False
    # A published alias can carry the venue noun. Never infer a tower,
    # monument, independent section or branch from the parent attraction.
    if n.startswith(p):
        permitted = {
            "temple": {"寺", "庙"}, "museum": {"博物馆", "博物院", "美术馆", "纪念馆"},
            "park": {"公园"}, "heritage": {"寺", "庙", "祠"},
        }
        return not _INSTITUTION.search(p) and n[len(p):] in permitted.get(kind, set())
    if not p.endswith(suffix[0]):
        return False
    prefixes = set()
    for value in (town, area):
        name = key(value)
        prefixes.add(name)
        if name.endswith(("市", "县", "区")):
            prefixes.add(name[:-1])
    # A label may add an accurate administrative scope. It cannot widen
    # the scope of the primary name by removing or replacing a district.
    return n.endswith(p) and n[:-len(p)] in prefixes and len(p)-len(suffix[0]) >= 2


def enrich(groups, cache):
    labels = read_names(cache / "public_labels.json")
    alternatives = read_names(cache / "public_aliases.json")
    names = defaultdict(set)
    additions = defaultdict(set)
    by_id = {}
    for (area, town), lines in groups.items():
        for row in lines:
            fields = row.split("\t")
            name, ref, kind = fields[0], fields[3], fields[4]
            if ref != fields[5] or ref in by_id:
                raise ValueError("Additional labels require unique matching Wikidata IDs")
            by_id[ref] = area, town, fields
            existing = {name, *fields[7].split("|")} - {""}
            for word in existing:
                names[(key(town), key(word))].add(ref)
            approved = labels.get(ref, set())
            if not public(name) or ("zh", name) not in approved:
                continue
            proposed = {x for lang, x in approved if lang in ("zh-hans", "zh-hant") and variant(name, x)}
            proposed.update(x for _, x in alternatives.get(ref, set())
                            if alternate(name, x, kind, town, area, existing))
            for candidate in proposed - existing:
                word = key(candidate)
                if word in {key(area), key(town)}:
                    continue
                names[(key(town), word)].add(ref)
                additions[ref].add(candidate)
    changed = defaultdict(set)
    for ref, (area, town, fields) in by_id.items():
        eligible = {x for x in additions[ref] if len(names[(key(town), key(x))]) == 1}
        if eligible:
            previous = set(fields[7].split("|")) - {""}
            fields[7] = "|".join(sorted(previous | eligible))
        changed[(area, town)].add("\t".join(fields))
    return changed
