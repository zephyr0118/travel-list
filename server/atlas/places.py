"""Conservative public-entity matching. No raw query is stored or sent remotely."""
from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass
import re
import sqlite3

from .common import CODE, OSM, OSM_DATE, coords, key, locality, metres, public_label, reference
from .guides import (BUILDING_DESTINATIONS, DOORS, ENTITY, HOTEL_MEALS, OPERATORS,
                     REVIEWED, STREET_CORNERS, TEXT_LOCATIONS)
from .international import city_alias
from .europe import LOCAL_NAMES, sign
from .kansai import reviewed_label
from .reviewed import AREA_LABELS, STATION_COMPLEX, STREET_BRANCH
from .waypoints import BINDINGS, KIX_TOWN, KIX_T2, as_row

_RAIL = {"station", "train_station", "halt"}
_TERMINALS = _RAIL | {"metro", "ferry_terminal", "terminal", "aerodrome", "pier", "bus_station",
                      "border_terminal", "cable_station", "tram_stop"}
_EAT = {"restaurant", "cafe", "food_court", "ice_cream", "bakery", "pastry", "marketplace"}
_STAY = {"hostel", "hotel", "guest_house", "camp_site", "resort"}
_SHOP = {"mall", "books", "marketplace", "department_store", "gift"}
_AREA = {"park", "garden", "quarter", "village", "hamlet", "town", "suburb", "neighbourhood", "bay", "islet",
         "island", "lake", "river", "water_park", "theme_park", "nature_reserve", "protected_area", "national_park"}
_LOCAL_AREAS = {"suburb", "town", "neighbourhood", "quarter", "hamlet", "village"}
_PREFECTURES = {"甘孜州": "甘孜藏族自治州", "甘孜": "甘孜藏族自治州",
                "陵水": "陵水黎族自治县", "陵水县": "陵水黎族自治县",
                "昌江": "昌江黎族自治县", "保亭": "保亭黎族苗族自治县", "乐东": "乐东黎族自治县",
                "阿坝州": "阿坝藏族羌族自治州", "阿坝": "阿坝藏族羌族自治州",
                "西双版纳": "西双版纳傣族自治州", "大理州": "大理白族自治州", "恩施州": "恩施土家族苗族自治州"}
_LANDMARKS = {"attraction", "viewpoint", "heritage", "site", "temple", "shrine", "place_of_worship", "monument",
              "memorial", "castle", "garden", "park", "island", "nature_reserve", "museum", "tower", "ruins"}
_ACCESS = {"entrance", "exit", "ticket", "visitor", "subway_entrance", "parking", "gate", "pickup"}
_KIND = {
    "RAIL": _RAIL, "TRAIN": _RAIL, "高铁": _RAIL, "火车": _RAIL,
    "AIR": {"terminal", "aerodrome"}, "FLIGHT": {"terminal", "aerodrome"},
    "METRO": {"metro"}, "地铁": {"metro"}, "BUS": {"bus_stop", "bus_station"},
    "BUS_TERMINAL": {"bus_station"}, "BUS_STOP": {"bus_stop"},
    "FERRY": {"ferry_terminal", "pier"}, "TRANSIT": _TERMINALS, "TRANSPORT": _TERMINALS,
    "HOTEL": _STAY, "住宿": _STAY, "FOOD": _EAT, "餐饮": _EAT, "SHOPPING": _SHOP,
    "ENTRANCE": {"entrance", "subway_entrance"}, "EXIT": {"exit"}, "PARKING": {"parking"},
    "TICKET": {"ticket"}, "VISITOR": {"visitor"}, "PICKUP": {"pickup"},
}
_GENERIC = set("公园 车站 酒店 机场 火车站 高铁站 客栈 老城 古城 古镇 旧城 自由活动 休息 自由时间 早餐 午餐 晚餐 夜宵 美食 小吃 餐厅 餐馆 民宿 景点 商场 广场 地铁站 博物馆 美术馆 图书馆 学校 酒吧 接驳 打车 市中心 景区 附近 住宿 入口 出口 东门 西门 南门 北门 主入口 游客中心 游客服务中心 售票处 动车站 登机口 检票口 机场大巴 火车 高铁 航班 交通 hotel restaurant cafe museum airport station park".split())
_UNAVAILABLE = re.compile(r"待建|预留站|停业|已停运|已关闭|在建|未开放|未开通|已拆除|废弃|建设中|筹建")
_NUMBERED_GATE = re.compile(r"\d{1,2}号门$")
_GATE = re.compile(r"入口|出口|东门|西门|南门|北门|门点|检票|游客中心|售票|停车场|进站口|出站口|\d{1,2}号门$")
_BRANCH = re.compile(r"(?:[东西南北本主新老中总分][分]?馆|校区|院区|旗舰店|总店|分店|[道路街巷]店|航站楼|站房|t\d{1,2})$")
_TERMINAL = re.compile(r"t\d{1,2}$")
_REVIEW = {"SIGHTSEEING", "ACTIVITY", "景点"}
# Exact public aliases, constrained by locality. The selected record must still be in the source index.
_ALIAS = {
    ("苏州", "苏博西馆"): "苏州博物馆西馆", ("苏州", "苏博本馆"): "苏州博物馆",
    ("苏州", "苏州博物馆本馆"): "苏州博物馆", ("南京", "南博"): "南京博物院",
    ("南京", "南博本馆"): "南京博物院", ("北京", "故宫午门"): "午门",
    ("北京", "故宫博物院午门"): "午门", ("北京", "故宫神武门"): "神武门",
    ("北京", "故宫博物院神武门"): "神武门", ("泉州", "大开元寺"): "泉州开元寺",
    ("泉州", "关岳庙"): "通淮关岳庙", ("泉州", "蟳埔村"): "蟳埔",
    ("太原", "晋祠博物馆"): "晋祠", ("太原", "永祚寺"): "双塔寺",
    ("太原", "永祚寺双塔寺"): "双塔寺", ("福州", "林觉民故居"): "冰心故居/林觉民故居",
    ("福州", "乌山历史风貌区"): "乌山风景区", ("福州", "于山风景名胜公园"): "于山风景区",
    ("福州", "三坊七巷南后街"): "南后街", ("厦门", "鼓浪屿三丘田码头"): "三丘田码头",
    ("厦门", "鼓浪屿历史国际社区"): "鼓浪屿",
    ("厦门", "中山路步行街"): "中山路", ("南京", "老门东"): "老门东历史文化街区",
    ("南京", "夫子庙"): "南京夫子庙", ("北京", "王府井"): "王府井大街",
    ("北京", "首都机场"): "北京首都国际机场", ("北京", "大兴机场"): "北京大兴国际机场",
    ("香港", "维港"): "维多利亚港",
    ("澳门", "玫瑰堂"): "玫瑰圣母堂",
    ("澳门", "龙环葡韵"): "龙环葡韵住宅式博物馆",
    ("厦门", "艺术西区"): "沙坡尾艺术西区",
    ("万宁", "巴厘村"): "巴厘村景区", ("稻城", "亚丁风景区"): "稻城亚丁景区",
    ("小金", "猫鼻梁"): "猫鼻梁观景台",
    ("台北", "台北站"): "台北车站", ("高雄", "高雄站"): "高雄车站",
    ("大阪", "近铁大阪难波站"): "大阪难波站",
    ("三亚", "鹿回头风景区"): "鹿回头公园", ("武夷山", "武夷山风景区"): "武夷山风景名胜区",
    ("南平", "武夷山风景区"): "武夷山风景名胜区",
    ("北京", "天坛"): "天坛公园",
}
_PREFIX = re.compile(r"^(?:到达|抵达|返回|前往|参观|游览|入住|退房|游玩|入住酒店)\s*")
_SUFFIX = re.compile(r"(?:出发|抵达|到达|候车|检票|进站|入住|退房|寄存行李|取行李)$")
_SIGHT_SUFFIX = re.compile(r"(?:历史文化街区|风景名胜区|旅游风景区|旅游景区|风景区|景区)$")


