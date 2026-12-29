package com.example.tripexecutor.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.GeoPoint
import com.example.tripexecutor.provider.RoadKey
import com.example.tripexecutor.provider.RouteResult
import com.example.tripexecutor.provider.canPlot
import com.example.tripexecutor.provider.distanceTo
import kotlinx.coroutines.delay
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

internal data class MealAlternative(
    val stop:ItemEntity, val outMinutes:Int, val backMinutes:Int, val mealMinutes:Int,
    val queueLimit:Int, val price:String, val sameAddress:Boolean,
)

internal data class MealEstimate(
    val available:Int?, val afterQueue:Int?, val queueMinutes:Int?,
    val constraint:String, val alternative:MealAlternative?=null,
    val guidance:String="", val leaveBy:String?=null, val preview:Boolean=false, val queueLimit:Int?=null,
)

private val mealClock=DateTimeFormatter.ofPattern("HH:mm",Locale.ROOT)
private val mealSpan=Regex("""(\d{1,2}:\d{2})[-~～–—至](\d{1,2}:\d{2})""")
private val roughPin=Regex("临街侧|街口参考|街道步行点|沿街参考|仅到路边|楼宇接驳|楼内位置|区域中心|入口待核|道路参考")
private val mealCommitment=Regex("已(?:预约|订位|订座|订餐|预订|付款|下单)|(?:预约|订位|订座|订餐|预订|付款)成功|不可退")
private const val MEAL_DAY=86_400_000L

private fun ItemEntity.isMealIn(b:Book)=type==ItemType.FOOD && poolState==PoolState.SCHEDULED &&
    tripId==b.trip.id && dayId!=null && b.day(dayId)?.tripId==tripId && b.stop(id)==this &&
    status in setOf(ItemStatus.PLANNED,ItemStatus.ACTIVE) && actualCompletedAt==null &&
    !b.trip.archived && b.trip.status !in setOf(TripStatus.ARCHIVED,TripStatus.COMPLETED)

private fun ItemEntity.keepMeal()=actualCostMinor!=null || purchased==true || !bookingNote.isNullOrBlank() ||
    fixedLevel!=FixedLevel.FLEXIBLE || priority==Priority.MUST_GO || bufferLocked || travelWindow!=null ||
    notes?.let(mealCommitment::containsMatchIn)==true

private fun ItemEntity.mealPin():GeoPoint? {
    if(datum!="WGS84" || address.isNullOrBlank() || address.trim()==title.trim() || cloudAreaMarker() ||
        unconfirmedCloudPlace() || cloudApproximateAnchor() ||
        listOfNotNull(address,entranceNote,arrivalHint,arrivalContext,sourceType).any(roughPin::containsMatchIn))return null
    if(travelEvidence!=null && stationSources()==null)return null
    return GeoPoint(latitude ?: return null,longitude ?: return null)
        .takeIf{it.canPlot() && (it.latitude!=0.0 || it.longitude!=0.0)}
}

private fun ZonedDateTime.mealCut(text:String):ZonedDateTime? = runCatching{
    val time=LocalTime.parse(text.trim().padStart(5,'0'))
    toLocalDate().atTime(time).uniqueTime(zone)
}.getOrNull()

private data class Hours(val until:ZonedDateTime?,val note:String?=null)

/** Accept only a full, unambiguous daily interval that contains the arrival.
 * Do not extrapolate a weekday, holiday exception or lunch break. */
