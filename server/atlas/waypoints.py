"""A small, reversible set of reviewed public identities and street junctions.

OSM snapshot 2026-12-25T21:21:35Z, © OpenStreetMap contributors, ODbL 1.0.
See SOURCES.md. No customer coordinates, account data or personal addresses.
Each additional coordinate is a public node or a point inside a mapped
footprint. Retain the feature ID, kind and administrative area when exposing it.
"""
from __future__ import annotations

from .common import OSM, OSM_DATE, key, reference


# These are public street approaches only. They are neither access nodes nor
# guesses at an entrance. Each street is adjacent to the identified footprint
# at the reviewed node. Do not expose them as a POI or a scenic-tour waypoint.
_FRONTAGES = {
    "r1227556": ("Musée d'art Hyacinthe-Rigaud", "", "n287248713", 42.6978271, 2.8928397,
                 "Rue Mailly 步行街口", "w26232846", "https://www.musee-rigaud.fr/acces"),
    "w81671139": ("Le Castillet", "", "n5105515078", 42.7005623, 2.8943193,
                  "Place de Verdun 广场步道", "w524679471",
                  "https://mairie.perpignan.fr/culture-patrimoine/culture/musees/casa-pairal"),
    "r7422814": ("Sant Pau Recinte Modernista", "", "n8225239949", 41.4113996, 2.1744792,
                 "Sant Antoni Maria Claret 临街步道", "w1318881698",
                 "https://santpaubarcelona.org/es/prepara-la-teva-visita/"),
    "w435797919": ("Appart'City Perpignan Centre Gare", "", "n8778718495", 42.6958828, 2.8782711,
                   "Saint-Assiscle 大道酒店侧人行横道", "w948398717",
                   "https://www.appartcity.com/en/destinations/france/occitania/perpignan/perpignan-centre-gare"),
    "w569095378": ("隆兴寺", "正定县", "n5472182660", 38.1409029, 114.5762966, "中山东路临街段",
                   "w669066299", "https://wglj.sjz.gov.cn/columns/fe0104ee-ad62-4770-b099-5afbc2481b52/"
                   "202005/19/a53a04ab-4751-4b63-830b-005b05679b24.html"),
    "w577550177": ("临济寺", "正定县", "n5536454173", 38.1344415, 114.5671978, "寺院南侧临街段",
                   "w577550179", "https://www.openstreetmap.org/way/577550177"),
    "n13423478551": ("王家烧麦", "正定县", "n5472183499", 38.1412061, 114.5657363, "邻近大十字街口",
                     "w1012776904", "https://www.sjz.gov.cn/columns/3e5658bc-2f1f-47e3-95ac-3674e0c6ee74/"
                     "202312/01/1e6f22b7-05a3-4b0b-8524-ffc9f7976108.html"),
}


def walk_frontage(place):
    site = _FRONTAGES.get(place["id"])
    reviewed = site is None
    if reviewed:
        from .approaches90 import reviewed_frontage
        site = reviewed_frontage(place)
    if not site or (place["name"], place["district"]) != site[:2]:
        return None
    label, district, marker, y, x, street, way, evidence = site
    extra = {}
    if reviewed:
        from .common import coords, metres
        # Distinct from the road snap offsets. Never add this to the route.
        extra["catalogueOffsetM"] = round(metres(coords(place), (y, x)))
    return dict(id=marker, name=label+" · "+street, city=place["city"], district=district,
                kind="street", lat=y, lon=x, crs="WGS84", source=OSM, url=reference(marker)[1],
                role="STREET_POINT", precision="street_frontage", anchorFor=label,
                anchorSourceUrl=evidence, streetUrl=reference(way)[1], parentId=place["id"],
                snapshotAt=OSM_DATE, pedestrianOnly=True, confidence="high",
                reason="仅按临街路段估算步行衔接，实际入口、过街位置和开放情况以现场标识为准", **extra)


def _feature(ident, city, district, name, kind, lat, lon, q=""):
    return dict(id=ident, city=city, district=district, name=name, kind=kind, y=round(lat*1e6), x=round(lon*1e6),
                q=q, parent="", parent_id="", score=100)


