"""Small public source directory for identity, gate direction and operator links.

Facts are scoped to the specific public ID. No temporary opening hours are
turned into recurring rules. Opening or ticket availability always requires
a separate date-specific check.
"""
from __future__ import annotations

from .common import key

DPM = "https://www.dpm.org.cn/Visit.html"
DPM_TICKETS = "https://ticket.dpm.org.cn/"
XIAMEN_FERRY = "https://m.xmferry.com/wx/hbjgd/index.htm"
KAIYUAN = "https://quanzhou.gov.cn/lyb/lytj/rmjdtj/202202/t20220224_2699974.htm"
SUZHOU = "https://www.szmuseum.com/"
YALONG = "https://park.ylwpark.com/travel/detail/id/9.html"
WEST_ISLAND = "https://lwj.sanya.gov.cn/wljsite/gqdt/202307/b16dd08c8e8f4117a068b0b11003897a.shtml"
WEST_VILLAGE = "https://zhuanti.mct.gov.cn/csxz2022/hainan/detail/1527.html"
WEST_MAINLAND = "https://lwj.sanya.gov.cn/wljsite/gqdt/202610/c99803930b3b4f3a8e98a8af6f6bdf43.shtml"
WEST_PIERS = "https://news.hainan.net/zixun/2026/02/10/4801939.shtml"
SHERATON = "https://www.marriott.com.cn/hotels/syxps-sheraton-shenzhou-peninsula-resort/dining/"
WESTIN = "https://www.marriott.com.cn/hotels/hakwi-the-westin-haikou/dining/"
TOKYO = "https://www.jreast.co.jp/estation/stations/1039.html"
WANNING = "https://en.hainan.gov.cn/englishsite/Fitness/202506/db880ed71768499aae24fa961a1eed2e.shtml"
PUTIAN = "https://www.fj.gov.cn/zwgk/ztzl/sxzygwzxsgzx/flsxkmh/202605/t20260519_7149311.htm"
FOUR_POINTS = "https://www.marriott.com.cn/hotels/syxfp-four-points-hainan-sanya/dining/"
FOUR_POINTS_WANNING = "https://www.marriott.com.cn/hotels/syxpf-four-points-by-sheraton-shenzhou-peninsula/dining/"
SHANHAITIAN = "https://www.marriott.com.cn/hotels/syxak-the-shanhaitian-resort-sanya-autograph-collection/dining/"
MERIDIEN = "https://www.marriott.com.cn/hotels/syxmd-le-meridien-shimei-bay-beach-resort-and-spa/dining/"
KIX = "https://www.kansai-airports.co.jp/business/airports-kix/"
KIX_STATION = "https://www.kansai-airport.or.jp/faq/101"
NARA_OFFICE = "https://www.city.nara.lg.jp/site/kankou/73039.html"
MACAO_PORTS = "https://www.macaotourism.gov.mo/zh-hant/travelessential/before-you-travel/travelling-to-macao?tab=by-land"
SHENZHEN_PORTS = "https://ka.sz.gov.cn/bmfw/katgfw/"
REVIEWED = "2026-12-27"
OPERATORS = {
    "n7683151460": ("石梅湾艾美度假酒店", MERIDIEN, ""),
    "r13509327": ("海口美兰机场逸唐飞行酒店", "https://mobil.hnahotels.com/hotel/425170.html", ""),
    "w481218748": ("文化和旅游部", "https://zhuanti.mct.gov.cn/hn_detail/218.html", ""),
    "w138665720": ("澳门特别行政区政府旅游局", MACAO_PORTS, ""),
    "w138665744": ("澳门特别行政区政府旅游局", MACAO_PORTS, ""),
    "w548115237": ("澳门特别行政区政府旅游局", MACAO_PORTS, ""),
    "w130965710": ("深圳市人民政府口岸办公室", SHENZHEN_PORTS, ""),
    "w189787553": ("深圳市人民政府口岸办公室", SHENZHEN_PORTS, ""),
    "w240804171": ("深圳市人民政府口岸办公室", SHENZHEN_PORTS, ""),
    "w192573674": ("澳门特别行政区政府旅游局",
                   "https://www.macaotourism.gov.mo/zh-hans/sightseeing/macao-world-heritage/leal-senado-building", ""),
    "w527264674": ("汕头市国资委", "https://www.shantou.gov.cn/gzw/tpxw/content/post_2533202.html", ""),
    "r9436735": ("関西エアポート", KIX, ""),
    "n6468743342": ("関西国際空港", KIX_STATION, ""),
    "n12149865448": ("南海電気鉄道", "https://www.nankai.co.jp/traffic/station/kansaiairport.html", ""),
    "w61818937": ("関西国際空港", "https://www.kansai-airport.or.jp/faq/10546", ""),
    "w185622234": ("関西国際空港", "https://www.kansai-airport.or.jp/node/61", ""),
    "w491526306": ("関西国際空港", "https://www.kansai-airport.or.jp/faq/10546", ""),
    "n3340028686": ("近畿日本鉄道", "https://www.kintetsu.co.jp/soukatsu/kounai/kyoto.html", ""),
    "n4896347865": ("都シティ 近鉄京都駅", "https://www.miyakohotels.ne.jp/kyoto-station/access/train/", ""),
    "w30913263": ("京都市観光協会", "https://shugakuryoko.kyoto.travel/spot/536/", ""),
    "w526198271": ("京都市観光協会", "https://ja.kyoto.travel/komafuda/show.php?id=2239&lang=ja", ""),
    "w328903218": ("八坂神社", "https://www.yasaka-jinja.or.jp/access/", ""),
    "w637023828": ("大阪観光局", "https://osaka-info.jp/spot/nanbayasakajinja/", ""),
    "w222634209": ("相鉄フレッサイン", "https://www.sotetsu-hotels.com/fresa-inn/namba-ekimae/access/", ""),
    "n2332951165": ("千房", "https://shop.chibo.com/detail/28/", ""),
    "n5081499684": ("デザインポケット", "https://www.designpocket.net/access", ""),
    "w180244952": ("たこ焼道楽 わなか", "https://www.takoyaki-wanaka.com/", ""),
    "w448808776": ("奈良県", "https://www.pref.nara.jp/site/park/2589.html", ""),
    "w158013852": ("奈良市観光戦略課", NARA_OFFICE, ""),
    "r9511883": ("故宫博物院", DPM, DPM_TICKETS),
    "n3884441391": ("故宫博物院", DPM, DPM_TICKETS),
    "r10994474": ("厦门轮渡有限公司", XIAMEN_FERRY, "https://m.xmferry.com/hxjpj/yk/hx/index.htm"),
    "r9964491": ("厦门轮渡有限公司", XIAMEN_FERRY, "https://m.xmferry.com/hxjpj/yk/hx/index.htm"),
    "n6855784035": ("厦门轮渡有限公司", "https://xmferry.com/mtjjt/ylzhxmt/mtjj/index.htm", XIAMEN_FERRY),
    "n7644089607": ("泉州市人民政府",
                    "https://www.quanzhou.gov.cn/lyb/lytj/lyrxtj/201810/t20181031_785570.htm", ""),
    "w1469685542": ("亚龙湾热带天堂森林公园", YALONG, "https://www.ylwpark.com/notices/ticket.html"),
    "r9443829": ("三亚市旅游和文化广电体育局", WEST_ISLAND, ""),
    "n5683003447": ("三亚市旅游和文化广电体育局", WEST_MAINLAND, ""),
    "r22578412": ("三亚市人民政府", "https://english.sanya.gov.cn/syen/routes/202308/0d88df641cbb439d9ba7e06f2b2013d9.shtml", ""),
    "n4790348922": ("神州半岛喜来登度假酒店", SHERATON, ""),
    "n7683720904": ("海口威斯汀酒店", WESTIN, ""),
    "w743812645": ("三亚福朋喜来登酒店", FOUR_POINTS, ""),
    "n4790348927": ("神州半岛福朋喜来登酒店", FOUR_POINTS_WANNING, ""),
    "n7681218278": ("三亚绿发山海天酒店·傲途格精选", SHANHAITIAN, ""),
    "n13423478551": ("石家庄市人民政府",
                     "https://www.sjz.gov.cn/columns/3e5658bc-2f1f-47e3-95ac-3674e0c6ee74/"
                     "202312/01/1e6f22b7-05a3-4b0b-8524-ffc9f7976108.html", ""),
    "n7873239685": ("海南省人民政府", WANNING, ""),
    "w480355448": ("三亚市旅游发展局", "https://www.visitsanya.com/destination/first-market-night-market", ""),
    "n13253369877": ("福州市人民政府", "https://www.fuzhou.gov.cn/zgfzhd/znhd/swwj/wwjz/202506/t20250627_5039499.htm", ""),
    "n1879551038": ("泉州市丰泽区人民政府", "https://www.qzfz.gov.cn/zcjd/hygq/202407/t20240704_3056831.htm", ""),
    "Q283196": ("东日本旅客铁道", TOKYO, ""),
    "w229531797": ("泉州市人民政府", KAIYUAN, ""),
    "w542534202": ("苏州博物馆", SUZHOU, "https://www.szmuseum.com/Account/VenuesReservation"),
    "r17918221": ("苏州博物馆西馆", "https://www.szmuseum.com//News/Index/OpenGuide", ""),
    "w29228773": ("北京市园林绿化局",
                  "https://yllhj.beijing.gov.cn/ggfw/bjsggml/lsmy/lsmy2/202206/t20220620_2746555.shtml", ""),
    "w941885688": ("成都大熊猫繁育研究基地", "https://www.panda.org.cn/yd/service/notice/",
                    "https://m.panda.org.cn/yd/service/"),
    "w161090899": ("上海博物馆人民广场馆", "https://reservation.shanghaimuseum.net/", ""),
    "w1034667864": ("上海博物馆东馆", "https://www.shanghaimuseum.net/mu/frontend/pg/m/en/service/visit-east",
                    "https://reservation.shanghaimuseum.net/"),
    "Q321242": ("大阪城天守阁", "https://www.osakacastle.net/guide/?lang=ja", ""),
    "Q221716": ("清水寺", "https://www.kiyomizudera.or.jp/news/open-hour.php", ""),
    "Q2310134": ("近畿日本铁道", "https://www.kintetsu.co.jp/soukatsu/kounai/nanba.html", ""),
    "Q6414371": ("近畿日本铁道", "https://www.kintetsu.co.jp/soukatsu/kounai/nara.html", ""),
    "Q460367": ("东大寺", "https://www.todaiji.or.jp/pdf/panflet.pdf", ""),
    "Q3012032": ("东大寺", "https://www.todaiji.or.jp/pdf/panflet.pdf", ""),
    "Q3341341": ("东大寺", "https://www.todaiji.or.jp/pdf/panflet.pdf", ""),
    "Q3139218": ("东大寺", "https://www.todaiji.or.jp/information/hokkedo/", ""),
    "Q1070863": ("兴福寺", "https://www.kohfukuji.com/emergency/", ""),
    "Q1203099": ("元兴寺", "https://www.gangoji-tera.or.jp/access/", ""),
    "n11169283816": ("変なホテルプレミア 奈良", "https://www.hennnahotel.com/nara/access/", ""),
    "n11110469905": ("いろはグランホテル近鉄奈良駅前", "https://nara.168hotel.jp/", ""),
    "w344611525": ("天極堂 奈良本店", "https://kudzu.co.jp/shop.htm", ""),
    "n4772027222": ("釜粋", "https://narakamaiki.com/aboutus/", ""),
    "w313173666": ("平宗 奈良店", "https://hiraso.jp/shop/shop-nara/", ""),
    "n4848693888": ("鹿の舟 食堂 竈", "https://www.kuruminoki.co.jp/shikanofune/kamado/", ""),
    "n3201575991": ("樫舎", "https://kasiya.jp/otoiawase/index.html", ""),
    "w309684104": ("奈良市", "https://www.city.nara.lg.jp/site/shisetsu/6243.html", ""),
    "n2447751651": ("奈良县观光局", "https://www.visitnara.jp/venues/S01099/", ""),
    "w507687002": ("香港民政事务总署",
                   "https://www.gohk.gov.hk/tc/spots/spot_detail.php?spot=Tai+O+Kwan+Tai+Old+Temple", ""),
    "n4450002689": ("澳门旅游局",
                    "https://www.macaotourism.gov.mo/zh-hant/dining/qtsas-restaurant/9970502", ""),
    "w536254041": ("香港口岸", "https://www.hzmb.gov.hk/tc/hkbcf.html", ""),
    "Q57599408": ("香港口岸", "https://www.hzmb.gov.hk/tc/hkbcf.html", ""),
    "n5061866437": ("泉州市人民政府",
                     "https://quanzhou.gov.cn/lyb/lytj/rmjdtj/202202/t20220224_2699973.htm", ""),
    "w568851188": ("河北省文物局", "https://wenwu.hebei.gov.cn/system/2025/08/07/030353641.shtml", ""),
    "r19260773": ("海南省人民政府",
                  "https://en.hainan.gov.cn/englishsite/Attractions/202506/49924622e6ab4b17aa3ab99dd39ca29f.shtml", ""),
    "g13532958": ("海南省人民政府",
                  "https://en.hainan.gov.cn/englishsite/Attractions/202507/68c87c70d8764ff187b85155e2b19c8d.shtml", ""),
}
for _site, _operator in (
        ("Q5642677", "r9511883"), ("Q5642712", "r9511883"), ("Q7126241", "r9511883"),
        ("Q5642719", "r9511883"), ("Q7126233", "r9511883"), ("Q5642706", "r9511883"),
        ("n2149761647", "Q283196"), ("n13731947846", "Q283196"),
        ("n6631008279", "Q2310134"), ("n4452353501", "Q6414371"), ("w1134669589", "Q460367"),
        ("w43558121", "Q460367"), ("w43558119", "Q3012032"), ("w354993353", "Q3341341"),
        ("w196087156", "Q3139218"), ("w1134439456", "Q1070863"), ("w158203506", "Q1070863"),
        ("w218642880", "Q1203099"), ("w1550234049", "Q321242"), ("w336641107", "Q221716")):
    OPERATORS[_site] = OPERATORS[_operator]

