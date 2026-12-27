"""Exact names for selected administrative boundaries and transit labels.

Only explicit labels are translated. Never derive the user's country from
language alone, or equate a city with its whole province or metro area.
"""
from __future__ import annotations

from .common import key
from .regions import SOUTH_KOREA, SINGAPORE

# Local metropolitan municipalities and independent city boundaries.
# Gwangju Metropolitan City must stay distinct from Gwangju in Gyeonggi.
_KR = {
    "서울특별시": ("首尔", "서울", "Seoul", "首爾特別市"),
    "인천광역시": ("仁川", "인천", "Incheon", "仁川廣域市"),
    "부산광역시": ("釜山", "부산", "Busan", "釜山廣域市"),
    "대구광역시": ("大邱", "대구", "Daegu", "大邱廣域市"),
    "울산광역시": ("蔚山", "울산", "Ulsan", "蔚山廣域市"),
    "대전광역시": ("韩国大田", "대전", "Daejeon", "大田廣域市"),
    "광주광역시": ("光州", "광주", "Gwangju", "光州廣域市"),
    "세종특별자치시": ("世宗", "세종", "Sejong", "世宗特别自治市"),
    "제주시": ("济州", "제주", "Jeju", "濟州市"),
    "서귀포시": ("西归浦", "서귀포", "Seogwipo", "西歸浦市"),
    "수원시": ("水原", "수원", "Suwon"),
    "전주시": ("韩国全州", "전주", "Jeonju"),
    "경주시": ("庆州", "경주", "Gyeongju"),
    "김해시": ("金海", "김해", "Gimhae"),
    "김포시": ("金浦", "김포", "Gimpo"),
    "성남시": ("城南", "성남", "Seongnam"),
    "춘천시": ("春川", "춘천", "Chuncheon"),
    "강릉시": ("韩国江陵", "강릉", "Gangneung"),
    "속초시": ("束草", "속초", "Sokcho"),
    "평창군": ("平昌郡", "평창", "Pyeongchang"),
    "여수시": ("韩国丽水", "여수", "Yeosu"),
    "청주시": ("清州", "청주", "Cheongju"),
}

# OSM, 2026-12-25, © OpenStreetMap contributors, ODbL. This extract
# contains cross-border fringe relations, including ambiguous names. An
# explicit level-6 label list avoids interpreting all Korean-language
# municipalities or the merged metropolitan province as a single city.
_KR_LOCAL = """
가평군=加平郡 강진군=康津郡 거제시=巨济 거창군=居昌郡 경산시=庆山 계룡시=鸡龙 고령군=高灵郡 고양시=韩国高阳 고창군=高敞郡
고흥군=高兴郡 곡성군=谷城郡 공주시=公州 과천시=果川 광명시=韩国光明 광양시=光阳 광주시=京畿道光州 괴산군=槐山郡 구례군=求礼郡
구리시=九里 구미시=龟尾 군산시=群山 군포시=军浦 금산군=锦山郡 김제시=金堤 김천시=金泉 나주시=罗州 남양주시=南杨州
남원시=南原 남해군=南海郡 논산시=论山 단양군=丹阳郡 담양군=潭阳郡 당진시=唐津 동두천시=东豆川 동해시=韩国东海 목포시=木浦
무안군=务安郡 무주군=茂朱郡 문경시=闻庆 밀양시=密阳 보령시=保宁 보성군=宝城郡 보은군=报恩郡 봉화군=奉化郡 부안군=扶安郡
부여군=扶余郡 부천시=富川 사천시=泗川 산청군=山清郡 삼척시=三陟 상주시=尚州 서산시=瑞山 서천군=舒川郡 성주군=星州郡
순창군=淳昌郡 순천시=顺天 시흥시=韩国始兴 신안군=新安郡 아산시=牙山 안동시=安东 안산시=安山 안성시=安城 안양시=安养
양구군=杨口郡 양산시=韩国梁山 양양군=襄阳郡 양주시=杨州 양평군=杨平郡 여주시=骊州 연천군=涟川郡 영광군=灵光郡 영덕군=盈德郡
영동군=永同郡 영암군=灵岩郡 영양군=英阳郡 영월군=宁越郡 영주시=荣州 영천시=韩国永川 예산군=礼山郡 예천군=醴泉郡 오산시=乌山
옥천군=沃川郡 완도군=莞岛郡 완주군=完州郡 용인시=龙仁 울릉군=郁陵郡 울진군=蔚珍郡 원주시=韩国原州 음성군=阴城郡 의령군=宜宁郡
의성군=义城郡 의왕시=义王 의정부시=议政府 이천시=韩国利川 익산시=益山 인제군=麟蹄郡 임실군=任实郡 장성군=长城郡 장수군=长水郡
장흥군=长兴郡 정선군=旌善郡 정읍시=井邑 제천시=堤川 증평군=曾坪郡 진도군=珍岛郡 진안군=镇安郡 진주시=韩国晋州 진천군=镇川郡
창녕군=昌宁郡 창원시=昌原 천안시=天安 청도군=清道郡 청송군=青松郡 청양군=青阳郡 충주시=忠州 칠곡군=漆谷郡 태백시=韩国太白
태안군=泰安郡 통영시=统营 파주시=坡州 평택시=平泽 포천시=抱川 포항시=浦项 하남시=韩国河南 하동군=河东郡 함안군=咸安郡
함양군=咸阳郡 함평군=咸平郡 합천군=陕川郡 해남군=海南郡 홍성군=洪城郡 홍천군=洪川郡 화성시=华城 화순군=和顺郡 화천군=华川郡
횡성군=横城郡
"""
for _entry in _KR_LOCAL.split():
    _local, _translated = _entry.split("=")
    _KR[_local] = (_translated, _local if _local == "광주시" else _local.removesuffix("시"))

