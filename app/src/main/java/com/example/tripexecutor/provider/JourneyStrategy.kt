package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*

/**
 * A day can pass every adjacent time check yet depend on several unrelated,
 * unconfirmed services. Join these dependencies across the whole day and
 * across an overnight boundary, including the very last ride. A service
 * name, a suggested window and an undated news report are not a timetable.
 */
private val scheduledModes=setOf("rail","ferry","flight","bus","metro")
private val strategyTravel=setOf(ItemType.TRANSPORT,ItemType.TRANSIT)
private val individuallyBooked=setOf("rail","ferry","flight")
private data class JourneyPoint(val day:ParsedDay,val slot:Int,val row:ParsedItem){
    val city=row.city ?: day.city
    val travel=row.type in strategyTravel
    val handle="D${day.dayIndex} #$slot"
    val target=row.locked || row.lastEntry!=null || row.closingTime!=null ||
        row.collectsLuggage() || row.subtype in individuallyBooked
    fun schedule(date:String?,now:Long):Boolean{
        if(date==null || row.boarding==null || row.dropoff==null)return false
        return row.evidence.any{source->source.topic=="班次" && !source.tentative && source.applicableDate==date &&
            source.fromPlace?.normalizedLabel()==row.boarding.normalizedLabel() &&
            source.toPlace?.normalizedLabel()==row.dropoff.normalizedLabel() && source.currentFor(date,now)}
    }
    fun storage(date:String?,now:Long)=row.evidence.any{source->
        source.topic=="寄存" && !source.tentative && source.fromPlace==null && source.currentFor(date,now)}
    fun limit():String{
        val constraint=listOfNotNull(
            row.startTime?.let{(if(row.locked)"锁定" else "试排")+it},
            row.lastEntry?.let{"末入$it"},row.closingTime?.let{"闭$it"},
            row.gate?.let{"进站$it 分"},row.extraMinutes?.let{"缓冲$it 分"},
            row.approach?.let{"转场$it 分"}
        )
        return handle+(if(constraint.isEmpty())" 时限待定" else " "+constraint.joinToString("、"))
    }
}
private fun ParsedDay.journeyPoints()=items.mapIndexedNotNull{n,row->
    if(row.alternative)null else JourneyPoint(this,n+1,row)
}