def role(kind, name):
    if kind in _ACCESS:
        return {"subway_entrance": "ENTRANCE"}.get(kind, kind.upper())
    if kind in _TERMINALS or kind == "bus_stop":
        return "STATION"
    if kind == "peak":
        return "PEAK"
    if kind in {"street", "walkway"} or name.endswith(("步行街", "老街")):
        return "STREET"
    if kind in _AREA or kind in {"cableway", "beach_resort"} or name.endswith(
            ("景区", "历史文化街区", "名胜区", "山脉")) or name in {"玄武湖", "三亚湾", "亚龙湾"}:
        return "AREA"
    if kind in _EAT | _STAY | _SHOP or _BRANCH.search(key(name)):
        return "BRANCH"
    return "SUBJECT"


def point(row) -> dict:
    name, ident, category = row["name"], row["id"], row["kind"]
    # Distinct named buildings, not a verified main entrance or store number.
    if ident in {"n11478792345", "n3126479345"} and name == "中华城":
        name += "（北侧楼宇）" if ident == "n3126479345" else "（南侧楼宇）"
    parent = row["parent"]
    if parent and not name.startswith(parent):
        name = parent + " · " + name
    if category in _RAIL | {"metro"} and not name.endswith(("站", "駅")) and re.fullmatch(r"[\u4e00-\u9fff]{2,12}", name):
        name += "站"
    source, url = reference(ident)
    result = dict(id=ident, name=name, city=row["city"], district=row["district"], kind=category,
                  lat=row["y"] / 1e6, lon=row["x"] / 1e6, crs="WGS84",
                  role=role(category, name), source=source, url=url)
    if source == OSM:
        result["snapshotAt"] = OSM_DATE
    if row["city"] in LOCAL_NAMES:
        result["localCity"] = LOCAL_NAMES[row["city"]]
    if ident == "w435797919":
        result["wheelchair"] = "yes"
    if ident in {"n1805052016", "n1805052272"}:
        result["wheelchair"] = "limited"
    if ident in {"n5312707122", "n5313865123"} and category == "metro" and name == "Sants Estació":
        line, rel = ("L3", "r7646611") if ident == "n5312707122" else ("L5", "r7646625")
        result.update(name=name+" · "+line, line=line, lineSourceUrl=reference(rel)[1],
                      operator="Transports Metropolitans de Barcelona",
                      reason="请按 "+line+" 线及乘车方向核对站内标识，铁路站厅与地铁站台位置不同")
        if line == "L5":
            result.update(guideUrl="https://noticies.tmb.cat/transport/"
                          "nou-ascensor-sants-estacio-millorar-lacces-linia-5-de-metro",
                          reason="L5 地铁站厅与铁路主厅有电梯衔接，需另核当日设施状态和站内换乘时间")
    if ident == "r9436735":
        result.update(role="AREA", reason="机场范围标记，须按航班确认航站楼后前往")
    if category == "border_terminal":
        result.update(reason="仅确认此侧旅检楼，进出境楼层、候车区和通关安排须另核")
    if ident == "w581117553":
        result.update(reason="香港侧公共运输交汇处，未确定巴士站台。须按指引办理通关")
    if ident == "r6970394":
        result.update(reason="皇后像广场南区，按公共步行入口衔接，活动管制需另核")
    if ident in {"n2991175178", "n4857589318", "n6853986575", "n6853986578"}:
        result.update(pedestrianOnly=True)
    if ident in {"w41707454", "n6587699060", "w502324061"}:
        result["name"] = {"w41707454": "港鐵元朗站", "n6587699060": "輕鐵元朗站",
                          "w502324061": "元朗站（北）公共運輸交匯處"}[ident]
    if ident == "r19414193":
        result.update(role="AREA", reason="以少林寺常住院作游览区域参考，入园、停车和游客中心位置需另核")
    if ident == "w181147410":
        result.update(role="AREA", reason="塔林保护区范围标记，请按开放线路参观，未定位到出入口")
    if ident == "w1466372698":
        result.update(role="STREET", pedestrianOnly=True, reason="北京路步行街路段，未指定具体门店")
    if ident == "n4848404944":
        result.update(pedestrianOnly=True, reason="冬季码头的岛侧位置，须按当日公告核对实际离岛码头",
                      pierUrl=reference("w492872817")[1])
    if ident == "n5683003447":
        result.update(reason="大陆侧游客登船点，需核对当日班次和岛上返程码头",
                      ferryUrl=reference("w596628069")[1])
    if category == "walkway":
        result.update(pedestrianOnly=True, reason="以公开步行街段上的位置为参考，未指定门牌号")
    if ident == "w297888106":
        result.update(reason="仅定位到伏见稻荷的裏参道（神幸道）步行街段，未指定餐厅或神社入口",
                      guideUrl="https://inari.jp/trip/map02/")
    # A Barcelona subway record carries the QID of the mainline terminus.
    if row["q"] and (ident, row["q"]) != ("n5312707122", "Q800453"):
        result["entity"] = row["q"]
    if ident in ENTITY:
        result.update(sourceEntity=row["q"], entity=ENTITY[ident], entityReviewed=REVIEWED)
    if row["parent_id"]:
        result["parentId"] = row["parent_id"]
    if ident in OPERATORS:
        result.update(operator=OPERATORS[ident][0], guideUrl=OPERATORS[ident][1])
    return result


def by_id(db, ident: str):
    if not isinstance(ident, str) or not CODE.fullmatch(ident):
        return None
    return db.execute("select * from poi where id=? order by n limit 1", (ident,)).fetchone() or as_row(ident)


