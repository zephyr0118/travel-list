"""Local corrections for public sites with common names, stops or multiple access points.

Coordinates are WGS84, reviewed on 2026-12-27. Q rows are Wikidata CC0 P625.
n/w rows and corrections refer to the pinned China PBF © OpenStreetMap
contributors under ODbL 1.0. For ways use the interior representative point
for a closed shape or the midpoint of an open line. Streets, parks and bays
represent an area, never a shop, gate or boarding point. See SOURCES.md.
"""
from __future__ import annotations

# ID, city, district, name, latitude, longitude, category, alternate names, linked item
_SITES = (
    ("Q5642677", "北京市", "东城区", "中和殿", 39.916472, 116.390611, "heritage",
     "故宫中和殿|故宫博物院中和殿", ""),
    ("Q5642712", "北京市", "东城区", "保和殿", 39.917028, 116.390611, "heritage",
     "故宫保和殿|故宫博物院保和殿", ""),
    ("Q7126241", "北京市", "东城区", "乾清宫", 39.918778, 116.3905, "heritage",
     "故宫乾清宫|故宫博物院乾清宫", ""),
    ("Q5642719", "北京市", "东城区", "交泰殿", 39.919083, 116.3905, "heritage",
     "故宫交泰殿|故宫博物院交泰殿", ""),
    ("Q7126233", "北京市", "东城区", "坤宁宫", 39.919389, 116.390472, "heritage",
     "故宫坤宁宫|故宫博物院坤宁宫", ""),
    ("Q5642706", "北京市", "东城区", "养心殿", 39.91835, 116.3894, "heritage",
     "故宫养心殿|故宫博物院养心殿", ""),
    ("Q10401578", "北京市", "西城区", "烟袋斜街", 39.937692, 116.388597, "street", "", ""),
    ("Q1297152", "莆田市", "秀屿区", "湄洲岛", 25.076, 119.122, "island", "Meizhou Island", ""),
    ("Q7262281", "莆田市", "秀屿区", "莆田站", 25.353611, 119.0575, "station", "莆田火车站", ""),
    ("w885927440", "莆田市", "秀屿区", "鹅尾海蚀地质公园", 25.029853, 119.118744, "nature_reserve", "", ""),
    ("Q1569595", "福州市", "平潭县", "海坛岛", 25.546667, 119.776667, "island", "平潭岛|Haitan Island", ""),
    ("n5061866437", "泉州市", "丰泽区", "老君岩", 24.947633, 118.594691, "monument", "老君造像|清源山老君岩", "Q15904563"),
    # man_made=tower at the intersection specified by Quanzhou tourism.
    # The separate Wikidata coordinate lies hundreds of metres outside it.
    ("n7644089607", "泉州市", "鲤城区", "泉州钟楼", 24.915319, 118.58658, "tower",
     "钟楼|西街钟楼|泉州西街钟楼|泉州古城钟楼", ""),
    ("w294706463", "泉州市", "鲤城区", "中山中路", 24.911697, 118.585592, "street", "", ""),
    ("w294973991", "泉州市", "鲤城区", "金鱼巷", 24.910304, 118.58129, "street", "", ""),
    ("n4279265192", "泉州市", "晋江市", "五店市", 24.820488, 118.574139, "quarter",
     "五店市传统街区|晋江五店市传统街区|五店市传统文化旅游区", ""),
    ("w911417987", "厦门市", "思明区", "厦门市妇幼保健院", 24.452834, 118.076181, "hospital", "", ""),
    ("w106281039", "厦门市", "思明区", "大同路", 24.45956, 118.073779, "street", "Datong Road", ""),
    ("w106280928", "厦门市", "思明区", "开禾路", 24.461062, 118.069388, "street", "Kaihe Road", ""),
    ("w905727013", "厦门市", "思明区", "三明路", 24.452127, 118.062966, "street",
     "鼓浪屿三明路|Sanming Road", ""),
    # West junction of Sanming Road. The camera position is on public paths.
    # No claim about access to, or a coordinate inside, the historic building.
    ("n2402054329", "厦门市", "思明区", "最美转角（三明路口）", 24.452167, 118.062534, "viewpoint",
     "最美转角|鼓浪屿最美转角|鼓新路最美转角|三明路与鼓新路交叉口|鼓新路与三明路交叉口", ""),
    ("n8410922481", "泉州市", "丰泽区", "站房主入口", 24.975572, 118.563305, "gate", "泉州站主入口", ""),
    ("n11180423969", "厦门市", "集美区", "南侧出租车候车点", 24.638343, 118.070932, "pickup", "厦门北站出租车上客点", ""),
    ("Q16895506", "海口市", "龙华区", "冯小刚电影公社", 19.921944, 110.340278, "theme_park",
     "海口电影公社|观澜湖华谊冯小刚电影公社", ""),
    ("w1086121743", "三亚市", "海棠区", "三亚国际免税城", 18.373486, 109.746535, "mall",
     "cdf三亚国际免税城", ""),
    ("w671408695", "三亚市", "吉阳区", "亚龙湾海底世界", 18.234862, 109.65263, "quarter", "", ""),
    ("n634139253", "甘孜藏族自治州", "康定市", "折多山口", 30.074341, 101.804066, "saddle", "折多山垭口", ""),
    ("n710090121", "甘孜藏族自治州", "康定市", "子梅垭口", 29.517889, 101.72109, "saddle", "", ""),
    ("w292437519", "甘孜藏族自治州", "稻城县", "五色海", 28.380349, 100.351218, "lake", "亚丁五色海", ""),
    ("w292441041", "甘孜藏族自治州", "稻城县", "牛奶海", 28.37451, 100.346669, "lake", "亚丁牛奶海", ""),
    ("w292582075", "甘孜藏族自治州", "稻城县", "珍珠海(卓玛拉措)", 28.425153, 100.35146, "lake",
     "卓玛拉措|珍珠海|亚丁珍珠海", ""),
    ("n2959964824", "甘孜藏族自治州", "稻城县", "夏诺多吉", 28.385025, 100.417038, "peak", "", "Q10932172"),
    ("Q4779988", "香港", "深水埗区", "鴨寮街", 22.328716, 114.163927, "street", "Apliu Street", ""),
    ("w103239090", "香港", "深水埗区", "基隆街", 22.326787, 114.164639, "street", "Ki Lung Street", ""),
    ("w48126232", "香港", "离岛区", "大澳永安街", 22.253762, 113.862313, "street", "Tai O Wing On Street", ""),
    ("w95645357", "香港", "离岛区", "石仔埗街", 22.255322, 113.856898, "street",
     "大澳石仔埗街|Shek Tsai Po Street", "Q15910814"),
    ("Q7985661", "香港", "油尖旺区", "西九文化區", 22.3051, 114.162, "quarter",
     "西九龍文化區|West Kowloon Cultural District", ""),
    ("Q1984341", "香港", "离岛区", "昂坪360", 22.2565, 113.902, "cableway", "Ngong Ping 360", ""),
    ("w26321659", "香港", "离岛区", "東涌纜車站", 22.29017, 113.938643, "cable_station",
     "昂坪360東涌纜車站|Tung Chung Cable Car Terminal", "Q7225075"),
    # The public passenger building. Keep the port, bus islands, and its
    # surrounding restricted area separate. The broad port QID is omitted.
    ("w536254041", "香港", "离岛区", "港珠澳大橋香港口岸旅檢大樓", 22.317985, 113.951418, "border_terminal",
     "港珠澳大橋旅檢大樓|HZMB Passenger Clearance Building", ""),
    ("Q57599408", "香港", "离岛区", "港珠澳大橋香港口岸", 22.318083, 113.951111, "quarter", "HZMB Hong Kong Port", ""),
    ("Q11105143", "澳门", "大堂区", "板樟堂前地", 22.19447, 113.54045, "square", "Largo de S. Domingos", ""),
    ("w183607324", "澳门", "嘉模堂区", "官也街", 22.153585, 113.556974, "street", "Rua do Cunha", "Q7375637"),
    ("w842783264", "天津市", "和平区", "先农大院", 39.113358, 117.198655, "quarter", "天津先农大院", ""),
)

