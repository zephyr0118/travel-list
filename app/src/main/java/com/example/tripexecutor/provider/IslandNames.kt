package com.example.tripexecutor.provider

/** Small WGS84 fallback for older itineraries, available before the full index
 * loads. Public OSM/Wikidata references identify subjects, never entrances.
 * Only spellings recorded in a row are eligible. A bare local alias needs a city. */
private class LegacyPlace(
    city:String, val source:String, lat:Double, lon:Double, name:String, vararg aliases:String
) {
    val point=GeoPoint(lat,lon)
    val area=city.placeKey()
    val full=name.placeKey()
    val labels=aliases.mapTo(mutableSetOf(full)) { it.placeKey() }
}

private val places=listOf(
    LegacyPlace("广州","Q112862260",23.1940722,113.2413194,"广州白云站"),
    LegacyPlace("万宁","n7873239685",18.6640799,110.3268501,"万宁神州半岛灯塔","神州半岛灯塔"),
    LegacyPlace("琼海","n6717818085",19.2295257,110.6038942,"中国海南南海博物馆","南海博物馆"),
    LegacyPlace("文昌","n2647881189",19.6700002,111.0186286,"文昌铜鼓岭","铜鼓岭"),
    LegacyPlace("琼海","n3921776006",19.241613,110.4876438,"琼海站"),
    LegacyPlace("万宁","n3923323853",18.7265247,110.3034002,"万宁神州站","神州站"),
    LegacyPlace("海口","n4619876791",20.0447272,110.3376498,"海口骑楼老街","骑楼老街"),
    LegacyPlace("海口","n5926619448",19.9855366,110.3377307,"海口东站"),
    LegacyPlace("文昌","n7639835672",19.6080567,110.7329071,"文昌站"),
    LegacyPlace("文昌","n8201699520",19.6363088,111.0295905,"文昌石头公园","石头公园"),
    LegacyPlace("文昌","n9915313439",19.63405,110.9984756,"文昌龙楼淇水湾","龙楼淇水湾","淇水湾"),
    LegacyPlace("海口","n11465792412",20.0385655,110.2337506,"海口假日海滩","假日海滩"),
    LegacyPlace("海口","n12747885398",20.0293688,110.1568832,"海口站","海口火车站"),
    LegacyPlace("海口","w215499148",20.045755,110.34167,"海口水巷口","水巷口"),
    LegacyPlace("文昌","w317374321",19.616058,110.749124,"文昌文南老街","文南老街"),
    LegacyPlace("琼海","w618063039",19.146675,110.572784,"博鳌亚洲论坛","博鳌亚洲论坛永久会址"),
    LegacyPlace("万宁","w844022320",18.63001,110.215668,"万宁日月湾","日月湾"),
    LegacyPlace("海口","w1128191043",20.048775,110.312154,"海口云洞图书馆","云洞图书馆"),
    LegacyPlace("海口","w1171637360",20.046601,110.337221,"海口钟楼","钟楼"),
    LegacyPlace("海口","w1235354269",20.035404,110.308398,"海口万绿园","万绿园"),
    LegacyPlace("万宁","w1349392049",18.664272,110.267077,"万宁凤凰九里书屋","凤凰九里书屋"),
    LegacyPlace("琼海","w1460883593",19.144463,110.580231,"博鳌玉带滩","玉带滩")
)

fun islandPoint(query:String?):GeoPoint? {
    val label=query?.placeKey() ?: return null
    return places.singleOrNull { it.full==label }?.point
}

internal fun islandSite(city:String?,title:String):GeoPoint? {
    val area=city?.placeKey()?.removeSuffix("市") ?: return null
    val label=title.placeKey()
    return places.singleOrNull { it.area==area && label in it.labels }?.point
}
