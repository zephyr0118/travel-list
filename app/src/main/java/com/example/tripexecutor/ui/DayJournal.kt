package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.isPublicPlace
import java.time.*
import java.time.format.DateTimeFormatter

internal data class JournalVisit(val row:ItemEntity,val plans:String?,val arrival:String?,val finish:String?,
                                 val photos:List<String>,val paid:String?){
    val clock get()=listOfNotNull(plans?.let{"计划 "+it},arrival?.let{"到达 "+it},finish?.let{"完成 "+it})
        .joinToString(" · ")
}

internal data class DayJournal(val day:DayEntity,val visits:List<JournalVisit>,val planned:Int,val skipped:Int){
    val photos get()=visits.flatMap{it.photos}.distinct()
    val actual get()=visits.count{it.arrival!=null || it.finish!=null}
    val expenses get()=visits.count{it.paid!=null}
    val sources get()=buildList{
        add(visits.size.toString()+" 站已完成")
        if(actual>0)add(actual.toString()+" 站有实际时间")
        if(photos.isNotEmpty())add(photos.size.toString()+" 张个人照片")
        if(expenses>0)add(expenses.toString()+" 笔实付")
    }.joinToString(" · ")
    val suggested:String get(){
        val highlights=visits.filter{it.row.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.FOOD)}
            .map{it.row.title}.distinct()
        val stops=visits.size.toString()+" 站"
        return when(highlights.size){
            0->"这一天，完成了 "+stops+"。"
            1->"这一天，记住了"+highlights.first()+"。"
            else->"从"+highlights.first()+"到"+highlights.last()+"，这一天走过了 "+stops+"。"
        }
    }
}

/** No time interpolation and no position traces. A planned visit, a skipped
 * stop and a payment are not check-ins. Keep currencies independent. */
internal fun Book.journal(day:DayEntity):DayJournal{
    val scheduled=on(day.id).filter{it.type!=ItemType.NOTE}
    val visits=scheduled.filter{it.status==ItemStatus.COMPLETED}.map{row->
        fun time(value:String?,end:Boolean):String?=value?.let{
            runCatching{
                val zone=ZoneId.of((if(end)row.arrivalTimezoneId else null) ?: row.timezoneId
                    ?: day.timezoneId ?: trip.defaultTimezoneId ?: return@runCatching null)
                val local=Instant.parse(it).atZone(zone)
                val label=if(local.toLocalDate().toString()==day.date)"HH:mm" else "MM/dd HH:mm"
                local.format(DateTimeFormatter.ofPattern(label))
            }.getOrNull()
        }
        val arrived=time(row.arrivedAt,false)
        val ordered=runCatching{row.arrivedAt==null || row.actualCompletedAt==null ||
            !Instant.parse(row.actualCompletedAt).isBefore(Instant.parse(row.arrivedAt))}.getOrDefault(false)
        val photos=(listOfNotNull(row.photoUri)+row.attachments()).filter{it.startsWith("content://")}.distinct()
        val currency=row.currency ?: trip.baseCurrency
        val paid=row.actualCostMinor?.let{moneyAmount(it,currency)+" "+currency}
        JournalVisit(row,row.startLocalTime,arrived,
            if(ordered)time(row.actualCompletedAt,true) else null,photos,paid)
    }
    return DayJournal(day,visits,scheduled.count{it.status==ItemStatus.PLANNED},scheduled.count{it.status==ItemStatus.SKIPPED})
}

private val sensitiveJournal=Regex("""(?i)住宿|家庭|公寓|我家|小区|宿舍|住宅|民宿|酒店|宾馆|旅馆|饭店|房号|房间|联系|号码|账单|集合|护照|电话|快递|住址|地址|坐标|订单|车票|预订|预约|身份证|证件|票号|登机|出发|返程|上车|航站|车站|机场|民航|微信|临时|[0-9０-９@:/\\#]|hotel|home|address|mobile|passport|airport|booking""")

/** Default-deny. The public version never reads the private draft, private
 * photos, actual times, exact dates, prices, positioning or ticket details. */
internal fun DayJournal.publicEntries():List<Pair<ItemEntity,ShareLine>> = visits.mapNotNull{visit->
    val s=visit.row
    if(s.type!=ItemType.SIGHTSEEING || s.purchased==true || s.boarding!=null || s.dropoff!=null ||
        s.photoUri!=null || s.personalGalleryOnly() || s.isStayTask() || s.status!=ItemStatus.COMPLETED ||
        s.stationSources()?.let{!it.edited && !it.restored && !it.cloudVisit.isNullOrBlank()}!=true)
        return@mapNotNull null
    val name=s.routeTitle()
    val city=s.city ?: day.primaryCity ?: return@mapNotNull null
    if(name.length !in 2..44 || name.personalTravelData() || sensitiveJournal.containsMatchIn(name) ||
        !safeText(name) || !isPublicPlace(city,name))return@mapNotNull null
    s to ShareLine(day.dayIndex,"足迹",name)
}.distinctBy{it.second.label}