# Closed relations excluded from the fast node/way index. For a public
# attraction in a former residence the additional museum evidence is required.
FEATURES = {item["id"]: item for item in (
    # Public walking section, at the junction with Huagai Road Lane 2
    # (n5071716993). Do not extend the binding to the residential segment.
    _feature("w520336814", "佛山市", "顺德区", "华盖路步行街", "walkway", 22.8377977, 113.2478812),
    # Public footbridge, not the parallel railway bridge. The reference
    # lies on w852229507 between nodes 7949448604 and 7949448603.
    _feature("w852229507", "東京", "", "すみだリバーウォーク", "walkway", 35.712023, 139.800970, "Q101084953"),
    # Inside the public retail footprint. Not a door or an individual shop.
    _feature("w948627906", "東京", "墨田区", "東京ミズマチ", "mall", 35.710778, 139.804540),
    # Passenger terminal linked to the winter pier by ferry way 596628069.
    # n12016649001 is the adjacent navigation light, not the pier itself.
    _feature("n5683003447", "三亚市", "天涯区", "肖旗港码头", "ferry_terminal", 18.2926303, 109.3650985),
    _feature("n4848404944", "三亚市", "天涯区", "西岛冬季码头", "pier", 18.2448743, 109.364925),
    _feature("w306982652", "澳门", "花王堂区", "戀愛巷 Travessa da Paixão", "walkway",
             22.1971608, 113.5404425, "Q11074354"),
    _feature("w971880716", "澳门", "花王堂区", "大三巴街 Rua de S. Paulo", "walkway", 22.1964752, 113.5407444),
    _feature("w1202242138", "香港", "离岛区", "寶珠潭橋 Po Chue Tam Bridge", "walkway", 22.2581356, 113.8625445),
    _feature("w244106714", "香港", "离岛区", "吉慶街 Kat Hing Street", "walkway", 22.254838, 113.863157),
    _feature("w1210195722", "香港", "深水埗区", "福榮街 Fuk Wing Street", "walkway", 22.3327269, 114.1616512),
    # Shared traffic signal on w494691403 and w103274845. No crossing
    # direction, parking or storefront position is inferred.
    _feature("n6705233155", "香港", "深水埗区", "汝州街與桂林街交叉口", "viewpoint", 22.3302024, 114.1611067),
    _feature("w26305251", "香港", "中西区", "嘉咸街 Graham Street", "walkway", 22.2835678, 114.1541035),
    # r6970394 comprises two separate parks. All four public entrances
    # below lie on the larger southern perimeter w42293434.
    _feature("r6970394", "香港", "中西区", "皇后像廣場 Statue Square", "park", 22.2810582, 114.1598371, "Q840577"),
    _feature("n2991175178", "香港", "中西区", "皇后像广场南区西侧入口", "entrance", 22.2810723, 114.1595834),
    _feature("n4857589318", "香港", "中西区", "皇后像广场南区东侧入口", "entrance", 22.2809271, 114.1600964),
    _feature("n6853986575", "香港", "中西区", "皇后像广场南区北侧入口", "entrance", 22.2813357, 114.159897),
    _feature("n6853986578", "香港", "中西区", "皇后像广场南区南侧入口", "entrance", 22.2808079, 114.1596803),
    # HK public bus interchange is beyond immigration and separate from
    # the Shenzhen terminal. Do not send the interchange centroid to a car.
    _feature("w581117553", "香港", "", "深圳灣口岸公共運輸交匯處", "bus_station", 22.5013484, 113.9454384),
    # Registered aparthotel on Boulevard Saint-Assiscle. Q1119894 refers to
    # the intermunicipal authority, not this property. Omit that image key.
    _feature("w435797919", "佩皮尼昂", "", "Appart'City Perpignan Centre Gare", "hotel", 42.695618, 2.878121),
    _feature("w785683140", "佩皮尼昂", "", "Place de la Loge", "walkway", 42.6996901, 2.8947802),
    # Opposite platforms are separate even when their public sign matches.
    _feature("n1805052016", "佩皮尼昂", "", "Gare TGV · 西南侧站台", "bus_stop", 42.6961167, 2.8781514),
    _feature("n1805052272", "佩皮尼昂", "", "Gare TGV · 东北侧站台", "bus_stop", 42.6962291, 2.8783298),
    _feature("n1668597282", "佩皮尼昂", "", "Vauban 1", "bus_stop", 42.701106, 2.8925479),
    _feature("n1668597235", "佩皮尼昂", "", "Vauban 2", "bus_stop", 42.7009159, 2.8918341),
    # The Kansai airport footprint is a multi-municipality relation. Its
    # interior marker must never be used as a terminal or road destination.
    _feature("r9436735", "大阪府", "", "関西国際空港", "aerodrome", 34.434205, 135.222523, "Q193682"),
    _feature("n6468743342", "田尻町", "", "関西空港駅", "station", 34.4359259, 135.2434129, "Q844023"),
    _feature("n12149865448", "田尻町", "", "関西空港駅", "station", 34.4357969, 135.2435406, "Q844023"),
    _feature("w61818937", "田尻町", "", "関西国際空港第1ターミナル", "terminal",
             34.434332, 135.244197, "Q131761978"),
    _feature("w185622234", "田尻町", "", "関西国際空港第2ターミナル国内線", "terminal", 34.437004, 135.231058),
    _feature("w491526306", "田尻町", "", "関西国際空港第2ターミナル国際線", "terminal", 34.438853, 135.232863),
    _feature("w297888106", "京都市", "伏見区", "神幸道", "walkway", 34.9678146, 135.7717409),
    _feature("w30913263", "京都市", "東山区", "二寧坂", "walkway", 34.998448, 135.780840, "Q80622906"),
    _feature("w526198271", "京都市", "東山区", "産寧坂", "walkway", 34.997529, 135.781062, "Q11574990"),
    _feature("w175990735", "大阪市", "中央区", "法善寺横丁", "walkway", 34.668189, 135.503115),
    _feature("w448808776", "奈良市", "", "登大路園地", "park", 34.683166, 135.834294),
    _feature("w158013852", "奈良市", "", "奈良近鉄ビル", "station_building", 34.684006, 135.827944, "Q108836760"),
    _feature("n5081499684", "大阪市", "中央区", "デザインポケット", "gift", 34.6645439, 135.5033899),
    _feature("w138665720", "珠海市", "香洲区", "拱北口岸", "border_terminal", 22.218580, 113.548925),
    _feature("w138665744", "澳门", "花地玛堂区", "關閘邊檢大樓", "border_terminal", 22.216459, 113.549030, "Q7234412"),
    _feature("w548115237", "澳门", "", "港珠澳大橋澳門邊檢大樓", "border_terminal", 22.201699, 113.576170),
    _feature("w130965710", "深圳市", "福田区", "福田口岸", "border_terminal", 22.518280, 114.064779),
    _feature("w189787553", "深圳市", "罗湖区", "罗湖口岸", "border_terminal", 22.531076, 114.113307, "Q877115"),
    _feature("w240804171", "深圳市", "南山区", "深圳湾口岸旅检大楼", "border_terminal",
             22.504063, 113.944716, "Q5972370"),
    _feature("w192573674", "澳门", "", "市政署大樓", "heritage", 22.193268, 113.539584, "Q3181816"),
    _feature("w527264674", "汕头市", "金平区", "广场轮渡站", "ferry_terminal", 23.353532, 116.681222),
    _feature("w532956287", "汕头市", "金平区", "小公园中山纪念亭", "monument", 23.357852, 116.669452),
    _feature("w325864950", "甘孜藏族自治州", "康定市", "红海子", "lake", 30.184337, 101.775382),
    _feature("r207840", "臺北市", "萬華區", "剝皮寮歷史街區", "attraction", 25.036846, 121.502268, "Q10899202"),
    _feature("r5177809", "臺北市", "中正區", "華山文創園區", "arts_centre", 25.044609, 121.529183, "Q14594864"),
    _feature("r6171020", "臺北市", "士林區", "士林官邸公園", "park", 25.092725, 121.530894, "Q133067699"),
    _feature("n9974435156", "臺北市", "信義區", "台北101/世貿站", "metro", 25.0329794, 121.5624453, "Q7676267"),
    _feature("r3986680", "新北市", "淡水區", "淡水紅毛城", "fort", 25.175392, 121.432904, "Q713077"),
    _feature("r3705172", "新北市", "淡水區", "真理大學", "university", 25.177066, 121.435234, "Q4716513"),
    _feature("r10279515", "新北市", "萬里區", "野柳地質公園", "park", 25.211347, 121.696375, "Q716932"),
    _feature("w290506100", "新北市", "淡水區", "淡水小白宮", "attraction", 25.174118, 121.436205, "Q10898933"),
    _feature("n2712624398", "新北市", "淡水區", "中正路與馬偕街交叉口", "viewpoint", 25.1719779, 121.4376473),
    _feature("n965531277", "臺北市", "大同區", "迪化街一段與永昌街交叉口", "viewpoint", 25.0554707, 121.5100283),
    _feature("n661201062", "臺北市", "大安區", "永康街與信義路二段交叉口", "viewpoint", 25.0336428, 121.5299535),
)}