# Verifiable public addresses without a reliably licensed navigation pin.
# Never turn a neighbouring bus stop, branch or post-office into this place.
TEXT_LOCATIONS = {
    ("香港", key("大澳公眾碼頭")): ("香港土木工程拓展署",
                           "https://www.pierimprovement.gov.hk/tc/Project_Overview/Tai_O_Public_Pier/",
                           "新大澳公众码头在大澳文物酒店附近。请核对当天船公司的实际靠泊点，未套用海滨长廊码头"),
    ("泉州", "西街游客服务中心"): ("泉州晚报社", "https://www.qzwb.com/spec/content/2021-03/04/content_7078854.htm",
                              "公开地址为鲤城区西街219号。街区内请核对服务中心门牌，未将西街中点当成服务台"),
    ("三亚", "西岛游客码头"): ("海南在线", WEST_PIERS,
                           "岛上有冬季、夏季码头，实际离岛安排请按当日通知核对。大陆侧游客登船点为肖旗港码头"),
    ("三亚", "西岛夏季码头"): ("海南在线", WEST_PIERS, "尚未确认夏季码头的本期安排和登船位置，请留意现场通知"),
    ("三亚", "西岛渔村广场"): ("文化和旅游部", WEST_VILLAGE, "渔村广场在岛上，请按村内指引步行前往"),
    ("三亚", "西岛渔村"): ("文化和旅游部", WEST_VILLAGE, "西岛渔村在岛上，入村前先核对返程船和游客码头"),
    ("三亚", "西岛海上书房"): ("文化和旅游部", WEST_VILLAGE, "海上书房在西岛渔村广场一带，未确认独立入口"),
    ("三亚", "西岛渔村市集"): ("文化和旅游部", WEST_VILLAGE, "岛上渔村线路途经市集，出摊和营业情况需另查"),
    ("万宁", "神州半岛"): ("海南省人民政府", WANNING, "半岛范围较大，可选神州半岛灯塔或已预订酒店作为具体目的地"),
    ("莆田", "莆田古谯楼"): ("福建省人民政府", PUTIAN, "古谯楼位于荔城区兴化府历史文化街区，未核实楼前落客点"),
    ("莆田", "县巷"): ("福建省人民政府", PUTIAN, "县巷属于兴化府历史文化街区，未确定步行入口"),
    ("莆田", "兴化府历史文化街区"): ("福建省人民政府", PUTIAN, "街区在荔城区，包含县巷、大路街等老街，未指定具体入口"),
    ("福州", "同利肉燕老铺三坊七巷店"): ("福建省商务厅",
                                 "https://swt.fujian.gov.cn/xxgk/jgzn/jgcs/ltyfzc/lzh/202309/t20230928_6267133.htm",
                                 "老铺位于南后街澳门路一带，请核对门店，未套用整条街道的坐标"),
}

