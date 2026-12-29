package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.distanceTo

/** Reading aid only. A station's postal address is never a boarding gate
 * or a destination for navigation. Positions are coarse local atlas checks. */
internal data class StationAddress(
    val names:Set<String>,val cities:Set<String>,val centre:GeoPoint,
    val address:String,val source:String,val url:String,val checked:String="2026-12-29"
)

private val referenceStations=listOf(
    StationAddress(setOf("广州南站","广州南","廣州南站","Guangzhou South"),
        setOf("广州","广州市","番禺区","廣州"),GeoPoint(22.9914,113.2640),
        "广州市番禺区石壁街道石壁村南站北路","广州市政府公报",
        "https://www.gz.gov.cn/attachment/7/7950/7950443/10611451.pdf#page=56"),
    StationAddress(setOf("东京站","東京駅","東京站","Tokyo Station"),
        setOf("东京","東京","東京都","千代田区","Tokyo"),GeoPoint(35.6813,139.7667),
        "東京都千代田区丸の内1丁目","JR 東日本",
        "https://www.jreast.co.jp/estation/station/info.aspx?stationcd=1039"),
    StationAddress(setOf("京都站","京都駅","Kyoto Station"),
        setOf("京都","京都市","京都府","下京区","Kyoto"),GeoPoint(34.9854,135.7588),
        "京都府京都市下京区烏丸通塩小路下ル東塩小路町","JR 西日本",
        "https://eki.jr-odekake.net/top?id=0610116")
)

internal fun ItemEntity.stationAddress():StationAddress?{
    if(!ticketOrDeparture() || subtype in setOf("flight","ferry") || datum!="WGS84" ||
        unconfirmedCloudPlace() || cloudApproximateAnchor())return null
    val sources=stationSources()
    if(sources?.edited==true)return null
    val start=cloudBoardingPoint()
    val name=start?.name ?: routeTitle()
    if(start==null && (!address.isNullOrBlank() || !dropoff.isNullOrBlank() ||
        !boarding.isNullOrBlank() && boarding!=name))return null
    val point=if(start!=null)GeoPoint(start.latitude,start.longitude)
        else GeoPoint(latitude ?: return null,longitude ?: return null)
    return referenceStations.singleOrNull{name.trim() in it.names && (start?.city ?: city) in it.cities &&
        point.distanceTo(it.centre)<=650}
}