# Only explicit, reviewed names. A missing regional package or conflicting
# district/type is never permission to point at a similarly named object.
_BINDINGS = [
    ("佛山", "w520336814", "华盖路步行街 大良华盖路步行街 顺德华盖路步行街 大良华盖路商业步行街 华盖路商业步行街"),
    ("香港", "w244106714", "大澳吉慶街 大澳吉庆街 吉慶街 吉庆街"),
    ("沈阳", "Q5976633", "小南教堂 小南天主教堂 南关天主教堂 沈阳天主教堂"),
    ("郑州", "n3667615213", "登封汽车总站 登封客运总站 登封汽车客运总站 登封汽车客车总站"),
    ("郑州", "r19414193", "嵩山少林寺 少林寺常住院 嵩山少林寺常住院 少林景区 嵩山少林景区"),
    ("郑州", "w181147410", "少林寺塔林 嵩山少林寺塔林"),
    ("广州", "w1466372698", "北京路步行街 北京路商业步行街 越秀区北京路步行街"),
    ("泉州", "w890978653", "承天禅寺 泉州承天禅寺 泉州承天寺"),
    ("沈阳", "r13632122", "沈阳故宫博物院 沈阳故宫博物馆 盛京皇宫"),
    ("沈阳", "w53625036", "北陵公园 沈阳北陵公园"),
    ("广州", "w520935699", "陈氏书院 广东民间工艺博物馆"),
    ("广州", "n3039260120", "上下九步行街 上下九商业步行街"),
    ("佛山", "w195929060", "佛山祖庙博物馆 佛山市祖庙博物馆"),
    ("佛山", "w195061277", "顺德清晖园 顺德清晖园博物馆 佛山市顺德区清晖园博物馆"),
    ("台北", "n3502704225", "诚品生活松烟店 誠品生活松菸店 松菸誠品 誠品生活松菸"),
    ("台北", "w201280869", "台北霞海城隍庙 大稻埕霞海城隍庙 迪化街霞海城隍庙"),
    ("澳门", "w306982652", "戀愛巷 恋爱巷 澳門戀愛巷"),
    ("澳门", "w971880716", "大三巴街 澳門大三巴街"),
    ("澳门", "n4664838891", "龍環葡韻 龙环葡韵 龍環葡韻住宅式博物館 龙环葡韵住宅式博物馆"),
    ("香港", "w1202242138", "寶珠潭橋 宝珠潭桥 大澳寶珠潭橋 大澳宝珠潭桥"),
    ("香港", "w1210195722", "福榮街 福荣街 深水埗福榮街 深水埗福荣街 福榮街玩具街"),
    ("香港", "w26305251", "嘉咸街 中環嘉咸街"),
    ("香港", "n6257419188", "嘉咸街市集 嘉咸街街市 中環嘉咸街街市"),
    ("香港", "r6970394", "皇后像廣場 中環皇后像廣場 皇后像广场 中环皇后像广场"),
    ("香港", "r1528216", "中環街市 中环街市"),
    ("香港", "n4315810199", "沾仔記（威靈頓街） 沾仔记（威灵顿街） 沾仔記（威靈頓街店） 沾仔记（威灵顿街店）"),
    ("香港", "n4337018081", "麥文記麵家 麥文記麵家（佐敦） 麦文记面家 麦文记面家（佐敦）"),
    ("香港", "n13673760101", "佳佳甜品（佐敦） 佳佳甜品（佐敦店） 佳佳甜品（白加士街）"),
    ("香港", "n4714345989", "劉森記麵家（桂林街） 劉森記麵家（桂林街店） 刘森记面家（桂林街） 刘森记面家（桂林街店）"),
    ("香港", "w581117553", "深圳灣口岸公共運輸交匯處 深圳湾口岸公共运输交汇处 深圳灣口岸巴士總站 深圳湾口岸巴士总站"),
    ("香港", "w502324061", "元朗站（北）公共運輸交匯處 元朗站公共運輸交匯處 元朗站北公共运输交汇处 元朗站公共运输交汇处"),
    ("香港", "n6587699060", "輕鐵元朗站 轻铁元朗站"),
    ("香港", "w41707454", "港鐵元朗站 港铁元朗站 屯馬綫元朗站 屯馬線元朗站 屯马线元朗站"),
    ("澳门", "n11401270262", "澳門輕軌媽閣站 澳门轻轨妈阁站 輕軌媽閣站 轻轨妈阁站"),
    ("三亚", "n5683003447", "肖旗港 肖旗港码头 西岛肖旗港码头 西岛肖旗港 三亚肖旗港码头"),
    ("三亚", "n4848404944", "西岛冬季码头 西岛景区冬季码头"),
    ("三亚", "n12369401263", "大东海旅游区 三亚大东海旅游区"),
    ("海口", "r13509327", "海口美兰国际机场酒店 海口美兰机场逸唐飞行酒店 美兰机场逸唐飞行酒店"),
    ("万宁", "n7683151460", "海南石梅湾艾美度假酒店 万宁石梅湾艾美度假酒店 海南万宁石梅湾艾美度假酒店"),
    ("海口", "w481218748", "雷琼海口火山群世界地质公园 海口火山群世界地质公园 雷琼海口火山群地质公园"),
    ("深圳", "w130965710", "福田口岸 福田口岸联检大楼"),
    ("深圳", "w189787553", "罗湖口岸 罗湖口岸联检楼"),
    ("深圳", "w240804171", "深圳湾口岸 深圳湾口岸旅检大楼 深圳灣管制站"),
    ("珠海", "w138665720", "拱北口岸 拱北边检大楼 拱北口岸旅检大楼"),
    ("澳门", "w138665744", "關閘 關閘口岸 關閘邊檢大樓 关闸 关闸口岸 关闸边检大楼"),
    ("澳门", "w548115237", "港珠澳大橋澳門邊檢大樓 港珠澳大橋邊檢大樓 港珠澳大桥澳门口岸  港珠澳大桥澳门口岸旅检大楼 港珠澳大桥澳门边检大楼"),
    ("澳门", "w192573674", "市政署大樓 市政署大楼"),
    ("澳门", "w230576208", "東望洋燈塔 东望洋灯塔"),
    ("香港", "w766438817", "大澳巴士總站 大澳巴士总站"),
    ("香港", "w688157640", "大澳楊侯古廟 大澳杨侯古庙"),
    ("汕头", "w532956287", "小公园中山纪念亭 中山纪念亭 小公园亭 小公园开埠区中山纪念亭"),
    ("汕头", "w527264674", "广场轮渡 广场轮渡码头 广场轮渡站"),
    ("潮州", "n4855495321", "泰佛殿 开元寺泰佛殿 潮州开元寺泰佛殿"),
    ("甘孜藏族", "w325864950", "康定红海子 红海子"),
    ("南京", "w91997119", "愚园（胡家花园） 胡家花园（愚园） 南京愚园 金陵愚园 愚園（胡家花園）"),
    ("京都", "w297888106", "伏見稲荷大社裏参道 伏見稲荷大社神幸道 伏見稲荷裏参道 伏见稻荷大社里参道 伏见稻荷大社裏参道"),
    ("京都", "w30913263", "二寧坂 二年坂 二宁坂"),
    ("京都", "w526198271", "産寧坂 三年坂 产宁坂"),
    ("京都", "n3340028686", "近鉄京都駅 近铁京都站"),
    ("京都", "n3628707764", "東海道新幹線京都駅 京都站新干线"),
    ("京都", "n4421726588", "総本家にしんそば松葉本店 总本家にしんそば松叶本店"),
    ("京都", "w328903218", "祇園八坂神社 祇园八坂神社 東山八坂神社"),
    ("奈良", "w448808776", "奈良公園登大路園地 登大路園地"),
    ("大阪", "w637023828", "難波八阪神社 難波八坂神社 难波八阪神社 难波八坂神社"),
    ("大阪", "w222634209", "相鉄フレッサイン大阪なんば駅前 SotetsuFresaInnOsakaNambaEkimae"),
    ("大阪", "w175990735", "法善寺横丁 法善寺横町"),
    ("大阪", "n2332951165", "千房道頓堀ビル店 千房道顿堀大楼店"),
    ("大阪", "w180244952", "たこ焼道楽わなか千日前本店 わなか千日前本店"),
    ("大阪", "n5081499684", "食品サンプル専門店デザインポケット大阪本店 デザインポケット大阪本店"),
    ("大阪", "r9436735", "関西国際空港 関西空港 关西国际机场 大阪关西国际机场 关西机场 大阪关西机场 KIX KansaiInternationalAirport"),
    ("田尻町", "n6468743342", "関西空港駅 关西机场站 JR関西空港駅 JR关西机场站"),
    ("田尻町", "n12149865448", "南海関西空港駅 南海关西机场站"),
    ("田尻町", "w61818937", "関西国際空港第1ターミナル 関西空港第1ターミナル 关西国际机场T1 关西机场T1 关西国际机场T1航站楼 关西机场第一航站楼"),
    ("田尻町", "w185622234", "関西国際空港第2ターミナル国内線 关西机场T2国内线 关西国际机场T2国内线 关西国际机场T2航站楼国内出发"),
    ("田尻町", "w491526306", "関西国際空港第2ターミナル国際線 关西机场T2国际线 关西国际机场T2国际线 关西国际机场T2航站楼国际出发"),
    ("三亚", "n7681218278", "三亚山海天大酒店傲途格精选 三亚绿发山海天酒店傲途格精选"),
    ("万宁", "n4790348927", "万宁神州半岛福朋喜来登酒店"),
    ("石家庄", "n13423478551", "南仓口王家烧麦总店 南仓口王家传统烧麦馆总店 南仓口王家烧麦正定总店 王家传统烧麦馆总店"),
    ("台北", "r207840", "剝皮寮歷史街區 剝皮寮 剥皮寮历史街区 剥皮寮"),
    ("台北", "r5177809", "華山1914文創園區 華山1914文化創意產業園區 華山1914 華山文創園區"),
    ("台北", "r6171020", "士林官邸公園 士林官邸"),
    ("台北", "n9974435156", "台北101世貿站 世貿台北101站"),
    ("台北", "w827791918", "臺北故宮博物院 台北故宫 国立故宫博物院"),
    ("台北", "w516455044", "饶河街夜市 饶河夜市 饒河街夜市 饒河夜市 饶河街观光夜市"),
    ("台北", "w396410905", "宁夏路夜市"),
    ("新北", "r3986680", "淡水紅毛城 紅毛城"),
    ("新北", "r3705172", "真理大学 淡水真理大学"),
    ("新北", "r10279515", "野柳地质公园 野柳地質公園"),
    ("新北", "w290506100", "小白宫 淡水小白宫 前清淡水關稅務司官邸"),
    ("新北", "n9989764684", "淡水渔人码头 淡水漁人碼頭 渔人码头 漁人碼頭"),
    ("新北", "n8043755931", "淡水渔人码头站 淡水漁人碼頭站"),
    ("新北", "n3933530681", "板桥车站 台铁板桥站 板桥火车站"),
    ("新北", "n289131555", "瑞芳车站 瑞芳火车站 台铁瑞芳站"),
    ("新北", "w780733310", "八里左岸"),
    ("桃园", "w9847873", "桃园机场T1 桃园国际机场T1 台湾桃园国际机场T1 桃园机场第一航厦 桃园国际机场第一航厦 第一航厦"),
    ("桃园", "w9847872", "桃园机场T2 桃园国际机场T2 台湾桃园国际机场T2 桃园机场第二航厦 桃园国际机场第二航厦 第二航厦"),
    ("大阪", "n280487841", "南海难波站 南海なんば駅 南海难波 南海电铁难波站"),
    ("大阪", "n6631008279", "大阪难波 近铁大阪难波"),
    ("奈良", "w98093571", "興福寺五重塔"),
    ("北京", "w136998797", "首都博物馆本馆 首都博物馆主馆"),
    ("广州", "n3677030154", "广州南站 广州南火车站 广州南高铁站"),
    ("广州", "w584204634", "广州塔 小蛮腰"),
    ("香港", "w536254041", "港珠澳大桥香港口岸旅检大楼 港珠澳大橋香港口岸旅檢大樓 香港口岸旅檢大樓 香港口岸旅检大楼"),
    ("香港", "r2462122", "上环港澳码头 上环港澳客运码头"),
    ("香港", "r16105017", "香港机场"),
    ("香港", "w965343484", "东涌巴士总站 东涌站巴士总站"),
    ("澳门", "w709236761", "外港码头"),
    ("澳门", "w709157095", "氹仔码头"),
    ("澳门", "w192183185", "大三巴"),
]