# These level-6 counties are part of metropolitan cities. Do not replace
# those cities with overlapping independent county polygons.
_METRO_COUNTIES = {"강화군", "기장군", "군위군", "달성군", "울주군"}
_CITY = {
    "fukuoka": "福岡", "福冈": "福岡", "福冈县福冈": "福岡", "福岡県福岡": "福岡",
    "hiroshima": "广岛", "广岛县广岛": "广岛", "广岛県广岛": "广岛",
    "dazaifu": "太宰府", "福冈县太宰府": "太宰府", "福岡県太宰府": "太宰府",
    "sapporo": "札幌", "北海道札幌": "札幌", "otaru": "小樽", "北海道小樽": "小樽",
    "chitose": "千岁", "千歳": "千岁", "北海道千歳": "千岁", "北海道千岁": "千岁",
    "hakodate": "函馆", "北海道函馆": "函馆",
    "nagasaki": "长崎", "kumamoto": "熊本", "beppu": "别府",
    "kagoshima": "鹿儿岛", "singapore": "新加坡", "johorbahru": "新山",
    "马来西亚新山": "新山", "柔佛新山": "新山",
    "韩国广州": "京畿道光州", "京畿道广州": "京畿道光州", "경기도광주시": "京畿道光州",
    "韩国京畿道光州": "京畿道光州", "韩国京畿道广州": "京畿道光州",
    "pohang": "浦项", "andong": "安东", "gongju": "公州", "yeosu": "韩国丽水",
    "goyang": "韩国高阳", "suncheon": "顺天", "paju": "坡州",
    "gapyeong": "加平郡", "yongin": "龙仁", "mokpo": "木浦", "tongyeong": "统营",
}
for _local, _labels in _KR.items():
    for _form in (_local, *_labels):
        _CITY[key(_form)] = _labels[0]
    _CITY[key("韩国"+_labels[0].removeprefix("韩国"))] = _labels[0]


def city_alias(town: str) -> str:
    from .europe import MUNICIPAL_NAMES
    return _CITY.get(town, MUNICIPAL_NAMES.get(town, town))


def area_label(tags, region):
    """Return the municipal name and its layer, or no usable boundary."""
    level = tags.get("admin_level")
    name = tags.get("name", "")
    if region == SOUTH_KOREA:
        local = tags.get("name:ko", name)
        if local in _KR and level == ("4" if local.endswith(("광역시","특별시","특별자치시")) else "6"):
            return _KR[local][0], "city"
        if level == "6" and (local in _METRO_COUNTIES or
                              local == "옹진군" and tags.get("wikidata") == "Q50310"):
            return local, "district"
        if level in {"6", "7", "8"} and local.endswith("구"):
            return local, "district"
    elif region == SINGAPORE:
        if (level == "2" and (tags.get("ISO3166-1") == "SG" or tags.get("ISO3166-1:alpha2") == "SG"
                              or tags.get("name:en") == "Singapore" or name == "Singapore")):
            return "新加坡", "city"
        # Include the actual city council only. The district (Daerah Johor
        # Bahru) is considerably larger and includes different municipalities.
        if level in {"6", "7", "8", "9"} and (
                name == "Majlis Bandaraya Johor Bahru" or tags.get("name:en") == "Johor Bahru City Council"):
            return "新山", "city"
    return "", ""

