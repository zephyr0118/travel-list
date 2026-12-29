package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.*
import java.time.*
import java.io.File

internal fun Book.moneyChanges(revised:Book):List<String>{
    fun totals(book:Book)=book.route.asSequence().filter{it.status!=ItemStatus.SKIPPED}
        .groupingBy{it.currency ?: book.trip.baseCurrency}
        .fold(0L){total,item->total+(item.actualCostMinor ?: item.expectedCostMinor ?: 0L)}
    val before=totals(this)
    val after=totals(revised)
    return (before.keys+after.keys).mapNotNull{unit->
        val change=(after[unit] ?: 0L)-(before[unit] ?: 0L)
        if(change==0L)null else (if(change>0)"+" else "")+moneyAmount(change,unit)+" "+unit
    }
}

internal fun Book.transferChange(revised:Book,change:Delta):String?{
    if(!change.clearsLeg())return null
    val original=stop(change.id) ?: return null
    val updated=revised.stop(change.id) ?: return null
    if(updated.status==ItemStatus.SKIPPED)return "此站已跳过，原接驳不再适用。恢复时请核对前一站和路程。"
    if(updated.dayId==null)return "移到待安排后，原站间接驳不再适用。重新排入时请核对路程。"
    fun Book.prior(row:ItemEntity)=on(row.dayId).takeWhile{it.id!=row.id}
        .lastOrNull{it.needsPin() && it.status!=ItemStatus.SKIPPED}
    val next=revised.prior(updated)
    val old=prior(original)
    val time=original.approach?.let{"原估算 "+it+" 分钟"} ?: "原接驳"
    return when{
        next==null->"已是当天首站，"+time+"不再适用。请预留从住处出发的时间。"
        next.id==old?.id && original.timeSensitiveLeg() && original.sameEndpoint(updated) &&
            old!=null && next.sameEndpoint(old) && !sameDeparture(old,revised,next)->
            "出发时刻有变化，"+time+"不再适用。请核对班次和路况。"
        next.id!=old?.id->"现在从「"+next.title+"」出发，"+time+"不再适用。新路程待核对，请预留交通时间。"
        else->"起点或终点有变化，"+time+"不再适用。新路程待核对，请预留交通时间。"
    }
}

