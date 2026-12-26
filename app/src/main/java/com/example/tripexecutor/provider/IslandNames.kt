package com.example.tripexecutor.provider

// WGS84 representative points from OSM, not entrances. See map attribution.
private val islandNames=mapOf(
    "广州白云站" to GeoPoint(23.1940722,113.2413194), // Wikidata Q112862260
    "万宁神州半岛灯塔" to GeoPoint(18.6640799,110.3268501), // n7873239685
    "中国海南南海博物馆" to GeoPoint(19.2295257,110.6038942), // n6717818085
    "文昌铜鼓岭" to GeoPoint(19.6700002,111.0186286), // n2647881189
    "琼海站" to GeoPoint(19.241613,110.4876438), // n3921776006
    "神州站" to GeoPoint(18.7265247,110.3034002), // n3923323853
    "万宁神州站" to GeoPoint(18.7265247,110.3034002), // n3923323853
    "海口骑楼老街" to GeoPoint(20.0447272,110.3376498), // n4619876791
    "海口东站" to GeoPoint(19.9855366,110.3377307), // n5926619448
    "文昌站" to GeoPoint(19.6080567,110.7329071), // n7639835672
    "文昌石头公园" to GeoPoint(19.6363088,111.0295905), // n8201699520
    "文昌龙楼淇水湾" to GeoPoint(19.63405,110.9984756), // n9915313439
    "海口假日海滩" to GeoPoint(20.0385655,110.2337506), // n11465792412
    "海口站" to GeoPoint(20.0293688,110.1568832), // n12747885398
    "海口火车站" to GeoPoint(20.0293688,110.1568832), // n12747885398
    "海口水巷口" to GeoPoint(20.045755,110.34167), // w215499148
    "文昌文南老街" to GeoPoint(19.616058,110.749124), // w317374321
    "博鳌亚洲论坛" to GeoPoint(19.146675,110.572784), // w618063039
    "万宁日月湾" to GeoPoint(18.63001,110.215668), // w844022320
    "海口云洞图书馆" to GeoPoint(20.048775,110.312154), // w1128191043
    "海口钟楼" to GeoPoint(20.046601,110.337221), // w1171637360
    "海口万绿园" to GeoPoint(20.035404,110.308398), // w1235354269
    "万宁凤凰九里书屋" to GeoPoint(18.664272,110.267077), // w1349392049
    "博鳌玉带滩" to GeoPoint(19.144463,110.580231), // w1460883593
)
fun islandPoint(query:String?)=query?.let{q->islandNames.entries.firstOrNull{q.startsWith(it.key)}?.value}

// A town or a hotel with a shared prefix must not inherit an attraction's pin.
internal fun islandSite(city:String?,title:String):GeoPoint? {
    val key=city?.removeSuffix("市") ?: return null
    if(key !in setOf("琼海","万宁","海口","文昌","三亚"))return null
    val name=title.replace("（海南）","海南").replace("(海南)","海南")
    if(key=="琼海" && name in setOf("中国海南南海博物馆","南海博物馆"))return islandNames["中国海南南海博物馆"]
    if(key=="琼海" && name=="博鳌亚洲论坛永久会址")return islandNames["博鳌亚洲论坛"]
    if(key=="文昌" && name=="淇水湾")return islandNames["文昌龙楼淇水湾"]
    return islandNames[key+name.removePrefix(key)]
}