def _entity(db, known):
    """A co-located label can supply a missing QID, never the coordinate.

    Keep brands, branches, transport subtypes and gates separate. Reject
    multiple QID results even when all of them are nearby.
    """
    if (known.get("entity") or known.get("parentId") or known["role"] == "BRANCH" or
            known["kind"] not in (_LANDMARKS | _RAIL | {"tower", "fort", "bridge"})):
        return known
    matches = set()
    rows = db.execute("""select poi.* from term join poi on term.row_num=poi.n
                         where term.name=? and poi.q!='' limit 128""", (key(known["name"]),))
    for row in rows:
        other = point(row)
        if ((known["kind"] in _RAIL) != (other["kind"] in _RAIL) or other["role"] == "BRANCH" or
                other["kind"] not in (_LANDMARKS | _RAIL | {"tower", "fort", "bridge"}) or
                locality(other["city"]) != locality(known["city"]) or
                key(other["name"]) != key(known["name"]) or key(other["name"]) in _GENERIC or
                metres(coords(other), coords(known)) > 90):
            continue
        matches.add(other["entity"])
    if len(matches) == 1:
        return dict(known, entity=next(iter(matches)), entityEvidence="same_city_name_and_location")
    return known


def canonical(db, supplied):
    """Only canonical points may key shared storage or authorise a public network request."""
    xy = coords(supplied)
    if not xy:
        return None
    ident = supplied.get("id", "")
    if not isinstance(ident, str) or not CODE.fullmatch(ident):
        return None
    for row in db.execute("select * from poi where id=? order by n limit 8", (ident,)):
        known = point(row)
        if metres(xy, coords(known)) <= 2:
            return dict(_entity(db, known), confidence="high")
    item = as_row(ident)
    if item:
        known = point(item)
        if metres(xy, coords(known)) <= 2:
            return dict(known, confidence="high")
    return None


def reviewed_walkway(db, supplied):
    """A reviewed pedestrian street may have a longer label in a saved plan.

    Match only an explicit city/name binding, not names inferred from a
    restaurant, another street in the same district or a landmark nearby.
    Never silently replace the saved provider point with these coordinates.
    """
    if (not isinstance(supplied, dict) or supplied.get("confidence") != "high" or
            supplied.get("crs") != "WGS84" or not coords(supplied) or
            supplied.get("kind") != "street" or supplied.get("role") != "STREET" or
            supplied.get("precision") != "street" or not re.fullmatch(r"ext_[a-f0-9]{24}",str(supplied.get("id"))) or
            not all(isinstance(supplied.get(k),str) and supplied[k] for k in ("city","district","name"))):
        return
    city, district = locality(supplied["city"]), locality(supplied["district"])
    ident = BINDINGS.get((city, key(supplied["name"])))
    feature = as_row(ident) if ident else None
    if (not feature or feature["kind"] != "walkway" or locality(feature["city"]) != city or
            not district or locality(feature["district"]) != district):
        return
    current = canonical(db, point(feature))
    if (current and current["kind"] == "walkway" and current.get("pedestrianOnly") and
            metres(coords(current),coords(supplied)) <= 200):
        return current


def access(db, ident, *, known=None):
    if not CODE.fullmatch(ident):
        return []
    rows = db.execute("select * from poi where parent_id=? and parent_id!='' order by n limit 48", (ident,))
    points = [dict(point(row), confidence="high") for row in rows if row["kind"] in _ACCESS]
    if known and 40.45 <= known["lat"] <= 45.05 and .1 <= known["lon"] <= 4.95:
        from .eu_access import access as eu_access
        points.extend(eu_access(db, known))
    if ident=="w103295076":
        # OSM entrance=yes and the named public gate on Citang Street.
        # A street-side approach only, never a guarantee of outward access.
        for pin in points:
            if (pin["id"]=="n1192818263" and pin["name"]=="人民公园 · 北大门"
                    and pin["role"]=="ENTRANCE" and pin.get("parentId")==ident):
                pin.update(precision="gate_side", pedestrianOnly=True,
                           guideUrl="https://ditu.amap.com/place/B001C7YKYG",
                           reason="按北大门临街侧估算，未核实当天开放和通行方向，出园请服从现场指示。")
    if ident=="w852229507":
        # The two pedestrian access ends belong to connected footways
        # 852229507 / 1054588394 / 852229510. They are not train entrances.
        for node,y,x,side in (("n9663212548",35.7125951,139.8003128,"浅草"),
                              ("n7949448596",35.7116979,139.8021871,"墨田")):
            points.append(dict(id=node, name="すみだリバーウォーク · "+side+"侧步道口", parentId=ident,
                               lat=y,lon=x,city="東京",district="",role="GATE",kind="entrance",crs="WGS84",
                               source=OSM,url=reference(node)[1],confidence="high",snapshotAt=OSM_DATE,
                               pedestrianOnly=True,precision="walkway_end",
                               guideUrl="https://www.tokyo-mizumachi.jp/access/"))
    if ident in DOORS:
        for marker, direction in DOORS[ident]:
            row = by_id(db, marker)
            if row:
                points.append(dict(point(row), confidence="high", parentId=ident, role=direction,
                                   directionSourceUrl=OPERATORS[ident][1], reviewed=REVIEWED))
    if ident.startswith("w") and not any(p["role"] in {"ENTRANCE", "EXIT", "GATE"} for p in points):
        from .entries import access as additional
        points.extend(additional(db, ident))
    order = ["ENTRANCE", "EXIT", "GATE", "VISITOR", "TICKET", "PICKUP", "PARKING"]
    return sorted(points, key=lambda p: (order.index(p["role"]), p.get("wheelchair") != "yes", p["id"]))[:12]


def _forms(label, city, district):
    """A platform prefix changes identity. Do not turn 南京南站 into 南站."""
    forms = {label: 0}
    if label.endswith("火车站") and len(label) > 3:
        forms[label[:-3] + "站"] = 4
    if label.endswith("高铁站") and len(label) > 3:
        forms[label[:-3] + "站"] = 5
    if label.endswith("地铁站") and len(label) > 3:
        forms[label[:-3]] = 4
        forms[label[:-3] + "站"] = 4
    if label.endswith("站") or _TERMINAL.search(label):
        return forms
    for area in (city, district):
        if len(area) < 2:
            continue
        if label.startswith(area):
            shorter = re.sub(r"^[市区县]", "", label[len(area):])
            if len(shorter) >= 2 and shorter not in _GENERIC:
                forms[shorter] = 8
        else:
            forms[area + label] = 5
            forms[area + "市" + label] = 5
    shorter = _SIGHT_SUFFIX.sub("", label)
    if shorter != label and len(shorter) >= 3 and shorter not in _GENERIC:
        forms[shorter] = 15
    return forms


