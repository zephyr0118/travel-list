"""Area proof and public-place resolution. One address can have many entities."""
from dataclasses import dataclass
from hashlib import sha256
import re
import sqlite3
import time

from atlas.common import coords, key, locality, metres, public_label, readonly
from .coordinates import mainland, pair, projected
from .input import INJECTION, PRIVATE
from .quota import Failure
from .roads import CRS, TITLES, text

LINKS = {"amap":"https://www.amap.com/", "baidu_map":"https://map.baidu.com/",
         "tencent_map":"https://map.qq.com/", "geoapify":"https://www.geoapify.com/"}
GATE = re.compile(r"(?:入口|出入口|出口|[A-Z]\d?(?:[东西南北]{1,2})?口|\d{1,2}号?口|检票口|进站口|登机口|[门門])$", re.I)
RESTRICTED = re.compile(r"手机号|小区|公寓楼|住宅|住址|家庭|我家|身份证|房号|门牌|单元|私人|电话|订单|联系人|^我|"
                        r"^(?:酒店|住处|用餐|早餐|午餐|晚餐|餐厅|住宿|寄存|车站|机场|南门|北门|东门|西门|入口|出口|正门|"
                        r"公交站|候车|进站|回程|返程|上车|换乘|休息|休整|自由活动|待定|逛街|集合|附近|市区|周边|未定|安检)$"
                        r"|[0-9]{7,}|[+@%:;=/]|订单号|[0-9]室", re.I)
ZONES = {"Asia/Taipei":"TW", "Asia/Hong_Kong":"HK", "Asia/Macau":"MO",
         "Asia/Shanghai":"CN", "Asia/Urumqi":"CN"}
MARKETS = {"香港":"HK", "澳门":"MO", "台湾":"TW"}
# Additional one-to-one forms for the secondary catalogue lookup. Keep the
# original writing first, and never drop a branch, direction or terminal.
VARIANTS = str.maketrans({"見":"见", "稲":"稻", "蔵":"藏", "倉":"仓", "銭":"钱", "湯":"汤",
                         "櫓":"橹", "裏":"里", "嵐":"岚", "邇":"迩"})
SITE = re.compile(r"(?:大社|神社|寺|寺院|禅寺|宫|神宫|庙|公园|园林|景区|古城|博物馆|美术馆|纪念馆|城址|城堡)$")
PART = re.compile(r"(?:门|殿|堂|塔|坊|鳥居|鸟居|参道|拝殿|回廊|楼阁|牌楼|天守阁|商店街|步行街|商业街|美食街|小吃街)$")
HERITAGE = ("SIGHTSEEING", "ATTRACTION", "ACTIVITY", "")
STREET = re.compile(r"(?:商店街|步行街|商业街|购物街|美食街|小吃街|餐饮街|老街|参道)$")
ROAD_END = re.compile(r"(?:路|街|巷|大道|横丁|通り)$")
ROAD_TYPE = re.compile(r"(?:^|[;，,>、 |])(?:道路|街道|街巷|城市道路|普通道路|道路名|步行街|商业街|商店街)(?:$|[;，,>、 |])")
WORSHIP = re.compile(r"(?:大社|神社|寺|寺院|神宫|寺庙)$")
NUMBERED_GATE = re.compile(r"\d{1,2}号门$")
AIR_TERMINAL = re.compile(r"([\u3400-\u9fff]{0,30}?)机场t([1-9]\d?)$")
AIR_ROLES = ("AIR","FLIGHT","TRANSIT","TRANSPORT","BUFFER","ACTIVITY","")
RADIUS = 800
KIND = {
    "BUS": ("bus_stop", r"公交车站|巴士站|公共汽车站|公交站"),
    "RAIL": ("station", r"火车站|高铁站|铁路车站|动车站"),
    "METRO": ("metro", r"地铁站|轨道交通站|地铁"),
    "AIR": ("aerodrome", r"机场|航站楼"),
    "FOOD": ("restaurant", r"餐|美食|小吃|咖啡|茶楼|餐饮|甜品|饮品|面包|酒吧|茶馆"),
    "HOTEL": ("hotel", r"住宿|酒店|旅馆|客栈|宾馆|民宿|度假村"),
}


