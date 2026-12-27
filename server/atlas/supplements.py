"""Small manually checked public QID set and constrained legacy city streets.

The named Wikidata items below use public CC0 P625 values reviewed 2026-12-27.
The selected locality/aliases are for search only, never for route snapping.
See https://www.wikidata.org/wiki/<QID> and SOURCES.md.
"""
from __future__ import annotations

from collections import defaultdict
import gzip
from pathlib import Path
import struct

from .common import CODE, locality, public_label

# Destination, administrative subdivision if relevant, subject, Q number,
# WGS84 latitude, longitude, type and public aliases.
_ITEMS = (
    ("杭州", "西湖区", "西湖", "Q502371", 30.2375, 120.140833, "lake", "杭州西湖|West Lake"),
    ("北京", "", "北京首都国际机场三号航站楼", "Q55753751", 40.056944, 116.608889,
     "terminal", "首都机场T3|首都国际机场T3|北京首都机场T3|北京首都国际机场T3"),
    ("北京", "西城区", "什刹海", "Q1136851", 39.938019, 116.387061, "lake", "Shichahai"),
    ("天津", "", "天津之眼", "Q750548", 39.153364, 117.180262, "attraction", "天津之眼摩天轮"),
    ("天津", "和平区", "五大道", "Q5455997", 39.1095, 117.1967, "quarter", "五大道历史文化街区"),
    ("漳州", "龙海区", "漳州站", "Q8070491", 24.4569, 117.706, "station", "漳州火车站"),
    ("泉州", "晋江市", "泉州南站", "Q122927393", 24.740041, 118.580378, "station", ""),
    ("厦门", "集美区", "集美学村", "Q130362710", 24.567966, 118.088129, "quarter", "Jimei School Village"),
    ("南平", "武夷山市", "武夷山风景名胜区", "Q11123986", 27.65, 117.95, "nature_reserve", "武夷山风景区|武夷山景区"),
    ("南平", "武夷山市", "九曲溪", "Q109350315", 27.637518, 117.971531, "river", ""),
    ("三亚", "", "三亚湾", "Q7420780", 18.258045, 109.450092, "bay", "Sanya Bay"),
    ("三亚", "", "亚龙湾", "Q8047513", 18.210833, 109.654444, "bay", "Yalong Bay"),
    ("三亚", "", "天涯海角", "Q857031", 18.2911, 109.347, "attraction", "天涯海角游览区"),
    ("三亚", "", "南山寺", "Q4494941", 18.304336, 109.206161, "temple", "三亚南山寺"),
    ("三亚", "", "南山海上观音圣像", "Q2976528", 18.292222, 109.208331, "monument", "南山海上观音|海上观音"),
    ("成都", "锦江区", "成都太古里", "Q15933370", 30.654768, 104.083209, "mall", "太古里|成都远洋太古里"),
    ("重庆", "", "长江索道", "Q21051796", 29.55752, 106.58566, "cableway", "长江索道景区"),
    ("甘孜藏族自治州", "稻城县", "稻城亚丁", "Q1059996", 28.4635, 100.2812, "nature_reserve",
     "亚丁|稻城亚丁景区|亚丁自然保护区"),
    ("甘孜藏族自治州", "康定市", "新都桥镇", "Q11084411", 30.04866, 101.4929, "town", "新都桥"),
    ("阿坝藏族羌族自治州", "小金县", "四姑娘山", "Q832362", 31.10635, 102.90198, "peak", ""),
    ("香港", "", "太平山", "Q17541", 22.275469, 114.143828, "peak", "太平山顶|香港太平山顶|Victoria Peak"),
    ("香港", "", "香港故宫文化博物馆", "Q28121712", 22.3021, 114.1556, "museum", "香港故宫"),
    ("香港", "", "维多利亚港", "Q155643", 22.29, 114.17, "bay", "维港|Victoria Harbour"),
    ("香港", "", "尖沙咀天星码头", "Q857264", 22.293792, 114.168673, "ferry_terminal", "尖沙咀码头"),
    ("香港", "", "大馆", "Q10871919", 22.281262, 114.154045, "attraction", "Tai Kwun"),
    ("澳门", "", "议事亭前地", "Q837935", 22.193583, 113.539667, "attraction", "Senado Square"),
    ("澳门", "", "妈阁庙", "Q2149114", 22.186111, 113.531139, "temple", "A-Ma Temple"),
    ("澳门", "", "澳门旅游塔会展娱乐中心", "Q1568304", 22.179722, 113.536667, "tower", "澳门旅游塔|Macau Tower"),
    ("台北", "中正区", "台北车站", "Q700588", 25.047778, 121.517222, "station", "台北站|Taipei Main Station"),
    ("台北", "信义区", "台北101", "Q83101", 25.033611, 121.564722, "tower", "Taipei 101|台北101大楼"),
    ("台北", "士林区", "国立故宫博物院", "Q540668", 25.102222, 121.548611, "museum",
     "台北故宫博物院|台北故宫|National Palace Museum"),
    ("台北", "万华区", "西门町", "Q63227", 25.0426, 121.508, "quarter", "Ximending"),
    ("台北", "中正区", "中正纪念堂", "Q540794", 25.034444, 121.521667, "memorial", "Chiang Kai-shek Memorial Hall"),
    ("桃园", "大园区", "台湾桃园国际机场", "Q44856", 25.076389, 121.223889, "aerodrome",
     "桃园国际机场|桃园机场|TPE|Taoyuan International Airport"),
    ("高雄", "三民区", "高雄车站", "Q709900", 22.64, 120.302778, "station", "高雄站|Kaohsiung Station"),
    ("大阪", "大阪市", "大阪城", "Q321242", 34.687222, 135.525833, "castle", "Osaka Castle"),
    ("大阪", "大阪市", "大阪城公园", "Q150118", 34.687378, 135.525844, "park", "Osaka Castle Park"),
    ("大阪", "大阪市", "大阪站", "Q801694", 34.7025, 135.496111, "station", "JR大阪站|Osaka Station|大阪駅"),
    ("大阪", "中央区", "大阪难波站", "Q2310134", 34.667114, 135.499142, "station",
     "大阪難波駅|近铁大阪难波站|Osaka Namba Station"),
    ("大阪", "大阪市", "新大阪站", "Q801438", 34.733611, 135.5, "station", "新大阪駅|Shin Osaka Station"),
    ("大阪", "大阪市", "道顿堀", "Q964876", 34.668611, 135.501389, "quarter", "道頓堀|Dotonbori"),
    ("大阪", "大阪市", "心斋桥", "Q1049109", 34.6725, 135.5, "quarter", "心齋橋|心斋桥筋|Shinsaibashi"),
    ("大阪", "大阪市", "通天阁", "Q1148463", 34.652222, 135.506111, "tower", "Tsutenkaku"),
    ("大阪", "大阪市", "日本环球影城", "Q1375103", 34.6647, 135.433, "theme_park",
     "大阪环球影城|环球影城|USJ|Universal Studios Japan"),
    ("大阪", "", "关西国际机场", "Q193682", 34.430556, 135.230278, "aerodrome",
     "关西机场|关西空港|KIX|Kansai International Airport"),
    ("京都", "", "京都站", "Q801046", 34.985556, 135.758611, "station", "京都駅|JR京都站|Kyoto Station"),
    ("京都", "", "清水寺", "Q221716", 34.994831, 135.785003, "temple", "Kiyomizu-dera"),
    ("京都", "", "伏见稻荷大社", "Q714828", 34.967202, 135.773386, "shrine", "伏见稻荷|Fushimi Inari-taisha"),
    ("京都", "", "鹿苑寺", "Q270983", 35.0395, 135.7285, "temple", "金阁寺|Kinkakuji"),
    ("京都", "", "慈照寺", "Q257473", 35.026667, 135.798333, "temple", "银阁寺|銀閣寺|Ginkakuji"),
    ("京都", "", "岚山", "Q2859566", 35.009583, 135.666389, "peak", "嵐山|Arashiyama"),
    ("京都", "", "渡月桥", "Q11561923", 35.012806, 135.677722, "bridge", "Togetsukyo"),
    ("京都", "", "二条城", "Q1013399", 35.014167, 135.7475, "castle", "二條城|Nijo Castle"),
    ("京都", "", "祇园", "Q926312", 35.00349, 135.77505, "quarter", "祗园|Gion"),
    ("京都", "", "八坂神社", "Q692714", 35.003645, 135.778529, "shrine", "Yasaka Shrine"),
    ("京都", "", "锦市场", "Q11650434", 35.005028, 135.766139, "marketplace", "錦市場|Nishiki Market"),
    ("奈良", "", "奈良公园", "Q1186358", 34.685453, 135.843411, "park", "Nara Park"),
    ("奈良", "", "东大寺", "Q460367", 34.689167, 135.839722, "temple", "Todaiji"),
    ("奈良", "", "东大寺大佛殿", "Q3012032", 34.689, 135.8399, "temple", "東大寺大仏殿"),
    ("奈良", "", "东大寺二月堂", "Q3341341", 34.689278, 135.844278, "temple", "東大寺二月堂|Nigatsu-do"),
    ("奈良", "", "东大寺法华堂", "Q3139218", 34.688745, 135.844046, "temple",
     "東大寺法華堂|东大寺法华堂（三月堂）|東大寺三月堂|Hokke-do"),
    ("奈良", "", "兴福寺", "Q1070863", 34.683207, 135.831302, "temple", "興福寺|Kofukuji|Kohfukuji"),
    ("奈良", "", "元兴寺", "Q1203099", 34.678056, 135.831111, "temple", "元興寺|元興寺（極楽坊）|Gangoji"),
    ("奈良", "", "猿泽池", "Q11572131", 34.681389, 135.830833, "pond", "猿沢池|Sarusawa Pond"),
    ("奈良", "", "汉国神社", "Q11565493", 34.683488, 135.825222, "shrine", "漢國神社|漢国神社"),
    ("奈良", "", "奈良町", "Q11274524", 34.67584, 135.82998, "quarter", "ならまち|Naramachi"),
    ("奈良", "", "奈良町资料馆", "Q11445139", 34.676889, 135.830028, "museum", "奈良町資料館"),
    ("奈良", "", "春日大社", "Q714559", 34.681336, 135.848348, "shrine", "Kasuga Taisha"),
    ("奈良", "", "奈良站", "Q1150978", 34.680661, 135.819022, "station", "JR奈良站|奈良駅|Nara Station"),
    ("奈良", "", "近铁奈良站", "Q6414371", 34.684436, 135.827419, "station", "近鉄奈良駅|Kintetsu Nara Station"),
    ("奈良", "", "奈良国立博物馆", "Q147312", 34.6837, 135.8364, "museum", "Nara National Museum"),
    ("神户", "", "神户港塔", "Q798766", 34.6825, 135.186667, "tower", "Kobe Port Tower"),
    ("神户", "", "新神户站", "Q801435", 34.706667, 135.195833, "station", "新神戸駅|Shin Kobe Station"),
    ("姬路", "", "姬路城", "Q188754", 34.839444, 134.693611, "castle", "Himeji Castle"),
    ("东京", "", "东京站", "Q283196", 35.680833, 139.766944, "station", "東京駅|Tokyo Station"),
    ("东京", "", "浅草寺", "Q615183", 35.714556, 139.796639, "temple", "淺草寺|Sensoji"),
    ("东京", "", "东京晴空塔", "Q57965", 35.710056, 139.810722, "tower", "东京天空树|Tokyo Skytree"),
    ("东京", "", "东京铁塔", "Q183536", 35.658611, 139.745556, "tower", "东京塔|Tokyo Tower"),
    ("东京", "", "东京国际机场", "Q204853", 35.553333, 139.781111, "aerodrome", "羽田机场|HND"),
    ("成田", "", "成田国际机场", "Q36454", 35.7649, 140.38845, "aerodrome", "成田机场|NRT"),
    ("浦安", "", "东京迪士尼乐园", "Q843997", 35.632778, 139.880556, "theme_park", "Tokyo Disneyland"),
    ("浦安", "", "东京迪士尼海洋", "Q1202341", 35.626667, 139.888056, "theme_park", "Tokyo DisneySea"),
)
JAPAN = {"东京", "京都", "大阪", "奈良", "神户", "姬路", "成田", "浦安"}