TEXT_LOCATIONS[("三亚", "西岛码头")] = TEXT_LOCATIONS[("三亚", "西岛游客码头")]
for _pier in ("大澳公众码头", "大澳公共码头"):
    TEXT_LOCATIONS[("香港", _pier)] = TEXT_LOCATIONS[("香港", key("大澳公眾碼頭"))]
for _lift in ("中環至半山自動扶手電梯", "中環至半山自動扶梯", "中环至半山自动扶梯", "中环至半山自动扶手电梯"):
    for _suffix in ("", "系統", "系统"):
        TEXT_LOCATIONS[("香港", key(_lift+_suffix))] = (
            "香港旅游发展局", "https://www.discoverhongkong.com/tc/place-to-go/travel.guide-central-mid-levels-escalator.html",
            "中环至半山扶梯从皇后大道中通往干德道，分段运行且有方向变化。请核对当天入口、方向和停运公告")

# Verified on-property destinations. Their own names are deliberately not
# entered as aliases of the hotel. A caller may route to the public building
# while keeping indoor location, photographs and hours unverified.
HOTEL_MEALS = {
    ("佩皮尼昂", key("Appart'City Confort Perpignan Centre Gare")): "w435797919",
    ("佩皮尼昂", key("Appart'City Perpignan Centre Gare")): "w435797919",
    ("三亚", "三亚福朋喜来登酒店"): "w743812645",
    ("三亚", "三亚山海天大酒店傲途格精选"): "n7681218278",
    ("三亚", "三亚绿发山海天酒店傲途格精选"): "n7681218278",
    ("万宁", "万宁神州半岛福朋喜来登酒店"): "n4790348927",
    ("万宁", "神州半岛福朋喜来登酒店"): "n4790348927",
}
BUILDING_DESTINATIONS = {
    ("巴塞罗那", key("El Mercat de l'Estació")): ("n2158044594", "站内餐厅",
        "https://smarttravelers.areas.com/areas/es/store/ESTACION-SANTS-MERCAT"),
    ("佩皮尼昂", key("Relay Hall Saint Assiscle")): ("n448465221", "圣阿西斯克大厅商店",
        "https://www.garesetconnexions.sncf/fr/gares-services/perpignan/services-commerces/relay-hall-saint-assiscle"),
    ("奈良", "近铁奈良站观光案内所"): ("w158013852", "一层游客咨询处", NARA_OFFICE),
    ("奈良", "近铁奈良站游客咨询处"): ("w158013852", "一层游客咨询处", NARA_OFFICE),
    ("三亚", "聚味轩海景中餐厅"): ("w743812645", "聚味轩海景中餐厅", FOUR_POINTS),
    ("三亚", "三亚福朋喜来登酒店聚味轩海景中餐厅"): ("w743812645", "聚味轩海景中餐厅", FOUR_POINTS),
    ("万宁", "海南石梅湾艾美度假酒店艾美中餐厅"): ("n7683151460", "艾美中餐厅", MERIDIEN),
    ("万宁", "石梅湾艾美度假酒店艾美中餐厅"): ("n7683151460", "艾美中餐厅", MERIDIEN),
    ("万宁", "万宁神州半岛福朋喜来登酒店宜客乐餐厅"): ("n4790348927", "宜客乐餐厅", FOUR_POINTS_WANNING),
    ("万宁", "神州半岛福朋喜来登酒店宜客乐餐厅"): ("n4790348927", "宜客乐餐厅", FOUR_POINTS_WANNING),
    ("万宁", "神州半岛福朋喜来登酒店宜客乐"): ("n4790348927", "宜客乐", FOUR_POINTS_WANNING),
    ("万宁", "万宁神州半岛喜来登度假酒店采悦轩中餐厅"): ("n4790348922", "采悦轩中餐厅", SHERATON),
    ("万宁", "神州半岛喜来登度假酒店采悦轩中餐厅"): ("n4790348922", "采悦轩中餐厅", SHERATON),
    ("万宁", "万宁神州半岛喜来登度假酒店盛宴餐厅"): ("n4790348922", "盛宴餐厅", SHERATON),
    ("万宁", "神州半岛喜来登度假酒店盛宴餐厅"): ("n4790348922", "盛宴餐厅", SHERATON),
    ("海口", "海口威斯汀酒店知味餐厅"): ("n7683720904", "知味餐厅", WESTIN),
    ("海口", "海口威斯汀酒店seasonaltastes"): ("n7683720904", "知味餐厅", WESTIN),
}