def public(s, length=76):
    return (isinstance(s, str) and 1 < len(s.strip()) <= length and public_label(s) and
            not RESTRICTED.search(s) and not RESTRICTED.search(key(s)) and
            not INJECTION.search(s) and not PRIVATE.search(s))


def alias_key(s):
    return key(s.translate(VARIANTS))


def street_request(label,kind):
    name=alias_key(label)
    return ((kind in (*HERITAGE,"FOOD","SHOPPING") and STREET.search(name) is not None)
            or (kind in ("FOOD","SHOPPING") and ROAD_END.search(name) is not None))


def street_point(point,label):
    """Physical streets and named pedestrian districts, never a same-name shop."""
    if not point or point.get("role") not in ("SUBJECT","STREET"):
        return False
    return (point.get("kind") in ("street","walkway")
            or (point.get("kind")=="attraction" and not point.get("provider")
                and STREET.search(alias_key(label)) is not None))


def terminal_name(label,area):
    """A search form, never a proof that a terminal or an airport exists."""
    match=AIR_TERMINAL.fullmatch(alias_key(label))
    if not match or area.market!="CN" or not area.city:
        return ""
    airport,number=match.groups()
    airport=airport.removesuffix("国际")
    if airport.startswith(area.city):
        airport=airport[len(area.city):].removeprefix("市")
    if len(airport)<2 or "机场" in airport or airport in ("国际","国内","民用","市区","附近"):
        return ""
    return f"{area.city}{airport}国际机场T{number}航站楼"


def confirmed_terminal(point, expected, area):
    if (not expected or not point or point.get("kind") not in ("terminal","aerodrome")
            or point.get("role")!="STATION" or locality(point.get("city",""))!=area.city):
        return None
    name=point["name"]
    if point.get("parentId") and alias_key(point.get("parentName","")).endswith("机场"):
        if re.fullmatch(r"t[1-9]\d?",alias_key(name)):
            name=point["parentName"]+"-"+name
    if terminal_name(name,area)==expected:
        return dict(point,name=name,kind="terminal",precision="terminal")
    return None


def landmark_parts(label, kind):
    """Only split a named public site and a physical feature. No branch trimming."""
    if kind not in (*HERITAGE, "SHOPPING"):
        return None
    match = re.fullmatch(r"([\u3400-\u9fff]{2,32})[\s‐–・-]+([\u3400-\u9fff]{2,18})", label)
    if match:
        pairs = [match.groups()]
    elif re.fullmatch(r"[\u3400-\u9fff]{4,50}",label) and PART.search(alias_key(label)):
        # A missing separator is common after text extraction. Accept only
        # one possible public-site split. Both names still require proof.
        pairs = [(label[:i],label[i:]) for i in range(max(2,len(label)-18),min(33,len(label)-1))]
    else:
        return None
    valid = [(site,part) for site,part in pairs if SITE.search(alias_key(site)) and PART.search(alias_key(part))
             and (kind != "SHOPPING" or STREET.search(alias_key(part))) and public(site) and public(part)]
    if len(valid)==1:
        return valid[0]
    return None


def museum_pair(label, kind):
    """A museum in a named historic site can have two independent catalogue IDs."""
    if kind not in HERITAGE:
        return None
    match = re.fullmatch(r"([\u3400-\u9fff]{2,32})\s*[（(]([\u3400-\u9fff]{2,28})[）)]", label)
    if match:
        a, b = match.groups()
        for building, site in ((a,b),(b,a)):
            if (public(building) and public(site) and alias_key(building).endswith(("博物馆","美术馆","纪念馆"))
                    and SITE.search(alias_key(site))):
                return building, site
    return None


