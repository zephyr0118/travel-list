package com.example.tripexecutor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject

internal data class ReviewedRoad(val affected:ChangedConnection,val mode:String,val reply:RouteResult,
    val revision:LegRevision,val startTown:String?,val endTown:String?,
    val via:String="",val accessVersion:Long=ChosenAccess.changes.value,
    val cloud:CloudApproach?=null,val packet:JsonObject?=null){
    fun stillValid(vm:MainViewModel):Boolean=
        accessVersion==ChosenAccess.changes.value &&
        cloud?.proof?.expired(System.currentTimeMillis())!=true &&
        revision.start==PublicData.choiceRevision(vm.context,affected.from,startTown) &&
        revision.end==PublicData.choiceRevision(vm.context,affected.to,endTown)

    fun description():String{
        val gap=affected.gap
        val room=gap?.minus(affected.to.requiredTravel(reply.durationMinutes))
        return listOfNotNull(mode.legName(cloud?.proof)+" · 约 "+reply.durationMinutes+" 分钟",
            if(mode=="打车")if(cloud?.proof?.carTime!=false)"按驾车估算，不含等车" else "不含等车" else null,
            if(cloud?.frontage?.isNotEmpty()==true){
                if(room!=null && room<0)"仅临街段就缺 "+(-room)+" 分钟，进出另计" else STREET_ONLY_NOTICE
            }else if(mode=="打车" && (affected.to.extraMinutes ?: 0)==0)"请预留等车时间"
            else if(affected.to.departureAnchor() && affected.to.gate==null)"进站预留待核"
            else if(room==null)"时间待定" else if(room<0)"缺 "+(-room)+" 分钟" else "余 $room 分钟",
            via.takeIf{it.isNotBlank()},reply.source).joinToString(" · ")
    }
}

/** Each observation is bound to both immutable visits. A second preview,
 * back press or a personal map correction must never apply the old result. */
internal fun Review.withRoads(checked:List<ReviewedRoad>):Review{
    require(checked.isNotEmpty() && !readOnly && checked.map{it.affected.to.id}.distinct().size==checked.size)
    val next=book.withChanges(changes)
    val scope=book.connectionChanges(next).toSet()
    val edits=checked.map{road->
        val leg=road.affected
        val result=road.reply
        require(leg in scope && leg.needsRoute())
        require(leg.to.status==ItemStatus.PLANNED && (!ai || !leg.to.cloudLocked()))
        if(road.cloud!=null){
            val proof=requireNotNull(road.cloud.proof)
            require(proof.anchor==leg.to.stationSources()?.incomingReceipt &&
                matchesVisits(leg.from,leg.to,road.cloud.prior,road.cloud.next,proof.anchor) &&
                proof.seconds in 1..864000 && (proof.seconds+59)/60==result.durationMinutes &&
                road.mode==road.cloud.key.mode && road.cloud.line==result && result.distanceMeters>0 &&
                result.checkedAt in 1..System.currentTimeMillis() && !proof.expired(System.currentTimeMillis()))
            if(road.mode in setOf("公交","驾车","打车"))require(proof.departure!=null &&
                proof.departure.toEpochSecond()==next.departureSeconds(leg.from))
        }else require(road.mode in setOf("步行","骑行","驾车","打车") && result.usableRoad())
        val source=leg.to.sourceType.orEmpty().substringBefore("｜抵达")+"｜抵达"+road.mode+
            " "+result.source+" · "+result.distanceMeters+" 米，约 "+result.durationMinutes+" 分钟"+
            (if(road.mode=="打车")if(road.cloud?.proof?.carTime!=false)"（按驾车估算，不含等车）" else "（不含等车）" else "")+
            (if(road.via.isBlank())"" else "（"+road.via+"）")
        Op("stop",leg.to.id,mapOf("sourceType" to source,"approach" to result.durationMinutes.toString()))
    }
    val merged=changes.associateBy{it.id}.toMutableMap()
    for(delta in next.propose(edits,false)){
        val road=checked.firstOrNull{it.affected.to.id==delta.id}
        val proof=road?.cloud?.proof
        val after=if(road!=null && proof!=null){
            val row=requireNotNull(delta.after).entity<ItemEntity>()
            val sources=requireNotNull(row.stationSources())
            val origin=requireNotNull(road.affected.from.stationSources()?.cloudVisit)
            val clock=ConnectionClock(road.mode,origin,proof.departure?.toEpochSecond(),proof.seconds,
                road.reply.checkedAt,proof.validUntil,road.reply.distanceMeters,
                streetOnly=road.cloud.frontage.isNotEmpty())
            require(clock.valid())
            row.copy(travelEvidence=sources.copy(connectionClock=clock).stored()).row()
        }else delta.after
        merged[delta.id]=(merged[delta.id] ?: delta).copy(after=after)
    }
    val all=merged.values.toList()
    if(ai)book.requirePlannerSafe(all)
    return copy(changes=all,grouped=true,
        routePackets=routePackets+checked.mapNotNull{r->r.packet?.let{r.affected.to.id to it}}.toMap(),
        note=listOf(note,"已补入 "+checked.size+" 段路程，核对后再保存。").filter{it.isNotBlank()}.joinToString("\n"))
}