# Streets and historic buildings sometimes have a publicly described
# exterior viewpoint but no entrance. Keep it independent from the building.
CORNER_SOURCE = "https://xm.bendibao.com/tour/2023429/84859.shtm"
STREET_CORNERS = {
    ("厦门", title): ("n2402054329", "鼓新路与三明路交叉口", venue, CORNER_SOURCE)
    for title, venue in [
        ("鼓新路", "鼓新路"), ("鼓浪屿鼓新路", "鼓新路"),
        ("宏宁医院旧址", "宏宁医院旧址外观"), ("鼓浪屿医院旧址", "宏宁医院旧址外观"),
        ("鼓浪屿宏宁医院旧址", "宏宁医院旧址外观"),
    ]
}
for _city, _ident, _location, _source, _titles in (
        ("香港", "n6705233155", "汝州街与桂林街交叉口",
         "https://www.discoverhongkong.com/tc/place-to-go/travel.guide-yu-chau-street.html",
         ("汝州街", "珠仔街", "汝州街珠仔街", "深水埗汝州街", "深水埗珠仔街")),
        ("新北", "n2712624398", "中正路与马偕街交叉口",
         "https://newtaipei.travel/zh-tw/attractions/detail/109658", ("淡水老街",)),
        ("台北", "n965531277", "迪化街一段与永昌街交叉口",
         "https://www.travel.taipei/zh-tw/attraction/details/105", ("迪化街", "迪化街一段", "大稻埕", "大稻埕迪化街")),
        ("台北", "n661201062", "永康街与信义路二段交叉口",
         "https://travel.taipei/zh-tw/media/audio-guide/details/195", ("永康街", "永康街商圈", "永康商圈"))):
    for _title in _titles:
        STREET_CORNERS[(_city, _title)] = (_ident, _location, _title, _source)