@dataclass(frozen=True)
class Landmark:
    """Verified public site from Atlas. Never populated from a user's near point."""
    identifier: str
    name: str
    district: str
    center: tuple

    @classmethod
    def verified(cls, point, wanted, area):
        if (not point or point.get("confidence") != "high" or point.get("crs") != "WGS84"
                or point.get("role") not in ("SUBJECT", "AREA") or not coords(point)
                or not re.fullmatch(r"[nwrQ][1-9][0-9]{0,17}", point.get("id",""))
                or not public(point.get("name")) or alias_key(point["name"]) != alias_key(wanted)
                or point.get("kind") in ("memorial","viewpoint","monument","station","bus_stop")
                or not SITE.search(alias_key(wanted)) or not area.contains(coords(point))
                or area.name not in (locality(point.get("city","")), locality(point.get("district","")))):
            return None
        return cls(point["id"],point["name"],point.get("district",""),coords(point))

    def covers(self, point, name, area, radius=RADIUS):
        if alias_key(name) in ("本堂","本殿","大殿","主殿","正殿","拝殿","大雄宝殿"):
            radius=min(radius,100)
        return bool(point and coords(point) and point.get("id") != self.identifier
                    and point.get("crs") == "WGS84" and point.get("confidence") == "high"
                    and point.get("role") in ("SUBJECT", "GATE", "ENTRANCE", "EXIT", "STREET")
                    and point.get("kind") not in ("memorial", "viewpoint", "station", "monument", "bus_stop")
                    and (not point.get("parentId") or point.get("parentId")==self.identifier
                         or point.get("siteId")==self.identifier)
                    and (not STREET.search(alias_key(name)) or street_point(point,name))
                    and (point.get("role")!="STREET" or STREET.search(alias_key(name)))
                    and alias_key(name) in {alias_key(label) for label in [point["name"], *point.get("aliases",[])]}
                    and area.name in (locality(point.get("city","")),locality(point.get("district","")))
                    and (not self.district or not point.get("district") or
                         locality(self.district) in (locality(point["district"]),locality(point.get("providerCity",""))))
                    and metres(self.center,coords(point)) <= radius)


@dataclass(frozen=True)
class Area:
    name: str
    market: str = ""
    city: str = ""
    zone: str = ""
    center: tuple = ()

    def contains(self, p):
        if self.market == "CN" and not mainland(*p):
            return False
        return not self.center or metres(self.center, p) < 215000


def area_for(atlas, place):
    """Use the indexed administrative and timezone gazetteers, not a China rectangle."""
    if not public(place, 40):
        return Area("")
    name = locality(place)
    fallback = Area(name)
    for token, region in MARKETS.items():
        if name.startswith(token):
            fallback = Area(name, region, token, next(z for z, v in ZONES.items() if v == region))
            break
    if not getattr(atlas, "db_file", None):
        return fallback
    try:
        with readonly(atlas.db_file) as db:
            areas = db.execute("SELECT DISTINCT parent_city,province,y,x FROM area WHERE name=? LIMIT 9",
                               (name,)).fetchall()
            towns = db.execute("SELECT DISTINCT tz,y,x FROM town WHERE name=? LIMIT 9", (name,)).fetchall()
    except (OSError, sqlite3.Error):
        return fallback
    if len(areas)>8 or len(towns)>8:
        return fallback
    zones = {t[0] for t in towns if t[0]}
    town = None
    if len(zones)==1:
        zone = next(iter(zones))
        town = Area(name,ZONES.get(zone,"INT"),name,zone,tuple(towns[0][1:3]) if len(towns)==1 else ())
    # Administrative names may exist at both the city and county levels.
    # Compare only like levels. Ambiguous peers must not be selected by order.
    raw=key(place)
    district=raw.endswith(("区","县","旗")) and raw!=name and not raw.endswith("特别行政区")
    explicit_city=raw.endswith("市") and raw!=name
    rows=[(locality(r[0]),locality(r[1]),tuple(r[2:4])) for r in areas if r[0] and r[1]]
    municipal=[r for r in rows if r[0]==name]
    subordinate=[r for r in rows if r[0]!=name]
    if municipal and subordinate:
        if district:
            rows=subordinate
        elif explicit_city or town and town.center and any(metres(town.center,r[2])<=25000 for r in municipal):
            rows=municipal
    if (town and town.center and not municipal and subordinate and not district and
            all(town.market!=MARKETS.get(r[1],"CN") for r in subordinate)):
        # The same spelling can refer to a district on a different side of
        # a border. Require a city qualifier to use the independent town.
        return town if explicit_city else fallback
    local = {(r[0],r[1]) for r in rows}
    if len(local) == 1:
        city, province = next(iter(local))
        region = MARKETS.get(province, "CN")
        if fallback.market and fallback.market!=region:
            return fallback
        zone = next(z for z, v in ZONES.items() if v == region)
        center=rows[0][2] if len(rows)==1 else ()
        if (not center and not district and city==name and town and town.market==region and town.center
                and sum(metres(town.center,r[2])<=25000 for r in rows)==1):
            center=town.center
        return Area(name,region,city,zone,center)
    if local:
        return fallback
    return town if town and (not fallback.market or town.market==fallback.market) else fallback


