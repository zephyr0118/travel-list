package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class StopFace { PLACE, TICKET, NOTE, LUGGAGE, LINK }
internal data class StationView(
    val face:StopFace, val kind:StopLayout, val category:String, val number:Int?,
    val title:String, val clock:String?, val start:String?, val end:String?, val copy:String?,
    val limit:String?, val status:String?, val origin:String?, val destination:String?, val action:String
)

internal fun DayEntity.tabName():String = date?.let {
    runCatching {
        val day=LocalDate.parse(it)
        day.format(DateTimeFormatter.ofPattern("MM.dd", Locale.ROOT))+" 周"+"一二三四五六日"[day.dayOfWeek.value-1]
    }.getOrNull()
} ?: "DAY $dayIndex"

internal fun TripEntity.caption(days:Int):String {
    val range=listOfNotNull(startDate,endDate).distinct().joinToString("至"){it.takeLast(5).replace('-','.')}
    return listOf(range,"${days}天"+if(days>1)"${days-1}晚" else "").filter(String::isNotBlank).joinToString(" ")
}

internal fun ItemEntity.face(kind:StopLayout=layout()):StopFace = when {
    isDepartureOnly() -> StopFace.PLACE
    kind==StopLayout.LUGGAGE -> StopFace.LUGGAGE
    type in setOf(ItemType.NOTE,ItemType.BUFFER,ItemType.FREE_TIME) -> StopFace.NOTE
    kind==StopLayout.LINK && boarding==null && dropoff==null -> StopFace.LINK
    kind in setOf(StopLayout.RAIL,StopLayout.AIR,StopLayout.FERRY,StopLayout.BUS,StopLayout.METRO) ||
        type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) && (boarding!=null || dropoff!=null || service!=null || "→" in title) -> StopFace.TICKET
    else -> StopFace.PLACE
}

internal fun ItemEntity.stationView(number:Int?, localCopy:String?=null, day:DayEntity?=null,
                                     defaultZoneId:String?=null):StationView {
    val kind=layout()
    val face=face(kind)
    val dateTime=startLocalTime?.let { dayLabel()+it }
    val end=finishLabel(day,defaultZoneId)
    val category=when(face) {
        StopFace.TICKET -> service?.takeIf { it.isNotBlank() } ?: when(kind) {
            StopLayout.AIR -> "航班"
            StopLayout.FERRY -> "轮渡"
            StopLayout.RAIL -> "列车"
            StopLayout.BUS -> "公交"
            StopLayout.METRO -> "地铁"
            else -> "交通"
        }
        StopFace.NOTE -> when(type) {
            ItemType.BUFFER -> "机动"
            ItemType.FREE_TIME -> "休息"
            else -> "自定义"
        }
        StopFace.LUGGAGE -> when {
            subtype=="luggage_drop" -> "寄存"
            subtype=="luggage_pickup" -> "取行李"
            subtype=="check_out" -> "退房"
            else -> "住宿"
        }
        StopFace.LINK -> when(subtype) {
            "walk" -> "步行"
            "taxi" -> "打车"
            else -> "接驳"
        }
        StopFace.PLACE -> when(type) {
            ItemType.BUFFER -> if(subtype=="flight")"航班" else if(subtype=="rail")"车票" else "固定出发"
            ItemType.SIGHTSEEING -> "景点"
            ItemType.FOOD -> when(subtype) {
                "food_area" -> "用餐片区"
                "snack" -> "小吃"
                else -> "美食"
            }
            ItemType.HOTEL -> if(subtype=="check_in")"入住" else "住宿"
            ItemType.SHOPPING -> if(subtype=="market")"市集" else "购物"
            ItemType.ACTIVITY -> if(subtype=="show") "演出" else "活动"
            else -> "交通"
        }
    }
    val limit=listOfNotNull(lastEntry?.let{"最晚 $it 入场"},closingTime?.let{"$it 关闭"},
        gate?.takeIf{it>0}?.let{"提前 $it 分钟进站"}).joinToString("，").ifBlank{null}
    val history=if(travelEvidence==null)null else stationSources()
    val state=when(status) {
        ItemStatus.COMPLETED -> "已完成"
        ItemStatus.SKIPPED -> "已跳过"
        ItemStatus.ACTIVE -> "进行中"
        ItemStatus.PLANNED -> when {
            purchased==true -> "已购"
            fixedLevel==FixedLevel.HARD || bufferLocked -> "锁定"
            dayId==null -> "备选"
            history?.edited==true -> "资料有改动"
            history?.restored==true -> "资料待核"
            else -> null
        }
    }
    val visit=visit()?.takeIf { it.title==title }
    val description=displayNote()?.takeUnless { it=="建议" || it=="规划建议 · " }
        ?: visit?.intro?.takeIf(String::isNotBlank) ?: localCopy ?: beats().firstOrNull()?.action
        ?: priceNote ?: address?.takeUnless { it==title }
    val focus=when {
        subtype=="show" || subtype=="museum" -> openingHoursRaw?.takeIf { !it.isBlank() && it.length<=48 && limit==null }
        subtype=="check_in" -> nights?.takeIf { it>0 }?.let { "计划入住 $it 晚" }
        subtype=="restaurant" || subtype=="snack" -> priceNote?.takeIf { it.isNotBlank() && it.length<=36 }
        else -> null
    }?.takeUnless { description?.contains(it)==true }
    val text=stationNotes(limit,focus,description)
    val timeRange=listOfNotNull(dateTime,end?.takeUnless { it==dateTime }).joinToString(" - ").ifBlank{null}
    val schedule=timeRange ?: durationMinutes?.takeIf{it>0 && face!=StopFace.TICKET}?.let{"约 "+shortMinutes(it.toLong())}
    val action=when {
        face==StopFace.NOTE && attachments().isEmpty() && sourceVisit==null -> "编辑备注"
        face==StopFace.TICKET -> "查看交通"
        subtype=="trail" || subtype=="stroll" -> "查看游览路线"
        subtype=="museum" -> "查看参观安排"
        subtype=="food_area" -> "查看用餐片区"
        else -> "查看详情"
    }
    return StationView(face,kind,category,number.takeIf { face==StopFace.PLACE },title,
        schedule,dateTime,end,text,limit,state,
        boarding ?: title.substringBefore("→","").trim().ifBlank { null },
        dropoff ?: title.substringAfter("→","").trim().ifBlank { null },action)
}

