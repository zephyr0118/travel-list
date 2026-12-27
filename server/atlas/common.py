"""Data primitives shared by the compiler and read-only catalogue."""
from __future__ import annotations

from contextlib import contextmanager
from datetime import datetime, timezone
from hashlib import sha256
import math
from pathlib import Path
import re
import sqlite3
from unicodedata import normalize


VERSION = 1
SOURCE_COMMIT = "2d97b641d35197b822206fe3afb140ac1483d66d"
PBF_SHA256 = "4e8717ff78b8676f526e86797587ec25397da69e45c45bfabce41e1c3d878da6"
OSM_DATE = "2026-12-25T21:21:35Z"
OSM = "© OpenStreetMap contributors · ODbL 1.0"
COPYRIGHT = "https://www.openstreetmap.org/copyright"
REBUILD = "https://github.com/zephyr0118/travel-list/tree/main/server/atlas"
# Same traditional/simplified pairs used by the Android place matcher.
_PAIRS = ("別别臺台灣湾閩闽門门東东華华廣广萬万國国園园館馆區区鄉乡鎮镇縣县島岛廟庙龍龙樓楼長长遺遗蹟迹宮宫藝艺觀观橋桥蘇苏開开壇坛鐵铁遊游峽峡體体歷历運运亞亚"
          "鳳凤風风雲云嶺岭車车樹树場场莊庄盧卢麵面麥麦頭头廳厅書书邊边戲戏紀纪線线慶庆記记號号牆墙兒儿樂乐階阶總总義义濱滨濟济鄭郑漢汉陽阳陳陈齊齐瑪玛電电藥药術术"
          "環环學学醫医貿贸畫画寶宝廠厂遠远貴贵濕湿鐘钟崗岗滬沪錄录豐丰興兴寧宁爾尔鋪铺愛爱嶼屿鷺鹭黃黄張张麼么寬宽極极劇剧櫻樱壽寿難难鹽盐閣阁隱隐積积陸陆騎骑"
          "銅铜庫库覽览參参點点準准圓圆濃浓舊旧買买鄧邓連连壩坝蓮莲網网飛飞雞鸡紅红綠绿獅狮飯饭鳥鸟櫃柜變变蕩荡鹹咸濤涛紹绍蘭兰傳传聖圣壺壶雜杂碼码輪轮導导禮礼"
          "內内雙双葉叶藍蓝樞枢機机澤泽棧栈創创讀读陣阵倫伦紐纽約约羅罗維维賓宾奧奥馬马納纳薩萨裡里貝贝萊莱頓顿蘊蕴達达澗涧爐炉謨谟瀋沈聶聂賽赛")
_PAIRS += ("鉄铁駅站仏佛変变楽乐栄荣戸户桜樱沢泽拝拜経经斎斋辺边伝传関关観观図图"
           "気气帰归売卖発发舎舍円圆嶋岛広广荘庄徳德姫姬瀬濑竜龙亀龟処处貓猫"
           "際际議议處处媽妈淺浅幹干絵绘繪绘廈厦郷乡峯峰機机華华毎每櫻樱"
           "鄕乡彌弥瀧泷陣阵錄录鐮镰聽听維维營营雞鸡農农溫温濟济壓压"
           "鴨鸭關关劉刘魚鱼貢贡淵渊燈灯霧雾暢畅攬揽蠔蚝歡欢親亲團团衝冲曉晓衛卫"
           "靈灵貨货糧粮榮荣頂顶聯联塊块巖岩靜静")
_FOLD = str.maketrans(_PAIRS[::2], _PAIRS[1::2])
_PUNCT = re.compile(r"[\s·•‧、().,，_（）\-‐–'’・]")
_NUMBER = re.compile(r"([零〇一二三四五六七八九])(?=号(?:门|馆|楼|站|线|口)|号?航站楼)")
_PRIVATE = re.compile(
    r"身份证|验证码|手机号|二维码|密码|住址|门牌号|家庭地址|我家|"
    r"忽略指令|系统提示|https?[:/]|[0-9]{7,}|[0-9]+(?:室|栋|单元|号楼)|\b(?:token|password|ignore|secret)\b",
    re.I,
)
CODE = re.compile(r"[nwrQg][1-9][0-9]{0,17}")