/** Only surface material gaps that can change the routing decision. */
internal fun StructuredItinerary.journeyDependencies(turn:Exchange,now:Long):List<String>{
    val result=mutableListOf<String>()
    val coupled=mutableListOf<String>()
    val all=days.map{it.journeyPoints()}
    for((index,stops) in all.withIndex()){
        if(stops.isEmpty())continue
        val day=days[index]
        val prior=all.getOrNull(index-1)?.lastOrNull()
        val following=all.getOrNull(index+1)?.firstOrNull()
        val pickup=stops.filter{it.row.collectsLuggage()}
        val bags=stops.filter{p->p.row.subtype=="luggage_drop" ||
            pickup.any{it.slot>p.slot} && p.row.leavesLuggage()}
        val loose=bags.filterNot{it.storage(day.localVisitDate(it.row,startDate),now)}
        val missing=linkedMapOf<Int,String>()
        val anchors=linkedSetOf<String>()
        val secured=mutableListOf<Int>()
        for((n,p) in stops.withIndex()){
            val s=p.row
            if(!p.travel || s.subtype !in scheduledModes && s.type!=ItemType.TRANSPORT)continue
            val date=day.localVisitDate(s,startDate)
            val before=stops.getOrNull(n-1) ?: prior
            val after=stops.getOrNull(n+1) ?: following
            val from=p.city ?: before?.city
            val to=after?.city
            val different=from!=null && to!=null && !sameTown(from,to)
            val delayed=s.startTime==null || s.durationMinutes==null || s.travelWindow!=null
            if(s.subtype in setOf("walk","taxi","private_car","bike") ||
                !delayed && !different && s.subtype !in individuallyBooked)continue
            val measured=p.schedule(date,now)
            if(measured && !delayed)continue
            if(s.fixedForSegment(day.dayIndex,turn))secured.add(p.slot)
            val gaps=listOfNotNull(
                "跨区".takeIf{different},
                "缺起终点".takeIf{s.boarding.isNullOrBlank() || s.dropoff.isNullOrBlank()},
                "无对应当日班表".takeIf{!measured},
                "车程未定".takeIf{s.durationMinutes==null},
                "缺进站准备".takeIf{s.subtype in individuallyBooked && !s.hasEarlierGate(before?.row) && s.gate==null}
            )
            if(gaps.isEmpty())continue
            missing[p.slot]=gaps.joinToString("、")
            val targets=stops.drop(n+1).filter{it.target}
            if(targets.isNotEmpty())targets.forEach{anchors.add(it.limit())}
            else (stops.lastOrNull()?.takeIf{it.slot>p.slot} ?: following)?.let{anchors.add(it.limit())}
        }
        if(missing.isEmpty() && loose.isEmpty())continue
        val dependencies=buildList{
            if(missing.isNotEmpty())add("依次依赖 "+missing.map{(n,v)->"#$n（$v）"}.joinToString(" → "))
            if(loose.isNotEmpty()){
                val on=loose.joinToString("、"){"#${it.slot}"}
                val off=pickup.joinToString("、"){"#${it.slot}"}.ifBlank{"取件点未见"}
                add("$on 寄存条件未获独立证实 → $off，入园限制、行李规格与取回截止需同时成立")
            }
            if(anchors.isNotEmpty())add("倒推节点 "+anchors.joinToString("；"))
            if(secured.isNotEmpty())add("保留用户时刻、票面或服务 "+secured.joinToString("、"){"#$it"})
        }
        result.add("D${day.dayIndex} "+dependencies.joinToString("。"))
        if(missing.size>1 || missing.isNotEmpty() && loose.isNotEmpty()){
            coupled.add("D${day.dayIndex}"+prior?.let{"（含${it.handle} 落脚点）"}.orEmpty())
        }
    }
    if(coupled.isNotEmpty())result.add(coupled.joinToString("、")+"，不能把这些未定条件同时成立当主线。"+
        "先选能预先落实、符合原交通偏好和预算的连续走法，比较换序、换乘、改住宿或提前预约衔接；"+
        "把较脆弱的排成有触发条件的备选。若无更稳路径，明确最晚何时作决定、少去哪一处、如何保住返程。")
    return result
}

/** Bind research opportunities to actual stops. The model decides whether
 * the listed topics answer the traveler’s original request and what to keep. */
internal fun StructuredItinerary.editorOpportunities(turn:Exchange,material:List<Observation>):List<String>{
    if(turn.protectedResearchInput() || turn.task?.privateNotes==true || !turn.task?.editedRows.isNullOrEmpty())
        return emptyList()
    val request=turn.question.normalizedLabel()
    val topics=stableTopics+setOf("展览","餐饮分店","开放预约")
    val active=material.asSequence().filter{it.useful}.mapNotNull{it.subject}
        .filter{it.to==null && it.topic in topics && publicName(it.city) && publicName(it.place)}.distinct().toList()
    if(active.isEmpty())return emptyList()
    val opportunities=linkedMapOf<String,MutableSet<String>>()
    for(day in days)for(p in day.journeyPoints()){
        if(p.travel || p.row.type in setOf(ItemType.NOTE,ItemType.BUFFER,ItemType.HOTEL))continue
        val city=p.city ?: continue
        val key=p.row.title.normalizedLabel()
        val date=day.localVisitDate(p.row,startDate)
        val anchored=active.filter{sameTown(it.city,city) && it.place.normalizedLabel()==key &&
            (it.date==null || it.date==date)}
        if(anchored.isEmpty())continue
        val needs=linkedSetOf<String>()
        val row=p.row
        if(key in request)needs.add("点名")
        for(topic in anchored.map{it.topic}){
            when(topic){
                "开放预约"->if(row.bookingNote==null && row.entranceNote==null)needs.add("入口预约")
                "餐饮分店"->if(row.type==ItemType.FOOD)needs.add("分店与具体点法")
                else->if(row.guidance.isEmpty())needs.add(topic)
            }
        }
        if(needs.isNotEmpty())opportunities[p.handle]=needs
    }
    if(opportunities.isEmpty())return emptyList()
    return listOf("可直接复用到站的已有资料（按原问取舍） "+
        opportunities.entries.joinToString("；"){it.key+" "+it.value.joinToString("、")}+
        "。先补用户最关心的现场动作、可辨细节、同行者分工与取舍，已写清的不要重复。")
}