/**
 * Keep the first screen about the stop. Where useful, bring a short
 * entrance or ticket instruction next to its timing. The full directions
 * and their source links are still available in Practical.
 */
private fun ItemEntity.stationNotes(limit:String?,focus:String?,description:String?):String? {
    val lines=mutableListOf<String>()
    fun addDistinct(value:String?){
        val line=value?.trim()?.takeIf{it.isNotEmpty()} ?: return
        if(lines.none{it.contains(line)})lines+=line
    }
    addDistinct(limit)
    // Choose the relevant instruction first. A description which already
    // contains it should not pull an unrelated fallback onto the card.
    val access=entranceNote?.trim()?.takeUnless{it.isEmpty() || it==title}
    val booking=bookingNote?.trim()?.takeIf{it.isNotEmpty()}
    val instruction=when(subtype){
        "museum","show","reservation"->booking ?: access
        "trail","stroll","landmark","shopping","market"->access ?: booking
        "restaurant","snack","food_area","check_in"->booking
        else->access ?: booking
    }?.takeUnless{description?.contains(it)==true}
    // A long booking policy must not crowd out the actual walking plan.
    val early=instruction?.takeIf{limit==null && focus==null && it.length<=26}
    addDistinct(early)
    addDistinct(focus)
    addDistinct(description)
    if(early==null && (description==null || instruction?.length?.let{it<=58}==true))addDistinct(instruction)
    return lines.joinToString("\n").ifBlank{null}
}

internal data class ConnectionView(val mode:String?,val caption:String,val gap:Long?,val slack:Long?,
    val conflict:Boolean,val distance:String?=null,val indoor:Boolean=false)

internal fun ItemEntity.sameBuildingAs(next:ItemEntity):Boolean {
    if(!cloudBuildingAnchor() && !next.cloudBuildingAnchor())return false
    if(tripId!=next.tripId || dayId==null || dayId!=next.dayId || latitude==null || longitude==null ||
        latitude!=next.latitude || longitude!=next.longitude || datum!="WGS84" || next.datum!=datum)return false
    // A verified drop-off can share its station hall with a luggage desk.
    // Never use the origin of a train, or infer a venue from a name alone.
    if(type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT))
        return next.type in setOf(ItemType.ACTIVITY,ItemType.FOOD) && next.cloudBuildingAnchor() &&
            !dropoff.isNullOrBlank() && cloudBoardingPoint()?.arrivalLat==latitude
    val local=setOf(ItemType.FOOD,ItemType.HOTEL,ItemType.BUFFER,ItemType.ACTIVITY)
    return type in local && next.type in local
}
internal fun Book.connectionView(from:ItemEntity, to:ItemEntity, routeMode:String?=null,
    meters:Int?=null, minutes:Int?=null):ConnectionView {
    val gap=gapTo(from,to)
    val saved=if(skippedOrigin(to) || to.status==ItemStatus.SKIPPED) ""
        else to.sourceType?.substringAfter("｜抵达","").orEmpty().trim()
    val selected=saved.substringBefore(" ").takeIf{it in setOf("步行","骑行","公交","公共交通","地铁","驾车","打车")}
    val indoor=from.sameBuildingAs(to) && !skippedOrigin(to)
    val mode=when{
        indoor->"楼内步行"
        routeMode=="驾车" && selected=="打车"->selected
        else->routeMode ?: selected
    }
    val time=minutes ?: approachEvidence(from,to)?.doorMinutes
    val distance=meters?.takeIf{it>0}?.let {
        if(it<1000)"${it} 米" else String.format(Locale.ROOT,"%.1f 公里",it/1000.0)
    }
    val reserve=(to.gate ?: 0)+(to.extraMinutes ?: 0)
    val slack=if(time!=null && gap!=null) gap-time-reserve else null
    val label=when {
        indoor -> "楼内步行"
        minutes!=null && minutes>0 -> "约 "+roadMinutes(minutes.toLong())
        mode!=null -> "用时待核"
        else -> "交通待核实"
    }
    return ConnectionView(mode,label+(slack?.takeIf{it<0}?.let{" · 缺 "+shortMinutes(-it)} ?: ""),
        gap,slack,(slack ?: gap ?: 0)<0,distance,indoor)
}

internal fun roadMinutes(value:Long)=if(value<60)"$value 分钟"
    else (value/60).toString()+" 小时"+if(value%60==0L)"" else " "+value%60+" 分钟"

internal fun shortMinutes(m:Long):String =
    if(m<60)"${m}分钟" else "${m/60}小时"+if(m%60==0L) "" else "${m%60}分钟"
