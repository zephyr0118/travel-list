package com.example.tripexecutor.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.platform.DepartureChecks
import com.example.tripexecutor.provider.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

@Composable private fun localCheckTime():Instant{
    val time by produceState(Instant.now()){while(true){delay(60_000);value=Instant.now()}}
    return time
}

@Composable internal fun DayLoadRow(b:Book,day:DayEntity,now:Instant,focus:ItemEntity?=null){
    if(b.on(day.id).size<2)return
    val summary=remember(b,day,now.epochSecond/60){b.dayLoad(day,now)}
    val text=summary.summary(focus?.let{b.ticketApproachHint(it,now)})
    if(text.isEmpty())return
    var open by rememberSaveable(day.id){mutableStateOf(false)}
    Row(Modifier.fillMaxWidth().testTag("onroad:day").clickable(role=Role.Button){open=!open}
        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Outlined.DirectionsWalk,null,Modifier.size(18.dp),Sub)
        Space(6)
        Box(Modifier.weight(1f)){Caption(text,Ink)}
        Icon(if(open)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,if(open)"收起当天概览" else "展开当天概览",
            Modifier.size(19.dp),Sub)
    }
    if(open){
        val a=summary
        Column(Modifier.fillMaxWidth().padding(bottom=8.dp)){
            if(a.steps!=null)Caption("约 "+a.steps+" 步，按每步 0.7 米估算。只计已核路段，换乘步行计一次。")
            if(a.estimated>0)Caption("含 "+a.estimated+" 段计划估算，实际交通请再核对。")
            val hours=listOfNotNull(a.first?.let{"首站 "+it},a.last?.let{"末次乘车 "+it},
                if(a.continuous>0)"连续游览约 "+humanMinutes(a.continuous.toLong()) else null,
                if(a.rests>0)"自由时间 "+humanMinutes(a.rests.toLong()) else null)
            if(hours.isNotEmpty())Caption(hours.joinToString(" · "))
            a.tightestDetail?.let{Caption(it,if((a.tightest?.second ?: 0L)<0)C.error else Ink)}
            if(a.missing>0)Caption("待核段未计入合计和最紧衔接，不能据此判断一定赶得上。")
            if(a.continuous>=120 && a.rests<15)Caption("长时间连续游览，可在途中安排休息和补水。",Ink)
            if(a.flexible.isNotEmpty())Caption("有余力再去 · "+a.flexible.joinToString("、"))
        }
    }
}

@Composable internal fun ReviewWarning(vm:MainViewModel,b:Book,day:String?=null){
    val grant=vm.cloud.departures.firstOrNull{it.trip==b.trip.id} ?: return
    val now=localCheckTime().toEpochMilli()
    val risk=remember(grant,b,day,now){
        grant.visibleFacts(b,now,day).firstOrNull{it.isRisk(now)}
    } ?: return
    if(!vm.context.reviewAllowed() || !vm.cloud.canSync)return
    Row(Modifier.fillMaxWidth().clickable{vm.go("清单")}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Outlined.Info,null,Modifier.size(18.dp),C.error)
        Space(8)
        Box(Modifier.weight(1f)){Caption("行前变化 · "+risk.message,C.error)}
        Icon(Icons.Outlined.ChevronRight,"打开清单",Modifier.size(19.dp),Sub)
    }
}