private suspend fun ChangedConnection.checkRoad(vm:MainViewModel,book:Book,remote:Boolean):ReviewedRoad?{
    val ctx=vm.context
    val day=book.day(to.dayId) ?: return null
    val startTown=from.mapCity() ?: from.city ?: day.primaryCity
    val endTown=to.mapCity() ?: to.city ?: day.primaryCity
    val start=PublicData.choiceRevision(ctx,from,startTown)
    val end=PublicData.choiceRevision(ctx,to,endTown)
    val version=ChosenAccess.changes.value
    val segment=vm.cloud.resources.segment(book,from,to)
    if(segment!=null){
        val view=segment.view
        val mode=when(val requested=to.preferredMode() ?: view.link.mode){
            "公交","地铁","公共交通","巴士"->"公交"
            "打车","驾车","步行","骑行"->requested
            else->return null
        }
        if(!view.link.allows(mode) || mode in setOf("打车","驾车","公交") && view.window.at==null)return null
        val a=view.link.prior.point
        val z=view.link.next.point
        fun chosen(leaving:Boolean)=ChosenAccess.key(from,to,leaving,if(leaving)a else z,if(leaving)z else a,
            if(leaving)startTown else endTown)?.let{ChosenAccess.stored(ctx,it)}!=null
        if(chosen(true) || chosen(false) || PublicData.choice(ctx,from,startTown)!=null ||
            PublicData.choice(ctx,to,endTown)!=null)return null
        val now=System.currentTimeMillis()
        val saved=SegmentChoices(view.known,now).measured(mode)?.takeIf{
            it.proof?.expired(now)==false && it.line.checkedAt<=now}
        var packet:JsonObject?=null
        val selected=saved ?: run{
            if(!remote || segment.job.sensitive || !vm.cloud.resources.canCompare(segment))return null
            val result=vm.cloud.resources.previewSegment(segment,mode,SegmentChoices(view.known,now).expired(mode))
            packet=result
            view.link.decode(segment.job,result,mode,view.window) ?: return null
        }
        val proof=selected.proof ?: return null
        if(proof.expired(System.currentTimeMillis()) || selected.line.checkedAt>System.currentTimeMillis() ||
            version!=ChosenAccess.changes.value)return null
        return ReviewedRoad(this,mode,selected.line,LegRevision(start,end),startTown,endTown,
            proof.short.take(80),version,selected,packet)
    }
    return withContext(Dispatchers.IO){checkLocalRoad(vm,book,remote)}
}

private suspend fun ChangedConnection.checkLocalRoad(vm:MainViewModel,book:Book,remote:Boolean):ReviewedRoad?{
    val ctx=vm.context
    val day=book.day(to.dayId) ?: return null
    val startTown=from.mapCity() ?: from.city ?: day.primaryCity
    val endTown=to.mapCity() ?: to.city ?: day.primaryCity
    val start=PublicData.choiceRevision(ctx,from,startTown)
    val end=PublicData.choiceRevision(ctx,to,endTown)
    if(from.unconfirmedCloudPlace() || to.unconfirmedCloudPlace() || from.cloudApproximateAnchor() ||
        to.cloudApproximateAnchor() || from.datum=="示意" || to.datum=="示意" || to.arrivalRoad()==null)return null
    val sheets=legSheets(ctx,from,to,startTown,endTown,day.primaryCity)
    val version=ChosenAccess.changes.value
    val resolved=accessRoad(ctx,from,to,startTown,endTown,day.primaryCity,sheets) ?: return null
    val key=resolved.key
    val share=remote && resolved.start?.automatic!=false && resolved.end?.automatic!=false &&
        from.canShareRoadPoint(ctx,startTown,start) && to.canShareRoadPoint(ctx,endTown,end)
    val result=vm.openAtlas.suggest(key,publicPair=share,allowRemote=share) ?: return null
    if(!result.usableRoad() || version!=ChosenAccess.changes.value || start!=PublicData.choiceRevision(ctx,from,startTown) ||
        end!=PublicData.choiceRevision(ctx,to,endTown))return null
    return ReviewedRoad(this,if(to.preferredMode()=="打车" && key.mode=="驾车")"打车" else key.mode,result,LegRevision(start,end),startTown,endTown,resolved.via,version)
}

