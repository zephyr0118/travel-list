package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*

internal fun ItemEntity.isDepartureOnly()=type==ItemType.BUFFER &&
    (purchased==true || subtype in setOf("rail","flight","ferry") && gate!=null) &&
    fixedLevel==FixedLevel.HARD && startLocalTime!=null

internal fun ItemEntity.needsPin()=isDepartureOnly() ||
    type !in setOf(ItemType.NOTE,ItemType.FREE_TIME,ItemType.BUFFER) &&
    (type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) || boarding!=null || dropoff!=null || title.endsWith("站") || latitude!=null)

/** An explicit approach card is already included in the preceding stop.
 * The transfer clock and the local repair pass must count it exactly once. */
internal fun ItemEntity.deliversTo(next:ItemEntity):Boolean {
    if((durationMinutes ?: 0)<=0 || dropoff.isNullOrBlank() ||
        dropoff.trim()!=(next.boarding ?: next.title).trim() ||
        layout() !in setOf(StopLayout.LINK,StopLayout.BUS,StopLayout.METRO))return false
    // A matching station label cannot waive a distinct entrance or an
    // independently recorded transfer, including a stale one.
    if(!next.entranceNote.isNullOrBlank() && next.entranceNote.trim()!=dropoff.trim() ||
        next.connectionClock()!=null)return false
    if(!countryCode.isNullOrBlank() && !next.countryCode.isNullOrBlank() &&
        !countryCode.equals(next.countryCode,ignoreCase=true))return false
    // Compare the confirmed arrival town first. Without it, conflicting
    // town labels veto the shortcut but cannot locate the drop-off.
    val arrival=cloudBoardingPoint()?.arrivalCity?.takeIf{it.isNotBlank()} ?: city
    return arrival.isNullOrBlank() || next.city.isNullOrBlank() ||
        arrival.trim().removeSuffix("市")==next.city.trim().removeSuffix("市")
}

internal data class DayAdjustment(
    val ops:List<Op>,val message:String,val shortened:Int=0,val needsReview:Boolean=false,
    val protectedId:String?=null,val freeMinutes:Int=0
)

private val lastServiceName=Regex("末班|末趟|最后一班")
internal fun ItemEntity.namedLastService()=type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) &&
    startLocalTime!=null && lastServiceName.containsMatchIn(title) &&
    layout() in setOf(StopLayout.BUS,StopLayout.METRO)

// Incoming receipts and mode choices are bound to a pair within a single day.
// Keep plain hand-entered budgets as estimates when both stops are known.
internal fun ItemEntity.unboundOvernightFrom(from:ItemEntity)=dayId!=from.dayId && !from.deliversTo(this) &&
    (!from.needsPin() || !needsPin() || from.isAiSuggestion() || isAiSuggestion() ||
        from.type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) && from.dropoff.isNullOrBlank() ||
        type in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) && boarding.isNullOrBlank() ||
        preferredMode()!=null || arrivalContext!=null || stationSources()?.incomingReceipt!=null)

private val bagHandling=Regex("行李|寄存|取包|取回大件|寄放|寄包")
internal fun ItemEntity.handlesBags()=!departureAnchor() && type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) &&
    (subtype in setOf("luggage_drop","luggage_pickup") ||
        type in setOf(ItemType.BUFFER,ItemType.HOTEL,ItemType.ACTIVITY) &&
        (bagHandling.containsMatchIn(title) || type in setOf(ItemType.BUFFER,ItemType.HOTEL) &&
            bagHandling.containsMatchIn(notes.orEmpty())))

// A checkout without luggage must not be described as a pickup.
internal fun ItemEntity.stayDeadline()=handlesBags() || type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) &&
    (subtype=="check_out" || type in setOf(ItemType.BUFFER,ItemType.ACTIVITY) && "退房" in title)

