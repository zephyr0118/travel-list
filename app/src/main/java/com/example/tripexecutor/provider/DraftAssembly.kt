package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.CancellationException
import java.time.LocalTime

/** Only validated data survives a tool call. Existing time-based steps use
 * local clock times, so convert them back to offsets when a new day arrives. */
private fun StructuredItinerary.asPlanInput(): JsonObject {
    val clean=copy(warnings=emptyList(),days=days.map{day->
        day.copy(items=day.items.map{it.copy(guidance=emptyList(),evidence=emptyList())})
    })
    val encoded=Json.encodeToJsonElement(clean).jsonObject
    val rows=encoded.getValue("days").jsonArray.mapIndexed { d,day->
        val items=day.jsonObject.getValue("items").jsonArray.mapIndexed { i,row->
            val value=days[d].items[i]
            if(value.guidance.isEmpty() || value.startTime==null)row else {
                val start=days[d].guideStart(value,timezone)
                    ?: throw DraftConflict(listOf("D${d+1} ${value.title} · 分时建议起点需核对时区"))
                val steps=buildJsonArray{
                    value.guidance.forEach{step->
                        val offset=start.elapsedTo(LocalTime.parse(step.time))
                            ?: throw DraftConflict(listOf("D${d+1} ${value.title} · 分时建议处于时区切换，需核对钟点"))
                        add(buildJsonArray{add(offset);add(step.action)})
                    }
                }
                JsonObject(row.jsonObject+("visit" to steps))
            }
        }
        JsonObject(day.jsonObject+("items" to JsonArray(items)))
    }
    // The serializer omits values equal to defaults, but a confirmed base
    // currency or timezone must survive a switch to another destination.
    val quote=originalBudgetQuote()?.let{mapOf("budgetAmount" to JsonPrimitive(it))}.orEmpty()
    val meta=buildJsonObject{
        if(warnings.none{it.startsWith("D1 出发城市未能唯一辨认")})put("timezone",timezone)
        if(warnings.none{it.startsWith("D1 旅行币种未核对")})put("currency",currency)
    }
    return JsonObject(encoded+("days" to JsonArray(rows))+meta+quote)
}

/** Keep local/curated provenance and avoid another paid step request when
 * an unchanged stop is repeated verbatim with missing or identical guidance. */
internal fun StructuredItinerary.keepVerifiedSteps(previous:StructuredItinerary?):StructuredItinerary {
    if(previous==null || timezone!=previous.timezone)return reconcileArrivals(previous)
    val before=previous.days.associateBy{it.dayIndex}
    return copy(days=days.map{day->
        val old=before[day.dayIndex]?.takeIf{it.city==day.city && it.date==day.date && it.timezoneId==day.timezoneId} ?: return@map day
        // Refreshing a source is independent of a prior guide's author.
        // Never revive an expired source by returning the entire old row.
        fun ParsedItem.key()=copy(guidance=emptyList(),evidence=emptyList())
        val prior=old.items.associateBy{it.key()}
        fun ParsedItem.guideAnchor()=key().copy(notes=null,arrivalHint=null)
        val byIdentity=old.items.groupBy{it.guideAnchor()}
        day.copy(items=day.items.map{row->
            val original=prior[row.key()] ?: byIdentity[row.guideAnchor()]?.singleOrNull()?.takeIf{
                row.guidance.isNotEmpty() && row.guidance.map{beat->beat.time to beat.action}==
                    it.guidance.map{beat->beat.time to beat.action}
            }
            if(original!=null && original.guidance.isNotEmpty() &&
                (row.guidance.isEmpty() || row.guidance.map{it.time to it.action}==original.guidance.map{it.time to it.action}))
                row.copy(guidance=original.guidance) else row
        })
    }).reconcileArrivals(previous)
}

/** Stable identity is (taskId, dayIndex); a revised day replaces only itself.
 * The final call can commit the assembled result without repeating old days. */
internal class DraftAssembly(private val turn:Exchange, private val sources:EvidenceIndex=EvidenceIndex(turn)) {
    var current:StructuredItinerary?=turn.plan
        private set
    var route:List<String> = turn.task?.route.orEmpty()
        private set
    var pendingCut:DraftCut?=null
        private set