BINDINGS = {(city, key(name)): ident for city, ident, names in _BINDINGS for name in names.split()}
for _town, _ident, _names in (
        ("巴塞罗那", "n2158044594", ("Barcelona Sants", "Estació de Barcelona Sants", "Estación de Barcelona Sants",
                                     "Barcelona Sants Station", "巴塞罗那桑茨站", "巴塞罗那桑斯站", "桑茨火车站")),
        ("巴塞罗那", "n5314028227", ("Sant Pau - Dos de Maig",)),
        ("巴塞罗那", "r7422814", ("Recinte Modernista de Sant Pau", "Sant Pau Art Nouveau Site",
                                   "圣保罗医院现代主义建筑群", "圣十字圣保罗医院旧址")),
        ("巴塞罗那", "r9194723", ("圣家堂", "圣家族大教堂", "Sagrada Família", "Sagrada Familia",
                                   "La Sagrada Família", "La Sagrada Familia")),
        ("巴塞罗那", "w66713401", ("古埃尔公园", "桂尔公园", "Park Güell", "Parc Güell", "Parc Guell")),
        ("巴塞罗那", "r6288735", ("波盖利亚市场", "Mercat de la Boqueria", "La Boqueria")),
        ("佩皮尼昂", "n448465221", ("Gare de Perpignan", "Perpignan Station", "佩皮尼昂火车站", "佩皮尼昂站")),
        ("佩皮尼昂", "n1749738540", ("Office de Tourisme Perpignan Centre du Monde", "佩皮尼昂旅游咨询处")),
        ("佩皮尼昂", "n1295091008", ("Cinéma Le Castillet", "Cinema Le Castillet", "Cinéma Castillet")),
        ("佩皮尼昂", "w81690355", ("Cathédrale Saint-Jean-Baptiste de Perpignan", "Cathédrale de Perpignan",
                                     "Cathedrale Saint-Jean-Baptiste de Perpignan")),
        ("佩皮尼昂", "w435797919", ("Appart'City Confort Perpignan Centre Gare", "Appart'City Perpignan Centre Gare")),
        ("佩皮尼昂", "w785683140", ("Place de la Loge", "Plaça de la Llotja")),
        ("佩皮尼昂", "n1668597282", ("Vauban 1",)), ("佩皮尼昂", "n1668597235", ("Vauban 2",))):
    for _term in _names:
        BINDINGS[(_town, key(_term))] = _ident