internal fun ItemEntity.canShift()=status==ItemStatus.PLANNED && !protected() && !stayDeadline() && actualCostMinor==null &&
    arrivedAt==null && actualCompletedAt==null && fixedLevel==FixedLevel.FLEXIBLE &&
    type !in setOf(ItemType.HOTEL,ItemType.TRANSPORT,ItemType.TRANSIT) && travelWindow==null &&
    (editedSteps==null || isAiSuggestion())

private fun ItemEntity.shrinkable():Int {
    val stay=durationMinutes ?: return 0
    if(!canShift() || type !in setOf(ItemType.ACTIVITY,ItemType.SIGHTSEEING,ItemType.FOOD,ItemType.SHOPPING) ||
        Regex("午休|休息|厕所|取行李|补给|安检|排队|退房|办理入住|检票").containsMatchIn(title))return 0
    if(Regex("寄存|行李|还车|登机|排队|休整|如厕|行李提取").containsMatchIn(title))return 0
    val floor=if(type==ItemType.FOOD)30 else 15
    // A traveller's explicit minimum wins. Without one, preserve most of a
    // visit and never trade an entire meal or an un-timed stop for a train.
    val minimum=maxOf(floor,minDurationMinutes ?: maxOf(30,(stay*2+2)/3))
    return (stay-minimum).coerceAtLeast(0)
}

private fun Book.windowSlack(s:ItemEntity,clock:String?,stay:Int=0):Int? {
    if(clock==null)return null
    val t=requireNotNull(s.clockStart(day(s.dayId),trip.defaultTimezoneId)){"请先核对"+s.title+"的时间"}
    val end=requireNotNull(t.toLocalDate().atTime(java.time.LocalTime.parse(clock)).uniqueTime(t.zone)){
        s.title+"遇到时区切换，截止时间待核对"
    }
    return java.time.Duration.between(t,end).toMinutes().toInt()-stay
}

private fun Book.shiftedClock(s:ItemEntity,delay:Int):String {
    val start=requireNotNull(s.clockStart(day(s.dayId),trip.defaultTimezoneId)){s.title+" 开始时间待核对"}
    val next=start.plusMinutes(delay.toLong())
    require(next.toLocalDate()==start.toLocalDate()){s.title+" 将跨日，请核对目标日期"}
    return requireNotNull(start.clockAfter(delay.toLong())){"当地时间切换，请核对 "+s.title+" 的时区"}.toString()
}

internal fun Book.dependentRows(first:ItemEntity):List<ItemEntity>{
    val same=on(first.dayId).dropWhile{it.id!=first.id}.filter{it.status!=ItemStatus.SKIPPED}.toMutableList()
    val last=same.lastOrNull() ?: return same
    // Follow only a real overnight dependency, never a free-standing next day.
    val start=at(last) ?: return same
    val end=start.plusMinutes(last.durationMinutes?.toLong() ?: return same)
    val overnight=last.type in setOf(ItemType.HOTEL,ItemType.TRANSPORT,ItemType.TRANSIT) ||
        end.toLocalDate()!=start.toLocalDate()
    val nextDay=days.filter{it.dayIndex>(day(last.dayId)?.dayIndex ?: return same)}.minByOrNull{it.dayIndex}
        ?: return same
    val next=on(nextDay.id).filter{it.status!=ItemStatus.SKIPPED}
    val gap=next.firstOrNull()?.let{gapTo(last,it)} ?: return same
    // A late visit ending before midnight can still feed a fixed early
    // departure. Do not pull an independent morning into the adjustment.
    if(gap>=360)return same
    val ticket=next.firstOrNull{it.status==ItemStatus.PLANNED && it.departureAnchor()}
    if(overnight || ticket!=null && (gapTo(last,ticket) ?: Long.MAX_VALUE)<360)same.addAll(next)
    return same
}

/** Simulate forward, then buy back only a proven deficit at each deadline.
 * No model, route lookup, Room write or reminder change occurs in this pass. */