OPERATORS.update({
    "n2158044594": ("Adif", "https://www.adif.es/w/71801-barcelona-sants", ""),
    "n5314028227": ("TMB", "https://www.tmb.cat/es/conoce-tmb/accesibilidad-universal/herramientas", ""),
    "r7422814": ("Sant Pau Recinte Modernista", "https://santpaubarcelona.org/es/prepara-la-teva-visita/", ""),
    "r9194723": ("Basílica de la Sagrada Família", "https://sagradafamilia.org/en/web/guest/schedules-how-to-get", ""),
    "w66713401": ("Park Güell", "https://parkguell.barcelona/es/planifica-la-visita/tarifas-y-horarios", ""),
    "n448465221": ("SNCF Gares & Connexions", "https://www.garesetconnexions.sncf/fr/gares-services/perpignan/accessibilite", ""),
    "w435797919": ("Appart'City", "https://www.appartcity.com/en/destinations/france/occitania/perpignan/perpignan-centre-gare", ""),
    "w785683140": ("佩皮尼昂市政府", "https://mairie.perpignan.fr/culture-patrimoine/patrimoine/monuments/la-place-de-la-loge", ""),
    "n1295091008": ("佩皮尼昂市政府", "https://mairie.perpignan.fr/culture-patrimoine/patrimoine/edifices-du-xxe-siecle/cinema-le-castillet", ""),
    "n1749738540": ("东比利牛斯旅游局", "https://www.tourisme-pyreneesorientales.com/sorganiser/office-de-tourisme-perpignan-centre-du-monde-perpignan-fr-5743023/", ""),
    "n11401270262": ("澳门轻轨", "https://www.mlm.com.mo/tc/station_locationDetail/article/lphpolkr.html", ""),
    "r6970394": ("香港旅游发展局", "https://www.discoverhongkong.com/tc/place-to-go/travel.guide-statue-square.html", ""),
    "w26305251": ("香港旅游发展局", "https://www.discoverhongkong.com/tc/place-to-go/travel.guide-graham-street-market.html", ""),
    "r1528216": ("中环街市", "https://www.centralmarket.hk/tc/contact-us", ""),
    "n4315810199": ("米其林指南", "https://guide.michelin.com/mo/zh_HK/hong-kong-region/hong-kong/restaurant/tsim-chai-kee-wellington-street", ""),
    "n4337018081": ("麦文记面家", "https://www.mmk.hk/", ""),
    "n13673760101": ("米其林指南", "https://guide.michelin.com/hk/zh_HK/hong-kong-region/hong-kong/restaurant/kai-kai", ""),
    "n4714345989": ("香港旅游发展局", "https://www.discoverhongkong.com/tc/place-to-go/travel.guide-lau-sum-kee-noodle.html", ""),
    "w581117553": ("香港运输署", "https://www.td.gov.hk/tc/transport_in_hong_kong/land_based_cross_boundary_transport/access_to_shenzhen_bay_port/", ""),
    "w502324061": ("香港运输署", "https://www.td.gov.hk/tc/transport_in_hong_kong/land_based_cross_boundary_transport/access_to_shenzhen_bay_port/", ""),
    "w41707454": ("港铁", "https://exit.mtrmb.mtr.com.hk/stations/yul", ""),
    "r19414193": ("登封市人民政府", "https://www.dengfeng.gov.cn/jpxl.jhtml", ""),
    "w181147410": ("登封市人民政府", "https://www.dengfeng.gov.cn/gtwh/5265344.jhtml", ""),
    "n3667615213": ("登封市人民政府", "https://www.dengfeng.gov.cn/tzgg/9580923.jhtml", ""),
    "w1466372698": ("广州市文化广电旅游局", "https://wglj.gz.gov.cn/ztmb/gzhyn/ajjq/4a/content/post_8929507.html", ""),
    "w890978653": ("泉州市人民政府", "https://www.quanzhou.gov.cn/lyb/lysy/zjsm/200808/t20080811_3512.htm", ""),
    "r13632122": ("辽宁省文化和旅游厅", "https://whly.ln.gov.cn/whly/wlzt/sjly/ajjq/2026031617080553830/index.shtml", ""),
    "w53625036": ("辽宁省人民政府", "https://www.ln.gov.cn/web/sqgk/whly/ajjq/sy/2025101511272963734/", ""),
    "w306982652": ("澳门特别行政区政府旅游局", "https://www.macaotourism.gov.mo/zh-hans/sightseeing/other-attractions/travessa-da-paixao", ""),
    "n4664838891": ("澳门特别行政区政府旅游局", "https://www.macaotourism.gov.mo/zh-hans/step-out-macao/taipa/taipa-houses", ""),
    "w1202242138": ("香港特别行政区政府", "https://www.info.gov.hk/gia/general/202605/03/P2026050300302.htm", ""),
    "w1210195722": ("香港旅游发展局", "https://www.discoverhongkong.com/tc/place-to-go/travel.guide-fuk-wing-street.html", ""),
    "n280487841": ("南海電気鉄道", "https://www.nankai.co.jp/traffic/station/namba.html", ""),
    "w98093571": ("興福寺", "https://www.kohfukuji.com/property/a-0001/", "https://www.kohfukuji.com/news/2065/"),
    "n9974435156": ("臺北捷運", "https://web.metro.taipei/pages2026/WebStation/100/1", ""),
    "n9989764684": ("新北市政府觀光旅遊局", "https://newtaipei.travel/zh-tw/Attractions/Detail/109659", ""),
    "w9847873": ("桃園國際機場", "https://web.taoyuan-airport.com/airportmrt_inairport", ""),
    "w9847872": ("桃園國際機場", "https://web.taoyuan-airport.com/airportmrt_inairport", ""),
})

