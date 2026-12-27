package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.VisitWindow
import com.example.tripexecutor.domain.forDate
import com.example.tripexecutor.domain.elapsedTo
import com.example.tripexecutor.domain.safeText
import java.time.*

/** Failures here are actionable, local calculations. Never publish a day
 * that would be refused by the same time-window rules on adoption. */
internal class DraftConflict(val conflicts:List<String>):IllegalArgumentException("草案时窗待修正") {
    val feedback get()=conflicts.distinct().joinToString("；").take(1400)
    val visibleReason get()=feedback.takeIf{safeText(it) && "@@" !in it && '<' !in it && '{' !in it}
        ?.replace('\n',' ')?.take(150) ?: "日期、费用或约束需要重新确认"
}

internal const val missingTravelSuffix=" · 缺少实际路程，不能把空档当作通行时间"
private val transitTypes=setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
private val localTypes=setOf(ItemType.SIGHTSEEING,ItemType.FOOD,ItemType.SHOPPING,ItemType.HOTEL,ItemType.ACTIVITY)
private data class TimedStop(val day:Int,val city:String?,val item:ParsedItem,val start:Instant,val zone:ZoneId)
private data class LeftBag(val day:Int,val city:String?,val at:ParsedItem)

/** A bare administrative name and that same name followed by 市/县/区 can
 * denote one place. Two explicit, different administrative units cannot.
 * Keep short proper names ending in 县, e.g. the name of a two-character town. */
internal fun sameTown(a:String,b:String):Boolean {
    val x=a.trim()
    val y=b.trim()
    return x==y || x.length>=2 && (y=="${x}市" || y=="${x}县" || y=="${x}区") ||
        y.length>=2 && (x=="${y}市" || x=="${y}县" || x=="${y}区")
}

internal fun StructuredItinerary.consistentCities():StructuredItinerary{
    val labels=days.flatMap{d->listOfNotNull(d.city)+d.items.mapNotNull{it.city}}.distinct()
    fun canonical(value:String?):String? {
        val actual=value?.trim()?.takeIf{it.isNotBlank()} ?: return null
        val options=labels.filter{sameTown(actual,it)}
        // If both a 市 and a 县 with the same stem were named, keep them
        // separate. A bare spelling is not evidence for either one.
        if(options.any{a->options.any{b->!sameTown(a,b)}})return actual
        return options.firstOrNull()?.trim() ?: actual
    }
    return copy(days=days.map{d->d.copy(city=canonical(d.city),items=d.items.map{i->
        i.copy(city=canonical(i.city))
    })})
}

private val pickupDuringStay=Regex("取(?:回|出|走|好|上)?(?:之前|提前)?(?:(?:寄放|寄存|暂存)的?)?(?:行李|包|箱)|领取(?:行李|包裹)")
private val uncertainPickup=Regex("未取|没取|不取|无需取|不必取|不用取|尚未取|可能|忘记取|下次取|明天取|改天取|次日取|还没取|取消取|不能取|仍需取|能否取")
private fun ParsedItem.pickupAtHotel()=(title+"。"+notes.orEmpty()).split('。','，','；','！','\n',',',';').any{
    pickupDuringStay.containsMatchIn(it) && !conditionalStorage.containsMatchIn(it) && !uncertainPickup.containsMatchIn(it)
}
private val storageAction=Regex("""退房(?:并|时|后|直接|顺便|同时|先|再|及)*(?:寄包|寄行李|寄存行李|寄存包|寄存箱|存包|放包)""")
private val conditionalStorage=Regex("""[?？]|是否|如若|假如|如果|能否|不能|不可|不支持|不确定|无法|需确认|不寄|不存""")
private val luggageAction=Regex("""[\s·•-]*(?:退房(?:并)?)?(?:取回|取走|取|提取|领取|寄存|寄|存|放)(?:寄存的?)?(?:行李|包|箱子|箱)$""")
private fun ParsedItem.storageAtCheckout():Boolean {
    if(subtype!="check_out")return false
    return (title+"。"+notes.orEmpty()).split('。','，','；','！','\n',',',';').any{clause->
        storageAction.containsMatchIn(clause) && !conditionalStorage.containsMatchIn(clause)
    }
}
private fun ParsedItem.storageSite():String=if(subtype in setOf("check_out","luggage_drop","luggage_pickup"))
    title.replace(luggageAction,"").trim() else title