@Composable fun Diff(vm:MainViewModel) {
    val r=vm.review ?: return
    val selectionSaver=remember(r){
        listSaver<SnapshotStateList<String>,String>(
            save={it.toList()},restore={restored->
                val present=r.changes.map{it.id}.toSet()
                restored.filter{it in present}.toMutableStateList()
            }
        )
    }
    val selected=rememberSaveable(r,saver=selectionSaver){r.changes.map{it.id}.toMutableStateList()}
    val chosen=remember(r,selected.toList()){r.changes.filter{it.id in selected}}
    val revised=remember(r,chosen){r.book.withChanges(chosen)}
    val issues=remember(r,revised){revised.issues()-r.book.issues().toSet()}
    val overview=remember(r,chosen,vm.cloud.reviewJob?.key){
        if(r.ai && vm.cloud.reviewJob!=null)r.book.reviewGroups(chosen) else emptyList()
    }
    val protection=remember(r,chosen){
        if(!r.ai || chosen.isEmpty())null else
            try{r.book.requirePlannerSafe(chosen);null}
            catch(e:IllegalArgumentException){e.message?.takeIf(::safeText) ?: "这组改动涉及受保护的安排"}
            catch(_:IllegalStateException){"这组改动涉及受保护的安排"}
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("cloud:diff"),
            contentPadding=PaddingValues(horizontal=20.dp,vertical=14.dp),
            verticalArrangement=Arrangement.spacedBy(13.dp)) {
            item {
                if(r.changes.size>1){
                    Head(if(r.coupled)"核对关联调整" else "选择想保留的改动",22)
                    Gap(5)
                }
                if(overview.isNotEmpty()){
                    Gap(10)
                    AiFrame(Modifier.testTag("cloud:review-groups")){
                        overview.forEachIndexed{index,(kind,names)->
                            if(index>0)Gap(11)
                            Row(Modifier.fillMaxWidth()){
                                Box(Modifier.weight(.34f)){Caption(kind,if(kind=="删除")C.error else muted)}
                                Space(10)
                                Box(Modifier.weight(.66f)){Caption(names,coal)}
                            }
                        }
                    }
                    Gap(13)
                }
                val reminders=r.note.lineSequence().filter{it.isNotBlank() && it !in issues && it!=protection}
                    .distinct().joinToString("\n")
                if(reminders.isNotBlank())Caption(reminders,Ink)
                if(r.ai && r.changes.any{it.movesToPool() || it.preservesOriginal()})Caption("待安排保留照片和备注。关联调整可一起撤销。")
                else if(r.changes.size>1)Caption(if(r.coupled)"一起采纳 · 可整组撤销" else "取消勾选即可保留原安排")
                val all=chosen.size==r.changes.size
                val legs=remember(r.book,revised){r.book.connectionChanges(revised)}
                val options=vm.reviewRoads.checked?.takeIf{all}?.filter{
                    it.affected in legs && (it.packet==null || vm.reviewRoads.allowed()) && it.stillValid(vm)
                }
                val connections=RoadPreview(legs,options,r.routePackets.keys.intersect(selected.toSet()))
                val affected=chosen.mapNotNull{r.book.stop(it.id)?.dayId}.distinct()
                val earliest=chosen.mapNotNull{r.book.stop(it.id)?.sortOrder}.minOrNull() ?: 0
                val train=if(affected.size==1)revised.on(affected.first()).firstOrNull{
                    it.departureAnchor() && it.sortOrder>=earliest && it.status==ItemStatus.PLANNED &&
                        (it.id !in selected || r.book.stop(it.id)?.let{old->
                            old.dayId==it.dayId && old.startLocalTime==it.startLocalTime && old.service==it.service &&
                                old.title==it.title && old.purchased==it.purchased && old.fixedLevel==it.fixedLevel
                        }==true)
                } else null
                if(train!=null) {
                    val timed=vm.cloud.resources.timed(revised,train.dayId)
                    val detail=connections.ticketDetail(timed,train,vm.journeyClock.instant())
                    Gap(6)
                    Band(Icons.Rounded.Lock,"保留 "+train.startLocalTime.orEmpty()+" "+(train.service ?: train.title),detail)
                }
                RouteChanges(vm,r,revised,all,connections)
                issues.forEach { Caption(it,C.error) }
                if(protection!=null)Caption(protection,C.error)
                if(issues.isNotEmpty() && r.ai && protection==null && !r.readOnly){
                    Action("按路程顺延未锁定站",Icons.Rounded.Schedule){
                        vm.runAction{
                            val changes=r.book.repair(chosen)
                            vm.review=r.copy(changes=changes,note="本机已顺延有冲突的后续时段，未改锁定项。请核对以下变化。")
                        }
                    }
                }
                val money=remember(r.book,revised){r.book.moneyChanges(revised)}
                fun Book.activeMinutes()=route.sumOf{if(it.status==ItemStatus.SKIPPED)0 else it.durationMinutes ?: 0}
                val minutes=revised.activeMinutes()-r.book.activeMinutes()
                val totals=listOfNotNull(
                    if(minutes!=0 && (!r.grouped || "缩短 " !in reminders))"停留变化 "+(if(minutes>0)"+" else "")+minutes+" 分钟" else null,
                    money.takeIf{it.isNotEmpty()}?.let{"费用变化 "+it.joinToString("，")})
                if(totals.isNotEmpty())Caption(totals.joinToString(" · "),coal)
                r.book.items.filter{it.fixedLevel==FixedLevel.HARD && it.id !in selected && it.id!=train?.id &&
                    (affected.isEmpty() || it.dayId in affected)}.take(4).forEach{
                    Caption("保留 "+it.startLocalTime.orEmpty()+" "+it.title)
                }
                Gap()
            }
            items(r.changes,key={it.id}) { d ->
                val checked=d.id in selected
                val canSelect=r.changes.size>1
                val border=if(canSelect && checked)coal else C.outlineVariant
                val toggle=if(!canSelect)Modifier else Modifier.toggleable(checked,role=Role.Checkbox,enabled=!vm.saving){accept->
                    if(r.coupled){
                        selected.clear()
                        if(accept)selected.addAll(r.changes.map{it.id})
                    }else if(!accept)selected.remove(d.id) else if(!checked)selected.add(d.id)
                }
                val shape=RoundedCornerShape(20.dp)
                Row(Modifier.fillMaxWidth().testTag("cloud:change:"+d.id).clip(shape)
                    .border(if(canSelect && checked)1.75.dp else 1.dp,border,shape)
                    .then(toggle).padding(horizontal=15.dp,vertical=16.dp)) {
                    if(canSelect){
                        AiCheck(checked,Modifier.padding(top=1.dp))
                        Space(12)
                    }
                    Column(Modifier.weight(1f)) {
                        if(r.book.stop(d.id)?.let{it.protected() || it.actualCostMinor!=null}==true) Caption("涉及保护项",C.error)
                        val old=r.book.stop(d.id)
                        val new=remember(r.book,d){r.book.withChanges(listOf(d)).stop(d.id)}
                        if(d.kind=="stop") {
                            if(old!=null && new!=null && old.title==new.title && old.type==new.type) {
                                if(d.movesToPool()){
                                    AiChangeLabel("移到待安排")
                                    Gap(6)
                                }
                                Head(old.title,17)
                                if(old.status!=new.status && ItemStatus.SKIPPED in listOf(old.status,new.status))
                                    Caption(if(new.status==ItemStatus.SKIPPED)"保留记录，跳过此站" else "恢复到行程",Blue)
                                if(old.startLocalTime!=new.startLocalTime || old.durationMinutes!=new.durationMinutes ||
                                    d.movesToPool()){
                                    Gap(10)
                                    AiChangePair { index->
                                        val x=if(index==0)old else new
                                        val color=if(index==0)muted else coal
                                        Caption(if(index==0)"原计划" else "调整后")
                                        if(old.startLocalTime==new.startLocalTime && old.durationMinutes!=new.durationMinutes){
                                            Head(x.durationMinutes?.let{"$it 分"} ?: "待定",20,color)
                                            runCatching{x.startLocalTime!!.plusMinutesSafe(x.durationMinutes!!)}.getOrNull()?.let{Caption("$it 结束")}
                                        } else {
                                            Head(x.startLocalTime ?: if(index==1 && d.movesToPool())"待安排" else "未排",20,color)
                                            x.durationMinutes?.let{Caption("停留 $it 分")}
                                        }
                                    }
                                }
                            } else if(old!=null && new!=null && old.title!=new.title && old.sameEndpoint(new)) {
                                Caption("只改站名")
                                Head(old.title,16,Sub)
                                Gap(6)
                                Head(new.title,18)
                            } else if(old!=null && new!=null && old.photoUri==new.photoUri && old.art(r.book.trip)==new.art(r.book.trip)) {
                                // A shared theme image cannot tell two different places apart.
                                Caption("原计划")
                                Head(listOfNotNull(old.startLocalTime,old.title).joinToString("  "),16,Sub)
                                Gap(8)
                                Caption("改去",muted)
                                Head(listOfNotNull(new.startLocalTime,new.title).joinToString("  "),18)
                            }else AiChangePair {index->
                                val x=if(index==0)old else new
                                if(x!=null){
                                    val parent=if(index==0)r.book else revised
                                    val day=parent.day(x.dayId)
                                    val model=remember(x,day,parent.trip.defaultTimezoneId){
                                        x.stationView(null,day=day,defaultZoneId=parent.trip.defaultTimezoneId)
                                    }
                                    StationPhoto(x,parent.trip,x.city ?: day?.primaryCity,model)
                                    Gap(6)
                                    Caption(x.startLocalTime ?: "待排",if(index==1)coal else muted)
                                    Head(x.title,15)
                                }else AiChangeLabel(if(index==0)"新增" else "移除")
                            }
                            Gap(7)
                            if(old!=null && new!=null){
                                val dt=(new.durationMinutes ?: 0)-(old.durationMinutes ?: 0)
                                if(dt!=0 && old.durationMinutes!=null && new.durationMinutes!=null) AiChangeLabel(if(dt>0)"延长 $dt 分钟" else "缩短 ${-dt} 分钟")
                            }
                        }
                        val routeChange=remember(r,d,revised){
                            r.book.transferChange(if(d.id in selected)revised else r.book.withChanges(r.changes),d)
                        }
                        val lines=d.describe(r.book).substringAfter("\n").lines().filterNot{
                            routeChange!=null && (it.startsWith("预计路上分钟") || it.startsWith("来源 ")) ||
                                d.movesToPool() && (it.startsWith("日期 ") || it.startsWith("开始 ")) ||
                                d.kind=="stop" && old!=null && new!=null && old.title==new.title &&
                                old.startLocalTime!=new.startLocalTime && it.startsWith("开始 ")
                        }
                        if(routeChange!=null)Caption(routeChange,Blue)
                        if(d.kind!="stop") Caption(d.describe(r.book),Ink)
                        else {
                            if(old!=null && new!=null && !d.movesToPool() && old.sortOrder!=new.sortOrder){
                                val from=r.book.on(old.dayId).indexOfFirst{it.id==old.id}+1
                                val to=revised.on(new.dayId).indexOfFirst{it.id==new.id}+1
                                if(from>0 && to>0 && from!=to)Caption("第 $from 站 → 第 $to 站",Blue)
                            }
                            lines.filterNot {it.startsWith("顺序 ") || it.startsWith("坐标系") || (it.startsWith("私人备注") && new?.notes?.startsWith("原计划（")==true) || (old!=null && new!=null && it.startsWith("停留分钟")) || it.startsWith("纬度")||it.startsWith("经度")||it.startsWith("datum ")||it.startsWith("名称 ")||it.startsWith("类别 ")}.forEach { Caption(it,Ink) }
                            if(old!=null && new!=null && old.type!=new.type) Caption("${types[old.type]} → ${types[new.type]}")
                            if(old!=null && new!=null && old.title!=new.title && old.latitude==null && !old.sameEndpoint(new)) Caption("新地点的地址与入口需要核实",C.error)
                            if(new?.notes?.startsWith("原计划（")==true && old?.notes!=new.notes) Caption("原备注会保留在旧地点名下")
                            if(old?.latitude!=new?.latitude || old?.longitude!=new?.longitude)Caption(if(new?.latitude==null)"原坐标将移除，需重新确认位置" else "将更新地图坐标",C.error)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=11.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            TripCapsule("放弃",null,Modifier.weight(1f,fill=false),enabled=!vm.saving){if(r.ai)vm.studio.decision("已拒绝"); vm.back()}
            val single=r.changes.singleOrNull()
            val to=single?.after?.str("title")?.takeIf {it.length<=9 && single.before?.str("title")!=it && single.before!=null}
            val rename=single!=null && to!=null && r.book.stop(single.id)?.sameEndpoint(revised.stop(single.id))==true
            Space(12)
            TripCapsule(if(r.readOnly || protection!=null)"仅供预览" else if(rename)"确认改名" else if(to!=null)"换成$to" else if(single?.after==null && single!=null)"确认删除" else "确认调整",null,Modifier.weight(2f),black=true,enabled=!r.readOnly && protection==null && !vm.saving && selected.isNotEmpty() && (!r.ai || issues.isEmpty())){vm.applyReview(r,selected.toSet())}
        }
    }
}
@Composable fun Replan(vm:MainViewModel,b:Book) {
    val d=b.day(vm.dayId) ?: return
    val first=b.stop(vm.focus)?.takeIf{it.dayId==d.id} ?: b.current?.takeIf{it.dayId==d.id}
        ?: b.on(d.id).firstOrNull{it.status==ItemStatus.PLANNED}
    var delay by rememberSaveable(b.trip.id,d.id,first?.id){mutableStateOf((vm.replanSeed?.minutes ?: 30).toString())}
    var stay by rememberSaveable(b.trip.id,d.id,first?.id){mutableStateOf(vm.replanSeed?.stay==true)}
    val timed=remember(vm,b){derivedStateOf{vm.cloud.resources.timed(b)}}.value
    val extraStay=stay && (delay.toIntOrNull() ?: 0)>0
    val trial=remember(timed,d.id,first,delay,extraStay){
        delay.toIntOrNull()?.let{timed.delayTrial(d.id,first?.id,it,false,extraStay)}
    }
    fun compare(option:DelayOption){
        if(first==null || trial==null)return
        val duration=(if(extraStay)"多停留" else "晚了")+delay+"分钟"
        vm.words="从「"+first.title+"」"+duration+"。"+trial.suggestion.answer.lineSequence().first()+
            "。请只试算受影响的接驳和时段。"+option.text+
            "。这是约束上限，请核实际出入口、改后出发时段、费用和接续，不用时间差当路程。保留已购、寄存和必去，行不通就保留原案。"
        vm.openAssistant(first.id,if(first.dayId==option.to?.dayId || option.to==null)"当天" else "全程")
    }
    Sheet {
        Head(if(extraStay)"想多留多久？" else "晚了多久？",23)
        Caption(dayLabel(d))
        first?.let{Caption("从 ${it.title} 开始")}
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val perRow=when((maxWidth.value/(36*LocalDensity.current.fontScale+12)).toInt()){
                in 0..2->2
                in 3..5->3
                else->6
            }
            Column(Modifier.fillMaxWidth().selectableGroup()){
                listOf(10,15,30,35,45,60).chunked(perRow).forEach{values->
                    Row(Modifier.fillMaxWidth()){
                        values.forEach{m->AiTab("$m 分",delay==m.toString(),Modifier.weight(1f)){delay=m.toString()}}
                    }
                }
            }
        }
        var more by rememberSaveable {mutableStateOf(false)}
        val best=trial?.suggestion
        val other=trial?.options.orEmpty()
        if(best!=null) {
            if(other.isNotEmpty()){
                val pick=other.first()
                Caption(best.answer.lineSequence().first(),C.error)
                AiFrame(open={compare(pick)}){
                    Head(pick.label,16)
                    Gap(7)
                    Caption(pick.condition)
                    Gap(7)
                    Caption("带入助手试算，确认后再发送",muted)
                }
            }else if(best.changes.isEmpty()) Caption(best.answer,if("不变" in best.answer || "自由时间" in best.answer)Sub else C.error)
            else AiFrame(open={vm.previewAdjustment(b,best)}){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Icon(JourneyIcons.route,null,tint=coal,modifier=Modifier.size(21.dp))
                    Space(10)
                    Box(Modifier.weight(1f)){Head(if("缩短" in best.answer)"保留地点，缩短部分停留" else "只顺延受影响的时段",16)}
                    Icon(Icons.Rounded.ChevronRight,null,Modifier.size(18.dp),tint=muted)
                }
                Gap(9)
                Caption(best.answer)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween,modifier=Modifier.fillMaxWidth()){
            Action(if(more)"收起" else "其他时长和方案"){more=!more}
            Action("改程历史"){vm.go("改程历史")}
        }
        if(!more)return@Sheet
        if(first!=null && first.status in setOf(ItemStatus.PLANNED,ItemStatus.ACTIVE)){
            Row(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement=Arrangement.spacedBy(15.dp)){
                AiTab("延误",!stay){stay=false}
                AiTab("多停留",stay){stay=true}
            }
        }
        AiField(delay,"晚了几分钟，提前用负数"){delay=it}
        other.drop(1).forEach{alternative->
            Menu(alternative.label,alternative.condition+"。带入助手试算"){compare(alternative)}
        }
        Menu("按坐标减少折返","只交换可移动站点的时段。按直线邻近比较，未查询道路。") {
            val stops=b.on(d.id)
            val plan=DayOptimizer().optimize(stops)
            val changes=plan.orderedIds.mapIndexedNotNull { index,id ->
                val slot=stops[index]
                if(slot.id==id) null else Op("stop",id,mapOf("sortOrder" to slot.sortOrder.toString(),"startLocalTime" to slot.startLocalTime.orEmpty()))
            }
            if(changes.isEmpty()) vm.report("没有可优化的坐标组合") else vm.change(b,changes,true)
        }
        val alternate=remember(timed,d.id,first,delay,extraStay){
            delay.toIntOrNull()?.let{timed.disruption(d.id,first?.id,it,true,extraStay)}
        }
        if(alternate!=null && alternate.changes.isNotEmpty() && alternate.changes!=best?.changes)
            Menu("优先压缩可选地点",alternate.answer){vm.previewAdjustment(b,alternate)}
        if(delay.toIntOrNull()==null)Caption("请填写分钟数，提前可用负数。",C.error)
        AiSection("问沿途 AI")
        listOf("下雨，改去室内，保留票和酒店","轮渡停航，找陆路替代，标注待核费用","长辈累了，减少步行，加午休").forEach { q -> Menu(q,"带入助手，确认后再发送"){vm.words=q;vm.openAssistant(vm.focus,"当天")} }
    }
}

@Composable private fun AiChangeLabel(label:String){
    Text(label,Modifier.background(chalk,CircleShape).padding(horizontal=10.dp,vertical=5.dp),
        color=coal,fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium)
}

@Composable private fun AiChangePair(content:@Composable ColumnScope.(Int)->Unit){
    val stacked=LocalDensity.current.fontScale>1.25f || LocalConfiguration.current.screenWidthDp<340
    if(stacked){
        Column(Modifier.fillMaxWidth()){
            content(0)
            Icon(Icons.Rounded.South,null,Modifier.padding(vertical=7.dp).size(18.dp),tint=muted)
            content(1)
        }
    }else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){content(0)}
        Icon(Icons.Rounded.East,null,Modifier.padding(horizontal=8.dp).size(18.dp),tint=muted)
        Column(Modifier.weight(1f)){content(1)}
    }
}