def point_id(who, uid):
    return "ext_" + sha256((who + ":" + uid).encode()).hexdigest()[:24]


def names_of(row):
    raw = [row.get("name")]
    other = row.get("other_names")
    if isinstance(other, dict):
        for k in ("name:en", "name:ja", "name:zh", "name:zh-Hans", "name:zh-Hant", "int_name", "alt_name"):
            value = other.get(k)
            if isinstance(value,str) and len(value) < 250:
                raw.extend(s.strip() for s in value.split(";")[:3])
    return list(dict.fromkeys(v for v in raw if public(v,120)))[:12]


def domestic_rows(who, payload):
    if who == "amap":
        for row in (payload.get("pois") or [])[:6]:
            if not isinstance(row,dict):
                continue
            yield row
            for child in (row.get("children") or [])[:32]:
                if isinstance(child, dict):
                    yield dict(child, cityname=row.get("cityname"), adname=row.get("adname"),
                               adcode=row.get("adcode"), citycode=row.get("citycode"),
                               parent=row.get("id"), parentTitle=row.get("name"))
    elif who == "baidu_map":
        yield from (payload.get("results") or [])[:6]
    elif who == "tencent_map":
        yield from (payload.get("data") or [])[:6]


def label_of(who, row, area, *, landmark=None):
    if who == "amap":
        uid, name, city, district = (row.get(k) for k in ("id", "name", "cityname", "adname"))
        val = pair(*row["location"].split(",")[::-1])
        detail, parent = row.get("type"), row.get("parent")
    elif who == "baidu_map":
        uid, name, city, district = (row.get(k) for k in ("uid", "name", "city", "area"))
        val = pair(row["location"]["lat"], row["location"]["lng"])
        info = row.get("detail_info") or {}
        detail, parent = info.get("tag"), info.get("parent_id")
    elif who == "tencent_map":
        uid, name = row.get("id"), row.get("title")
        info = row.get("ad_info") or {}
        city, district = info.get("city"), info.get("district")
        val = pair(row["location"]["lat"], row["location"]["lng"])
        detail, parent = row.get("category"), None
    elif who == "geoapify":
        uid, name, city, district = (row.get(k) for k in ("place_id", "name", "city", "district"))
        val = pair(row["lat"], row["lon"])
        detail, parent = row.get("result_type"), None
        if detail=="street" and not name:
            name=row.get("street")
        if area.market in ("HK", "MO", "TW") and str(row.get("country_code")).upper() != area.market:
            raise Failure("ambiguous")
        country = str(row.get("country_code")).upper()
        if area.market == "INT" and country == "CN" or area.zone == "Asia/Tokyo" and country != "JP":
            raise Failure("ambiguous")
        if detail in ("country", "state", "county", "city", "postcode", "district", "suburb"):
            raise Failure("ambiguous")
        rank = row.get("rank") or {}
        if (landmark or detail=="street") and (
                detail not in ("amenity","street") or not isinstance(rank,dict)
                or rank.get("match_type") != "full_match"
                or type(rank.get("confidence")) not in (int,float) or not .95 <= rank["confidence"] <= 1
                or (row.get("timezone") or {}).get("name") != area.zone
                or not area.zone or landmark and metres(val,landmark.center) > RADIUS):
            raise Failure("ambiguous")
    else:
        raise Failure("unsupported",sent=False)
    if not (public_label(name) and not INJECTION.search(name) and not PRIVATE.search(name)
            and re.fullmatch(r"[A-Za-z0-9_.:-]{2,720}", str(uid or ""))):
        raise Failure("invalid")
    city, district = text(city), text(district)
    original_city = city
    if area.name not in (locality(city), locality(district)):
        # A multilingual result can corroborate the locality with a physical
        # city anchor and an independently verified timezone, never spelling alone.
        tz = (row.get("timezone") or {}).get("name") if who == "geoapify" else ""
        if not (who == "geoapify" and area.zone and area.zone == tz and
                (landmark or area.center and metres(val, area.center) < 35000 and
                 rank.get("confidence_city_level", 0) >= .95)):
            raise Failure("ambiguous")
        city = area.name
    datum = CRS[who]
    lat, lon = projected(val, datum, area.market)
    if not area.contains((lat, lon)):
        raise Failure("invalid")
    uid = str(uid)
    point = dict(id=point_id(who, uid), providerId=uid, provider=who, name=name, city=city, district=district,
                 crs="WGS84", lat=lat, lon=lon, sourceCrs=datum, sourceLat=val[0], sourceLon=val[1],
                 source=TITLES[who], url=LINKS[who], market=area.market, kind="attraction", role="SUBJECT")
    if who == "geoapify":
        point.update(aliases=names_of(row), source="Geoapify · © OpenStreetMap contributors")
        if WORSHIP.search(alias_key(name)) and re.search(
                r"viewpoint|memorial|monument|commercial|public_transport|catering|accommodation",
                str(row.get("category",""))):
            raise Failure("ambiguous")
        if landmark:
            point.update(siteId=landmark.identifier, providerCity=original_city, country=country,
                         category=text(row.get("category")), resultType=detail)
    if isinstance(parent, str) and re.fullmatch(r"[\w.-]{2,100}", parent):
        point["parentId"] = point_id(who, parent)
    if public(row.get("parentTitle"),120):
        point["parentName"] = row["parentTitle"]
    if who == "amap" and re.fullmatch(r"\d{3,5}", str(row.get("citycode"))):
        point["cityCode"] = str(row["citycode"])
    category = text(detail)
    if re.search(r"(?:公园|园林|风景(?:名胜)?区|森林公园|景区|度假区|旅游区|步行街|水乡)$",name):
        point.update(kind="park",role="AREA")
    if re.search("游客(?:服务|接待|咨询)?中心$|访客中心$",name):
        point.update(kind="visitor",role="VISITOR")
    for kind, (tag, pattern) in KIND.items():
        if re.search(pattern, category):
            point.update(kind=tag, role="BRANCH" if kind in ("FOOD", "HOTEL") else "STATION")
            break
    if point["kind"]=="aerodrome" and re.search(
            r"机场大巴|巴士|停车|货运|酒店|餐饮|接送|售票|地铁|客运站|加油|高速|公交|商店|行李寄存",category):
        point.update(kind="service",role="BRANCH")
    if ((who=="geoapify" and detail=="street" and
            not re.search(r"commercial|catering|accommodation|public_transport|building|shop",str(row.get("category"))))
            or (who!="geoapify" and ROAD_TYPE.search(category) and
                point["role"] not in ("BRANCH","STATION") and not re.search("门店|商店|商场|公交|地铁|停车",category.replace("商店街","")))):
        point.update(kind="street",role="STREET",precision="street")
    if (GATE.search(name) and point["role"]!="BRANCH" and
            (point["role"]!="STATION" or
             point["kind"]!="bus_stop" and re.search("站口|出入口|地铁口|出口|入口",category))):
        exit_only = name.endswith("出口") and not name.endswith("出入口")
        point.update(kind="exit" if exit_only else "entrance", role="EXIT" if exit_only else "ENTRANCE")
    return point