    // A failed timing check may require one revised day. Retain the
    // candidate only in memory for repair, never as a visible draft.
    private var repairBase:JsonObject?=null
    private var candidate:JsonObject?=null
    var revision:Int=0
        private set
    fun retainForRepair(){repairBase=candidate.takeIf{reviewBasis==null}}

    // Keep newly established hard stops in a completed, still editable
    // candidate. A generic transit line does not become a booking.
    private var reviewBasis:StructuredItinerary?=null
    fun beginReview(){
        reviewBasis=requireNotNull(current)
        repairBase=null
        candidate=null
    }
    fun checkReview(plan:StructuredItinerary):StructuredItinerary{
        val original=reviewBasis ?: return plan
        if(plan.days.size<original.days.size || original.startDate!=plan.startDate ||
            original.people!=null && original.people!=plan.people || original.budgetMinor!=null &&
            (original.budgetMinor!=plan.budgetMinor || original.currency!=plan.currency))
            throw DraftConflict(listOf("复核时请保留原日期、已排天数、人数与预算。"))
        fun keepsLimit(old:String?,updated:String?)=old==null ||
            updated!=null && !LocalTime.parse(updated).isAfter(LocalTime.parse(old))
        val distinctClocks=original.days.asSequence().flatMap{it.items.asSequence()}.filterNot{it.alternative}
            .mapNotNull{it.startTime}.groupingBy{it}.eachCount().filterValues{it==1}.keys
        for(old in original.days){
            val day=plan.days[old.dayIndex-1]
            val matches=day.items.toMutableList()
            for(stop in old.items){
                val requestedService=stop.service?.let{it.isNotBlank() && it in turn.question}==true
                // A single explicit departure may be a user constraint, even
                // when the author missed the lock. Avoid freezing every day's
                // breakfast because it happens to share the same clock.
                val requestedClock=!stop.alternative && stop.startTime?.let{at->
                    (at in distinctClocks || listOfNotNull(stop.title,stop.boarding,stop.dropoff)
                        .any{it.isNotBlank() && it in turn.question}) && turn.question.givesClock(at)
                }==true
                if(!requestedService && !requestedClock && !stop.copy(service=null).needsPreservation(old.dayIndex,turn.task))continue
                val slot=matches.indexOfFirst{i->
                    i.title==stop.title && i.type==stop.type && i.locked==stop.locked &&
                    i.alternative==stop.alternative && i.startTime==stop.startTime &&
                    i.durationMinutes==stop.durationMinutes && (i.dateShift ?: 0)==(stop.dateShift ?: 0) &&
                    (i.gate ?: 0)>=(stop.gate ?: 0) && (i.extraMinutes ?: 0)>=(stop.extraMinutes ?: 0) &&
                    keepsLimit(stop.lastEntry,i.lastEntry) && keepsLimit(stop.closingTime,i.closingTime) &&
                    (i.timezoneId ?: day.timezoneId ?: plan.timezone)==(stop.timezoneId ?: old.timezoneId ?: original.timezone) &&
                    i.arrivalTimezoneId==stop.arrivalTimezoneId && day.date==old.date &&
                    ((stop.city ?: old.city)==null || (stop.city ?: old.city)?.let{a->
                        (i.city ?: day.city)?.let{b->sameTown(a,b)}}==true) &&
                    i.service==stop.service && i.boarding==stop.boarding && i.dropoff==stop.dropoff &&
                    i.cost==stop.cost && (i.cost==null || (stop.currency ?: original.currency)==(i.currency ?: plan.currency))
                }
                if(slot<0)throw DraftConflict(listOf("D${old.dayIndex} ${stop.title.take(62)} · 保留原锁点、票面、站点、时刻及时长，必要时调整它之前的安排"))
                matches.removeAt(slot)
            }
        }
        return plan
    }
    fun retainedProposal(reason:String):String?{
        val plan=current ?: return null
        if(reviewBasis==null || pendingCut!=null)return null
        return proposal(buildJsonObject{
            put("summary",reason)
            put("plan",plan.asPlanInput())
        },null,turn.category)
    }