def _kind_ok(kind, label, row):
    current = row["kind"]
    if _NUMBERED_GATE.search(label) and kind in _REVIEW | {"", "ATTRACTION"}:
        return current in {"gate", "entrance", "city_gate", "cave_entrance"}
    if current in _ACCESS and not (_GATE.search(label) or kind in _KIND and current in _KIND[kind]):
        return False
    if current in {"bus_stop", "bus_station", "metro", "subway_entrance"} and not (
            kind in {"公交", "BUS", "BUS_TERMINAL", "BUS_STOP", "METRO", "地铁", "ENTRANCE"} or
            any(x in label for x in ("公交", "地铁", "汽车站", "客运站", "换乘"))):
        return False
    if label.endswith("地铁站"):
        return current == "metro"
    if ((current in {"street", "walkway"} or row["id"] == "w1466372698" or
            current == "attraction" and row["name"].endswith(("步行街", "老街"))) and
            kind in {"SHOPPING", "FOOD"} and label.endswith(("街", "路", "巷", "市集", "夜市", "横丁", "坂"))):
        return True
    if kind in _KIND:
        return current in _KIND[kind]
    if current in _RAIL and not label.endswith(("站", "駅", "station", "역")):
        return False
    if kind in _REVIEW and current in _TERMINALS | _STAY | _EAT:
        return False
    if not kind and label.endswith("站") and current not in _TERMINALS:
        return False
    return True


def _bound_kind(kind, label, row):
    if row["id"] == "w297888106" and kind in {"FOOD", "SHOPPING", "餐饮"}:
        return True
    if _kind_ok(kind, label, row):
        return True
    if not kind and row["id"] in {"n2158044594", "n448465221"}:
        return True
    if kind not in {"", "TRANSIT", "TRANSPORT"}:
        return False
    current = row["kind"]
    if current == "metro":
        return label.endswith("站") or row["id"] == "n5314028227"
    if current == "bus_stop":
        return row["id"] in {"n1668597282", "n1668597235"}
    if current == "bus_station":
        return label.endswith(("巴士总站", "公交总站", "客运总站", "汽车总站", "客车总站")) or (
            row["id"] in {"w581117553", "w502324061"} and label.endswith((key("交匯處"), "交汇处")))
    return current in _RAIL and not kind and row["id"] in {"n6631008279", "n280487841"}


def _station_conflict(db, station, label, kind, town, region):
    """Do not confuse a mainline station with a same-name metro far away."""
    if (kind not in {"", "TRANSIT", "TRANSPORT"} or station["kind"] not in _RAIL or not town or
            label.endswith(("火车站", "高铁站", "动车站", "铁路站", "车站"))):
        return []
    stem = label.removesuffix("站")
    if len(stem) < 2 or key(station["name"]).removesuffix("站") != stem:
        return []
    alternatives = {}
    for term in (stem, stem+"站"):
        for row in _query(db, term, False):
            if (row["kind"] != "metro" or row["score"] < 90 or
                    locality(row["city"]) != locality(station["city"]) or
                    region and locality(row["district"]) != region or
                    _UNAVAILABLE.search(row["name"]) or
                    key(row["name"]).removesuffix("站") != stem):
                continue
            candidate = point(row)
            if metres(coords(station), coords(candidate)) > 700:
                alternatives[candidate["id"]] = candidate
    return list(alternatives.values())[:4]


def _station_alias(label, display, city, indexed=False):
    # An obsolete short station alias must not silently redirect passengers
    # from a city station to its North, South, East or West namesake.
    request = re.sub(r"(?:高铁|火车|动车)站$", "站", label)
    primary = key(display)
    if indexed and request.endswith("站") and any(
            request == prefix+primary for prefix in ("近铁", "南海", "京阪", "阪急", "阪神", "西铁", "小田急", "东武")):
        return True
    if re.fullmatch(r"[\u3400-\u9fff]+站", request) and re.fullmatch(r"[\u3400-\u9fff]+站", primary):
        return (primary == request or (city and primary == city+request) or
                (city and request == city+primary))
    return True


def _query(db, form, prefix):
    if prefix:
        return db.execute("""select poi.*, 63 as score from term join poi on poi.n=term.row_num
                             where term.name>=? and term.name<? limit 301""", (form, form + "\U0010ffff"))
    return db.execute("""select poi.*, term.score from term join poi on poi.n=term.row_num
                         where term.name=? limit 3001""", (form,))


def scoped_hall(db, site, feature, district=""):
    """Resolve a physical worship hall via an indexed name inside a verified site.

    An ordinary city lookup cannot tell homonymous halls apart. Only allow an
    exact stored name/alias and a separate building within the immediate site.
    Never derive a point from the parent, an itinerary anchor or a train stop.
    """
    missing = _out("missing", "未确认独立殿堂位置", code="not_found")
    label = key(feature)
    if not label.endswith(("殿", "堂")) or not public_label(feature):
        return missing
    root = by_id(db, site)
    worship = {"temple", "shrine", "place_of_worship"}
    if not root or root["kind"] not in worship or _UNAVAILABLE.search(root["name"]):
        return missing
    parent = point(root)
    city = city_alias(locality(parent["city"]))
    ids = {site}
    districts = {locality(d) for d in (district, root["district"]) if d}
    # A Wikidata parent may lack the district supplied by its OSM counterpart.
    # Restrict the join to the same public entity in this immediate vicinity.
    if root["q"]:
        peers = db.execute("SELECT * FROM poi WHERE q=? AND q!='' LIMIT 12", (root["q"],))
        for row in peers:
            if (row["kind"] in worship and city_alias(locality(row["city"])) == city and
                    metres(coords(parent), coords(point(row))) <= 350):
                ids.add(row["id"])
                if row["district"]:
                    districts.add(locality(row["district"]))
    if not city or len(districts) > 1:
        return missing
    matches = {}
    for i, row in enumerate(_query(db, label, False)):
        if i == 3000:
            return missing
        if (row["score"] < 96 or row["id"] in ids or row["kind"] not in worship | {"building"}
                or not row["id"].startswith(("w", "r")) or _UNAVAILABLE.search(row["name"])
                or not key(row["name"]).endswith(("堂", "殿"))
                or city_alias(locality(row["city"])) != city
                or (districts and locality(row["district"]) not in districts)
                or (row["parent_id"] and row["parent_id"] not in ids)):
            continue
        p = point(row)
        distance = metres(coords(parent), coords(p))
        if distance <= 100 and (row["parent_id"] or distance > 1):
            matches[p["id"]] = dict(p, aliases=[feature], siteId=site)
    if len(matches)!=1:
        return missing
    return _out("matched", "按景点范围和公开名称核对殿堂建筑，入口请按现场指引确认",
                list(matches.values()), code="named_hall")


@dataclass
class Match:
    data: dict
    score: int
    distance: float