def resolve(who, payload, area, label, kind="", *, near=None, district="", landmark=None):
    """Names and locality are mandatory. Nearby travel alone never proves a match."""
    rows = domestic_rows(who, payload) if who != "geoapify" else (payload.get("results") or [])[:6]
    pts = []
    for row in rows:
        try:
            pts.append(label_of(who, row, area, landmark=landmark))
        except (KeyError, TypeError, ValueError, AttributeError, Failure):
            continue
    return choose_points(who, dict(points=pts, checkedAt=int(time.time())), area, label, kind,
                         near=near, district=district, landmark=landmark)


METRO_EXIT = re.compile(r"^(.{2,30}?)(?:地铁|轨道交通)?站((?:[a-z][0-9]?(?:[东西南北]{1,2})?|[0-9]{1,2}号?)口)$")


def gate_equivalent(wanted,found):
    a,b=alias_key(wanted),alias_key(found)
    if a==b:
        return True
    x,y=METRO_EXIT.fullmatch(a),METRO_EXIT.fullmatch(b)
    return bool(x and y and x.groups()==y.groups() and ("地铁" in a+b or "轨道交通" in a+b))


def same_building(exact, landmark, requested, kind):
    """Coalesce a named public building and its otherwise untyped POI pin.

    No distance-only deduplication. Keep distinct doors, branches and
    transport facilities ambiguous even if their coordinates are identical.
    """
    if not (landmark and len(exact)==2 and kind in HERITAGE and
            re.search(r"(?:门|殿|堂|塔|楼阁|天守阁)$", requested)):
        return None
    a,b = sorted(exact.values(), key=lambda p:p.get("category",""))
    if (a.get("category") != "" or b.get("category") != "building" or
            a.get("role") != b.get("role") or a.get("role") not in ("ENTRANCE","GATE","SUBJECT") or
            any(p.get("siteId") != landmark.identifier or p.get("resultType") != "amenity" or
                alias_key(p["name"]) != requested or metres(coords(p),landmark.center)>RADIUS for p in (a,b)) or
            any(not a.get(k) or a[k]!=b.get(k) for k in ("district","providerCity","country")) or
            metres(coords(a),coords(b)) > 24):
        return None
    return b