# These labels are attached to a primary ID, never rewritten globally.
# The two Macau temples intentionally remain distinct candidates.
ALIASES = {
    "g8384559": "故宫太和殿|故宫博物院太和殿",
    "w638807674": "故宫乾清门|故宫博物院乾清门",
    "w638308745": "故宫太和门|故宫博物院太和门",
    "w30802178": "故宫御花园|故宫博物院御花园",
    "w43921139": "天坛祈年殿|天坛公园祈年殿",
    "n13253369877": "衣锦坊水榭戏台|三坊七巷衣锦坊水榭戏台|三坊七巷水榭戏台",
    "w480355448": "第一市场|三亚第一市场|第一农贸市场",
    "n12399113673": "太琼糟粕醋海鲜火锅（亚龙湾店）|太琼百年糟粕醋海鲜火锅（亚龙湾店）",
    "w642501153": "美国领事馆旧址|原美国领事馆旧址|鼓浪屿美国领事馆旧址|前美国领事馆",
    "w127162549": "厦门中山路步行街",
    "w462460504": "亚龙湾沙滩|亚龙湾海滩",
    "r9443829": "西岛海洋文化旅游区|西岛景区|三亚西岛|西瑁洲岛",
    "n4790348922": "喜来登酒店|万宁神州半岛喜来登度假酒店|Sheraton Shenzhou Peninsula Resort",
    "n4790348927": "福朋酒店|万宁神州半岛福朋喜来登酒店|Four Points by Sheraton Shenzhou Peninsula",
    "n13731947846": "东京站京叶线|東京駅京葉線|京叶线东京站",
    "n11329319855": "东京站东海道新干线|東京駅東海道新幹線",
    "n11329319854": "东京站东北新干线|東京駅東北新幹線",
    "n6855784035": "厦鼓码头|邮轮中心厦鼓码头|厦门邮轮中心厦鼓码头|厦门国际邮轮中心厦鼓码头|东渡邮轮中心厦鼓码头",
    "n5275085628": "黄则和花生汤店|黄则和花生汤店（中山路店）|黄则和花生汤店（中山路总店）|黄则和花生汤（中山路总店）",
    "n11711254920": "南湖景区会景园码头|嘉兴南湖会景园码头",
    "w507687002": "大澳關帝古廟|大澳關帝廟|Tai O Kwan Tai Old Temple",
    "n281146548": "大澳渔村",
    "n4450002689": "福龍葡國餐|福龍葡國餐廳|Dragon Portuguese Cuisine",
    "w655138584": "哪吒庙|大三巴哪咤庙",
    "w693561337": "哪吒庙|哪吒古庙",
    "w164652578": "风琴博物馆",
    "w1240889775": "厦门园林植物园",
    "w568851188": "正定古城墙南城门|正定南城门|正定古城南门|正定长乐门",
    "w836093490": "双桥沟|双桥沟景区",
    "w836093487": "长坪沟|长坪沟景区",
    "w836093486": "海子沟|海子沟景区",
    "w1479827367": "千户藏寨",
    "r19260773": "分界洲岛",
    "w294978292": "闽台缘博物馆",
    "n4832607821": "惠丰饺子楼（西四北大街店）",
}