def _duplicates(a, b):
    if a["id"] == b["id"]:
        return True
    if locality(a["city"]) != locality(b["city"]):
        return False
    if a["kind"] in _ACCESS or b["kind"] in _ACCESS:
        return False
    distance = metres(coords(a), coords(b))
    if ({a["id"], b["id"]} <= {"Q34895580", "Q133650", "w366464114"}
            and key(a["name"]) == key(b["name"]) == "北海公园" and distance < 350):
        return True
    same_entity = a.get("entity") and a.get("entity") == b.get("entity")
    if (distance < 20 and {a["kind"], b["kind"]} <= {"artwork", "attraction", "monument"} and
            key(a["name"].split()[0]) == key(b["name"].split()[0])):
        return True
    if a["role"] == "BRANCH" or b["role"] == "BRANCH":
        return bool(same_entity and distance < 45 and key(a["name"]) == key(b["name"]))
    if a["kind"] in _RAIL and b["kind"] in _RAIL:
        if a["id"] in STATION_COMPLEX and STATION_COMPLEX[a["id"]] == STATION_COMPLEX.get(b["id"]):
            return True
        if same_entity and distance <= 25 and a["district"] == b["district"]:
            # A platform point and its station footprint may carry different
            # translations. Require the local sign as well as the same QID.
            signs = [key(p["name"].split()[0]).removesuffix("站") for p in (a,b)]
            if signs[0] == signs[1] and len(signs[0]) >= 2 and signs[0] not in _GENERIC:
                return True
        return key(a["name"]) == key(b["name"]) and distance < 350
    if a["kind"] == b["kind"] == "aerodrome" and distance < 3500:
        # A bilingual airport label can also occur as a Chinese-only GeoNames
        # point. Require the entire Chinese name including 国际机场.
        names = [key(p["name"]) for p in (a,b)]
        chinese = [re.fullmatch(r"([\u3400-\u9fff]{2,}机场)(?:[a-z]+)?", v) for v in names]
        same = names[0] == names[1] or (all(chinese) and chinese[0][1] == chinese[1][1])
        return same and any(p["id"].startswith("g") for p in (a, b))
    if a["kind"] == b["kind"] and a["kind"] in {"street", "walkway"}:
        return (a["district"] == b["district"] or same_entity) and distance < 2400 and key(a["name"]) == key(b["name"])
    if (a["kind"] == b["kind"] == "bridge" and distance < 50 and a["district"] == b["district"] and
            key(a["name"]) == key(b["name"])):
        return True
    if same_entity and "AREA" in (a["role"], b["role"]) and distance < 25_000:
        return True
    if (key(a["name"]) == key(b["name"]) and distance < 1150 and
            any(x["kind"] in _LOCAL_AREAS and y["kind"] in _LANDMARKS | {"street"}
                for x, y in ((a,b), (b,a)))):
        return True
    if (a["district"] == b["district"] and key(a["name"]) == key(b["name"]) and
            {a["kind"], b["kind"]} == {"street", "attraction"} and distance < 1600):
        return True
    if (a["role"] == b["role"] == "AREA" and key(a["name"]) == key(b["name"]) and
            "bay" in (a["kind"], b["kind"]) and distance < 3500):
        return True
    if same_entity and distance < (2200 if a["kind"] in _LANDMARKS else 700):
        return True
    if a["district"] == b["district"] and a["kind"] in _LANDMARKS and b["kind"] in _LANDMARKS:
        if key(a["name"]) == key(b["name"]) and (
                distance < 240 or (distance < 1600 and a["kind"] == b["kind"] and
                                    any(x.get("entity") and x["id"].startswith(("w", "r")) and
                                        y["id"].startswith("n") and not y.get("entity")
                                        for x, y in ((a, b), (b, a))))):
            return True
    if (a["kind"] == b["kind"] == "peak" and distance < 1000 and
            key(a["name"]) == key(b["name"]) and any(p["id"].startswith("g") for p in (a, b))):
        return True
    # Independent sources sometimes map the building and collection separately.
    return (distance < 240 and key(a["name"]) == key(b["name"]) and
            not (a["kind"] in _TERMINALS or b["kind"] in _TERMINALS) and
            (a["id"][0] in "Qg" or b["id"][0] in "Qg"))


def _out(status, reason, points=(), *, code, doors=()):
    matched = status == "matched"
    return {"status": status, "code": code, "point": dict(points[0], confidence="high") if matched else None,
            "candidates": list(points[:5]) if not matched else [],
            "access": list(doors), "reason": reason,
            "source": points[0]["source"] if points else "公共地名索引"}


def _stop_suggestions(db, town, region, label):
    """A street or gate and a bus stop may share a name. Preserve both meanings."""
    options = []
    for row in _query(db, label, False):
        if (row["kind"] not in {"bus_stop", "metro", "bus_station"} or row["score"] < 90 or
                locality(row["city"]) != town or region and locality(row["district"]) != region or
                _UNAVAILABLE.search(row["name"]) or key(row["name"]) != label):
            continue
        candidate = point(row)
        if not any(_duplicates(candidate, existing) for existing in options):
            options.append(candidate)
        if len(options) == 5:
            break
    return options