private fun ItemEntity.mealHours(arrival:ZonedDateTime):Hours {
    val raw=openingHoursRaw.orEmpty().filterNot(Char::isWhitespace).replace('：',':')
        .removePrefix("营业时间").removePrefix(":").removePrefix("每日").removePrefix("每天")
    val unknown=Hours(null,"营业时段未核，先问能否入座、何时停单。")
    val end=when(raw){
        "24小时","24小时营业","全天营业"->arrival.toLocalDate().plusDays(1).atStartOfDay(arrival.zone)
        else->{
            val spans=raw.split('、',',','，','/',';','；').map{piece->
                val match=mealSpan.matchEntire(piece) ?: return unknown
                val start=arrival.mealCut(match.groupValues[1]) ?: return unknown
                val close=arrival.mealCut(match.groupValues[2]) ?: return unknown
                if(close<=start)return unknown
                start to close
            }
            spans.filter{(open,close)->arrival>=open && arrival<close}.minOfOrNull{it.second}
                ?: return Hours(null,"到店时不在记录的营业时段，先确认是否接单。")
        }
    }
    return Hours(end)
}

/** Presence in OpenAtlas.roads means the path is already local. The source
 * must still have a timestamp, a continuous shape and matching endpoints. */
private fun Map<RoadKey,RouteResult>.mealWalk(a:GeoPoint,b:GeoPoint,now:Long,requiredAt:Long):Int? {
    val line=this[RoadKey(a,b,"步行")] ?: return null
    if(line.source !in setOf("OSRM","云端 OSM","离线 OSM") || line.checkedAt<=0 ||
        now-line.checkedAt !in 0L until MEAL_DAY || requiredAt-line.checkedAt !in 0L until MEAL_DAY ||
        line.durationMinutes !in 1..60 || line.distanceMeters !in 1..2_000 ||
        line.distanceMeters>line.durationMinutes*125+5 ||
        line.startOffset !in 0..15 || line.endOffset !in 0..15 ||
        line.points.size !in 2..5000 || line.breaks.isNotEmpty() || line.points.any{!it.canPlot()})return null
    val start=line.points.first().distanceTo(a)
    val finish=line.points.last().distanceTo(b)
    if(start>15 || finish>15 || abs(line.startOffset-start)>5 || abs(line.endOffset-finish)>5 ||
        start+finish>maxOf(5.0,a.distanceTo(b)*.25))return null
    var distance=0.0
    for(i in 1 until line.points.size)distance+=line.points[i-1].distanceTo(line.points[i])
    if(distance<1 || line.distanceMeters+5<distance*.975)return null
    return line.durationMinutes
}

private fun ItemEntity.mealCurrency(trip:TripEntity)=(currency ?: trip.baseCurrency).trim().uppercase(Locale.ROOT)
private data class Allowance(val currency:String,val cap:Long?)

private fun Book.mealAllowance(s:ItemEntity):Allowance? {
    val code=s.mealCurrency(trip)
    if(runCatching{minorUnitDigits(code)}.isFailure)return null
    val remaining=trip.budgetMinor?.let{total->
        if(code!=trip.baseCurrency.trim().uppercase(Locale.ROOT) || total<0)return null
        var left=total
        for(row in items){
            if(row.id==s.id || row.tripId!=trip.id || row.poolState!=PoolState.SCHEDULED)continue
            val cost=row.actualCostMinor ?: row.expectedCostMinor?.takeUnless{row.status==ItemStatus.SKIPPED} ?: continue
            if(row.mealCurrency(trip)!=code || cost !in 0..left)return null
            left-=cost
        }
        left
    }
    return Allowance(code,listOfNotNull(s.expectedCostMinor,remaining).minOrNull())
}