# OSM explicitly tags the named street or maps the specific restaurant
# inside the named mall. This is not a general suffix-removal rule.
STREET_BRANCH = {
    "n4832607821": {"惠丰饺子楼西四北大街店"},
    "n5275085628": {"黄则和花生汤店中山路店", "黄则和花生汤店中山路总店", "黄则和花生汤中山路总店"},
}

# References are OSM public_transport=station and have no separate berth or
# gate qualifier. Use the middle of the three station markers. The operator
# now calls this terminal 东渡客运码头. Never remap the generic 东渡码头.
NAMES = {"n6855784035": "东渡客运码头",
         "n4790348922": "神州半岛喜来登度假酒店", "n4790348927": "神州半岛福朋喜来登酒店"}
SEPARATE_TAGS = {"w1243692708": ("heritage", "Q123101942"),
                 "w1469685542": ("nature_reserve", ""),
                 "g8384559": ("heritage", "Q3393365"),
                 "w164669129": ("place_of_worship", "Q11180035")}
STATION_COMPLEX = {
    "n7160140842": "w478931114", "n14087531797": "w478931114", "w478931114": "w478931114",
    "n2149761647": "Q283196", "n11329319854": "Q283196", "n11329319855": "Q283196",
    "n13731947846": "Q283196", "Q283196": "Q283196",
}

# One reserve polygon and two point labels by the access road, neither of
# which is explicitly tagged as a gate. Use the reserve for the full name.
AREA_LABELS = frozenset({"n2783312831", "n4756490218"})

# The old Geonames parent field may describe a broad region. Do not change
# its source coordinate. See official locality evidence linked in SOURCES.md.
ADMIN = {
    "g8260819": ("甘孜藏族自治州", "康定市"),
    "g13532958": ("万宁市", "万宁市"),
}
# GeoNames' old county assignment conflicts with the verified island in
# Lingshui. Retain the full named OSM boundary r19260773 instead.
OMITTED = frozenset({"g13532966", "n6855784014", "n6855784025"})

# These separate public facilities are useful starting points. None is
# asserted to be the only legal route into a reserve.
ACCESS = {
    "w482899234": ("西岛", "r9443829", "parking"),
    "n8410922481": ("泉州站", "n1879551038", "gate"),
    "n11180423969": ("厦门北站", "n6527623010", "pickup"),
    "w1352518193": ("四姑娘山双桥沟景区", "w836093490", "ticket"),
    "n6034207696": ("四姑娘山长坪沟景区", "w836093487", "ticket"),
    "n3827820603": ("四姑娘山海子沟景区", "w836093486", "ticket"),
}


def landmarks():
    for ident, city, district, title, lat, lon, category, extra, q in _SITES:
        yield (city, district, title, lat, lon, ident, category,
               ident if ident.startswith("Q") else q, "", extra, "", "", "")