def lookup(db: sqlite3.Connection, name, city="", *, near=None, kind="", district=""):
    if (isinstance(name, str) and len(name) <= 96 and "|" in name and
            isinstance(kind, str) and kind.upper() in {"", "TRANSIT", "TRANSPORT", "METRO", "RAIL"} and
            public_label(city) and city_alias(locality(city)) in LOCAL_NAMES):
        name = sign(name)
    if isinstance(name, str) and len(name) < 30 and key(name) in {
            "台北101/世贸站", "捷运台北101/世贸站", "台北101/世贸"}:
        name = "台北101世贸站"
    if not public_label(name) or any(v and not public_label(v) for v in (city, district)):
        return _out("missing", "仅查询公开地名，未使用私人地址或备注", code="invalid_label")
    label = key(_SUFFIX.sub("", _PREFIX.sub("", name.strip())))
    town, region = city_alias(locality(city or "")), locality(district or "")
    if town in {"新北市淡水", "新北淡水", "淡水"} and not region:
        town, region = "新北", "淡水"
    if town in {"新北市瑞芳", "新北瑞芳"} and not region:
        town, region = "新北", "瑞芳"
    if key(city or "") in _PREFECTURES:
        town = locality(_PREFECTURES[key(city)])
    if not isinstance(kind, str) or len(kind) > 48:
        return _out("missing", "地点类型无效", code="invalid_kind")
    kind = kind.upper().strip()
    if (town in {"台北", "新北", "桃园", "高雄", "台中"} and label.startswith("捷运") and
            len(label)>3 and kind in {"", "TRANSIT", "TRANSPORT", "METRO", "地铁"}):
        label, kind = label[2:], "METRO"
    if label in _GENERIC or len(label) < 2 or kind in {"NOTE", "BUFFER", "FREE_TIME"}:
        return _out("missing", "未指定可以定位的地点", code="generic")
    if reviewed_label(town, label) and kind not in {"METRO", "地铁"}:
        return _out("ambiguous", "难波有多家铁路运营方，请核对大阪难波、南海难波或 JR 难波的站名",
                    code="operator")
    if town in KIX_TOWN and not region:
        # The island spans multiple municipalities, but its rail and air
        # facilities are not interchangeable. Never default to a T2 wing.
        if label in KIX_T2 and kind in {"", "AIR", "FLIGHT", "TRANSIT", "TRANSPORT"}:
            choices = [point(by_id(db, i)) for i in ("w185622234", "w491526306")]
            return _out("ambiguous", "关西机场第二航站楼分国内线和国际线，请按航班确认",
                        choices, code="terminal_wing")
        if BINDINGS.get(("大阪", label)) == "r9436735" and kind not in {"RAIL", "TRAIN", "METRO"}:
            town = "大阪"
        elif ("田尻町", label) in BINDINGS:
            town = "田尻町"
    if not region and town and (town != "新北" or key(city or "") == "新北区"):
        info = db.execute("select * from area where name=?", (town,)).fetchall()
        if len(info) == 1 and info[0]["parent_city"] and info[0]["parent_city"] != town:
            region, town = town, info[0]["parent_city"]
    # A bare "T2" is not an airport. Use the named airport, municipality,
    # district, feature class and terminal number together. Never substitute
    # a train or metro stop which includes the same words.
    if town == "成都" and kind in {"", "AIR", "FLIGHT", "TRANSIT", "TRANSPORT", "ACTIVITY"}:
        terminal = re.fullmatch(r"(?:成都)?(双流|天府)(?:国际)?机场(?:第)?t([12])", label)
        if terminal:
            airport, number = terminal.groups()
            admin, ids = {"双流": ("双流", ("w372544412", "w854222293")),
                          "天府": ("简阳", ("r18562220", "r18562218"))}[airport]
            row = by_id(db, ids[int(number)-1])
            if (row and row["kind"]=="terminal" and key(row["name"])=="t"+number and
                    locality(row["city"])==town and locality(row["district"])==admin and
                    (not region or region==admin)):
                terminal_point = dict(point(row),name=f"成都{airport}国际机场T{number}航站楼",precision="terminal")
                return _out("matched", "已核对机场和航站楼编号，值机区与登机口以当天指示为准",
                            [terminal_point],code="terminal")
    if (town == "成都" and region in ("", "都江堰") and kind in ("","SIGHTSEEING","ACTIVITY") and
            label in {"青城山前山", "青城山前山景区", "青城前山", "青城前山景区"}):
        main, centre = (by_id(db, ident) for ident in ("w410202467", "w1171914288"))
        if (main and centre and main["name"]=="青城山" and main["kind"]=="attraction" and
                centre["name"]=="青城山游客中心" and centre["kind"]=="visitor" and
                all((locality(p["city"]),locality(p["district"]))==("成都","都江堰") for p in (main,centre))):
            area = dict(point(main), role="AREA")
            visitor = dict(point(centre), parentId=area["id"], confidence="high", role="VISITOR",
                           precision="visitor_centre")
            return _out("matched","前山范围，接驳仅到游客中心，山门与景区接驳另留时间",
                        [area], code="reviewed_alias", doors=[visitor])
    if (town == "京都" and region in ("", "下京") and kind in ("","ACTIVITY","VISITOR") and
            label in {key("佐川急便 アスティ京都手荷物預かり・宅配カウンター"),
                      key("アスティ京都手荷物預かり・宅配カウンター")}):
        building = by_id(db,"n267316272")
        if building and building["kind"]=="station" and key(building["name"])==key("京都駅"):
            spot = dict(point(building),precision="building",anchorFor=name.strip(),anchorReviewed="2026-12-27",
                        anchorSourceUrl="https://www.sagawa-exp.co.jp/hands-freetravel/servicecenter/kyoto_station.html")
            return _out("matched","仅定位到京都站。站内前往 ASTY 京都一楼，柜台与开放时间请核对现场指示",
                        [spot],code="building")
    corner = STREET_CORNERS.get((town, label))
    if corner and (kind in {"", "SIGHTSEEING", "ACTIVITY", "景点", "STREET"} or
                   kind in {"FOOD", "SHOPPING"} and town in {"新北", "台北", "香港"}):
        ident, location, venue, source = corner
        row = by_id(db, ident)
        if (row and row["kind"] == "viewpoint" and locality(row["city"]) == town and
                (not region or region == locality(row["district"]))):
            why = f"仅定位到{location}，未核实建筑入口。请沿人行道步行，勿在车道上停留拍照"
            p = point(row)
            p.update(name=location, role="STREET_POINT", precision="street_corner",
                     anchorFor=name.strip(), anchorSourceUrl=source, anchorReviewed=REVIEWED, reason=why)
            return _out("matched", why, [p], code="street_corner")
    anchor = BUILDING_DESTINATIONS.get((town, label))
    unspecified_meal = kind in {"FOOD", "餐饮"} and (town, label) in HOTEL_MEALS
    if unspecified_meal:
        hotel = HOTEL_MEALS[(town, label)]
        anchor = (hotel, "酒店内用餐", OPERATORS[hotel][1])
    office = anchor and anchor[0] == "w158013852"
    railway_shop = anchor and anchor[0] in {"n2158044594", "n448465221"}
    if anchor and kind in ({"", "ACTIVITY", "VISITOR", "SIGHTSEEING"} if office else {"", "FOOD", "餐饮"}):
        ident, venue, source = anchor
        row = by_id(db, ident)
        host_kind = "station_building" if office else "station" if railway_shop else "hotel"
        if (row and row["kind"] == host_kind and locality(row["city"]) == town and
                (not region or region == locality(row["district"]))):
            why = ("仅定位至近铁大楼，游客咨询处位于一层，入口请按现场指引确认" if office else
                   f"仅定位至车站，{venue}的楼内位置、营业情况请另查" if railway_shop else
                   "仅定位至酒店楼宇，尚未指定餐厅，请到店确认用餐位置" if unspecified_meal else
                   "仅定位至酒店楼宇，餐厅楼层及具体入口需到店确认")
            building = point(row)
            building.update(precision="building", anchorFor=name.strip(),
                            anchorSourceUrl=source, anchorReviewed=REVIEWED, reason=why)
            if railway_shop and ident == "n448465221":
                building["arrivalGate"] = "n9293688326"
            return _out("matched", why, [building], code="building")
    if kind in {"", "TRANSIT", "TRANSPORT", "BUS"}:
        if label.endswith(("巴士总站", "公交总站", "客运总站", "汽车总站", "客车总站")):
            kind = "BUS_TERMINAL"
        elif label.endswith(("公交车站", "公交站")) and len(label.removesuffix("公交车站").removesuffix("公交站")) >= 2:
            kind = "BUS_STOP"
            label = label.removesuffix("公交车站").removesuffix("公交站")
        elif town == "澳门" and "/" in label:
            kind = "BUS_STOP"
    prefixed_metro = label.startswith("地铁") or (town and label.startswith((town+"地铁", town+"市地铁")))
    if label.endswith("地铁站") or prefixed_metro:
        if kind in _KIND and "metro" not in _KIND[kind]:
            return _out("missing", "地铁站与要求的交通类型冲突", code="role_mismatch")
        kind = "METRO"
        if prefixed_metro:
            label = label.split("地铁", 1)[1]
            if len(label) < 2:
                return _out("missing", "缺少地铁站名称", code="generic")
    explicit = BINDINGS.get((town, label))
    if town == "巴塞罗那" and kind in {"METRO", "地铁"} and not region:
        metro = re.fullmatch(r"santsestaci[óo](l[35])?", label)
        if metro:
            if not metro[1]:
                choices = [point(row) for i in ("n5312707122", "n5313865123") if (row := by_id(db, i))]
                if choices:
                    return _out("ambiguous", "Sants Estació 的 L3 和 L5 站厅不同，请指定线路",
                                choices, code="station_line")
            else:
                explicit = "n5312707122" if metro[1] == "l3" else "n5313865123"
    if town == "佩皮尼昂" and not region and label in {"garetgv", "vauban"} and kind in {
            "", "TRANSIT", "TRANSPORT", "BUS", "BUS_STOP"}:
        ids = ("n1805052016", "n1805052272") if label == "garetgv" else ("n1668597282", "n1668597235")
        choices = [point(by_id(db, i)) for i in ids]
        return _out("ambiguous", "同名公交站有多个站台，请核对当日线路、方向及具体站号",
                    choices, code="platform_direction")
    # SNCF tickets designate this station by its municipality. Never infer a
    # rail station for a city-only request without an explicit train mode.
    if town == "佩皮尼昂" and label == "perpignan" and kind in {"RAIL", "TRAIN", "火车", "高铁"}:
        explicit = "n448465221"
    if town == "香港" and label == "港珠澳大桥香港口岸" and kind in {"TRANSIT", "TRANSPORT"}:
        explicit = "w536254041"
    if town == "香港" and label == "元朗站" and region in {"", "元朗"}:
        if kind in {"", "TRANSIT", "TRANSPORT"}:
            choices = [point(row) for i in ("w41707454", "n6587699060", "w502324061") if (row := by_id(db, i))]
            if choices:
                return _out("ambiguous", "元朗站附近有港铁、轻铁和巴士交汇处，请按交通方式确认",
                            choices, code="station_mode")
        if kind in {"METRO", "地铁"}:
            explicit = "w41707454"
    if explicit and not (town == "新北" and key(city or "") == "新北区"):
        row = by_id(db, explicit)
        if (row and city_alias(locality(row["city"])) == town and
                (not region or region == locality(row["district"])) and
                (_bound_kind(kind, label, row) or
                 (explicit == "w41707454" and kind in {"METRO", "地铁"}))):
            p = point(row)
            detail = p.get("reason") or {"STATION": "定位至所选站点，核对方向、运营方与具体出入口",
                                         "AREA": "已确认区域，现场需核对出入口"}.get(
                                             p["role"], "已核对公开名称，地标不代表精确入口")
            return _out("matched", detail, [p], code="reviewed_alias", doors=access(db, explicit, known=p))
    label = _ALIAS.get((town, label), label)
    centres = db.execute("select distinct y,x from town where name=? limit 2", (town,)).fetchall()
    if not centres:
        centres = db.execute("select y,x from area where name=? and parent_city=?", (town, town)).fetchall()
    centre = tuple(centres[0]) if len(centres) == 1 else None
    anchors = [xy for xy in (coords(z) for z in (near[:2] if isinstance(near, list) else [near])) if xy]
    matches = {}
    conflicts = defaultdict(int)
    for prefix in (False, True):
        forms = {label: 0} if prefix else _forms(label, town, region)
        if not prefix and kind in {"METRO", "地铁"}:
            station = label
            if station.endswith("站") and len(station) > 2:
                forms[station[:-1]] = 6
            if town and (station.startswith(town+"市") or
                         town == "厦门" and station in {"厦门镇海路站", "厦门邮轮中心站", "厦门吕厝站"}):
                bare = station[len(town):].removeprefix("市")
                if len(bare.removesuffix("站")) >= 2:
                    forms[bare] = 6
                    station = bare
            if station.endswith("站") and len(station) > 2:
                forms[station[:-1]] = 6
            elif not station.endswith("站"):
                forms[station + "站"] = 6
        if prefix and (matches or not town or len(label) < 2):
            break
        for term, penalty in forms.items():
            for row in _query(db, term, prefix):
                district_name, city_name = locality(row["district"]), city_alias(locality(row["city"]))
                if town and town not in {city_name, district_name, key(row["city"])}:
                    conflicts["other_city"] += 1
                    continue
                if region and region != district_name:
                    conflicts["other_district"] += 1
                    continue
                if row["id"] in AREA_LABELS and label in {"亚龙湾热带天堂森林公园", "三亚亚龙湾热带天堂森林公园"}:
                    continue
                if _UNAVAILABLE.search(row["name"]) or not _kind_ok(kind, label, row):
                    conflicts["role_mismatch"] += 1
                    continue
                # The OSM Chinese alias of this restaurant is only its district
                # name. The two labels must never promote a shop to a town.
                if row["id"] == "n5604173673" and label == "道顿堀":
                    continue
                p = point(row)
                primary = key(p["name"])
                if prefix and not primary.startswith(label):
                    continue
                if _TERMINAL.search(label):
                    mt = _TERMINAL.search(primary)
                    if not mt or mt[0] != _TERMINAL.search(label)[0]:
                        conflicts["terminal"] += 1
                        continue
                # A candidate returned by a weak parent alias is not a located branch.
                if (not prefix and _BRANCH.search(label) and not primary.endswith(_BRANCH.search(label)[0])
                        and label not in STREET_BRANCH.get(row["id"], ())):
                    conflicts["branch"] += 1
                    continue
                if row["kind"] in _RAIL and (label in {town, city_name} or
                        city_name in LOCAL_NAMES and city_alias(label) == city_name):
                    conflicts["station"] += 1
                    continue
                if row["kind"] in _RAIL and not _station_alias(
                        label, p["name"], city_name, not prefix and term == label and row["score"] >= 96):
                    conflicts["role_mismatch"] += 1
                    continue
                if not prefix and _GATE.search(label) and row["kind"] not in _ACCESS | {"city_gate", "cave_entrance"}:
                    # Proper names such as 天安门 and 东门老街 can be real subjects.
                    if label != primary:
                        continue
                score = row["score"] - penalty
                if row["kind"] == "station":
                    score += 4
                if row["id"][0] in "nwr":
                    score += 4
                if p.get("entity"):
                    score += 2
                    if row["kind"] == "aerodrome" and row["id"][0] in "nwr":
                        score += 5
                if row["kind"] in _LOCAL_AREAS:
                    score -= 11 if primary != label else 5
                if row["kind"] == "street":
                    score += 2 if label.endswith(("街", "路", "巷")) else -3
                if row["kind"] in _LOCAL_AREAS and kind in _REVIEW:
                    score -= 6
                if row["kind"] == "viewpoint" and not label.endswith(("观景台", "观景点")):
                    score -= 3
                if row["kind"] == "monument" and label.endswith("碑"):
                    score += 6
                if not prefix and primary == label:
                    score += 4
                if row["kind"] in _LANDMARKS and row["id"].startswith(("w", "r")):
                    score += 1
                if prefix:
                    score -= min(10, max(0, len(primary) - len(term)))
                xy = coords(p)
                distance = sum(metres(xy, anchor) for anchor in anchors) / max(1, len(anchors))
                if anchors:
                    score += 8 if distance < 2000 else 4 if distance < 6500 else 0
                # A city centre is a tie-breaker for sightseeing, never a venue.
                if centre and row["kind"] not in _RAIL | _STAY | _EAT | _SHOP | _ACCESS:
                    distance_from_centre = metres(xy, centre)
                    if distance_from_centre < 6500:
                        score += 2
                if p["id"] not in matches or matches[p["id"]].score < score:
                    matches[p["id"]] = Match(p, score, distance)

    if (town and not kind and not label.endswith("站") and conflicts["role_mismatch"] and
            not any(m.score >= 85 for m in matches.values())):
        suggestions = _stop_suggestions(db, town, region, label)
        if suggestions:
            return _out("suggested", "有同名公交或地铁站，请确认站点类型及方向，未替代街道或景区入口",
                        suggestions, code="stop_or_place")
    if not matches:
        if not region and (town, label) in TEXT_LOCATIONS:
            publisher, link, explanation = TEXT_LOCATIONS[(town, label)]
            return dict(_out("suggested", explanation, code="address_only"), source=publisher,
                        sourceUrl=link, guideUrl=link, guideReviewed=REVIEWED)
        if (town and ((kind in {"", "TRANSIT", "TRANSPORT"} and len(label) > 2 and label.endswith("站"))
                      or (kind in {"TRANSIT", "TRANSPORT"} and len(label) >= 2))
                and not label.endswith(("火车站", "高铁站", "汽车站", "总站", "客运站", "巴士站", "公交站"))):
            # A station sign may omit the trailing 站. Do not fall back from
            # an explicitly requested mainline train or a bus to the metro.
            alternate = lookup(db, name, city, near=near, kind="METRO", district=district)
            if alternate["status"] == "matched":
                return alternate
        if conflicts["other_district"]:
            return _out("missing", "同名地点与指定区县不符", code="other_district")
        if conflicts["terminal"] or conflicts["branch"] or conflicts["role_mismatch"]:
            return _out("missing", "同名记录与请求的分店、航站楼或地点类型不符", code="role_mismatch")
        if conflicts["other_city"]:
            return _out("missing", "同名记录在其他城市，未设置地图点", code="other_city")
        return _out("missing", "公开索引中未找到足够依据，保留行程文字", code="not_found")
    ranked = sorted(matches.values(), key=lambda m: (-m.score, m.distance, m.data["id"]))
    unique = []
    for hit in ranked:
        if not any(_duplicates(hit.data, m.data) for m in unique):
            unique.append(hit)
        if len(unique) >= 6:
            break
    best = unique[0]
    points = [m.data for m in unique]
    if best.score < 85:
        return _out("suggested", "仅找到相似名称，需核对后再导航", points, code="partial_name")
    stations = _station_conflict(db, best.data, label, kind, town, region)
    if stations:
        return _out("ambiguous", "同名铁路站与地铁站相距较远，请按线路选择车站",
                    [best.data, *stations], code="station_mode")
    if not town and len(unique) > 1 and any(locality(m.data["city"]) != locality(best.data["city"]) for m in unique[1:]):
        return _out("ambiguous", "不同城市有同名地点，需确认所在城市", points, code="multiple_cities")
    if len(unique) > 1:
        runner = unique[1]
        if runner.score >= 85:
            business = best.data["kind"] in _STAY | _EAT | _SHOP | _ACCESS
            strong_anchor = bool(anchors and best.distance < 4500 and
                                 runner.distance >= max(12_000, 7 * best.distance))
            # An exact landmark plus an off-centre homonym in a different
            # county can be resolved by the city and entity type together.
            if (not strong_anchor and not region and centre and
                    best.data["kind"] in _LANDMARKS | {"street"} and
                    runner.data["kind"] == best.data["kind"] and
                    best.data["district"] != runner.data["district"] and
                    (best.data.get("entity") or best.data["kind"] == "street" or
                     best.data["district"].endswith("区") and runner.data["district"].endswith("县"))):
                strong_anchor = (metres(coords(best.data), centre) < 6500 and
                                 metres(coords(runner.data), centre) > 16_000)
            duplicate = runner.score >= best.score - 9
            if (best.data["kind"] == "monument" and runner.data["kind"] in _LOCAL_AREAS and
                    metres(coords(best.data), coords(runner.data)) < 10):
                duplicate = False
            if (best.data["kind"] in _LANDMARKS and runner.data["kind"] in _LANDMARKS | _LOCAL_AREAS and
                    key(best.data["name"]) == label and key(runner.data["name"]) != label and
                    metres(coords(best.data), coords(runner.data)) < 200):
                duplicate = False
            if business or (duplicate and not strong_anchor):
                return _out("ambiguous", "有多个同名地点，请核对分店或入口" if business else
                            "相近候选指向不同地点，暂不设置导航点", points,
                            code="branches" if business else "multiple")
    if not town and (len(label) < 4 or best.data["kind"] in _STAY | _EAT | _SHOP | _ACCESS):
        return _out("suggested", "缺少城市，仅展示候选", points, code="no_city")
    where = best.data["role"]
    doors = access(db, best.data["id"], known=best.data)
    caution = "已定位公共地标，主点不代表入口"
    if where in {"AREA", "PEAK", "STREET"}:
        caution = "地点范围标记，需另选出入口"
    elif where in {"ENTRANCE", "EXIT", "VISITOR", "TICKET", "GATE", "PARKING", "PICKUP"}:
        caution = "地图标注服务点，开放状态请向现场核实"
    elif where == "STATION":
        caution = "站点位置，具体检票口和乘车安排以运营方为准"
    if where == "STREET" and kind in {"FOOD", "SHOPPING"}:
        caution = "已定位觅食或购物街段，未指定具体门店"
    points[0] = _entity(db, points[0])
    return _out("matched", caution, points, code="public_id", doors=doors)