private fun Book.mealAlternative(
    s:ItemEntity, at:ZonedDateTime, deadline:ZonedDateTime, now:Instant, roads:Map<RoadKey,RouteResult>,
):MealAlternative? {
    val start=s.mealPin() ?: return null
    val allowance=mealAllowance(s) ?: return null
    fun option(other:ItemEntity):MealAlternative? {
        if(other.tripId!=trip.id || other.type!=ItemType.FOOD || other.id==s.id ||
            other.status!=ItemStatus.PLANNED || other.keepMeal() || other.actualCompletedAt!=null ||
            other.arrivedAt!=null || other.skippedAt!=null || other.startLocalTime!=null ||
            !(other.poolState==PoolState.TRIP_POOL && other.dayId==null ||
              other.poolState==PoolState.UNSCHEDULED_DAY && other.dayId==s.dayId))return null
        if(other.timezoneId!=null && other.timezoneId!=at.zone.id ||
            other.countryCode!=null && s.countryCode!=null && other.countryCode!=s.countryCode)return null
        val cost=other.expectedCostMinor ?: return null
        if(other.mealCurrency(trip)!=allowance.currency || cost !in 0..(allowance.cap ?: Long.MAX_VALUE))return null
        val stay=other.durationMinutes?.takeIf{it in 1..720} ?: return null
        val eat=maxOf(stay,s.minDurationMinutes ?: 0,other.minDurationMinutes ?: 0)
        if(eat !in 1..720)return null
        val to=other.mealPin() ?: return null
        val same=start==to
        if(same && (other.address?.trim()!=s.address?.trim() || other.city!=s.city))return null
        val epoch=now.toEpochMilli()
        val out=if(same)0 else roads.mealWalk(start,to,epoch,at.toInstant().toEpochMilli()) ?: return null
        val back=if(same)0 else roads.mealWalk(to,start,epoch,deadline.toInstant().toEpochMilli()) ?: return null
        val arrival=at.plusMinutes(out.toLong())
        val hours=other.mealHours(arrival).until ?: return null
        val close=other.closingTime?.let{arrival.mealCut(it) ?: return null}
        val last=other.lastEntry?.let{arrival.mealCut(it) ?: return null}
        val finish=minOf(hours,close ?: hours,deadline.minusMinutes(back.toLong()))
        val seated=finish.minusMinutes(eat.toLong())
        val maxWait=Duration.between(arrival,minOf(seated,last ?: seated)).toMinutes()
        if(maxWait<=0)return null
        return MealAlternative(other,out,back,eat,maxWait.toInt(),
            moneyAmount(cost,allowance.currency)+" "+allowance.currency,same)
    }
    return items.asSequence().mapNotNull(::option).minWithOrNull(
        compareBy<MealAlternative>{it.outMinutes+it.backMinutes}.thenByDescending{it.queueLimit}
            .thenBy{it.stop.expectedCostMinor}.thenBy{it.stop.id})
}

/** Clock only. The traveller is at the planned restaurant, so incoming travel
 * is already behind them. All subsequent travel and waits remain reserved. */
