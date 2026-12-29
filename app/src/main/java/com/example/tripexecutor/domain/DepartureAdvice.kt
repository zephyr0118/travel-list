package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

internal fun ItemEntity.departureAnchor()=isDepartureOnly() ||
    type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) &&
    (purchased==true || fixedLevel==FixedLevel.HARD || gate!=null || namedLastService() ||
        layout() in setOf(StopLayout.RAIL,StopLayout.AIR,StopLayout.FERRY))

private val transferDirections=Regex(
    """出发|动身|抵达|到站|换乘|接驳|乘坐|打车|驾车|地铁|公交|导航|步行|路况|车程|赶车|预留.{0,5}分钟|[0-2]?[0-9][:：][0-5][0-9].{0,8}(?:离开|前往|到达)""")

/** A ticket's free-form arrival directions are never a live road measurement. */
internal fun Book.ticketTravelCaption(item:ItemEntity,now:Instant):String?{
    val notes=item.notes.orEmpty()
    if(!transferDirections.containsMatchIn(notes))return null
    val ticket=if(item.departureAnchor())item else{
        // The same proposed departure can be repeated on the bag collection row.
        if(!Regex("出发|动身|赶车|最[晚迟].{0,10}离开").containsMatchIn(notes))return null
        dependentRows(item).getOrNull(1)?.takeIf{it.departureAnchor()} ?: return null
    }
    val clock=clockFor(ticket)
    val selected=ticket.preferredMode()
    val hasRoute=approachTo(ticket,now.toEpochMilli())?.proof!=null
    return when{
        clock?.streetOnly==true && (selected==null || selected==clock.mode)->
            if(hasRoute)"原计划备注 · $STREET_ONLY_NOTICE" else "原计划备注 · 历史路线$STREET_ONLY_NOTICE，请重核"
        hasRoute->"原计划备注 · 以当前接驳为准"
        else->"原计划备注 · 交通待重核"
    }
}

internal data class DepartureAdvice(
    val target:ItemEntity, val latest:ZonedDateTime?=null, val remaining:Long?=null,
    val reason:String, val stops:Int=0, val measured:Boolean=false,
    val missingLeg:Int?=null
) {
    fun clock(date:LocalDate):String=latest?.let{
        it.format(DateTimeFormatter.ofPattern(if(it.toLocalDate()==date)"HH:mm" else "MM/dd HH:mm"))
    } ?: "待核"

    val detail:String get()=when{
        remaining==null->reason
        remaining<0->"已晚 "+(-remaining)+" 分钟 · "+reason
        remaining==0L->"现在动身 · "+reason
        else->"还能停留 "+roadMinutes(remaining)+" · "+reason
    }
}

internal fun Book.importedApproachNotice(to:ItemEntity):String?=importedApproach(to)?.let{source->
    if(source.connectionClock?.streetOnly==true)"导入资料$STREET_ONLY_NOTICE，恢复后请重新核对"
    else "导入的接驳仅供参考，恢复后请重新核对"
}

/** Back-propagate through the *remaining* stops, preserving every unedited
 * stay. Work in instants and only render the result in the origin zone.
 * The last inbound leg alone is never a route from the current attraction. */