/** One queue per candidate, owned by the view model. Scrolling, rotation
 * and returning from details cannot start a second set of requests. */
internal class ReviewRoads(private val vm:MainViewModel,private val scope:CoroutineScope) {
    private var work:Job?=null
    var checked by mutableStateOf<List<ReviewedRoad>?>(null)
        private set
    var progress by mutableIntStateOf(0)
        private set
    var running by mutableStateOf(false)
        private set
    fun allowed()=vm.context.autoRoutesEnabled() && vm.context.publicInfoEnabled() &&
        !vm.cloud.privateMode && !vm.cloud.options.localOnly && vm.cloud.reviewJob?.sensitive!=true

    fun replace(review:Review?){
        work?.cancel()
        work=null
        checked=null
        progress=0
        running=false
        if(review!=null && !review.readOnly && review.routePackets.isEmpty() && allowed())start(review,true)
    }

    fun start(review:Review,automatic:Boolean=false){
        if(review!==vm.review || running || review.readOnly)return
        val online=allowed()
        if(automatic && !online)return
        running=true
        progress=0
        checked=null
        work=scope.launch{
            try{
                yield()
                val (revised,queue)=withContext(Dispatchers.Default){
                    val revised=review.book.withChanges(review.changes)
                    revised to review.book.connectionChanges(revised).routeQueue()
                }
                val results=mutableListOf<ReviewedRoad>()
                fun valid()=vm.review===review && !vm.saving && vm.chosen.value==review.book.trip.id &&
                    (!online || allowed())
                for(leg in queue){
                    ensureActive()
                    if(!valid())return@launch
                    val result=try{leg.checkRoad(vm,revised,online)}
                        catch(e:CancellationException){throw e}
                        catch(_:Exception){null}
                    ensureActive()
                    if(!valid())return@launch
                    if(result!=null && result.stillValid(vm))results.add(result)
                    progress++
                    checked=results.toList()
                    yield()
                }
                if(valid())checked=results
            }catch(e:CancellationException){throw e}
            catch(_:Exception){if(vm.review===review)checked=emptyList()}
            finally{if(vm.review===review)running=false}
        }
    }
}

/** One read-only view of the current candidate and its separately checked
 * options. Never merge results from a different selection or imply that
 * a suggested route already contributes minutes to the schedule. */
internal class RoadPreview(val rows:List<ChangedConnection>,checked:List<ReviewedRoad>?,val added:Set<String>){
    val queue=rows.routeQueue()
    val replies=checked?.filter{it.affected in queue && it.affected.to.id !in added}
        ?.distinctBy{it.affected.to.id}
    private val known=replies.orEmpty().associateBy{it.affected.to.id}
    fun suggestion(leg:ChangedConnection)=known[leg.to.id]?.takeIf{it.affected==leg}
    fun pending(leg:ChangedConnection)=leg.needsCheck && suggestion(leg)==null
    val pendingCount=rows.count(::pending)
    val proposedCount=rows.count{it.to.id in added && !it.needsCheck}
    val summary:String get()=listOfNotNull(
        if(known.isEmpty() && proposedCount==0)rows.size.toString()+" 段接驳有变化" else null,
        if(proposedCount>0)proposedCount.toString()+" 段已加入预览" else null,
        if(known.isNotEmpty())known.size.toString()+" 段已核未采纳" else null,
        if(pendingCount>0)pendingCount.toString()+" 段待核" else null
    ).joinToString(" · ")