# Named stops are independent from geographic points. No coordinate is
# fabricated for a transfer or an indoor venue lacking an open-data point.
GUIDE_STEPS = {
    "r19414193": (
        ("少林寺常住院", "visit", "按现场安检和开放范围参观，尊重宗教活动安排。"),
        ("少林寺塔林", "visit", "位于常住院以西，按开放步道和围栏参观。"),
        ("武术表演", "optional", "有余量再核对当日场次和演出地点，留出返程时间。"),
    ),
    "w1469685542": (
        ("兰花谷站", "shuttle", "入园后乘景区车，按开放情况选择谷内环线。"),
        ("过江龙站", "shuttle", "先核实吊桥开放和项目票，再选择观景或过桥。"),
        ("海棠站", "walk", "步行换乘上山的景区车。"),
        ("山顶公园站", "shuttle", "在山顶安排观景，回到车站乘车离园。"),
    ),
    "r9443829": (
        ("西岛渔村", "visit", "上岛后先确认当天返程船与游客登船点，勿去居民货运码头。"),
        ("渔村广场", "visit", "按村内标识找广场和海边步道，留意居民通道。"),
        ("海上书房", "visit", "与广场安排在同一段，按现场开放情况参观。"),
        ("牛王岭", "optional", "余量充足时再安排，先问清接驳点和返回时间。"),
    ),
}