internal fun Book.departureAdvice(first:ItemEntity,now:Instant,throughTicket:Boolean=false):DepartureAdvice? {
    if(stop(first.id)!=first || first.status !in setOf(ItemStatus.ACTIVE,ItemStatus.PLANNED))return null
    val rows=dependentRows(first).takeWhile{it.status!=ItemStatus.COMPLETED}
    val rest=rows.drop(1)
    val target=rest.firstOrNull{it.departureAnchor() && throughTicket}
        ?: rest.firstOrNull{it.departureAnchor() || it.protected() || it.type==ItemType.HOTEL}
        ?: rest.firstOrNull{it.stayDeadline()}
        ?: rows.getOrNull(1) ?: return null
    val last=rows.indexOf(target)
    fun missing(reason:String)=DepartureAdvice(target,reason=reason,stops=last)
    val local=at(first) ?: return missing("先核对"+first.title+"的日期和时区")
    val today=now.atZone(local.zone).toLocalDate()
    val active=current==first && first.status==ItemStatus.ACTIVE && (local.toLocalDate()==today ||
        first.arrivedAt?.let{runCatching{Duration.between(Instant.parse(it),now).toMinutes() in 0..1439}.getOrDefault(false)}==true)
    val costs=IntArray(last+1)
    var measured=true
    // Check evidence in travel order. When two links have expired, the
    // first useful action is to confirm the transfer directly ahead.
    for(i in 1..last){
        val to=rows[i]
        val from=rows[i-1]
        val edge=from.title+" → "+to.title
        fun issue(text:String)=missing(edge+" · "+text).copy(missingLeg=i)
        importedApproachNotice(to)?.let{return issue(it)}
        if(to.unboundOvernightFrom(from))return issue("跨日接驳请核对起点与路程")
        val explicit=from.deliversTo(to)
        val clock=clockFor(to)
        val mode=to.preferredMode()
        val bound=clock?.takeIf{mode==null || mode==it.mode}
        val travel=if(explicit)0 else plannedApproach(to) ?: return issue("请核对出入口和路程")
        if(!explicit){
            if(bound!=null){
                if(!bound.fresh(now.toEpochMilli()))return issue(if(bound.streetOnly)
                    "历史路线，$STREET_ONLY_NOTICE，请重核" else "历史路线，请重新核对")
                if(bound.streetOnly)return issue(STREET_ONLY_NOTICE)
                if(bound.variable && (bound.departure==null || bound.departure!=departureSeconds(from)))
                    return issue("请重新核对出发时段")
            }else{
                if(to.isAiSuggestion() && mode==null || travel<=0 || to.stationSources()?.incomingReceipt!=null && mode==null)
                    return issue("缺实查路程，请在站间交通核对")
                measured=false
            }
            if((mode ?: bound?.mode)=="打车" && (to.extraMinutes ?: 0)==0)
                return issue("请预留等车时间")
        }
        if(to.departureAnchor() && to.gate==null)return missing(to.title+" · 进站预留待核对")
        costs[i]=to.requiredTravel(travel)
    }
    var deadline=at(target)?.toInstant() ?: return missing("先核对"+target.title+"的开始时间")
    var cause=target.title
    for(i in last downTo 1){
        val to=rows[i]
        val from=rows[i-1]
        val edge=from.title+" → "+to.title
        deadline=deadline.minusSeconds(costs[i]*60L)
        val start=at(from) ?: return missing(from.title+" · 当地时间待核对")
        fun localCut(text:String)=runCatching{start.toLocalDate().atTime(LocalTime.parse(text)).uniqueTime(start.zone)?.toInstant()}.getOrNull()
        if(from.closingTime!=null){
            val close=localCut(from.closingTime) ?: return missing(from.title+" · 闭馆时刻待核对")
            if(close<deadline){deadline=close;cause=from.title+"闭馆"}
        }
        if(!from.deliversTo(to) && (clockFor(to)?.variable ?: to.timeSensitiveLeg())){
            val checked=departureSeconds(from)?.let(Instant::ofEpochSecond) ?: return missing(edge+" · 出发时刻待核对")
            if(checked<=deadline){deadline=checked;cause="按原时段去"+to.title}
            else return missing(edge+" · 原班次衔接不足，需重查")
            if(active && i==1 && now.truncatedTo(ChronoUnit.MINUTES)>checked)
                return missing(edge+" · 已过原出发时段，请重查班次或路况")
        }
        if(i>1){
            val stay=from.durationMinutes ?: return missing(from.title+" · 停留时长待核对")
            deadline=deadline.minusSeconds(stay*60L)
            if(from.lastEntry!=null){
                val limit=localCut(from.lastEntry) ?: return missing(from.title+" · 入场截止待核对")
                if(limit<deadline){deadline=limit;cause=from.title+"入场截止"}
            }
            if(deadline<start.toInstant())return missing(from.title+" · 原时段已冲突，请先试算改程")
            // A fixed intermediate stop may consume slack, never contribute
            // it. Still validate the onward leg and gate before showing a time.
            if(from.stayDeadline() || from.protected() || from.type==ItemType.HOTEL){
                if(deadline>start.toInstant())cause=if(from.handlesBags())"行李办理和后续车次" else from.title
                deadline=start.toInstant()
            }
        }
    }
    val left=if(active)Duration.between(now.truncatedTo(ChronoUnit.MINUTES),deadline).toMinutes() else null
    val reason=(if(measured)"按已核路线" else "按计划路程估算")+"，保留"+cause
    return DepartureAdvice(target,deadline.atZone(local.zone),left,reason,last,measured)
}