    /** A public result can arrive while a later day is being prepared. Save
     * its links and verified details against the latest draft immediately.
     * Keep the model's day revision unchanged, since this is local work. */
    fun acquiredDetails():PlanningSignal?{
        val prior=current ?: return null
        if(pendingCut!=null || repairBase!=null || turn.category!="对话")return null
        val amended=sources.enrich(prior,turn.task).preserveRows(turn.plan,turn.task)
        if(amended==prior)return null
        val count=amended.days.withIndex().sumOf{(d,day)->
            day.items.withIndex().count{(n,row)->row!=prior.days[d].items[n]}
        }
        if(count==0)return null
        current=amended
        return PlanningSignal(PlanningStage.DRAFT,"已为 $count 个站点补上资料和出处",
            artifactId="details",plan=amended)
    }

    private fun merged(delta:JsonObject?):JsonObject {
        val base=repairBase ?: current?.asPlanInput()
        if(delta==null)return requireNotNull(base)
        val incoming=delta["days"]?.jsonArray.orEmpty()
        val indices=incoming.map{it.jsonObject.getValue("dayIndex").jsonPrimitive.int}
        require(indices.distinct().size==indices.size)
        val prior=base?.get("days")?.jsonArray.orEmpty()
        val oldCurrency=base?.str("currency")
        if(base!=null && "currency" in delta && oldCurrency==null &&
            delta.str("currency")!=current?.currency && ("budgetMinor" in base ||
                prior.any{d->d.jsonObject.getValue("items").jsonArray.any{entry->
                    "cost" in entry.jsonObject && "currency" !in entry.jsonObject
                }}))
            throw DraftConflict(listOf("原金额未确认币种，请先保留原预算和金额，不能直接改记为另一币种。"))
        val repriced=if(oldCurrency!=null && "currency" in delta && oldCurrency!=delta.str("currency")){
            // Currency switches can never relabel a retained historic sum.
            prior.map{day->
                val rows=day.jsonObject.getValue("items").jsonArray.map{row->
                    val item=row.jsonObject
                    if("currency" !in item && "cost" in item)JsonObject(item+("currency" to JsonPrimitive(oldCurrency))) else row
                }
                JsonObject(day.jsonObject+("items" to JsonArray(rows)))
            }
        }else prior
        val all=repriced+incoming
        val byDay=all.associateBy{it.jsonObject.getValue("dayIndex").jsonPrimitive.int}.toSortedMap()
        require(byDay.keys.toList()==(1..byDay.size).toList()){"请从第一个缺少的日期顺序追加"}
        val old=if("budgetAmount" in delta || "budgetMinor" in delta)base.orEmpty()-"budgetMinor"-"budgetAmount" else base.orEmpty()
        if("currency" in delta && old["currency"]!=null && old["currency"]!=delta["currency"] &&
            ("budgetMinor" in old || "budgetAmount" in old))
            throw DraftConflict(listOf("请保留原预算币种或先确认新预算金额，不能直接替换币种。"))
        return JsonObject(old+delta+("days" to JsonArray(byDay.values.toList())))
    }

    private fun withTiming(input:JsonObject):JsonObject{
        val values=input["retime"]
        val insert=input["insert"]
        val refine=input["refine"]
        val segments=input["segments"]
        if(values==null && insert==null && refine==null && segments==null)return input
        require("plan" !in input && turn.category=="对话")
        val draft=requireNotNull(current)
        val timed=if(values==null)draft else draft.adjustTimes(values.jsonArray)
        if(insert!=null && refine!=null && refine.jsonArray.any{"fallback" in it.jsonObject})
            throw DraftConflict(listOf("请先插入站点，依据更新后的站序与实际时段再安排备线"))
        if(segments!=null && (insert!=null || "throughDay" in input ||
                refine?.jsonArray?.any{"fallback" in it.jsonObject}==true))
            throw DraftConflict(listOf("请先换线并核对新站序，再按需要插入地点、试算备线或调整天数"))
        val amended=if(refine==null)timed else timed.refineStations(refine.jsonArray,turn)
        val revised=amended.asPlanInput()
        val content=when{
            insert!=null->revised.withInsertions(insert.jsonArray)
            segments!=null->{
                val other=(refine?.jsonArray.orEmpty()+values?.jsonArray.orEmpty()).map{it.jsonObject}
                revised.withSegments(amended,segments.jsonArray,turn,other)
            }
            else->revised
        }
        return JsonObject((input-"retime"-"insert"-"refine"-"segments")+("plan" to content))
    }