private val facility=Regex("""^[·•（(\s]+(?:中餐厅|西餐厅|餐厅|早餐厅|早餐区|自助餐厅|大堂|前台)[）)]?$""")
internal fun ParsedItem.sameSite(other:ParsedItem):Boolean {
    if(!address.isNullOrBlank() && !other.address.isNullOrBlank())return address==other.address
    if(title==other.title)return true
    if(storageSite().length>=2 && storageSite()==other.storageSite())return true
    val hotel=when{
        type==ItemType.HOTEL && other.type==ItemType.FOOD->this
        other.type==ItemType.HOTEL && type==ItemType.FOOD->other
        else->return false
    }
    val dining=if(hotel===this)other else this
    return dining.title.startsWith(hotel.title) && facility.matches(dining.title.removePrefix(hotel.title))
}

internal fun ParsedItem.needsRouteTo(other:ParsedItem,cityA:String?,cityB:String?):Boolean=
    type in localTypes && other.type in localTypes &&
        (cityA!=null && cityB!=null && !sameTown(cityA,cityB) || !sameSite(other))

internal fun ParsedItem.normalizedTimes(date:LocalDate?=null,zone:ZoneId?=null):ParsedItem{
    if(startTime==null || endTime==null || durationMinutes!=null || alternative)return this
    if(arrivalTimezoneId!=null)
        throw DraftConflict(listOf("$title · 需提供实际经过分钟，不按两地钟点相减"))
    val local=(date ?: provisionalDate).plusDays(dateShift?.toLong() ?: 0).atTime(LocalTime.parse(startTime))
    val clock=(zone ?: ZoneOffset.UTC).forDate(date)
    val minutes=local.checkedInstant(clock,title).atZone(clock).elapsedTo(LocalTime.parse(endTime))
        ?: throw DraftConflict(listOf("$title · 当地时区切换，请确认结束时刻"))
    return copy(durationMinutes=minutes.toInt().takeIf{it>0})
}

internal data class TimingLine(val title:String,val detail:String)
internal data class DayChecks(val conflicts:List<String>,val open:List<String>,val times:List<TimingLine>){
    val warnings get()=conflicts.size+open.size
}
private val datePrefix=Regex("""^D\d+ """)
private fun String.forDay(number:Int)=startsWith("D$number ") || !datePrefix.containsMatchIn(this)
private fun String.transientHint()=datePrefix.containsMatchIn(this) && (
    endsWith(missingTravelSuffix) || endsWith(" · 尚未安排取回行李") ||
    contains(" · 建议乘车时段，") || contains(HANDOFF_MARKER) ||
    contains(" · 前段已到本站，路程可能重复计算") || contains(" · 前段已有进站准备，进站时间可能重复计算") ||
    endsWith(" · 未找到对应寄存点，请核对取件地点") || endsWith(" · 核对上下车地点") ||
    endsWith(" · 进站或安检时间尚未确定，出发前请向承运方核对") ||
    endsWith(" · 跨城接驳尚未单独安排，请核对班次与车站") ||
    endsWith("，未计入本币合计") || endsWith("，保留原报价") ||
    endsWith("，日期待定，需按实际夏令时复核衔接") || endsWith("，日期待定，需按实际夏令时复核抵达") ||
    endsWith("缺少开始或停留时间，尚不能完整试算"))

/** Present the same arithmetic used at draft validation, including the
 * previous day's last timed stop. Editing the departure time recomputes
 * the live window without hiding unrelated, manually supplied warnings. */
internal fun StructuredItinerary.dayChecks(day:ParsedDay,meals:Boolean=true):DayChecks{
    val result=try{assess(day.dayIndex)}catch(_:DateTimeException){
        return DayChecks(listOf("日期、时区或时刻无法核对"),warnings.filter{it.forDay(day.dayIndex)},emptyList())
    }
    val notes=result.open.filter{it.forDay(day.dayIndex)}+
        if(meals)day.mealIssues().map{it.description} else emptyList()
    val now=System.currentTimeMillis()
    val options=weekdayOptions(now)
    val week=options.advice(day.dayIndex)
    val conditional=conditionalClosures(options,now,day.dayIndex)
    return DayChecks(result.conflicts.filter{it.forDay(day.dayIndex)}.distinct(),
        (listOfNotNull(week,conditional)+notes).distinct(),result.times)
}