internal fun Book.mealEstimate(
    s:ItemEntity, now:Instant, roads:Map<RoadKey,RouteResult> = emptyMap(),
    queueMinutes:Int?=null, approximate:Set<String> = emptySet(),
):MealEstimate? {
    if(!s.isMealIn(this))return null
    val queue=queueMinutes?.takeIf{it in 0..1440}
    fun pending(reason:String)=MealEstimate(null,null,queue,reason,
        guidance="先核对时间再排队。赶车时优先原地打包，保留取行李和进站时间。")
    if(queueMinutes!=queue)return pending("排队请填 0 到 1440 的整数分钟")
    val start=at(s) ?: return pending("先核对本餐日期、时间和时区")
    val local=now.atZone(start.zone)
    if(local.toLocalDate()>start.toLocalDate())return pending("这顿饭的日期已过，请核对行程")
    val preview=local<start
    val base=maxOf(start,local)
    val duration=s.durationMinutes?.takeIf{it in 1..720} ?: return pending("本餐计划时长待核对")
    var limit=start.plusMinutes(duration.toLong())
    s.endLocalTime?.let{
        val end=start.mealCut(it) ?: return pending("原定用餐结束时间待核对")
        if(end<=start)return pending("跨日用餐请核对结束日期")
        limit=minOf(limit,end)
    }
    if(limit.toLocalDate()!=start.toLocalDate())return pending("跨日用餐请核对结束日期")

    // Unscheduled food in the same day's collection must not become a leg.
    val timed=if(items.any{it.poolState!=PoolState.SCHEDULED && it.dayId!=null})
        copy(items=items.filter{it.poolState==PoolState.SCHEDULED}) else this
    val downstream=timed.dependentRows(s).drop(1)
    val next=downstream.firstOrNull()
    var protection="保留原定结束时间"
    var estimated=false
    if(next!=null){
        val advice=timed.departureAdvice(s,now,throughTicket=true)
            ?: return pending("下一站接驳待核对")
        val onward=advice.latest ?: return pending(advice.reason)
        val chain=downstream.take(advice.stops)
        if(chain.any{it.id in approximate || it.cloudApproximateAnchor()} || s.cloudApproximateAnchor())
            return pending("接驳只到附近道路或楼宇，请核对实际出入口")
        if(chain.any{it.departureAnchor() && (it.gate ?: 0)<=0})return pending("请先确认进站或登机预留")
        if(chain.any{(it.extraMinutes ?: 0) !in 0..1440 || (it.gate ?: 0) !in 0..1440})
            return pending("请核对进站与候车预留")
        val due=timed.at(next) ?: return pending("下一站时间待核对")
        val travel=timed.plannedApproach(next) ?: return pending("请核对去下一站的路程")
        if(travel !in 1..10080)return pending("请核对去下一站的路程")
        val last=next.lastEntry?.let{due.mealCut(it) ?: return pending("下一站入场截止待核对")}
        val immediate=minOf(due,last ?: due).minusMinutes(next.requiredTravel(travel).toLong())
        limit=minOf(limit,onward,immediate.withZoneSameInstant(start.zone))
        estimated=!advice.measured
        val reserved=when{
            advice.target.departureAnchor()->"保留下一站、进站和候车时间"
            advice.target.handlesBags()->"保留下一站与取放行李时间"
            else->"保留下一站接驳时间"
        }
        protection=(if(estimated)"按计划路程估算，" else "按已核路线，")+reserved
    }
    val hours=s.mealHours(base)
    s.closingTime?.let{limit=minOf(limit,start.mealCut(it) ?: return pending("停业时间待核对"))}
    hours.until?.let{limit=minOf(limit,it)}
    val last=s.lastEntry?.let{base.mealCut(it) ?: return pending("停止入店时间待核对")}
    val available=Duration.between(base,limit).toMinutes().coerceIn(0,720).toInt()
    val after=queue?.let{(available-it).coerceAtLeast(0)}
    val queueLimit=s.minDurationMinutes?.takeIf{it in 1..available && hours.until!=null}?.let{minimum->
        val seating=last?.let{Duration.between(base,it).toMinutes().coerceIn(0,720).toInt()}
        minOf(available-minimum,seating ?: available)
    }
    val alternate=if(s.keepMeal() || estimated || available<=0 || s.cloudApproximateAnchor())null
        else mealAlternative(s,base,limit,now,roads)
    val advice=when{
        available<=0->"用餐窗口已过，别再排队，先核对下一站。"
        last!=null && base.plusMinutes((queue ?: 0).toLong())>last->"可能超过停止入店时间，请先问店家。"
        hours.note!=null->hours.note
        after==null->"排队时间未知。先问多久能入座、何时停单。"
        after<(s.minDurationMinutes ?: 1)->"排完队不够用餐，先问能否打包。"
        else->"按记录的营业时段试算，停单时间请问店家。"
    }
    val fallback=when{
        s.keepMeal()->"涉及消费、预约或固定安排，保留原店。"
        estimated->"接驳仍是估算，先核实交通，不建议绕路。"
        alternate==null && available>0->"暂无能核对往返、营业和费用的备选，优先原地简餐。"
        else->""
    }
    return MealEstimate(available,after,queue,protection,alternate,advice+fallback,
        limit.format(mealClock),preview,queueLimit)
}

