package com.example.tripexecutor.provider

import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.unconfirmedCloudPlace
import com.example.tripexecutor.domain.StopLayout

// Wikidata P625, CC0. Indicative landmark centroids, never a confirmed entrance.
data class Landmark(val city:String,val name:String,val source:String,val point:GeoPoint)
val landmarks=listOf(
    Landmark("扬州","个园","Q3277018",GeoPoint(32.402015,119.438148)),
    Landmark("杭州","九溪烟树","Q10878956",GeoPoint(30.21529,120.10873)),
    Landmark("成都","人民公园","Q16927648",GeoPoint(30.65945,104.05541)),
    Landmark("扬州","何园","Q10886081",GeoPoint(32.388188,119.44332)),
    Landmark("青岛","八大关","Q4837047",GeoPoint(36.04988,120.34826)),
    Landmark("南京","南京博物院","Q1815891",GeoPoint(32.0425,118.81944444444444)),
    Landmark("南京","南京总统府","Q1065016",GeoPoint(32.04527778,118.79222222)),
    Landmark("南京","南京站","Q986313",GeoPoint(32.088583,118.792189)),
    Landmark("成都","宽窄巷子","Q10951691",GeoPoint(30.66734,104.04918)),
    Landmark("苏州","寒山寺","Q1146619",GeoPoint(31.312389,120.564806)),
    Landmark("苏州","怡园","Q8053962",GeoPoint(31.3096,120.617)),
    Landmark("成都","成都东站","Q5091316",GeoPoint(30.6311,104.139)),
    Landmark("成都","成都博物馆","Q55696247",GeoPoint(30.65973,104.0612)),
    Landmark("成都","成都大熊猫繁育研究基地","Q1067861",GeoPoint(30.73861111,104.14194444)),
    Landmark("成都","成都站","Q986895",GeoPoint(30.69916667,104.07083333)),
    Landmark("苏州","拙政园","Q1076650",GeoPoint(31.325833333333,120.62444444444)),
    Landmark("成都","春熙路","Q5116461",GeoPoint(30.6587,104.0786)),
    Landmark("成都","杜甫草堂","Q4390891",GeoPoint(30.66217,104.02633)),
    Landmark("杭州","杭州站","Q986404",GeoPoint(30.246,120.1784)),
    Landmark("苏州","沧浪亭","Q5600169",GeoPoint(31.29654722,120.62151667)),
    Landmark("苏州","狮子林","Q6555424",GeoPoint(31.32322222,120.62505556)),
    Landmark("南京","玄武湖","Q7361660",GeoPoint(32.0731,118.798)),
    Landmark("苏州","留园","Q6553852",GeoPoint(31.31752778,120.58811111)),
    Landmark("绍兴","绍兴站","Q7213270",GeoPoint(30.0148,120.579)),
    Landmark("苏州","网师园","Q1193715",GeoPoint(31.30016667,120.62969444)),
    Landmark("苏州","苏州北站","Q5926126",GeoPoint(31.4236,120.639)),
    Landmark("苏州","苏州博物馆","Q998042",GeoPoint(31.32514,120.62354)),
    Landmark("苏州","苏州文庙","Q4807033",GeoPoint(31.296,120.619)),
    Landmark("苏州","苏州站","Q1045582",GeoPoint(31.3306,120.606)),
    Landmark("苏州","虎丘","Q8013177",GeoPoint(31.3375,120.576)),
    Landmark("成都","锦里","Q6202606",GeoPoint(30.6484759,104.04738)),
    Landmark("青岛","青岛站","Q1005878",GeoPoint(36.06416667,120.3075)),
    Landmark("青岛","青岛邮电博物馆","Q97352144",GeoPoint(36.063278,120.316667)),
    Landmark("绍兴","鲁迅故里","Q11173165",GeoPoint(29.995,120.58111111)),
)
fun ItemEntity.landmark(cityHint:String?=null):Landmark? {
    val mode=passengerMode()
    if (mode==StopLayout.METRO) return null
    // A ticket title can name the origin. Bundled railway photos and pins
    // belong only to the explicitly named destination on this card.
    val subject=if (mode==StopLayout.RAIL) dropoff.orEmpty().cleanPlace() else title.trim().removeSuffix("本馆")
    val town=(city?.ifBlank{null} ?: cityHint)?.removeSuffix("市")
    return landmarks.singleOrNull {
        it.city==town && (mode==null || it.name.endsWith("站")) &&
            (it.name==subject || it.name.endsWith("站") && subject in listOf(it.name+"抵达",it.name+"出发","抵达"+it.name))
    }
}
fun ItemEntity.worldPoint(cityHint:String?=null):GeoPoint? {
    if(unconfirmedCloudPlace())return null
    if(latitude!=null || longitude!=null)return if(datum=="WGS84" && latitude!=null && longitude!=null &&
        latitude in -90.0..90.0 && longitude in -180.0..180.0)GeoPoint(latitude,longitude) else null
    val here=city?.ifBlank{null} ?: cityHint
    // worldPoint reads embedded data only. Indexed passenger terminals are
    // resolved separately by CityAtlas.point after the city data is loaded.
    if (passengerMode()!=null) return landmark(here)?.point
    val surface=address?.takeIf{it.placeKey() in title.subjectKeys(here.orEmpty())}
    return landmark(here)?.point ?: islandSite(here,title) ?: if(here.isNullOrBlank()) islandPoint(surface) else null
}