    fun ticketDetail(book:Book,train:ItemEntity,now:java.time.Instant):String{
        val before=book.departureFor(train)
        val arrival=rows.firstOrNull{it.to.id==train.id}
        val option=arrival?.let(::suggestion)
        val advice=before?.let{book.departureAdvice(it,now,throughTicket=true)}?.takeIf{it.target.id==train.id}
        val history=book.historicalTicket(train,now)
        val approach=when{
            option!=null->option.mode+"约 "+option.reply.durationMinutes+" 分钟，已核未采纳"+
                (if(option.cloud?.frontage?.isNotEmpty()==true)"，$STREET_ONLY_NOTICE" else "")+
                (if(train.gate==null)"，进站预留待核" else "")
            arrival?.needsCheck==true->arrival.reviewText
            history!=null->history.original+"（历史，待重核）"
            before==null->"请确认从哪里出发"
            advice?.latest==null->advice?.reason ?: "出发时间或接驳待核实"
            else->(if(before.handlesBags())"取行李后" else "从"+before.title)+
                "最晚 "+advice.clock(advice.latest.toLocalDate())+" 动身"+
                when{
                    train.id in added->"（预览未保存）"
                    advice.measured->"（按已核路线）"
                    else->"（按计划估算）"
                }
        }
        val earlier=rows.filter{it.to.dayId==train.dayId && it.to.sortOrder<train.sortOrder && it.to.id!=train.id}
        val gaps=earlier.count(::pending)
        val options=earlier.count{suggestion(it)!=null}
        val risk=earlier.count{it.net!=null && it.net<0 && !it.needsCheck}
        val streets=earlier.count{it.streetOnly && !it.needsCheck && (it.net ?: 0)>=0}
        val outstanding=listOfNotNull(
            if(gaps>0)"$gaps 段待核" else null,
            if(options>0)"$options 段已核未采纳" else null,
            if(streets>0)"$streets 段只核到临街侧" else null,
            if(risk>0)"$risk 段时间不足" else null
        )
        return "到站段 · "+approach+if(outstanding.isEmpty())"" else
            "\n前序 "+outstanding.joinToString("、")+"，暂不能确认赶车余量"
    }
}

@Composable internal fun RouteChanges(vm:MainViewModel,review:Review,revised:Book,all:Boolean,preview:RoadPreview){
    val rows=preview.rows
    if(rows.isEmpty())return
    key(review,revised){
        val queue=preview.queue
        val state=vm.reviewRoads
        val replies=preview.replies
        val writable=replies.orEmpty().filter{!review.ai || !it.affected.to.cloudLocked()}
        var expanded by rememberSaveable{mutableStateOf(false)}
        val title=when{
            expanded->"收起接驳变化"
            all && state.running->"正在核对接驳 · "+state.progress+" / "+queue.size
            preview.pendingCount==rows.size->rows.size.toString()+" 段接驳有变化 · 查看详情"
            else->preview.summary
        }
        Column(Modifier.fillMaxWidth().testTag("changes:legs")){
            Action(title,if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore){expanded=!expanded}
            if(!expanded)return@Column
            for(leg in rows.sortedWith(compareBy<ChangedConnection>{!it.to.departureAnchor()}.thenBy{it.routePriority()})){
                val group=when{
                    leg.to.departureAnchor()->"到站段 · "
                    revised.on(leg.to.dayId).any{it.departureAnchor() && it.sortOrder>leg.to.sortOrder}->"前序 · "
                    else->""
                }
                Caption(group+leg.from.title+" → "+leg.to.title,Ink)
                val known=preview.suggestion(leg)
                val line=when{
                    known!=null->"已核未采纳 · "+known.description()
                    leg.to.id in preview.added && !leg.needsCheck->"已加入预览 · "+leg.reviewText
                    leg.needsCheck && !leg.to.departureAnchor()->{
                        val mode=leg.to.preferredMode() ?: vm.cloud.resources.segment(revised,leg.from,leg.to)?.view?.link?.mode
                        when(mode){
                            "步行"->"步行路程待核，请确认实际出入口"
                            "骑行"->"骑行路线待核，请确认出入口和停车点"
                            "公交","地铁","公共交通"->"出发时段有变，请核对班次和换乘"
                            "驾车","打车"->"请按新时段核对路况和上下车点"
                            else->"接驳待核，请确认出入口和路程"
                        }
                    }
                    else->leg.reviewText
                }
                Caption(line,if(known!=null)Blue else if(leg.needsCheck)C.error else Sub)
                Gap(6)
            }
            if(!all || review.readOnly || queue.isEmpty() || state.running)return@Column
            if(replies==null){
                Caption(if(state.allowed())"优先核对车票和紧张衔接，先用已保存的路线。"
                    else "只读取缓存和离线路网。未确认的出入口或班次请在地图里核对。")
                Action("按紧迫程度核对 "+queue.size+" 段",JourneyIcons.route,enabled=!vm.saving){state.start(review)}
            }else{
                if(replies.isEmpty())Caption("暂无可核实的路程，请在站间交通中确认位置和方式。")
                if(writable.size<replies.size)Caption("受保护站点的交通只供对照，请手动确认。")
                if(writable.isNotEmpty())Action("加入预览 · "+writable.size+" 段",Icons.Rounded.Check,enabled=!vm.saving){
                    vm.runAction{
                        if(vm.review===review && !vm.saving){
                            if(!writable.all{it.stillValid(vm) && (it.packet==null || state.allowed())}){
                                state.start(review)
                                error("位置、时效或授权有变，正在重新核对")
                            }
                            vm.review=review.withRoads(writable)
                        }
                    }
                }
            }
        }
    }
}