def landmarks():
    for city, district, name, ident, lat, lon, kind, aliases in _ITEMS:
        yield city, district, name, lat, lon, ident, kind, ident, "", aliases, "", "", ""


def _county_proofs(cities):
    areas = {}
    with gzip.open(cities / "areas61.gz", "rt", encoding="utf8") as stream:
        for line in stream:
            ref, level, district, city, *_ = line.split("\t")
            if level == "6":
                areas[int(ref[1:])] = district, city
    result = defaultdict(list)
    with (cities / "county61.bin").open("rb") as f:
        magic, size, count = struct.unpack(">4sHH", f.read(8))
        if magic != b"CT61" or size != 64:
            raise ValueError("Invalid county proofs")
        row = struct.Struct(">qiiiiH")
        items = [row.unpack(f.read(row.size)) for _ in range(count)]
        for ref, x0, y0, x1, y1, n in items:
            mask = gzip.decompress(f.read(n))
            district, city = areas[ref]
            if len(mask) != 512:
                raise ValueError("Invalid jurisdiction mask")
            for label in {locality(city), locality(district)}:
                result[label].append((district, city, x0, y0, x1, y1, mask))
    return result


def _city(proofs, y, x):
    for district, city, x0, y0, x1, y1, mask in proofs:
        if x0 <= x < x1 and y0 <= y < y1:
            row = (y-y0)*64 // (y1-y0)
            col = (x-x0)*64 // (x1-x0)
            if mask[row*8+col//8] & (1 << (col%8)):
                yield district, city


def streets(cities: Path, db):
    """Supplement named public pedestrian streets, guarded by district masks.

    No arbitrary older place rows, old stations or features in overlapping
    city rectangles are imported. Blocked or unclassified rows are excluded.
    """
    proofs = _county_proofs(cities)
    seen = set()
    for table in sorted(cities.glob("*.tsv.pack")):
        destination = locality(table.name.removesuffix(".tsv.pack"))
        with gzip.open(table, "rt", encoding="utf8") as source:
            for line in source:
                fields = line.rstrip().split("\t")
                if len(fields) != 6 or fields[4:] != ["2", "pedestrian"]:
                    continue
                label, lat, lon, ident = fields[:4]
                if (not CODE.fullmatch(ident) or not ident.startswith("w") or
                        not public_label(label) or len(label) < 2 or ident in seen):
                    continue
                if db.execute("select 1 from poi where id=? limit 1", (ident,)).fetchone():
                    continue
                hits = list(_city(proofs[destination], round(float(lat)*1e7), round(float(lon)*1e7)))
                if len(hits) != 1 or not hits[0][1]:
                    continue
                district, city = hits[0]
                seen.add(ident)
                yield city, district, label, lat, lon, ident, "street", "", "", "", "", "", ""

