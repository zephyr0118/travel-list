package com.example.tripexecutor.ui

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.Instant
import kotlin.math.roundToInt

internal enum class PrepSection(val label:String) {
    ACTION("需我操作"), DAY("出发当天再确认"), DONE("已解决")
}

internal data class Preparation(val item:ItemEntity,val section:PrepSection,val detail:String,
    val source:String?=null,val check:ChecklistEntity?=null,val label:String?=null,val risk:Boolean=false)

private val bookingTask=Regex("购票|门票|订票|预约|预订|预定|买票|取票|购入|出票|付款|已购买")
private val bagTask=Regex("取行李|寄存|还行李|提取行李")
private val depositing=Regex("寄存|寄放|寄包|存包|存行李")
private val collecting=Regex("取包|拿回|取回|提取行李|取行李|领行李|取寄存")

internal enum class BagStep(val short:String,val hint:String){
    DROP("寄存行李","确认寄存地点与领取凭证"),
    PICKUP("取回行李","取回行李，核对件数和证件"),
    CHECK("行李办理","核对行李办理地点、时间和凭证")
}

// A reminder to pack tonight is not a visit to reception. The broader
// protection in handlesBags still prevents shortening such a stop.
private val futurePacking=Regex("(?:收拾|整理|打包).{0,12}(?:明天|次日|翌日|退房后).{0,10}(?:寄存|寄放)")
private val previousDeposit=Regex("(?:取回|领回|拿回).{0,10}(?:寄存|寄放)的|凭寄存(?:凭证|单|牌|票).{0,6}(?:取回|领取|领回|提取)")
private val pickupTime=Regex("(?:确认|核对|问清).{0,8}(?:取回|取行李|领取)(?:的)?时间")

internal fun ItemEntity.packingForLater()=type==ItemType.HOTEL &&
    subtype !in setOf("luggage_drop","luggage_pickup","check_out") &&
    !bagTask.containsMatchIn(title) && futurePacking.containsMatchIn(notes.orEmpty()) &&
    !collecting.containsMatchIn(notes.orEmpty())

internal fun ItemEntity.bagStep():BagStep?{
    if(packingForLater())return null
    if(!handlesBags() && !bagTask.containsMatchIn(title))return null
    when(subtype){
        "luggage_drop"->return BagStep.DROP
        "luggage_pickup"->return BagStep.PICKUP
    }
    for(value in listOfNotNull(title,notes)){
        val task=value.replace(pickupTime,"")
        if(previousDeposit.containsMatchIn(task))return BagStep.PICKUP
        val pick=collecting.containsMatchIn(task)
        val drop=depositing.containsMatchIn(task)
        if(pick && drop)return BagStep.CHECK
        if(pick)return BagStep.PICKUP
        if(drop)return BagStep.DROP
    }
    return BagStep.CHECK
}
private val negativeBooking=Regex("免预约|无需预约|不用预约|无需购票|免门票|无需买票")
// The broad reservation guard in Plan protects a possible commitment.
// Completing a task needs affirmative evidence, never a rule or a question.
private val confirmedBooking=Regex(
    """(?:(?:我|本人|我们|本次|门票|车票|机票|船票|订单|预约状态|购票状态|状态)[:：]?)?""" +
        """(?:已(?:预约|预订|预定|订票|出票|付款|购票|购入|买票|购买(?:门票|车票|机票|船票)?)|(?:预约|预订|订票|购票|出票|付款)成功)[。.!！]?"""
)

private fun ItemEntity.bookingConfirmed():Boolean{
    purchased?.let{return it}
    return confirmedBooking.matches(bookingNote.orEmpty().filterNot{it.isWhitespace()})
}

/** A personal tick is an acknowledgement only. It never edits purchased,
 * fees, reminders or a real reservation. A changed date needs a new check. */