/** Distinguish a calculated shortfall (correct the affected day) from missing
 * facts (show a caution, never infer a zero-minute connection). */
internal fun StructuredItinerary.checkSchedule():StructuredItinerary {
    val result=assess(null)
    if(result.conflicts.isNotEmpty())throw DraftConflict(result.conflicts)
    return copy(warnings=result.open)
}

private fun StructuredItinerary.assess(showDay:Int?):DayChecks {
    val hard=shiftConflicts().toMutableList()
    val notes=mutableListOf<String>()
    val times=mutableListOf<TimingLine>()
    val firstDate=startDate?.let(LocalDate::parse)
    val baseDate=provisionalDate
    var last:TimedStop?=null
    var pendingTrip=false
    val bags=mutableListOf<LeftBag>()
    var cost=0L
    for(day in days){
        val date=day.date?.let(LocalDate::parse) ?: firstDate?.plusDays(day.dayIndex-1L)
        val prefix="D${day.dayIndex} "
        val real=day.items.filterNot{it.alternative}
        if(real.isEmpty())hard.add(prefix+"缺少实际安排或休息段")
        for((n,i) in real.withIndex()){
            val name=prefix+i.title.take(60)
            val town=i.city ?: day.city
            val prior=real.getOrNull(n-1)
            if(prior!=null && prior.type in transitTypes && i.type in localTypes &&
                prior.dropoff?.placeKey()==i.title.placeKey() && (i.approach ?: 0)>0 &&
                i.approach==prior.durationMinutes){
                notes.add("$name · 前段已到本站，路程可能重复计算 ${i.approach} 分钟，请核对是否另有接驳")
            }
            val zone=ZoneId.of(i.timezoneId ?: day.timezoneId ?: timezone)
            val unit=i.currency ?: currency
            i.unrecordedQuote()?.let{notes.add("$name · $it")}
            if(i.cost!=null){
                if(unit==currency)cost+=i.cost
                else notes.add("$name · ${moneyAmount(i.cost,unit)} $unit，未折算为 $currency，未计入本币合计")
            }
            when(i.subtype){
                "luggage_drop"->bags.add(LeftBag(day.dayIndex,town,i))
                "luggage_pickup","check_in","check_out"->{
                    val explicit=i.subtype=="luggage_pickup"
                    val leaves=i.storageAtCheckout()
                    if(leaves){
                        // A separate drop row takes precedence. A combined
                        // checkout can pair only with the same proven hotel.
                        if(real.none{it.subtype=="luggage_drop" && i.sameSite(it)})bags.add(LeftBag(day.dayIndex,town,i))
                    }else if(explicit || i.pickupAtHotel()){
                        val nearby=bags.filter{drop->drop.city==null || town==null || sameTown(drop.city,town)}
                        val match=nearby.lastOrNull{it.at.sameSite(i)} ?: if(explicit)
                            nearby.singleOrNull{it.at.subtype=="luggage_drop" && it.at.type!=ItemType.HOTEL && i.type!=ItemType.HOTEL &&
                                (i.address.isNullOrBlank() || it.at.address.isNullOrBlank())} else null
                        if(match!=null)bags.remove(match)
                        else if(explicit)notes.add("$name · 未找到对应寄存点，请核对取件地点")
                    }
                }
            }
            if(i.type in transitTypes){
                val scheduled=i.subtype in setOf("rail","flight","ferry","bus","metro") || !i.service.isNullOrBlank()
                val before=real.getOrNull(n-1)
                val after=real.getOrNull(n+1)
                val local=i.subtype in setOf("walk","taxi")
                val missingEnds=i.boarding.isNullOrBlank() || i.dropoff.isNullOrBlank()
                if(missingEnds && (scheduled || local && (before==null || after==null)))
                    notes.add("$name · 核对上下车地点")
                val hasBoardingBuffer=i.hasEarlierGate(before)
                if(hasBoardingBuffer && (i.gate ?: 0)>0 && i.gate==before?.durationMinutes)
                    notes.add("$name · 前段已有进站准备，进站时间可能重复计算 ${i.gate} 分钟")
                if(i.subtype in setOf("rail","flight","ferry") && i.gate==null && !hasBoardingBuffer)
                    notes.add("$name · 进站或安检时间尚未确定，出发前请向承运方核对")
            }
            val boarding=tryBoarding(day,real,n)
            if(boarding!=null)notes.addAll(boarding.notes)
            if(boarding==null && (i.startTime==null || i.durationMinutes==null) && (i.type in localTypes || i.type in transitTypes))
                notes.add("$name · 缺少开始或停留时间，尚不能完整试算")
            if(i.startTime==null){
                if(i.type in transitTypes)pendingTrip=true
                if(boarding!=null && showDay==day.dayIndex)times.add(TimingLine(i.title,boarding.detail.joinToString("\n")))
                continue
            }
            val crossedUnknown=pendingTrip
            pendingTrip=false
            val clock=LocalTime.parse(i.startTime)
            val effective=date ?: baseDate.plusDays(day.dayIndex-1L)
            val start=effective.plusDays(i.dateShift?.toLong() ?: 0).atTime(clock)
            val localClock=localDayPrefix(i.dateShift?.toLong() ?: 0,date)+clock
            if(date!=null && zone.rules.getValidOffsets(start).size!=1){
                hard.add("$name · 当地时区切换，请确认时刻")
                continue
            }
            val actualZone=zone.forDate(date)
            val local=start.atZone(actualZone)
            val here=TimedStop(day.dayIndex,town,i,local.toInstant(),zone)
            val duration=i.durationMinutes
            val arrival=i.arrivalTimezoneId?.let(ZoneId::of) ?: zone
            val crosses=arrival!=zone
            val needsDate=crosses && date==null && changingOffset(zone,arrival)
            if(needsDate)notes.add("$name · ${zone.id} 至 ${arrival.id}，日期待定，需按实际夏令时复核抵达")
            if(crosses && (i.type !in transitTypes || duration==null || duration<=0 || i.endTime!=null))
                hard.add("$name · 跨时区交通需出发地时刻和实际经过分钟")
            if(duration!=null && i.endTime!=null &&
                local.plusMinutes(duration.toLong()).toLocalTime()!=LocalTime.parse(i.endTime))
                hard.add("$name · 结束时刻与停留时长不一致")
            VisitWindow(i.lastEntry?.let(LocalTime::parse),i.closingTime?.let(LocalTime::parse))
                .check(local,duration ?: 0)?.let{hard.add("$name · $it")}
            val prev=last
            val timing=if(showDay==day.dayIndex)boarding?.detail?.toMutableList() ?: mutableListOf() else null
            val allowance=listOfNotNull(i.approach?.takeIf{it>0}?.let{"路程 $it 分钟"},
                i.gate?.takeIf{it>0}?.let{"进站 $it 分钟"},i.extraMinutes?.takeIf{it>0}?.let{"缓冲 $it 分钟"})
            val limits=listOfNotNull(i.lastEntry?.let{"最晚入场 $it"},i.closingTime?.let{"结束营业 $it"},
                "时刻锁定".takeIf{i.locked})
            if(timing!=null && (limits.isNotEmpty() || duration!=null)){
                val finish=duration?.takeUnless{needsDate}?.let{
                    local.plusMinutes(it.toLong()).withZoneSameInstant(arrival.forDate(date))
                }
                val end=finish?.let{
                    val days=java.time.temporal.ChronoUnit.DAYS.between(effective,it.toLocalDate())
                    val shift=localDayPrefix(days,date)
                    val offset=if(it.zone.rules.getValidOffsets(it.toLocalDateTime()).size==1)"" else "（UTC"+it.offset.id.replace("Z","+00:00")+"）"
                    shift+it.toLocalTime()+offset
                }
                if(crosses){
                    timing.add("$localClock 由 ${zone.id} 出发，经过 $duration 分钟")
                    timing.add(if(end==null)"抵达 ${arrival.id} 的当地钟点待核" else "$end 抵达（${arrival.id}）")
                }else timing.add(if(end==null || duration==0)"$localClock 开始" else "$localClock 至 $end，共 $duration 分钟")
                if(!crosses && (zone.id!=timezone || prev!=null && prev.zone!=zone))timing.add("当地时区 ${zone.id}")
                if(!crosses && finish!=null && finish.offset!=local.offset){
                    val delta=(finish.offset.totalSeconds-local.offset.totalSeconds)/60
                    val direction=if(delta>0)"调快" else "调慢"
                    timing.add("当地时钟调整，$direction ${kotlin.math.abs(delta)} 分钟")
                }
                if(limits.isNotEmpty())timing.add(limits.joinToString("，"))
            }
            if(prev!=null){
                val before=prev.item
                val link=before.title.take(40)+" → "+i.title.take(40)
                if(date==null && changingOffset(prev.zone,zone)){
                    notes.add(prefix+link+" · ${prev.zone.id} 至 ${zone.id}，日期待定，需按实际夏令时复核衔接")
                    if(timing!=null && timing.isNotEmpty())times.add(TimingLine(i.title,timing.joinToString("\n")))
                    last=here
                    continue
                }
                val knownTravel=listOfNotNull(i.approach,i.gate,i.extraMinutes).sum()
                val actualGap=Duration.between(prev.start,here.start).toMinutes()
                val deficit=(before.durationMinutes ?: 0).toLong()+knownTravel-actualGap
                if(deficit>0){
                    val reasons=listOfNotNull(before.durationMinutes?.let{"前站停留 $it 分钟"})+allowance
                    hard.add(prefix+link+" 已知时长至少缺 $deficit 分钟，两站开始相隔 $actualGap 分钟。"+reasons.joinToString("，"))
                }
                val needsRoute=!crossedUnknown && before.needsRouteTo(i,prev.city,town)
                val missing=needsRoute && (i.approach==null || i.approach==0)
                val previousEnd=before.durationMinutes?.let{prev.start.plusSeconds(it*60L).atZone(actualZone)}
                val departure=previousEnd?.let{
                    val offset=java.time.temporal.ChronoUnit.DAYS.between(it.toLocalDate(),effective)
                    val label=when{
                        offset==0L->""
                        date!=null->"${it.toLocalDate()} "
                        offset==1L->"前一天 "
                        else->localDayPrefix(-offset,null)
                    }
                    label+it.toLocalTime()+if(prev.zone!=zone)"（折为 ${zone.id}）" else ""
                }
                val window=if(crossedUnknown)"中间有未定交通，实际衔接仍需核对" else if(previousEnd==null)"前站结束时刻不明" else if(deficit>0)"至少缺 $deficit 分钟"
                    else if(missing)"可用于转场 ${-deficit} 分钟" else "扣除已知用时后余 ${-deficit} 分钟"
                if(missing && (prev.day==day.dayIndex || i.locked)){
                    val proof=if(prev.day!=day.dayIndex)"跨日衔接" else "${departure ?: "结束未定"} 至 $localClock"
                    notes.add(prefix+link+" · $proof，$window"+missingTravelSuffix)
                }
                if(timing!=null && (allowance.isNotEmpty() || missing || i.locked || i.lastEntry!=null || crossedUnknown)){
                    val prefixTime=if(departure!=null)"$departure 结束" else "结束时刻不明"
                    val known=if(allowance.isEmpty())"" else allowance.joinToString("，")+"。"
                    timing.add("前站 ${before.title} $prefixTime。$known$window"+if(missing)"，实际路程待核。" else "。")
                }
                if(!crossedUnknown && prev.city!=null && town!=null && !sameTown(prev.city,town) &&
                    before.type in localTypes && i.type in localTypes)
                    notes.add("$prefix$link · 跨城接驳尚未单独安排，请核对班次与车站")
            }
            if(timing!=null && prev==null && allowance.isNotEmpty())
                timing.add(allowance.joinToString("，")+"。前站时刻不明，无法试算余量。")
            if(timing!=null && timing.isNotEmpty())times.add(TimingLine(i.title,timing.joinToString("\n")))
            last=here
        }
    }
    for((day,_,item) in bags)notes.add("D$day ${item.title.take(60)} · 尚未安排取回行李")
    notes.addAll(handoffRisks().map{it.description})
    if(budgetMinor!=null && cost>budgetMinor)
        hard.add("估计费用超过总预算 ${moneyAmount(cost-budgetMinor,currency)} $currency")
    return DayChecks(hard,(warnings.filterNot{it.transientHint()}+notes).distinct(),times)
}