def choose_points(who, answer, area, label, kind="", *, near=None, district="", landmark=None):
    requested = alias_key(label)
    wants_street=street_request(label,kind)
    terminal=area.market=="CN" and kind in AIR_ROLES and AIR_TERMINAL.fullmatch(requested)
    target=terminal_name(label,area) if terminal else ""
    exact, suggestions = {}, {}
    # A food stop identified by a shopping centre can only be resolved
    # to that building. Never pretend we have found a particular restaurant.
    building_food = kind=="FOOD" and requested.endswith(("购物中心","购物广场","商场","商厦","百货大楼"))
    venues = {}
    for p in answer["points"]:
        if district and locality(p["district"]) != locality(district):
            continue
        if terminal:
            if confirmed:=confirmed_terminal(p,target,area):
                exact[p["id"]]=confirmed
            continue
        if ((wants_street and not street_point(p,label)) or
                (not wants_street and p.get("role")=="STREET")):
            continue
        labels = [p["name"], *p.get("aliases", [])]
        if p.get("parentName"):
            labels.append(p["parentName"] + p["name"])
        keys = {alias_key(x) for x in labels}
        if not any(requested == s or requested == area.name+s or s == area.name+requested or
                   gate_equivalent(requested,s) for s in keys):
            if any(requested in s or (len(s)>=4 and requested.endswith(s)) for s in keys):
                suggestions[p["id"]] = p
            continue
        if (building_food and alias_key(p["name"])==requested and not p.get("parentId") and
                p.get("kind") in ("attraction","mall","department_store","shopping_mall") and
                p.get("role") in ("SUBJECT","BRANCH") and locality(p["city"])==area.city):
            venues[p["id"]] = dict(p,precision="building",anchorFor=label,anchorSourceUrl=p.get("url"))
            continue
        if (not wants_street and kind in KIND and who != "geoapify" and KIND[kind][0] != p["kind"]
                 and not (kind in ("METRO","RAIL") and p["role"] in ("EXIT","ENTRANCE") and GATE.search(label))):
            suggestions[p["id"]] = p
            continue
        if kind in ("SIGHTSEEING", "ATTRACTION") and p["role"] in ("STATION","BRANCH"):
            continue
        if GATE.search(label) and (not GATE.search(p["name"]) or p.get("role") in ("STATION","BRANCH")):
            continue
        if (p.get("parentName") and GATE.search(label) and
                alias_key(p["parentName"]+p["name"]) == requested):
            p = dict(p,name=p["parentName"]+"-"+p["name"])
        exact[p["id"]] = p
    if venues and not exact:
        exact = venues
    if who=="geoapify" and (building:=same_building(exact,landmark,requested,kind)):
        exact={building["id"]:building}
    elif GATE.search(label) and len(exact)>1 and kind in HERITAGE:
        gates = [p for p in exact.values() if p.get("role") in ("ENTRANCE","EXIT","GATE")]
        if len(gates)==1 and all(p.get("parentId") and p.get("parentId")==gates[0].get("parentId") and
                              metres(coords(p),coords(gates[0]))<24 for p in exact.values()):
            exact={gates[0]["id"]:gates[0]}
    checked = answer["checkedAt"]
    if len(exact)==1 and not wants_street and kind in ("FOOD","HOTEL","SHOPPING") and suggestions:
        # A parent brand and a qualified branch can share a pin or address.
        # A brand-only request still does not identify a specific branch.
        siblings = {uid:p for uid,p in suggestions.items() if alias_key(p["name"]).startswith(requested)
                    and p["name"].endswith(("店","店）","店)","分馆","分店"))}
        exact.update(siblings)
    if len(exact) == 1:
        return dict(status="matched", point=dict(next(iter(exact.values())), confidence="high"),
                    checkedAt=checked, source=TITLES[who])
    if exact or suggestions:
        pts = list((exact or suggestions).values())
        if coords(near):
            pts.sort(key=lambda p: metres(coords(p), coords(near)))
        return dict(status="ambiguous" if exact else "suggested", reason="地点仍需确认，未自动选择导航点",
                    candidates=pts[:4], checkedAt=checked, source=TITLES[who], code="multiple" if exact else "similar")
    raise Failure("empty")