internal fun Book.preparations(now:Instant):List<Preparation> = buildList {
    for(s in route){
        if(s.status!=ItemStatus.PLANNED)continue
        val d=day(s.dayId) ?: continue
        val at=at(s)
        if(at!=null && at.toLocalDate()<now.atZone(at.zone).toLocalDate())continue
        val palace=s.visitSource(s.city ?: d.primaryCity)?.bookingWindow(s,d)
        val ticket=s.ticketOrDeparture()
        val old=s.stationSources()?.entries.orEmpty()
        val url=when {
            palace!=null->palaceTickets
            s.layout()==StopLayout.RAIL && s.subtype=="rail" &&
                s.service?.matches(Regex("[GCDTZKYS][0-9]{1,5}"))==true &&
                at?.zone?.id=="Asia/Shanghai"->"https://www.12306.cn/index/"
            else->old.firstOrNull{it.valid() && bookingTask.containsMatchIn(it.topic)}?.url
                ?: s.operatorGuide()?.url ?: s.visitSource(s.city ?: d.primaryCity)?.link
        }
        val text=s.bookingNote.orEmpty()
        val proof=s.bookingConfirmed()
        val requiresBooking=palace!=null || s.purchased==false && ticket ||
            bookingTask.containsMatchIn(negativeBooking.replace(text,""))
        val base=if(ticket)"核对车船或机票" else "核对入场预约"
        val label=base+" · "+s.title+" · "+(at?.toLocalDate()?.toString() ?: d.date ?: "第 "+d.dayIndex+" 天")+
            (s.startLocalTime?.let{" "+it} ?: "")+(s.service?.takeIf{it.isNotBlank()}?.let{" · "+it} ?: "")
        // Older unscoped checklist entries have no trustworthy date. Keep
        // them intact; only this occurrence can discharge the current task.
        val check=checks.firstOrNull{it.tripId==trip.id && (it.itemId==null || it.itemId==s.id) && it.text==label}
        if(proof || requiresBooking){
            val resolved=proof || check?.checked==true
            val detail=when{
                proof->"已有购票或预订记录"
                resolved->"已在清单核对"
                palace!=null->listOfNotNull(palace.notice,palace.release).joinToString(" · ")
                else->text.ifBlank{if(ticket)"票务状态待确认，请到承运方办理" else "请向场馆核对预约要求"}
            }
            add(Preparation(s,if(resolved)PrepSection.DONE else PrepSection.ACTION,detail,url,check,label))
        }
        val from=departureFor(s)
        val margin=from?.let{usableGap(it,s,now)}
        val details=listOfNotNull(
            s.lastEntry?.let{"最晚 "+it+" 入场"},
            if(ticket)listOfNotNull(s.service,s.startLocalTime,s.gate?.let{"提前 "+it+" 分钟进站"}
                ?: "进站预留待核对").joinToString(" · ") else null,
            (s.bagStep()?.hint ?: "核对退房时间和前台手续".takeIf{s.stayDeadline() && !s.packingForLater()})?.let{hint->
                listOfNotNull(s.startLocalTime,hint).joinToString(" · ")
            },
            when{
                from==null->null
                margin!=null && margin<0->"从"+from.title+"赶来还差 "+(-margin)+" 分钟"
                margin==0L->"从"+from.title+"赶来没有额外余量"
                margin!=null && margin<=10->"从"+from.title+"赶来只余 "+margin+" 分钟"
                margin==null && (ticket || s.lastEntry!=null || s.fixedLevel==FixedLevel.HARD)->"从"+from.title+"到这里的接驳待核"
                else->null
            })
        if(details.isNotEmpty())add(Preparation(s,PrepSection.DAY,details.joinToString(" · "),url,risk=margin!=null && margin<0))
    }
}.sortedBy{it.section}

private data class Movement(val minutes:Int,val walking:Int?=null,val estimate:Boolean=false)

/** Never turn an AI allocation, a stale route or a changed origin into
 * positive slack. A transit receipt already includes its access walks. */
private fun Book.movement(a:ItemEntity,z:ItemEntity,now:Instant):Movement? {
    val evidence=approachEvidence(a,z,now.toEpochMilli()) ?: return null
    if(evidence.covered)return Movement(0)
    val travel=evidence.doorMinutes ?: return null
    val proof=evidence.proof
    if(proof!=null) {
        return Movement((proof.seconds+59)/60,when(proof.mode){
            "步行"->proof.metres
            "公交"->proof.walkingMetres
            else->null
        })
    }
    return Movement(travel,estimate=true)
}

internal fun Book.usableGap(a:ItemEntity,z:ItemEntity,now:Instant):Long? {
    val leg=movement(a,z,now) ?: return null
    if(z.departureAnchor() && z.gate==null ||
        (z.preferredMode() ?: clockFor(z)?.mode)=="打车" && (z.extraMinutes ?: 0)==0)return null
    return (gapTo(a,z) ?: return null)-z.requiredTravel(maxOf(leg.minutes,plannedApproach(z) ?: 0))
}

/** A ticket is about the final approach. A spare minute before another
 * stop cannot establish that this passenger will make the connection. */
internal fun Book.ticketApproachHint(ticket:ItemEntity,now:Instant):String? {
    if(!ticket.departureAnchor() || ticket.status !in setOf(ItemStatus.ACTIVE,ItemStatus.PLANNED))return null
    val from=departureFor(ticket) ?: return "到站接驳待核，请确认起点和站口"
    val leg=approachEvidence(from,ticket,now.toEpochMilli())
    if(leg==null){
        val old=historicalTicket(ticket,now)
        return when{
            old?.streetOnly==true->"到站路线已过期，仅到临街侧，站口待核"
            old!=null->"到站路线已过期，请重核接驳"
            else->"到站接驳待核，请确认站口和路程"
        }
    }
    return when{
        leg.covered->"到站段已计入上一程，站内换乘另计"
        leg.proof?.streetOnly==true->"到站段仅到临街侧，站口待核"
        leg.proof==null->"到站段按预留估算，请核对实际路程"
        ticket.gate==null->"到站段的进站预留待核"
        else->"到站段已有路线，临行再核对"
    }
}