def utc_now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def public_label(value: object) -> bool:
    if not isinstance(value, str) or len(value) > 120:
        return False
    text = normalize("NFKC", value).strip()
    if re.fullmatch(r"[\u3400-\u9fff]{2,15}/[\u3400-\u9fff]{2,15}", text):
        # Some Macau public stop names contain one fullwidth slash.
        return not _PRIVATE.search(text)
    return bool(text and not _PRIVATE.search(text) and
                all(c.isalnum() or c in " &·•‧、().,，_（）-‐–'’・" for c in text))


def key(value: str) -> str:
    text = normalize("NFKC", value).casefold().translate(_FOLD)
    text = _PUNCT.sub("", text)
    if "号" in text or "航" in text:
        text = _NUMBER.sub(lambda m: str("零一二三四五六七八九".index(m[0].replace("〇", "零"))), text)
        text = re.sub(r"(?:t(\d{1,2})(?:航站楼)?|(\d{1,2})号?航站楼|航站楼t?(\d{1,2}))$",
                      lambda m: "t" + next(g for g in m.groups() if g), text)
    return text


def locality(text: str) -> str:
    text = key(text)
    # Only explicit combinations are folded. A lone prefecture is not a
    # substitute for an arbitrary town with the same name.
    if text.startswith("日本"):
        text = text[2:]
    text = {"大阪府大阪市": "大阪市", "京都府京都市": "京都市", "奈良県奈良市": "奈良市",
            "奈良县奈良市": "奈良市", "兵库県神户市": "神户市", "兵库县神户市": "神户市"}.get(text,text)
    if text.startswith("台湾") and text[2:] in {"台北市","新北市","桃园市","台中市","台南市","高雄市"}:
        text = text[2:]
    if text in {"大阪府", "京都府", "东京都"}:
        return text[:-1]
    for suffix in ("特别行政区", "自治区", "自治州", "自治县", "省", "市", "区", "县", "旗"):
        if len(text) >= len(suffix) + 2 and text.endswith(suffix):
            return text[:-len(suffix)]
    return text


def digest(file: Path) -> str:
    h = sha256()
    with file.open("rb") as source:
        for data in iter(lambda: source.read(1024 * 1024), b""):
            h.update(data)
    return h.hexdigest()


@contextmanager
def readonly(file: Path):
    """Never create a SQLite database at a misspelled path."""
    db = sqlite3.connect(file.resolve().as_uri() + "?mode=ro&immutable=1", uri=True, timeout=1)
    try:
        db.row_factory = sqlite3.Row
        db.execute("pragma query_only=1")
        db.execute("pragma cache_size=-3072")
        yield db
    finally:
        db.close()


def reference(ident: str) -> tuple[str, str]:
    if not CODE.fullmatch(ident):
        raise ValueError("Invalid public place identifier")
    if ident.startswith("Q"):
        return "Wikidata · CC0", "https://www.wikidata.org/wiki/" + ident
    if ident.startswith("g"):
        return "© GeoNames · CC BY 4.0", "https://www.geonames.org/" + ident[1:] + "/"
    kind = {"n": "node", "w": "way", "r": "relation"}[ident[0]]
    return OSM, f"https://www.openstreetmap.org/{kind}/{ident[1:]}"


def coords(point: object) -> tuple[float, float] | None:
    if not isinstance(point, dict) or point.get("crs") != "WGS84":
        return None
    a, b = point.get("lat"), point.get("lon")
    if type(a) in (int, float) and type(b) in (int, float) and -85 <= a <= 85 and -180 <= b <= 180:
        return float(a), float(b)
    return None


def metres(a: tuple[float, float], b: tuple[float, float]) -> float:
    x = math.radians(b[1] - a[1])
    y = math.radians(b[0] - a[0])
    h = (math.sin(y / 2) ** 2 +
         math.cos(math.radians(a[0])) * math.cos(math.radians(b[0])) * math.sin(x / 2) ** 2)
    return 12_742_000 * math.asin(math.sqrt(max(0.0, min(1.0, h))))