@Composable internal fun DeparturePanel(vm:MainViewModel,b:Book){
    val now=localCheckTime()
    val cloud=vm.cloud
    val ctx=vm.context
    val stamp by DepartureChecks.changes.collectAsState()
    val allowed=remember(stamp,cloud.canSync,cloud.authorizedForSegment){ctx.reviewAllowed() && cloud.canSync && cloud.authorizedForSegment}
    val grant=cloud.departures.firstOrNull{it.trip==b.trip.id}
    val candidate=cloud.history.firstOrNull{it.resourceTrip==b.trip.id && it.reviewable()}
    val canStart=candidate!=null && b.reviewable() && allowed
    val timed=remember(vm,b,now){derivedStateOf{cloud.resources.timed(b)}}.value
    val rows=remember(timed,now){timed.preparations(now)}
    val facts=if(allowed)remember(grant,b,now){grant?.visibleFacts(b,now.toEpochMilli()).orEmpty()} else emptyList()
    if(rows.isEmpty() && candidate==null && grant==null && !b.reviewable())return
    var open by rememberSaveable(b.trip.id){mutableStateOf(false)}
    val needs=rows.count{it.section==PrepSection.ACTION}
    val high=rows.count{it.risk}+facts.count{it.isRisk(now.toEpochMilli())}
    Menu("行前复核",listOfNotNull(if(high>0)""+high+" 项需留意" else null,if(needs>0)""+needs+" 项待办" else null,
        if(grant!=null)"云端复核" else "本机核对").joinToString(" · "),Icons.Outlined.EventAvailable){open=true}
    if(!open)return
    val index=visitorIndex()
    var showDone by rememberSaveable{mutableStateOf(false)}
    var more by rememberSaveable{mutableStateOf(false)}
    var notify by rememberSaveable{mutableStateOf(false)}
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        notify=it
        if(!it)vm.report("通知未开启，打开清单仍可查看结果")
    }
    val busy=cloud.reviewBusy
    AiSheet(onDismissRequest={open=false},title={Head("行前复核",22)},scrollBody=true,
        modifier=Modifier.testTag("departure:panel"),text={
        Column(Modifier.fillMaxWidth()){
            if(grant!=null){
                val state=when{
                    grant.action=="stop"->"停止待确认"
                    grant.action=="pause"->"暂停待确认"
                    grant.action=="resume"->"继续待确认"
                    grant.action=="start"->"等待云端接收"
                    grant.state=="paused"->"已暂停"
                    grant.state=="done"->"云端复核结束"
                    else->"已接收 · 剩 "+grant.pending+" 项"
                }
                Head(state,17)
                fun date(ms:Long)=Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                if(grant.synced>0)Caption("本机 "+date(grant.synced)+" 同步"+if(grant.state=="active" && grant.next>0)
                    " · 下次 "+date(grant.next) else "")
                if(grant.failures>0 || !cloud.connected)Caption("暂未联网核实，仅显示上次同步的资料。")
                if(grant.action=="stop")Caption("离线时只能在本机停用，云端停止需联网确认。")
                if(grant.action==null && grant.state!="paused" && facts.isNotEmpty()){
                    val sorted=facts.sortedByDescending{it.isRisk(now.toEpochMilli())}
                    (if(more)sorted else sorted.take(2)).forEach{fact->
                        val label=b.stop(grant.stops[fact.row])?.title ?: fact.city.orEmpty()
                        val local=fact.checkedAt?.let{Instant.ofEpochSecond(it).atZone(ZoneId.of(fact.zone))
                            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))}
                        Gap(9)
                        Head(label+" · "+fact.day,15)
                        Caption((if(fact.level>0 && !fact.valid(now.toEpochMilli()))"历史资料 · " else "")+
                            fact.message,if(fact.isRisk(now.toEpochMilli()))C.error else Ink)
                        if(local!=null)Caption("当地 "+local+" 核对"+fact.source?.let{" · "+it}.orEmpty())
                        for(credit in fact.attributions)Caption(credit)
                        fact.url?.let{url->Action("查看出处",Icons.Outlined.OpenInNew){ctx.openSource(url)}}
                    }
                    if(sorted.size>2)Action(if(more)"收起" else "查看全部 "+sorted.size+" 项"){more=!more}
                }
                Strip{
                    if(grant.action==null && grant.state!="done" && allowed)
                        Action(if(grant.state=="paused")"继续" else "暂停",enabled=!busy){
                            cloud.review(b,if(grant.state=="paused")"resume" else "pause")
                        }
                    if(grant.state!="done" && cloud.canSync)Action("立即同步",enabled=!busy){cloud.review(b,"sync")}
                    if(grant.action!="stop")Action(if(grant.state=="done")"清除复核" else "停止复核",enabled=!busy){
                        cloud.review(b,"stop")
                    }
                }
                Line();Gap(12)
            }
            if(rows.isEmpty())Caption("暂无需办理的票务或紧张衔接。")
            PrepSection.entries.forEach{section->
                val group=rows.filter{it.section==section}
                if(group.isNotEmpty()){
                    if(section==PrepSection.DONE)Action(section.label+" · "+group.size,
                        if(showDone)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore){showDone=!showDone}
                    else Head(section.label,17)
                    if(section!=PrepSection.DONE || showDone)group.forEach{p->
                        val town=b.day(p.item.dayId)?.primaryCity
                        val reference=p.source ?: index?.find(p.item,town)?.url
                        Row(Modifier.fillMaxWidth().clickable{open=false;vm.locate(p.item,"详情")}
                            .heightIn(min=48.dp).padding(top=9.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Head(p.item.title,16)
                                Gap(3)
                                if(group.count{it.item.title==p.item.title}>1){
                                    b.reviewSlot(p.item)?.let{slot->
                                        val start=p.item.startLocalTime?.takeUnless{p.detail.startsWith(it+" · ")}
                                        Caption(listOfNotNull(slot.localDate,start).joinToString(" · "),muted)
                                    }
                                }
                                Caption(p.detail,if(p.risk)C.error else muted)
                            }
                            Icon(Icons.Outlined.ChevronRight,"核对原安排",Modifier.size(19.dp),Sub)
                        }
                        if(section!=PrepSection.DONE)Strip{
                            reference?.let{url->Action("核对来源",Icons.Outlined.OpenInNew){ctx.openSource(url)}}
                            if(section==PrepSection.ACTION && p.label!=null)Action("标为已核对",Icons.Outlined.Check){
                                val op=p.check?.let{Op("check",it.id,mapOf("checked" to "true"))}
                                    ?: Op("check",set=mapOf("text" to p.label,"checked" to "true"))
                                vm.change(b,listOf(op))
                            }
                        }
                    }
                    Gap(8)
                }
            }
            Caption("标记只保存在清单，不会变更购票状态。请自行预约和办理，不代购或改签。")
            if(grant==null){
                Gap(12);Line();Gap(12)
                if(canStart){
                    Head("出发前自动复核",17)
                    Gap(5)
                    Caption("仅本次旅行。沿用已授权的云端原稿和额度，按当地日期核对天气、场馆、车次和紧张接驳。只查询必要公开资料，不上传新记录，不调用模型。")
                    Caption("复核只在原稿七天保留期内执行。手机关闭时结果留在云端，开机联网同步后可查看。")
                    CloudToggle("重要变化提醒","系统允许时，风险出现或升级才通知。",notify){v->
                        if(v && !CloudAlerts.permission(ctx))ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else notify=v
                    }
                    Action(if(busy)"正在确认" else "授权本次复核",enabled=!busy){
                        cloud.review(b,"start",candidate,notify)
                    }
                }else Caption(if(candidate==null)"本机核对 · 使用已保存的日程、清单与票宿。实时班次请向运营方确认。"
                    else "本机核对 · 云端复核需原稿与当前日程相符，并允许公开资料和自动核路。")
            }
        }
    },confirmButton={Action("完成",filled=true){open=false}})
}