internal data class DayLoad(
    val walking:Int?,val moving:Int,val missing:Int,val estimated:Int,val tightest:Pair<ItemEntity,Long>?,
    val continuous:Int,val rests:Int,val first:String?,val last:String?,val flexible:List<String>
) {
    val steps get()=walking?.let{(it/0.7).roundToInt()}
    fun summary(ticketHint:String?=null):String {
        val travel=when{
            estimated>0->"交通估算 "
            missing>0->"已知交通 "
            else->"交通约 "
        }
        val day=listOfNotNull(
            walking?.let{"步行约 "+legDistanceText(it)},
            if(moving>0)travel+humanMinutes(moving.toLong()) else null,
            tightest?.second?.let{when{
                it<0->(if(estimated>0)"按计划最紧差 " else "已知段最紧差 ")+(-it)+" 分"
                missing>0 || ticketHint!=null->null
                else->"计划最紧余 "+it+" 分"
            }},
            if(missing>0)""+missing+" 段待核" else null).joinToString(" · ")
        return listOfNotNull(ticketHint,day.takeIf{it.isNotEmpty()}?.let{"全天 · "+it}).joinToString("\n")
    }
    val tightestDetail get()=tightest?.let{(stop,margin)->
        val net=if(margin<0)"差 "+(-margin)+" 分" else "余 "+margin+" 分"
        "最紧的已知接驳 · "+stop.title+"。扣除路程和预留后，本段预计"+net+"。"
    }
}

internal fun Book.dayLoad(day:DayEntity,now:Instant):DayLoad {
    val rows=on(day.id).filter{it.status!=ItemStatus.SKIPPED && it.type!=ItemType.NOTE}
    var moving=0
    var walking=0L
    var missing=0
    var estimated=0
    var rests=0
    var consecutive=0
    var longest=0
    var tightest:Pair<ItemEntity,Long>?=null
    for((i,s) in rows.withIndex()){
        if(i>0){
            val a=rows[i-1]
            val leg=movement(a,s,now)
            if(leg==null){
                if(s.needsPin() || s.departureAnchor())missing++
            }else{
                moving+=leg.minutes
                if(leg.estimate)estimated++
                walking+=leg.walking ?: 0
                val net=usableGap(a,s,now)
                if(net!=null && net<(tightest?.second ?: Long.MAX_VALUE))tightest=s to net
            }
        }
        val minutes=s.durationMinutes ?: 0
        when(s.type){
            ItemType.TRANSPORT,ItemType.TRANSIT->{moving+=minutes;consecutive=0}
            ItemType.FREE_TIME,ItemType.FOOD,ItemType.HOTEL->{
                if(minutes>=15)consecutive=0
                if(s.type==ItemType.FREE_TIME)rests+=minutes
            }
            ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING->{
                consecutive+=minutes
                longest=maxOf(consecutive,longest)
            }
            else->Unit
        }
    }
    return DayLoad(walking.takeIf{it>0}?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt(),moving,missing,estimated,
        tightest,longest,rests,rows.firstOrNull()?.startLocalTime,rows.lastOrNull{it.ticketOrDeparture()}?.startLocalTime,
        rows.filter{it.priority==Priority.OPTIONAL && !it.protected() && it.actualCostMinor==null &&
            !it.isStayTask() && !it.handlesBags() && !it.ticketOrDeparture() && !bagTask.containsMatchIn(it.title)}.map{it.title})
}

/** Bind authorisation to travel facts, never the user's pictures or diary. */
internal fun Book.departureStamp():String=buildString{
    fun fields(vararg values:Any?){for(v in values){val s=v?.toString();append(s?.length ?: -1).append('/').append(s)}}
    fields(trip.id,trip.startDate,trip.defaultTimezoneId)
    for(day in days.sortedBy{it.dayIndex}){
        fields(day.dayIndex,day.date,day.primaryCity,day.timezoneId)
        for(s in on(day.id)){
            fields(s.id,s.type,s.title,s.address,s.city,s.latitude,s.longitude,s.timezoneId,s.arrivalTimezoneId,
                s.boarding,s.dropoff,s.service,s.startLocalTime,s.dateShift,s.durationMinutes,s.lastEntry,s.closingTime,
                s.gate,s.extraMinutes,s.approach,s.preferredMode(),s.entranceNote,s.status==ItemStatus.SKIPPED,
                s.fixedLevel,s.stationSources()?.cloudVisit,s.visitNotes()?.leave,s.visitNotes()?.enter)
        }
    }
}.encodeToByteArray().fingerprint()