    fun publish(input:JsonObject):PlanningSignal {
        val args=withTiming(input)
        require(args.isNotEmpty() && args.keys.all{it=="plan" || it=="route"})
        val nextRoute=args["route"]?.jsonArray?.map{
            require(it.jsonPrimitive.isString)
            it.jsonPrimitive.content.trim().also {label->
                require(label.length in 1..64 && safeText(label) && !label.contains('\n') && "@@" !in label)
            }
        }?.also{require(it.isNotEmpty())}
        val plan=args["plan"]?.let{
            val content=merged(it.jsonObject)
            candidate=content
            requireNotNull(turn.copy(plan=null).interpret("已排好部分日期\n@@PLAN\n$content",null).plan)
                .also{p->require(p.days.all{day->day.items.isNotEmpty()})}
                .let{sources.enrich(it,turn.task)}.keepVerifiedSteps(current)
                .preserveRows(turn.plan,turn.task).let(::checkReview)
        }
        require(plan!=null || nextRoute!=null)
        require(plan!=null && plan!=current || nextRoute!=null && nextRoute!=route){"草案没有变化"}
        if(nextRoute!=null)route=nextRoute
        val prior=current
        if(plan!=null){current=plan;repairBase=null;revision++}
        val days=plan?.days?.size
        val changedDays=if(plan==null || prior==null || reviewBasis==null)emptyList() else
            plan.days.filter{it!=prior.days.getOrNull(it.dayIndex-1)}.map{"第 ${it.dayIndex} 天"}
        val linked=plan?.days?.sumOf{d->d.items.count{it.evidence.isNotEmpty()}} ?: 0
        return PlanningSignal(
            PlanningStage.DRAFT,
            if(plan==null)"候选路线  "+route.joinToString(" → ").take(220)
            else if(changedDays.isNotEmpty())"已更新"+changedDays.joinToString("、")+"，可查看调整后的安排"
            else "已排好 $days 天，共 ${plan.days.sumOf{it.items.size}} 段，可先查看"+
                if(linked>0)"。$linked 个站点已附出处" else "",
            completed=days,artifactId=if(plan==null)"route" else "draft",plan=plan,route=nextRoute
        )
    }

    /** A complete multi-day call may fail only on a later day. Validate
     * contiguous append-only prefixes through exactly the same boundary as
     * a normal partial. Existing days, revisions and rejected raw rows never
     * enter a checkpoint through this fallback. Searching by halves avoids
     * a full reparse of all preceding days for every new date. */
    fun keepValidPrefix(args:JsonObject):PlanningSignal?{
        if(turn.category!="对话")return null
        val delta=args["plan"] as? JsonObject ?: return null
        val incoming=delta["days"] as? JsonArray ?: return null
        if(incoming.size<2)return null
        val size=current?.days?.size ?: 0
        val numbered=incoming.map{day->
            val i=((day as? JsonObject)?.get("dayIndex") as? JsonPrimitive)?.intOrNull ?: return null
            if(i<=size)return null
            i to day
        }.sortedBy{it.first}
        if(numbered.distinctBy{it.first}.size!=numbered.size)return null
        val limit=numbered.indices.firstOrNull{numbered[it].first!=size+1+it} ?: (numbered.size-1)
        var low=1
        var high=limit
        var accepted:PlanningSignal?=null
        while(low<=high){
            val count=low+(high-low)/2
            val rows=JsonArray(numbered.take(count).map{it.second})
            val subset=JsonObject(delta+("days" to rows))
            val test=DraftAssembly(turn.copy(plan=current),sources)
            val signal=try{test.publish(buildJsonObject{put("plan",subset)})}
                catch(e:CancellationException){throw e}
                catch(_:Exception){null}
            if(signal==null)high=count-1 else {
                accepted=signal
                low=count+1
            }
        }
        val valid=accepted ?: return null
        val retained=valid.plan ?: return null
        if(size>0 && retained.days.take(size)!=current?.days)return null
        current=retained
        revision++
        return valid.copy(message="已保留前 ${retained.days.size} 天，正在核对后续安排",retryable=true)
    }