def place_spec(who, name, area, *, landmark=None):
    city = area.city + "市" if area.city and not area.city.endswith(("市","州","盟")) else area.name
    if who == "amap":
        return "/v5/place/text", dict(keywords=name, region=city, city_limit="true", page_size=6,
                                       show_fields="children")
    if who == "baidu_map":
        return "/place/v2/search", dict(query=name, region=city, city_limit="true",
                                         page_size=6, scope=2, output="json")
    if who == "tencent_map":
        return "/ws/place/v1/search", dict(keyword=name, boundary=f"region({city},0)", page_size=6)
    if who == "geoapify":
        q = dict(text=f"{name}, {area.name}", format="json", limit=5,
                 lang="ja" if area.zone == "Asia/Tokyo" else "zh")
        if landmark:
            q.update(text=name,filter="circle:%.6f,%.6f,%d" % (*landmark.center[::-1], RADIUS))
        elif area.center:
            q["bias"] = "proximity:%.5f,%.5f" % tuple(area.center[::-1])
        if not landmark and area.market in ("TW","MO","HK"):
            q["filter"] = "countrycode:" + area.market.lower()
        return "/v1/geocode/search", q
    raise Failure("unsupported", sent=False)


def search(caps, broker, who, name, area, *, kind="", district="", near=None, deadline=None, cache_only=False,
           landmark=None):
    if not public(name) or not public(area.name, 40):
        raise Failure("invalid", sent=False)
    if not area.market or (area.market == "CN") == (who == "geoapify"):
        raise Failure("unsupported", sent=False)
    if landmark and (who != "geoapify" or not isinstance(landmark,Landmark)
                     or not area.contains(landmark.center) or not PART.search(alias_key(name))):
        raise Failure("invalid",sent=False)
    path, query = place_spec(who, name, area, landmark=landmark)
    # Candidate selection is local. Do not send a nearby personal stop to the supplier.
    args = dict(name=key(name), area=area.name, market=area.market, city=area.city, crs=CRS[who])
    if STREET.search(alias_key(name)) or ROAD_END.search(alias_key(name)):
        args["streetVersion"]=1
    if AIR_TERMINAL.fullmatch(alias_key(name)):
        args["terminalVersion"]=1
    if landmark:
        args.update(site=landmark.identifier, scope=query["filter"])
    def parse(payload):
        items = []
        rows = domestic_rows(who, payload) if who != "geoapify" else (payload.get("results") or [])[:6]
        for row in rows:
            try:
                items.append(label_of(who, row, area, landmark=landmark))
            except (KeyError, TypeError, ValueError, AttributeError, Failure):
                continue
        if not items:
            raise Failure("empty")
        return dict(points=items[:48], checkedAt=int(time.time()))
    answer = caps.call(broker, who, "poi", args, path, query, ttl=43200, deadline=deadline, cache_only=cache_only,
                       kind="credit" if who == "geoapify" else "request", parse=parse)
    return choose_points(who, answer, area, name, kind, near=near, district=district, landmark=landmark)