internal fun mealPrompt(b:Book?=null,s:ItemEntity?=null,window:MealEstimate?=null):String=buildString{
    val food=s?.takeIf{b!=null && it.type==ItemType.FOOD && it.tripId==b.trip.id}
    val title=food?.title?.trim()?.takeIf{it.length in 1..50 &&
        !Regex("""[\r\n@]|\d{6}|订单|证件|手机号|票号|房号""").containsMatchIn(it)}
    append(if(title==null)"请为这顿饭核对一家顺路的店。" else "请核对这顿饭的「"+title+"」。")
    if(window?.available!=null)append("按原店到店起算，最多可用 "+window.available+" 分钟。")
    window?.queueMinutes?.let{append("原店报排队 "+it+" 分钟，别套用到别家。")}
    if(food?.keepMeal()==true)append("保留原店和已有消费、预约，只核对能否按时用餐。")
    else append("先看原店，确实不合适时最多给一家备选，算清从原店出发再返回的步行时间。")
    append("按用餐时段核实营业、停单和招牌菜，核对金额与币种。排队没有可靠数据就说明待问。")
    append("保留下一站、取行李、候车和进站时间，缺路线请说明，不用时刻差代替路程。只给建议，不改行程，不下单。")
}

@Composable internal fun MealWindow(vm:MainViewModel,b:Book,s:ItemEntity){
    if(!s.isMealIn(b))return
    var expanded by remember(s){mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,
        onClickLabel=if(expanded)"收起用餐试算" else "展开用餐试算"){expanded=!expanded}
        .heightIn(min=48.dp).padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Outlined.Restaurant,null,Modifier.size(20.dp),tint=muted)
        Space(10)
        Text("还能排多久？",Modifier.weight(1f),fontSize=15.sp,color=coal)
        Icon(if(expanded)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,null,
            Modifier.size(20.dp),tint=muted)
    }
    if(!expanded)return
    val roads by vm.openAtlas.roads.collectAsState()
    val now by produceState(vm.journeyClock.instant(),vm.journeyClock){
        while(true){
            delay(15_000L)
            value=vm.journeyClock.instant()
        }
    }
    var queue by remember(s){mutableStateOf("")}
    val estimate=vm.cloud.resources.timed(b)
    val uncertain=estimate.dependentRows(s).zipWithNext().mapNotNull{(a,z)->
        z.id.takeIf{vm.cloud.resources.measured(a,z,estimate)?.approximate==true}
    }.toSet()
    val result=remember(estimate,s,now,roads,queue,uncertain){
        estimate.mealEstimate(s,now,roads,queue.toIntOrNull(),uncertain)
    } ?: return
    Column(Modifier.fillMaxWidth().padding(start=30.dp,bottom=10.dp)){
        result.available?.let{minutes->
            Head((if(result.preview)"按计划到店" else "按现在已到店")+" · 最多 "+minutes+" 分钟",16)
            Caption("最晚 "+result.leaveBy+" 离开原店，"+result.constraint)
            result.queueLimit?.let{Caption("按原定最短用餐时间，最多等 "+it+" 分钟入座。")}
            Gap(7)
            Field(queue,"店家报的排队分钟数（可不填）",numeric=true){text->
                if(text.length<=4 && text.all{it in '0'..'9'} && (text.toIntOrNull() ?: 0)<=1440)queue=text
            }
            result.afterQueue?.let{Caption("排完队最多剩 "+it+" 分钟用餐",journeyBlue)}
        } ?: Head(result.constraint,15)
        Caption(result.guidance)
        result.alternative?.let{alt->
            Gap(8)
            Head("备选 · "+alt.stop.title,15)
            val walk=if(alt.sameAddress)"同一地址，楼内通行另核"
                else "步行去约 "+alt.outMinutes+" 分钟，回原店约 "+alt.backMinutes+" 分钟"
            Caption(walk+"。留 "+alt.mealMinutes+" 分钟用餐，预计 "+alt.price+"。")
            Caption("这家排队另问。等位和进店合计不超过 "+alt.queueLimit+" 分钟才考虑。")
        }
        Action("请 AI 核对这顿饭",Icons.Outlined.AutoAwesome,enabled=!vm.studio.busy){
            vm.studio.open(b.trip.id,s.id,mealPrompt(b,s,result),"攻略",send=false)
        }
    }
}