    fun holdForReview(verified:StructuredItinerary):PlanningSignal?{
        val updated=verified.keepVerifiedSteps(current)
        if(updated==current)return null
        current=updated
        revision++
        repairBase=null
        return PlanningSignal(PlanningStage.DRAFT,"已排好 ${updated.days.size} 天，正在复核衔接",
            completed=updated.days.size,artifactId="draft",plan=updated)
    }

    fun final(input:JsonObject):String {
        pendingCut=null
        val args=withTiming(input)
        require(args.keys.all{it in setOf("summary","plan","throughDay","requestQuote")})
        val full=merged(args["plan"]?.jsonObject)
        val rows=full.getValue("days").jsonArray
        val cut=turn.cutFor(args,rows.size)
        val content=if(cut==null)full else JsonObject(full+("days" to JsonArray(rows.take(cut.after))))
        // Never put a reduced prefix in the in-memory repair base. A later
        // summary-only retry must use the complete earlier draft by default.
        if(cut!=null){
            require(!args.str("summary").isNullOrBlank())
            pendingCut=cut
            candidate=full
            return proposal(JsonObject((args-"throughDay"-"requestQuote")+("plan" to content)),null,turn.category)
        }
        candidate=content
        return proposal(JsonObject(args+("plan" to content)),null,turn.category)
    }
}

/** Only ordinary, reversible, validated changes can be applied automatically.
 * The model interprets the request; a local gate checks the allowed effects.
 * A missing approach to a hard stop is never treated as a zero-minute trip. */
internal fun Exchange.reversibleChanges(book:Book,scope:Set<String>?=null):List<Delta>? {
    if(!applyRequested || category!="对话" || patch.isEmpty() || question.previewOnly() || uncertainDelay(book) ||
        task?.fromDay!=null || !task?.outsideIds.isNullOrEmpty() ||
        base!=book.versionTag() || question.trimEnd().endsWith('?') || question.trimEnd().endsWith('？'))return null
    val safeFields=setOf("startLocalTime","durationMinutes","editedSteps","sortOrder")
    if(patch.any{op->
            val old=book.stop(op.id)
            old==null || old.protected() || old.actualCostMinor!=null || op.kind!="stop" || op.delete ||
                old.dayId==null || op.set.isEmpty() || op.set.any{(k,v)->k !in safeFields || v.isBlank()} ||
                (focusDay!=null && old.dayId!=focusDay) || (target!=null && op.id!=target)
        })return null
    val changes=runCatching{book.propose(patch,true,question,scope)}.getOrNull() ?: return null
    if(runCatching{book.requirePlannerSafe(changes)}.isFailure)return null
    val revised=book.withChanges(changes)
    if((revised.issues()-book.issues().toSet()).isNotEmpty())return null
    val changed=changes.map{it.id}.toSet()
    val prior=book.route.filter{it.status!=ItemStatus.SKIPPED}
    val predecessors=prior.zipWithNext().associate{(a,b)->b.id to a.id}
    val routes=revised.route.filter{it.status!=ItemStatus.SKIPPED}
    for((from,to) in routes.zipWithNext()){
        if(from.id !in changed && to.id !in changed)continue
        val scheduled=to.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)
        if(to.protected() || to.actualCostMinor!=null || scheduled){
            if(to.approach==null || scheduled && to.gate==null)return null
            val slack=revised.connectionView(from,to).slack ?: return null
            if(slack<0L)return null
        }
        // A newly adjacent pair cannot inherit the old road time.
        if(predecessors[to.id]!=from.id)return null
    }
    return changes
}