def city_code(caps, broker, area, *, deadline=None, cache_only=False):
    """AMap transit v5 accepts citycode only. A district adcode is not a citycode."""
    if area.market != "CN" or not public(area.city, 40):
        raise Failure("unsupported", sent=False)

    def code(payload):
        codes = {str(v.get("citycode")) for v in payload.get("districts", []) if isinstance(v, dict)
                 and v.get("level") in ("province","city") and locality(text(v.get("name"))) == area.city
                 and re.fullmatch(r"\d{3,5}", str(v.get("citycode")))}
        if len(codes) != 1:
            raise Failure("empty")
        return dict(code=next(iter(codes)))

    return caps.call(broker, "amap", "district", {"city": area.city}, "/v3/config/district",
                     dict(keywords=area.city, subdistrict=0, extensions="base"), ttl=604800,
                     parse=code, deadline=deadline, cache_only=cache_only)["code"]


def address(caps, broker, who, value, area, *, deadline=None, cache_only=False):
    """Only locate a named public street address. Return an area clue, never a unique POI."""
    if area.market != "CN" or not public(value) or not re.search(r"[街路巷道弄桥].{0,9}号$", value):
        raise Failure("unsupported", sent=False)
    if who == "amap":
        url, query = "/v3/geocode/geo", dict(address=value, city=area.city)
    elif who == "baidu_map":
        url, query = "/geocoding/v3/", dict(address=value, city=area.city, output="json")
    elif who == "tencent_map":
        url, query = "/ws/geocoder/v1/", dict(address=value, region=area.city)
    else:
        raise Failure("unsupported", sent=False)

    def parse(data):
        if who == "amap":
            items = data.get("geocodes") or []
            if len(items) != 1:
                raise Failure("ambiguous" if items else "empty")
            row = items[0]
            if area.name not in (locality(text(row.get("city"))), locality(text(row.get("district")))):
                raise Failure("ambiguous")
            pt = pair(*row.get("location", "").split(",")[::-1])
        else:
            row = data.get("result") or {}
            if who == "baidu_map" and not row.get("precise"):
                raise Failure("ambiguous")
            loc = row.get("location") or {}
            pt = pair(loc.get("lat"), loc.get("lng"))
        y, x = projected(pt, CRS[who], area.market)
        if not area.center or not area.contains((y,x)):
            raise Failure("ambiguous")
        return dict(status="suggested", checkedAt=int(time.time()), source=TITLES[who],
                    reason="仅核到街道地址，同址可能有多处入口，请确认地点名称",
                    area=dict(city=area.name, lat=y, lon=x, crs="WGS84", sourceCrs=CRS[who], precision="address"))
    return caps.call(broker, who, "address", {"name":key(value), "city":area.name, "crs":CRS[who]},
                     url, query, ttl=21600, parse=parse, deadline=deadline, cache_only=cache_only)