internal fun Book.adjustDay(first:ItemEntity,minutes:Int,preferOptional:Boolean=false,extraStay:Boolean=false):DayAdjustment {
    require(minutes in -720..720){"请填写 12 小时以内的变化，跨日安排请核对日期"}
    require(stop(first.id)==first && first.dayId!=null && first.status!=ItemStatus.SKIPPED){"这站已经改变，请重新选择"}
    if(minutes<=0)return DayAdjustment(emptyList(),if(minutes==0)"时间没有变化，保留原计划"
        else "多出 "+(-minutes)+" 分钟，先留作自由时间。"+(first.openingHoursRaw?.let{"开放信息 · $it。"} ?: "")+
            "开门和预约时段确认前，保留下站原定时间。",freeMinutes=-minutes)
    val rows=dependentRows(first)
    val recorded=first.status in setOf(ItemStatus.ACTIVE,ItemStatus.COMPLETED)
    val fixedStart=recorded || extraStay
    if(extraStay){
        require(first.status!=ItemStatus.COMPLETED){"这站已经完成，请从下一站试算延误"}
        require(first.type !in setOf(ItemType.TRANSIT,ItemType.TRANSPORT,ItemType.HOTEL) &&
            (recorded || first.canShift())){"这站有固定安排，请先核对原时段"}
        val duration=requireNotNull(first.durationMinutes){"请先填写原停留时长"}
        require(duration+minutes<=10080){"停留超过 7 天，请核对日期"}
        windowSlack(first,first.closingTime,duration+departureOffset(first))?.let{limit->
            require(minutes<=limit){first.title+" 闭馆前还差 "+(minutes-limit)+" 分钟，已保留原计划"}
        }
    }
    val shifts=IntArray(rows.size)
    val reductions=IntArray(rows.size)
    val slack=IntArray(rows.size)
    var anchor:ItemEntity?=null
    var last=0
    var uncertain=false
    var pending=0
    var expired=0
    var protectedName:String?=null
    fun recalculate(end:Int) {
        shifts[0]=minutes
        for(n in 1..end)shifts[n]=(shifts[n-1]-reductions[n-1]-slack[n]).coerceAtLeast(0)
    }
    fun meet(n:Int,limit:Int,includeCurrent:Boolean,reason:String) {
        val through=if(includeCurrent)n else n-1
        fun shortage()=(shifts[n]-(if(includeCurrent)reductions[n] else 0)-limit).coerceAtLeast(0)
        if(shortage()==0)return
        val eligible=(through downTo 0).filter{!(it==0 && fixedStart) && rows[it].shrinkable()>0}
        val ranked=if(preferOptional)eligible.sortedBy{rows[it].priority!=Priority.OPTIONAL} else eligible
        for(j in ranked){
            val need=shortage()
            if(need==0)break
            // Earlier cuts cannot jump across a period which has already
            // absorbed all of the delay. Never pull another stop ahead.
            val effect=(j+1..n).minOfOrNull{shifts[it]} ?: need
            val take=minOf(need,effect,rows[j].shrinkable()-reductions[j])
            if(take<=0)continue
            reductions[j]+=take
            recalculate(n)
        }
        val missing=shortage()
        if(missing>0){
            val options=if(pending+expired==0 && !includeCurrent && limit==0 && !rows[n].canShift())
                delayOptions(rows,n,missing,shifts,reductions) else emptyList()
            val deficit=if(pending+expired>0)"按现有资料至少还差 " else "还差 "
            throw DelayConflict(rows[n].title+" · "+reason+deficit+missing+" 分钟，已保留原计划",options)
        }
        protectedName=reason
    }
    for((n,s) in rows.withIndex()){
        last=n
        if(n>0){
            val prev=rows[n-1]
            val gap=gapTo(prev,s) ?: error(s.title+" 前的时间未定，已保留原计划")
            if(s.unboundOvernightFrom(prev))
                error(prev.title+" → "+s.title+" 跨日接驳请先核对起点与路程，已保留原计划")
            val covered=prev.deliversTo(s)
            val travel=if(covered)0 else plannedApproach(s)
            if(s.gate==null && (s.namedLastService() || s.layout() in setOf(StopLayout.RAIL,StopLayout.FERRY,StopLayout.AIR)))
                error(s.title+" 提前到站时间未核实，已保留原计划")
            val receipt=clockFor(s)?.takeIf{!covered && (s.preferredMode()==null || it.mode==s.preferredMode())}
            val unknown=travel==null || receipt?.streetOnly==true ||
                !covered && s.isAiSuggestion() && receipt==null && s.preferredMode()==null
            val stale=receipt!=null && !receipt.fresh(System.currentTimeMillis())
            if(unknown && travel==null){
                // A dated, adjacent public visit may shift as a block. Keep
                // all of its original transfer window, never convert that
                // window into a walking time or borrow any part of it.
                val canPreserve=s.isAiSuggestion() && prev.isAiSuggestion() && prev.dayId==s.dayId &&
                    s.canShift() && !s.departureAnchor() && !skippedOrigin(s) && s.preferredMode()==null &&
                    s.stationSources()?.cloudVisit!=null && prev.stationSources()?.cloudVisit!=null &&
                    gap>s.requiredTravel(0) && at(prev)!=null && at(s)!=null &&
                    rows.drop(n+1).any{it.departureAnchor() || it.stayDeadline() || it.type==ItemType.HOTEL}
                if(!canPreserve)error(s.title+" 路程未核实，请先核对这一段，已保留原计划")
            }
            val available=if(travel==null)0 else (gap-s.requiredTravel(travel)).coerceIn(-100_000L,100_000L).toInt()
            slack[n]=if(unknown || stale)minOf(0,available) else available
            if(unknown)pending++ else if(stale)expired++
            shifts[n]=(shifts[n-1]-reductions[n-1]-slack[n]).coerceAtLeast(0)
            if(shifts[n]==0){
                if(!s.canShift())anchor=s
                break
            }
        }else shifts[n]=minutes
        if(n==0 && fixedStart)continue
        if(!s.canShift()){
            anchor=s
            meet(n,0,false,when{
                s.purchased==true->"按已购票到站"
                s.type==ItemType.HOTEL->"按住宿时间抵达"
                else->"保留原定时间"
            })
            break
        }
        val stay=s.durationMinutes ?: error(s.title+" 停留时间未定，已保留原计划")
        windowSlack(s,s.lastEntry)?.let{meet(n,it,false,"最晚入场")}
        windowSlack(s,s.closingTime,stay)?.let{meet(n,it,true,"闭馆前完成游览")}
        if(shifts[n]<=reductions[n])break
    }
    val ops=mutableListOf<Op>()
    var absorbed=0
    for(i in 0..last){
        val row=rows[i]
        if(i>0){
            val inDelay=shifts[i-1]-reductions[i-1]
            absorbed+=(inDelay-shifts[i]).coerceAtLeast(0)
            if(inDelay>0 && row.timeSensitiveLeg())uncertain=true
        }
        if(i==0 && extraStay && !recorded){
            ops+=Op("stop",first.id,mapOf("durationMinutes" to (requireNotNull(first.durationMinutes)+minutes).toString()))
            continue
        }
        val offset=if(i==1 && first.status==ItemStatus.ACTIVE && first.dayId==row.dayId &&
            (shifts[i]>0 || row.timeSensitiveLeg())) {
            require(!row.protected() && row.actualCostMinor==null) {
                "抵达"+row.title+"的出发时间有变，请先核对班次或路况。原计划已保留。"
            }
            (departureOffset(first)+minutes).also{require(it<=1440){"已跨日，请核对后续行程"}}
        } else null
        if(i==0 && fixedStart || shifts[i]==0 && reductions[i]==0 && offset==null)continue
        val fields=linkedMapOf<String,String>()
        if(shifts[i]>0){
            fields["startLocalTime"]=shiftedClock(row,shifts[i])
            fields["sortOrder"]=row.sortOrder.toString()
        }
        if(reductions[i]>0)fields["durationMinutes"]=(requireNotNull(row.durationMinutes)-reductions[i]).toString()
        ops+=Op("stop",row.id,fields,fromDelay=offset)
    }
    val cut=reductions.sum()
    val summary=buildList{
        add((if(extraStay)"多停留 " else "晚了 ")+minutes+" 分钟")
        if(absorbed>0)add("用掉 "+absorbed+" 分钟空档")
        if(cut>0){
            val shortened=rows.indices.filter{reductions[it]>0}
            add((if(shortened.size==1)rows[shortened.first()].title else shortened.size.toString()+" 站合计")+"缩短 "+cut+" 分钟")
        }else{
            val shifted=ops.count{"startLocalTime" in it.set}
            if(shifted>0)add("顺延 "+shifted+" 站") else add("后续安排不变")
        }
        anchor?.let{locked->
            add((if(locked.handlesBags())"行李办理时间" else locked.title)+" 不变")
            val remaining=if(last==0)null else slack[last]-(shifts[last-1]-reductions[last-1])
            if(!uncertain && pending+expired==0 && remaining!=null && remaining>=0 && locked.gate!=null)
                add("扣除进站预留后按计划余 "+remaining+" 分钟")
            if(!uncertain)locked.gate?.takeIf{it>0}?.let{add("保留提前 "+it+" 分钟到站")}
        } ?: protectedName?.let{add("满足"+it+"时间")}
        if(pending+expired>0){
            add(""+(pending+expired)+" 段待核，保留原转场时间，请先确认能否走完")
        }else if(uncertain)add("出发时刻有变，需重新核对受影响的班次或路况")
    }.joinToString("，")
    return DayAdjustment(ops,summary,cut,uncertain || pending+expired>0,anchor?.id,absorbed)
}

