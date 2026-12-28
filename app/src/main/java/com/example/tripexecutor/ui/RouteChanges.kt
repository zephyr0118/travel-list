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

internal data class ReviewedRoad(val affected:ChangedConnection,val mode:String,val reply:RouteResult,
    val revision:LegRevision,val startTown:String?,val endTown:String?,
    val via:String="",val accessVersion:Long=ChosenAccess.changes.value){
    fun stillValid(vm:MainViewModel):Boolean=
        accessVersion==ChosenAccess.changes.value &&
        revision.start==PublicData.choiceRevision(vm.context,affected.from,startTown) &&
        revision.end==PublicData.choiceRevision(vm.context,affected.to,endTown)

    fun description():String{
        val gap=affected.gap
        val room=gap?.minus(affected.to.requiredTravel(reply.durationMinutes))
        return listOfNotNull("$mode · 约 "+reply.durationMinutes+" 分钟",
            if(room==null)"时间待定" else if(room<0)"缺 "+(-room)+" 分钟" else "余 $room 分钟",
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
        require(leg in scope && leg.needsCheck && !leg.indoor && leg.planned==null)
        require(leg.to.status==ItemStatus.PLANNED && (!ai || !leg.to.cloudLocked()))
        require(road.mode in setOf("步行","骑行","驾车") && result.usableRoad())
        val source=leg.to.sourceType.orEmpty().substringBefore("｜抵达")+"｜抵达"+road.mode+
            " "+result.source+" · "+result.distanceMeters+" 米，约 "+result.durationMinutes+" 分钟"+
            (if(road.via.isBlank())"" else "（"+road.via+"）")
        Op("stop",leg.to.id,mapOf("sourceType" to source,"approach" to result.durationMinutes.toString()))
    }
    val merged=changes.associateBy{it.id}.toMutableMap()
    for(delta in next.propose(edits,false)){
        merged[delta.id]=merged[delta.id]?.copy(after=delta.after) ?: delta
    }
    val all=merged.values.toList()
    if(ai)book.requirePlannerSafe(all)
    return copy(changes=all,grouped=true,
        note=listOf(note,"已补入 "+checked.size+" 段路程，核对后再保存。").filter{it.isNotBlank()}.joinToString("\n"))
}

private suspend fun ChangedConnection.checkRoad(vm:MainViewModel,book:Book,remote:Boolean):ReviewedRoad?{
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
    return ReviewedRoad(this,key.mode,result,LegRevision(start,end),startTown,endTown,resolved.via,version)
}

// Nothing is requested until the traveller explicitly checks these gaps.
@Composable internal fun RouteChanges(vm:MainViewModel,review:Review,revised:Book,all:Boolean){
    val rows=remember(review,revised){review.book.connectionChanges(revised)}
    if(rows.isEmpty())return
    key(review,revised){
        val pending=rows.filter{it.needsCheck}
        val canReadOnline=vm.context.autoRoutesEnabled() && !vm.cloud.privateMode &&
            !vm.cloud.options.localOnly && vm.cloud.reviewJob?.sensitive!=true
        val gaps=pending.filter{it.cause==ConnectionCause.ENDPOINT && it.planned==null && !it.indoor &&
            it.to.preferredMode()!="打车" && it.to.arrivalRoad()!=null && (!review.ai || !it.to.cloudLocked())}
        val scope=rememberCoroutineScope()
        var expanded by rememberSaveable{mutableStateOf(false)}
        var checked by remember{mutableStateOf<List<ReviewedRoad>?>(null)}
        var running by remember{mutableStateOf(false)}
        val title=if(expanded)"收起接驳变化" else rows.size.toString()+" 段接驳有变化"+
            if(pending.isNotEmpty())"，"+pending.size+" 段待核" else ""
        Column(Modifier.fillMaxWidth().testTag("changes:legs")){
            Action(title,if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore){expanded=!expanded}
            if(!expanded)return@Column
            for(leg in rows){
                Caption(leg.from.title+" → "+leg.to.title,Ink)
                val known=checked?.firstOrNull{it.affected==leg}
                Caption(known?.description() ?: leg.reviewText,if(known!=null)Blue else if(leg.needsCheck)C.error else Sub)
                Gap(6)
            }
            if(!all || review.readOnly || gaps.isEmpty())return@Column
            val replies=checked
            when{
                running->Caption("正在核对发生变化的路段…")
                replies==null->{
                    val count=minOf(gaps.size,2)
                    Caption(if(canReadOnline)"先用缓存和离线路网。已开启自动路线时，只向路由服务发送公开地点的坐标。"
                        else "只读取缓存和离线路网。未确认的出入口或班次请在地图里核对。")
                    Action("核对"+(if(gaps.size>count)"前" else "")+" $count 段路程",JourneyIcons.route,enabled=!vm.saving){
                        if(!running){
                            running=true
                            scope.launch{
                                try{
                                    val results=mutableListOf<ReviewedRoad>()
                                    for(leg in gaps.take(count)){
                                        if(vm.review!==review || vm.saving)return@launch
                                        val grant=canReadOnline && vm.context.autoRoutesEnabled() &&
                                            !vm.cloud.privateMode && !vm.cloud.options.localOnly
                                        val result=try{withContext(Dispatchers.IO){leg.checkRoad(vm,revised,grant)}}
                                            catch(e:CancellationException){throw e}
                                            catch(_:Exception){null}
                                        if(result!=null)results.add(result)
                                    }
                                    if(vm.review===review && !vm.saving)checked=results
                                }finally{running=false}
                            }
                        }
                    }
                }
                replies.isEmpty()->Caption("没有可核实的路程。保存后，请在站间交通中确认位置和方式。")
                else->Action("把已查路程加入预览",Icons.Rounded.Check,enabled=!vm.saving){
                    vm.runAction{
                        if(vm.review===review && !vm.saving){
                            if(!replies.all{it.stillValid(vm)}){
                                checked=null
                                error("地点已变，请重新核对路程")
                            }
                            vm.review=review.withRoads(replies)
                        }
                    }
                }
            }
        }
    }
}