# Dated, operator-published exception. It concerns two buildings only, never
# the surrounding park. This entry cannot be interpreted as a weekly closure.
NOTICES = {
    "Q321242": ({
        "scope": "大阪城天守阁、丰臣石垣馆", "topic": "closure",
        "validFrom": "2026-12-28", "validThrough": "2027-01-01", "published": "2026-12-15",
        "checked": REVIEWED, "sourceUrl": "https://www.osakacastle.net/news/detail.html?id=338",
        "fact": "两馆年末年初休馆。此公告未涉及大阪城公园其他区域。",
    },)
}
NOTICES["w1550234049"] = NOTICES["Q321242"]

# Three separately ticketed valleys. Last entry is not the last shuttle or
# an instruction to enter the reserve outside the regular visitor areas.
_WINTER = {
    "scope": "四姑娘山自然保护区户外活动", "topic": "restriction",
    "validFrom": "2026-12-01", "validThrough": "2027-02-28", "published": "2026-11-16",
    "checked": REVIEWED, "sourceUrl": "https://www.sgns.cn/info/notice/6891-2026-11-16-03-40-33",
    "fact": "保护区防火期暂停登山、露营、攀岩和徒步穿越。常规景区游览另查各沟公告。",
}
NOTICES["Q832362"] = (_WINTER,)
OPERATORS["Q832362"] = _SGNS = ("四姑娘山管理局", "https://www.sgns.cn/info/notice", "")
for _site, _door, _name, _end in (
        ("w836093490", "w1352518193", "双桥沟", "15:00"),
        ("w836093487", "n6034207696", "长坪沟", "14:30"),
        ("w836093486", "n3827820603", "海子沟", "14:30")):
    OPERATORS[_site] = OPERATORS[_door] = _SGNS
    NOTICES[_site] = NOTICES[_door] = (_WINTER, {
        "scope": _name+"入园时间", "topic": "admission",
        "validFrom": "2026-12-01", "validThrough": "2027-03-31", "published": "2026-11-20",
        "checked": REVIEWED, "sourceUrl": "https://www.sgns.cn/info/notice/6897-2026-11-20-06-02-16",
        "fact": f"{_name}冬季可入园时段为 08:30 至 {_end}。观光车及返程截止时间另行核对。",
    })

# Exact cross-source correction. Q3517481 is a broader same-name entry with
# no P625, while Q1721819 identifies the Quanzhou site at the OSM footprint.
ENTITY = {"w229531797": "Q1721819", "n3884441391": "Q2047427"}
# Entries are public OSM/GeoNames IDs from the matching source snapshot.
# The order is a suggestion, not a reproduction of an official tour script.
PALACE = ("w638156366", "w638308745", "g8384559", "w638807674", "w30802178", "w638741722")
TODAIJI = ("w43558121", "w43558119", "w354993353")
ORDERED = {
    "r9511883": PALACE,
    "n3884441391": PALACE,
    "w229531797": ("n8380411480", "w904695151", "w329620573", "w904695152", "n8380362590"),
    "w1134669589": TODAIJI,
    "Q460367": TODAIJI,
}
DOORS = {
    p: (("w638156366", "ENTRANCE"), ("w638741722", "EXIT"), ("w40343947", "EXIT"))
    for p in ("r9511883", "n3884441391")
}
DOORS.update({p: (("w43558121", "GATE"),) for p in ("w1134669589", "Q460367")})
DOORS["r6970394"] = tuple((gate, "GATE") for gate in
                          ("n2991175178", "n4857589318", "n6853986575", "n6853986578"))