internal fun Book.delayChanges(current:ItemEntity,minutes:Int):List<Delta>{
    require(minutes in 1..180 && current==this.current)
    val plan=adjustDay(current,minutes)
    if(plan.ops.isEmpty())return emptyList()
    return propose(plan.ops,true).also{changes->
        requirePlannerSafe(changes)
        val issue=(withChanges(changes).issues()-issues().toSet()).firstOrNull()
        require(issue==null){issue.orEmpty()}
    }
}

fun Book.disruption(dayId:String,from:String?,delay:Int,omit:Boolean,extraStay:Boolean=false):Suggestions =
    delayTrial(dayId,from,delay,omit,extraStay).suggestion

internal fun Book.delayTrial(dayId:String,from:String?,delay:Int,omit:Boolean,extraStay:Boolean=false):DelayTrial {
    val first=if(from==null)current?.takeIf{it.dayId==dayId} ?: on(dayId).firstOrNull{it.status==ItemStatus.PLANNED}
        else stop(from)?.takeIf{it.dayId==dayId}
    if(first==null)return DelayTrial(Suggestions(answer="请先选择需要调整的站点"))
    return try{
        val plan=adjustDay(first,delay,omit,extraStay)
        if(plan.ops.isNotEmpty()){
            val deltas=propose(plan.ops,true)
            requirePlannerSafe(deltas)
            (withChanges(deltas).issues()-issues().toSet()).firstOrNull()?.let{return DelayTrial(Suggestions(answer=it))}
        }
        DelayTrial(Suggestions(plan.ops,plan.message))
    }catch(e:DelayConflict){
        val hint=e.options.firstOrNull()?.let{"\n"+it.text}.orEmpty()
        DelayTrial(Suggestions(answer=e.message.orEmpty()+hint),e.options)
    }catch(e:IllegalArgumentException){DelayTrial(Suggestions(answer=e.message ?: "请先核对约束"))}
    catch(e:IllegalStateException){DelayTrial(Suggestions(answer=e.message ?: "请先核对接驳"))}
}
