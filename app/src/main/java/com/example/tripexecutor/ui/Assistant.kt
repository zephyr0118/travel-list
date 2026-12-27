package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
        next.id!=old?.id->"现在从「"+next.title+"」出发，"+time+"不再适用。新路程待核对，请预留交通时间。"
        else->"起点或终点有变化，"+time+"不再适用。新路程待核对，请预留交通时间。"
    }
}

@Composable fun Diff(vm:MainViewModel) {
    val r=vm.review ?: return
    val selected=remember(r){mutableStateListOf<String>().apply { addAll(r.changes.map {it.id}) }}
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
    Column {
        LazyColumn(Modifier.weight(1f).testTag("cloud:diff"),contentPadding=PaddingValues(18.dp)) {
            item {
                if(r.changes.size>1)Head(if(r.coupled)"核对关联调整" else "选择想保留的改动",21)
                if(overview.isNotEmpty()){
                    Gap(10)
                    Column(Modifier.fillMaxWidth().clip(Curve).background(Tint).padding(horizontal=12.dp,vertical=10.dp)
                        .testTag("cloud:review-groups"),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        overview.forEach{(kind,names)->
                            Row(Modifier.fillMaxWidth()){
                                Box(Modifier.widthIn(min=89.dp)){Caption(kind,if(kind=="删除")C.error else Blue)}
                                Box(Modifier.weight(1f)){Caption(names,Ink)}
                            }
                        }
                    }
                    Gap(8)
                }
                if(r.ai && r.changes.any(Delta::movesToPool))Caption("待安排里的站点仍保留照片和备注。关联调整需一起确认，之后可撤销。")
                else if(r.changes.size>1)Caption(if(r.coupled) "关联的日期或时段需要一起采纳" else "还未写入 · 取消勾选即可保留原安排")
                val reminders=r.note.lineSequence().filter{it.isNotBlank() && it !in issues && it!=protection}
                    .distinct().joinToString("\n")
                if(reminders.isNotBlank())Caption(reminders)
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
                Caption("停留变化 ${if(minutes>0)"+" else ""}$minutes 分钟"+if(money.isNotEmpty())
                    " · 费用变化 "+money.joinToString("，") else "",Blue)
                r.book.items.filter{it.fixedLevel==FixedLevel.HARD && it.id !in selected}.take(4).forEach{Caption("保留 ${it.startLocalTime} ${it.title}")}

                val affected=r.changes.mapNotNull {r.book.stop(it.id)?.dayId}.distinct()
                if(affected.size==1){
                    val train=r.book.on(affected.first()).firstOrNull {s->s.type==ItemType.TRANSIT && r.changes.none {it.id==s.id} && s.sortOrder>=(r.changes.mapNotNull {r.book.stop(it.id)?.sortOrder}.minOrNull() ?: 0)}
                    if(train!=null) {
                        val before=revised.on(train.dayId).lastOrNull {it.sortOrder<train.sortOrder && it.status!=ItemStatus.SKIPPED}
                        val approach=revised.plannedApproach(train)
                        val slack=before?.let {revised.gapTo(it,train)}?.let {if(train.gate!=null && approach!=null)it-train.gate-approach-(train.extraMinutes ?: 0) else null}
                        Gap();Band(Icons.Rounded.Lock,"保留 ${train.startLocalTime.orEmpty()} ${train.service ?: train.title}",revised.connectionTo(train,Instant.now())?.let {"最晚 ${it.leave.toLocalTime()} 出发"+(slack?.let{m->if(m>=0)" · 原估算余 "+humanMinutes(m) else " · 缺 ${-m} 分"} ?: "")} ?: "出发时间或接驳待核实")
                    }
                }
                Gap()
            }
            items(r.changes,key={it.id}) { d ->
                Row(Modifier.fillMaxWidth().testTag("cloud:change:"+d.id).clickable(enabled=r.changes.size>1) {if(r.coupled) { if(selected.isEmpty()) selected.addAll(r.changes.map { it.id }) else selected.clear() } else if(d.id in selected) selected.remove(d.id) else selected.add(d.id)}.padding(vertical=15.dp)) {
                    if(r.changes.size>1) Checkbox(d.id in selected,null,Modifier.padding(end=12.dp))
                    Column(Modifier.weight(1f)) {
                        if(r.book.stop(d.id)?.let{it.protected() || it.actualCostMinor!=null}==true) Caption("涉及保护项",C.error)
                        val old=r.book.stop(d.id)
                        val new=r.book.withChanges(listOf(d)).stop(d.id)
                        if(d.kind=="stop") {
                            if(old!=null && new!=null && old.title==new.title && old.type==new.type) {
                                if(d.movesToPool())Badge("移到待安排")
                                Head(old.title,17)
                                if(old.status!=new.status && ItemStatus.SKIPPED in listOf(old.status,new.status))
                                    Caption(if(new.status==ItemStatus.SKIPPED)"保留记录，跳过此站" else "恢复到行程",Blue)
                                if(old.startLocalTime!=new.startLocalTime || old.durationMinutes!=new.durationMinutes ||
                                    d.movesToPool())Row(Modifier.padding(top=8.dp),verticalAlignment=Alignment.CenterVertically){
                                    listOf(old,new).forEachIndexed { i,x->
                                        if(i>0) Icon(Icons.Rounded.East,null,Modifier.padding(horizontal=10.dp),Sub)
                                        Column(Modifier.weight(1f)){
                                            Caption(if(i==0)"原计划" else "调整后")
                                            if(old.startLocalTime==new.startLocalTime && old.durationMinutes!=new.durationMinutes){
                                                Head(x.durationMinutes?.let{"$it 分"} ?: "待定",21,if(i==0)Ink else Blue)
                                                runCatching{x.startLocalTime!!.plusMinutesSafe(x.durationMinutes!!)}.getOrNull()?.let{Caption("$it 结束")}
                                            } else {
                                                Head(x.startLocalTime ?: if(i==1 && d.movesToPool())"待安排" else "未排",21,if(i==0)Ink else Blue)
                                                x.durationMinutes?.let{Caption("停留 $it 分")}
                                            }
                                        }
                                    }
                                }
                            } else if(old!=null && new!=null && old.photoUri==new.photoUri && old.art(r.book.trip)==new.art(r.book.trip)) {
                                // A shared theme image cannot tell two different places apart.
                                Caption("原计划")
                                Head(listOfNotNull(old.startLocalTime,old.title).joinToString("  "),16,Sub)
                                Gap(8)
                                Caption("改去",Blue)
                                Head(listOfNotNull(new.startLocalTime,new.title).joinToString("  "),18)
                            } else Row(verticalAlignment=Alignment.CenterVertically){
                                for((idx,x) in listOf(old,new).withIndex()){
                                    if(idx==1) Icon(Icons.Rounded.East,null,Modifier.padding(horizontal=6.dp).size(19.dp),Sub)
                                    Column(Modifier.weight(1f)){
                                        if(x!=null){
                                            Stamp(x.type,x.title,x.photoUri,56)
                                            Gap(6);Caption(x.startLocalTime ?: "待排",if(idx==1) Blue else Sub);Head(x.title,15)
                                        } else Badge(if(idx==0)"新增" else "移除")
                                    }
                                }
                            }
                            Gap(7)
                            if(old!=null && new!=null){
                                val dt=(new.durationMinutes ?: 0)-(old.durationMinutes ?: 0)
                                if(dt!=0 && old.durationMinutes!=null && new.durationMinutes!=null) Badge(if(dt>0)"延长 $dt 分钟" else "缩短 ${-dt} 分钟")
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
                            if(old!=null && new!=null && old.title!=new.title && old.latitude==null) Caption("新地点的地址与入口需要核实",C.error)
                            if(new?.notes?.startsWith("原计划（")==true && old?.notes!=new.notes) Caption("原备注会保留在旧地点名下")
                            if(old?.latitude!=new?.latitude || old?.longitude!=new?.longitude)Caption(if(new?.latitude==null)"原坐标将移除，需重新确认位置" else "将更新地图坐标",C.error)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Action("放弃"){if(r.ai)vm.studio.decision("已拒绝"); vm.back()}
            val single=r.changes.singleOrNull()
            val to=single?.after?.str("title")?.takeIf {it.length<=9 && single.before?.str("title")!=it && single.before!=null}
            Action(if(r.readOnly || protection!=null)"仅供预览" else if(to!=null)"换成$to" else if(single?.after==null && single!=null)"确认删除" else "确认调整",filled=true,enabled=!r.readOnly && protection==null && !vm.saving && selected.isNotEmpty() && (!r.ai || issues.isEmpty())){vm.applyReview(r,selected.toSet())}
        }
    }
}
@Composable fun Replan(vm:MainViewModel,b:Book) {
    var delay by rememberSaveable { mutableStateOf("30") }
    val d=b.day(vm.dayId) ?: return
    Sheet {
        Band(Icons.AutoMirrored.Rounded.AltRoute,"晚了多久？",dayLabel(d))
        Caption("从 ${b.stop(vm.focus)?.title ?: "当天第一站"} 开始")
        Strip {listOf(15,30,45,60).forEach{m->Action("$m 分",filled=delay==m.toString()){delay=m.toString()}}}
        var more by rememberSaveable {mutableStateOf(false)}
        val best=runCatching {b.disruption(d.id,vm.focus,delay.toInt(),false)}.getOrNull()
        if(best!=null) {
            if(best.changes.isEmpty()) Caption(best.answer,C.error)
            else Menu("缩短停留，尽量不删地点",best.answer){vm.change(b,best.changes,true)}
        }
        Action(if(more)"收起" else "其他时长和方案"){more=!more}
        if(!more)return@Sheet
        Field(delay,"晚了几分钟，提前用负数"){delay=it}
        Menu("按坐标减少折返","只交换可移动站点的时段。按直线邻近比较，未查询道路。") {
            val stops=b.on(d.id)
            val plan=DayOptimizer().optimize(stops)
            val changes=plan.orderedIds.mapIndexedNotNull { index,id ->
                val slot=stops[index]
                if(slot.id==id) null else Op("stop",id,mapOf("sortOrder" to slot.sortOrder.toString(),"startLocalTime" to slot.startLocalTime.orEmpty()))
            }
            if(changes.isEmpty()) vm.report("没有可优化的坐标组合") else vm.change(b,changes,true)
        }
        for(omit in listOf(true)) {
            val result=runCatching { b.disruption(d.id,vm.focus,delay.toInt(),omit) }.getOrNull()
            Menu(if(omit) "先把可舍弃项放回待排" else "保留地点，缩短停留",result?.let { "${it.changes.size} 项变化 · ${it.answer}" } ?: "请核对时间，跨日请手动选日期") {
                if(result!=null && result.changes.isNotEmpty()) vm.change(b,result.changes,true)
                else vm.report("没有可直接采纳的调整")
            }
        }
        listOf("下雨，改去室内，保留票和酒店","轮渡停航，找陆路替代，标注待核费用","长辈累了，减少步行，加午休").forEach { q -> Menu(q,"带入助手，确认后再发送"){vm.words=q;vm.openAssistant(vm.focus,"当天")} }
    }
}