for _prefix in ("桃园机场", "桃园国际机场", "台湾桃园国际机场"):
    for _n, _ident in (("一","w9847873"), ("二","w9847872")):
        BINDINGS[("桃园", key(_prefix+"第"+_n+"航站楼"))] = _ident


for _ident, _names in (
    ("w852229507", ("すみだリバーウォーク", "Sumida River Walk", "隅田川铁路桥步道")),
    ("w948627906", ("東京ミズマチ", "Tokyo Mizumachi")),
):
    for _term in _names:
        BINDINGS[("东京", key(_term))] = _ident


KIX_TOWN = {"大阪", "泉佐野", "泉南", "田尻町", "大阪府泉佐野", "大阪府泉南",
            "泉南郡田尻町", "大阪府泉南郡田尻町", "关西机场", "关西空港"}
KIX_T2 = {key(prefix+suffix) for prefix in ("関西国際空港", "関西空港", "关西机场", "关西国际机场", "KIX")
          for suffix in ("T2", "T2航站楼", "第二航站楼", "第2航站楼", "第2ターミナル")}
for _prefix in ("関西国際空港", "関西空港", "关西机场", "关西国际机场", "KIX"):
    for _suffix in ("T1", "T1航站楼", "第一航站楼", "第1航站楼", "第1ターミナル"):
        BINDINGS[("田尻町", key(_prefix + _suffix))] = "w61818937"
    for _suffix in ("T2", "T2航站楼", "第二航站楼", "第2航站楼", "第2ターミナル"):
        for _direction, _ident in (("国内", "w185622234"), ("国际", "w491526306")):
            for _term in ("線", "线", "出发", "到达"):
                BINDINGS[("田尻町", key(_prefix + _suffix + _direction + _term))] = _ident


def as_row(ident):
    return FEATURES.get(ident)

