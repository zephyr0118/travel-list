"""Reviewed OSM identities for high-value names with sub-site ambiguity.

OSM 2026-12-25, © OpenStreetMap contributors, ODbL 1.0. The city, IDs
and locations can be checked from the fixed Kansai PBF. For closed ways use
the interior representative point, never an extrapolated street address.
Each alias below is local to its exact operator or physical building.
"""
from __future__ import annotations

from .common import key

# id, name, latitude, longitude, category, Wikidata, aliases, parent
NARA = (
    ("w1134669589", "東大寺", 34.688244, 135.839757, "temple", "Q460367", "Tōdai-ji|Todai ji", ""),
    ("w43558121", "南大門", 34.685798, 135.839874, "city_gate", "Q107020496",
     "東大寺南大門|东大寺南大门|Nandaimon", "w1134669589"),
    ("w43558119", "大仏殿", 34.689065, 135.839873, "temple", "Q3012032",
     "東大寺大仏殿|东大寺大佛殿|Great Buddha Hall|Daibutsu-den", "w1134669589"),
    ("n737367061", "主入口", 34.688698, 135.839854, "entrance", "",
     "東大寺大仏殿主入口", "w43558119"),
    ("w196087156", "法華堂（三月堂）", 34.688803, 135.844033, "temple", "Q3139218",
     "法華堂|三月堂|東大寺三月堂|東大寺法華堂|Hokke-do|Sangatsu Hall", "w1134669589"),
    ("w354993353", "二月堂", 34.689274, 135.844267, "temple", "Q3341341",
     "東大寺二月堂|Nigatsu Hall|Nigatsu-do", "w1134669589"),
    ("w342931923", "絵馬堂茶屋", 34.68859, 135.843655, "cafe", "",
     "東大寺絵馬堂茶屋|东大寺绘马堂茶屋", "w1134669589"),
    ("w1134439456", "興福寺", 34.682974, 135.831865, "temple", "Q1070863", "Kōfuku-ji|Kohfukuji", ""),
    ("w158203506", "中金堂", 34.683278, 135.831173, "temple", "Q117750900",
     "興福寺中金堂|Central Golden Hall", "w1134439456"),
    ("w218642880", "元興寺", 34.677632, 135.831319, "temple", "Q1203099",
     "元興寺（極楽坊）|Gangō-ji|Gangoji", ""),
    ("n2447751651", "ならまち格子の家", 34.675024, 135.830667, "attraction", "",
     "奈良町格子の家|奈良町格子之家|Koshi-no-Ie Residence", ""),
    ("n3201501110", "庚申堂", 34.676543, 135.829836, "temple", "Q11485999",
     "奈良町庚申堂|ならまち庚申堂", ""),
    ("w309684104", "奈良町にぎわいの家", 34.677268, 135.830264, "museum", "",
     "Naramachi Nigiwai-no-Ie", ""),
    ("n3201575991", "樫舎", 34.678581, 135.830523, "pastry", "", "萬御菓子誂處 樫舎|Kashiya", ""),
    ("n4772027222", "釜粋", 34.682975, 135.828814, "restaurant", "",
     "うどん専門店 釜粋|うどん専門店 讃岐仕込み 釜粋|Kamaiki", ""),
    ("n4848693888", "鹿の舟 食堂 竈", 34.67382, 135.830632, "restaurant", "",
     "食堂 竈 Kamado|鹿の舟 竈|鹿之舟 食堂 竈", ""),
    ("w344611525", "天極堂 奈良本店", 34.687002, 135.834928, "cafe", "",
     "吉野本葛 天極堂 奈良本店|天极堂奈良本店", ""),
    ("w313173666", "平宗 奈良店 本館", 34.680119, 135.830383, "pastry", "",
     "柿の葉ずし 平宗 奈良店 本館", ""),
    ("n11110469905", "いろはグランホテル近鉄奈良駅前", 34.68278, 135.827128, "hotel", "",
     "Iroha Grand Hotel Kintetsu Nara Ekimae", ""),
    ("n11169283816", "変なホテルプレミア 奈良", 34.683735, 135.826404, "hotel", "",
     "変なホテル 奈良|Henn na Hotel Nara|Henn na Hotel Premier Nara", ""),
)
KNOWN_IDS = frozenset(item[0] for item in NARA)


def landmarks():
    names = {item[0]: item[1] for item in NARA}
    for ident, name, lat, lon, kind, q, aliases, pid in NARA:
        yield "奈良市", "", name, lat, lon, ident, kind, q, "", aliases, "", names.get(pid, ""), pid


def reviewed_label(city, label):
    """Restrict uncertain platforms rather than defaulting to a single operator."""
    return key(city) == "大阪" and key(label) in {"难波站", "なんば站", "nambastation"}

