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

@Composable fun RowScope.JourneyActions(vm:MainViewModel,b:Book) {
    val s=b.stop(vm.focus) ?: b.current ?: return
    val next=b.route.drop(b.route.indexOf(s)+1).firstOrNull {it.status==ItemStatus.PLANNED}
    val active=s.status==ItemStatus.ACTIVE
    val planned=s.status==ItemStatus.PLANNED
    val another=b.current!=null && b.current!=s
    fun advance(){if(next==null)vm.go("回顾") else vm.locate(next,"跟走")}
    if(!another)Action("晚点了"){vm.go("改计划")}
    if(another) Action("回到当前站"){vm.locate(b.current!!,"跟走")}
    else if(planned) Action("我到了"){vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "ACTIVE"))))}
    if(planned)Action("导航",Icons.Rounded.NearMe,true){vm.navigate(s)}
    else Action(if(active)"完成本站" else if(next!=null)"下一站" else "回顾",filled=true){
        if(active)vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "COMPLETED"))),done=::advance) else advance()
    }
}

@Composable fun Now(vm:MainViewModel,b:Book,follow:Boolean) {
    LaunchedEffect(b.trip.id,follow){if(follow)vm.store.departure(b.trip.id)}
    val s=b.stop(vm.focus) ?: b.current ?: return
    val i=b.route.indexOf(s)
    val next=b.route.drop(i+1).firstOrNull { it.status==ItemStatus.PLANNED }
    val ticket=b.route.drop(i.coerceAtLeast(0)).firstOrNull { it.type==ItemType.TRANSIT && it.status in setOf(ItemStatus.ACTIVE,ItemStatus.PLANNED) }
    val instant by produceState(vm.journeyClock.instant(),s.id) { while(true) {
        delay(60_000L-System.currentTimeMillis()%60_000L+10L); value=vm.journeyClock.instant()
    }}
    val legacy by remember(b.trip.id) { vm.db.dao().transit(b.trip.id) }.collectAsState(emptyList())
    val guide=ticket?.let {b.guide(s,it,instant)}
    val margin=guide?.margin
    val live=guide?.live==true
    val urgent=follow && live && margin!=null && margin.slack<=40
    val d=b.day(s.dayId)
    key(s.id) {
        Sheet {
            val crowded=LocalDensity.current.fontScale>1.16f || with(LocalDensity.current){LocalWindowInfo.current.containerSize.width.toDp()<341.dp}
            val stamp=listOfNotNull(b.at(s)?.let{friendly(it.toLocalDate().toString(),d?.dayIndex ?: 1)} ?: d?.let{dayLabel(it)},if(s.datum=="示意" || b.trip.theme=="虚构演练")"模拟" else null,if(live)"${guide.clock(instant.atZone(guide.tripTime.zone))} 推算" else if(s==b.current && s.status!=ItemStatus.PLANNED)s.progress() else "查看计划").joinToString(if(crowded)" · " else "   ·   ")
            if(!follow){
                Box(Modifier.fillMaxWidth().height(if(s.photoUri!=null)212.dp else 155.dp).clip(Curve)){
                    Picture(s.art(b.trip),Modifier.matchParentSize(),s.photoUri,true,true)
                }
            }
            Caption(stamp)
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)) {
                    Text(if(" · " in s.title && s.title.length>9 && follow)s.title.replaceFirst(" · "," ·\n") else s.title,style=MaterialTheme.typography.titleLarge.copy(lineBreak=LineBreak.Heading),fontWeight=FontWeight.Bold,fontSize=if(follow)22.sp else 21.sp,lineHeight=29.sp)
                    Gap(5)
                    Row(Modifier.clickable{vm.edit("stop",s.id)}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                        Caption(listOfNotNull(s.startLocalTime ?: "设置时间",s.durationMinutes?.let{humanMinutes(it.toLong())},s.progress().takeUnless{it in stamp || it=="计划"}).joinToString("   ·   "),Blue)
                    }
                }
                if(follow && !urgent){Space();StopPicture(s,b.trip,d?.primaryCity,Modifier.size(80.dp).clip(Curve))}
            }
            if(follow && d!=null)DepartureWeather(vm,b,d.id)
            if(follow && s==b.current){
                next?.let{
                    Caption("下一站  "+it.title)
                    if(s.dayId==it.dayId && d!=null && hasLegEntry(vm,b,s,it)){
                        var details by rememberSaveable(s.id,it.id){mutableStateOf(false)}
                        LegRow(vm,b,d,s,it,false){details=true}
                        if(details)LegPanel(vm,b,s,it){details=false}
                    }
                }
                Strip{
                    Action("晚了30分钟",Icons.Rounded.Schedule,true){vm.delayNow(b,s,30)}
                    Action("告诉 AI 有变化",Icons.Rounded.AutoAwesome){vm.openAssistant(null,"当天")}
                }
                if(vm.lastAuto.any{it.before?.str("tripId")==b.trip.id})Action("撤销调整",Icons.Rounded.Undo){vm.undo(true)}
            }
            if(follow && !urgent){
                val beats=remember(s,d,b.trip.defaultTimezoneId){s.beats().ifEmpty{s.pacing(d,b.trip.defaultTimezoneId)}}
                var mark by rememberSaveable(s.id){mutableIntStateOf(0)}
                if(beats.isNotEmpty()){
                    Column(Modifier.fillMaxWidth().background(C.primaryContainer,Curve).padding(14.dp)){
                        val step=beats[mark.coerceIn(beats.indices)]
                        Caption("站内导览  ${mark+1}/${beats.size}  ·  "+step.origin,Blue)
                        Head(step.time+"  "+step.action,17)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            Action("上一步",enabled=mark>0){mark--}
                            Action("详情"){vm.locate(s,"详情")}
                            Action("下一步",enabled=mark<beats.lastIndex){mark++}
                        }
                    }
                    Gap(14)
                }
                Strip{
                    b.route.take(i.coerceAtLeast(0)).lastOrNull { it.status != ItemStatus.SKIPPED }
                        ?.let { z -> Action("上一站") { vm.locate(z, "跟走") } }
                    b.route.drop(i+1).firstOrNull { it.status != ItemStatus.SKIPPED }
                        ?.let { z -> Action("预览下一站") { vm.locate(z, "跟走") } }
                }
            }
            if(follow && ticket!=null){
                val danger=margin!=null && (live || guide.via!=null) && margin.slack<0
                val accent=if(danger)C.error else Blue
                Column(Modifier.fillMaxWidth().background(Tint,Curve).clickable {vm.locate(ticket,"票宿")}.padding(16.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Icon(if(ticket.art(b.trip)==Scene.FERRY)Icons.Rounded.DirectionsBoat else Icons.Rounded.Train,null,tint=accent)
                        Space()
                        Box(Modifier.weight(1f)){Head(ticket.service ?: ticket.title,16)}
                        Caption("看票",Blue);Icon(Icons.Rounded.ChevronRight,null,tint=Blue)
                    }
                    Gap(12)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Caption("最晚出发")
                            Head(if(margin==null)"待核" else guide.clock(margin.leave),if(urgent)34 else 29,accent)
                        }
                        Icon(Icons.Rounded.East,null,tint=Sub)
                        Column(Modifier.weight(1f),horizontalAlignment=Alignment.End) {
                            Caption(if(ticket.art(b.trip)==Scene.FERRY)"计划开船" else "计划发车")
                            Head(if(margin==null)ticket.startLocalTime ?: "待定" else guide.clock(margin.departure),25)
                        }
                    }
                    Gap(7);Head(ticket.destination(),16)
                    Caption(listOfNotNull(b.plannedApproach(ticket)?.let{"路上约 $it 分"},ticket.gate?.let{"提前 $it 分进站"}).joinToString("  ·  "))
                    if(margin!=null && (live || guide.via!=null)){
                        Gap(11);Line();Gap(9)
                        val base=if(live)"现在直达" else "按计划 ${guide.clock(margin.arrival.minusMinutes(ticket.approach!!.toLong()))} 离开"
                        Caption(base+(if(crowded)"\n" else "，")+"预计 ${guide.clock(margin.arrival)} 到站",Ink)
                        Head(when{
                            margin.arrival>=margin.departure->"可能误车，请核对班次"
                            danger->"占用 ${-margin.slack} 分钟进站缓冲"
                            else->if(live)"可用 ${margin.slack} 分钟" else "计划余量 "+if(margin.slack>=60)"${margin.slack/60} 小时 ${margin.slack%60} 分" else "${margin.slack} 分钟"
                        },17,if(danger)accent else Ink)
                        if(danger)Action("直接导航到站",Icons.Rounded.NearMe){vm.navigate(ticket)}
                    } else if (b.skippedOrigin(ticket)) Caption("中途有站已跳过，请重新核对进站路程")
                    else if(margin==null) Caption("日期、路耗或进站时间待核实")
                }
            }
            if(follow && next!=null)Row(Modifier.fillMaxWidth().clickable{vm.locate(next,"详情")}.padding(vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
                StopPicture(next,b.trip,b.day(next.dayId)?.primaryCity,Modifier.size(58.dp).clip(Curve));Space(12)
                Column(Modifier.weight(1f)){Caption("查看下一站   ${next.startLocalTime.orEmpty()}");Head(next.title,17)}
                Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
            }
            s.boardingLabel(b.day(s.dayId))?.let{Caption(it,Blue)}
            if(s.type==ItemType.TRANSIT)Head(listOfNotNull(s.service,if(s.purchased==true)"已购票" else "待核票",s.gate?.let{"提前 $it 分进站"}).joinToString(" · "),16,Blue)
            fun displayTime(raw:String)=runCatching {
                val zone=ZoneId.of(s.timezoneId ?: d?.timezoneId ?: b.trip.defaultTimezoneId)
                Instant.parse(raw).atZone(zone).format(java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm"))
            }.getOrDefault(raw)
            listOfNotNull(s.boarding?.let { "上车  $it" },s.dropoff?.let { "下车  $it" },s.address,s.notes,s.openingHoursRaw,s.priceNote,s.nights?.let { "住 $it 晚" },s.actualCostMinor?.let { "实付 ${moneyAmount(it,s.currency ?: b.trip.baseCurrency)} ${s.currency ?: b.trip.baseCurrency}" },s.arrivedAt?.let { "实际到达 ${displayTime(it)}" },s.actualCompletedAt?.let { "完成 ${displayTime(it)}" }).forEach {Text(it)}
            s.clockZones(d,b.trip.defaultTimezoneId)?.let { Caption("两地当地时间  $it") }
            legacy.firstOrNull { it.itemId==s.id }?.let { old ->
                val text=listOfNotNull(old.departurePlace,old.arrivalPlace,old.serviceNumber,old.bookingNote).joinToString(" · ")
                if(text.isNotBlank())Caption("原票据  $text")
                listOf(
                    Triple("原出发",old.departureLocalDateTime,old.departureTimezoneId),
                    Triple("原到达",old.arrivalLocalDateTime,old.arrivalTimezoneId)
                ).forEach { (label,clock,zone)->
                    if(!clock.isNullOrBlank() || !zone.isNullOrBlank())Caption(listOfNotNull(label,clock?.replace('T',' '),zone).joinToString("  "))
                }
            }
            if(s.reminderEnabled) Caption("提前 ${s.reminderMinutesBefore} 分提醒 · 需系统权限和有效日期")
            Line()
            if(follow)Strip{
                if(i>0)Action("上一步"){vm.locate(b.route[i-1],"详情")}
                Action("编辑"){vm.edit("stop",s.id)}
                Action("票夹"){vm.go("票宿")}
            }
            if(follow && s==b.current && s.status in setOf(ItemStatus.PLANNED,ItemStatus.ACTIVE))Strip {
                Action("多待 15 分"){vm.change(b,listOf(Op("stop",s.id,mapOf("durationMinutes" to ((s.durationMinutes ?: 0)+15).toString()))),true)}
                Action("跳过"){vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "SKIPPED"))),s.protected()){if(follow && next!=null)vm.locate(next,"跟走")}}
            }
            if(!follow && s.type in listOf(ItemType.TRANSIT,ItemType.HOTEL))Menu("查看凭证",icon=Icons.Rounded.ConfirmationNumber){vm.locate(s,"票宿")}
            if(d!=null && !follow)Menu("行程地图",icon=Icons.Rounded.Map){vm.openMap=true;vm.anchor++;vm.toDay()}
            Menu("复制目的地",s.destination(),Icons.Rounded.ContentCopy){vm.nav.copyAddress(s);vm.report("已复制")}
            Menu("加入收藏",icon=Icons.Rounded.BookmarkBorder){vm.edit("place",seed=mapOf("name" to s.title,"city" to s.city.orEmpty(),"address" to s.address.orEmpty()))}
        }
    }
}
