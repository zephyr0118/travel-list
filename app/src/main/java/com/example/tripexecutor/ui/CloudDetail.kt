package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.serialization.json.*

@Composable internal fun CloudHistory(vm:MainViewModel){
    val cloud=vm.cloud
    val jobs=cloud.history
    var filter by rememberSaveable{mutableIntStateOf(0)}
    val displayed=when(filter){
        1->jobs.filter{it.active || it.command!=null}
        2->jobs.filter{it.unread}
        3->jobs.filter{it.brief!=null}
        else->jobs
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(start=12.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup(),
                horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf("全部","进行中","未读","有成稿").forEachIndexed{i,label->
                    AiTab(label,i==filter){filter=i}
                }
            }
            IconButton(onClick={cloud.synchronize()},enabled=cloud.canSync){
                Icon(Icons.Outlined.Refresh,"同步",Modifier.size(20.dp),tint=if(cloud.canSync)coal else quiet)
            }
        }
        Line()
        key(filter){
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("cloud:history"),
                contentPadding=PaddingValues(horizontal=20.dp,vertical=15.dp)){
                item{
                    Caption("云端保留 7 天，取回后可在本机阅读和编辑。")
                    if(cloud.warning.isNotBlank())Caption(cloud.warning,C.error)
                    if(cloud.privateMode)Caption("本机模式中，暂不连接云端。")
                    Gap(12)
                }
                if(displayed.isEmpty())item{
                    Gap(28)
                    Icon(JourneyIcons.assistant,null,Modifier.size(32.dp),tint=coal)
                    Gap(13)
                    AiSection(if(!cloud.ready)"正在读取本机记录" else if(filter==0)"还没有规划" else "暂无符合条件的记录")
                    if(filter==0 && cloud.ready){
                        Gap(7)
                        Caption("说出想去的地方，收到回执后就可以关机。")
                        Gap(18)
                        TripCapsule("开始新旅行",JourneyIcons.add,black=true){vm.newWish()}
                    }
                }
                items(displayed,key={it.key}){job->
                    Row(Modifier.fillMaxWidth().testTag("cloud:history-row").clickable{cloud.open(job)}
                        .padding(vertical=14.dp),verticalAlignment=Alignment.Top){
                        val icon=when{
                            job.failure.isNotBlank()->Icons.Outlined.Info
                            job.adoptedCurrent->Icons.Outlined.Check
                            job.brief!=null->JourneyIcons.route
                            job.status=="paused"->Icons.Outlined.Pause
                            else->JourneyIcons.assistant
                        }
                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(15.dp)).background(
                            if(job.brief!=null)C.primaryContainer.copy(.54f) else chalk),
                            contentAlignment=Alignment.Center){
                            Icon(icon,null,Modifier.size(21.dp),tint=if(job.failure.isNotBlank())C.error else coal)
                        }
                        Space(12)
                        Column(Modifier.weight(1f)){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                if(job.unread){
                                    Box(Modifier.size(7.dp).clip(CircleShape).background(cyanLine));Space(5)
                                }
                                Text(job.label,color=when{
                                    job.failure.isNotBlank()->C.error
                                    job.active || job.unread->Blue
                                    else->muted
                                },fontWeight=FontWeight.Medium,fontSize=12.sp,lineHeight=18.sp,
                                    modifier=Modifier.weight(1f))
                                Space(4)
                                Caption(if(job.legacy && job.localOnly)"旧版记录" else cloudTime(job.updated.takeIf{it>0} ?: job.created))
                            }
                            Gap(3)
                            Text(job.displayTitle(vm,job.question),maxLines=2,overflow=TextOverflow.Ellipsis,
                                color=coal,fontWeight=FontWeight.SemiBold,fontSize=16.sp,lineHeight=22.sp)
                            val detail=job.failure.ifBlank{job.brief?.overview()?.takeIf{it.isNotBlank()} ?: job.progress}
                            if(detail.isNotBlank() && detail!=job.label){
                                Gap(5)
                                Text(detail,color=Sub,fontSize=13.sp,lineHeight=19.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                    HorizontalDivider(thickness=.6.dp,color=Tint)
                }
            }
        }
    }
}

internal fun StructuredItinerary.cloudMap(source:String):Book{
    val trip=TripEntity("preview",tripName,TripStatus.DRAFT,startDate=startDate,
        defaultTimezoneId=timezone,baseCurrency=currency,createdAt="",updatedAt="")
    val days=days.map{DayEntity("day-"+it.dayIndex,trip.id,it.dayIndex,date=it.date,
        primaryCity=it.city,timezoneId=it.timezoneId,sortOrder=it.dayIndex)}
    val records=buildList {
        this@cloudMap.days.forEachIndexed{i,day->
            var last:ParsedItem?=null
            var prior:ItemEntity?=null
            day.items.forEachIndexed{index,item->
                if(item.alternative)return@forEachIndexed
                val row=item.itineraryRow("station-"+day.dayIndex+"-"+index,trip.id,days[i],index,"",source,
                    trip.baseCurrency,trip.defaultTimezoneId,last,prior)
                add(row)
                last=item;prior=row
            }
        }
    }
    return Book(trip,days,records)
}

/** Match the itinerary's two-line ticket without action targets that would
 * suggest the clock can be edited on this read-only map. */
@Composable private fun AiReadOnlyTicket(stop:ItemEntity,view:StationView,day:DayEntity?,trip:TripEntity){
    val scale=LocalDensity.current.fontScale
    @Composable fun endpoint(place:String,time:String?){
        val stack=scale>1.35f || place.length>10 || time.orEmpty().length>8
        @Composable fun stamp(){
            if(time!=null)Text(time,color=muted,fontSize=14.sp,lineHeight=20.sp,
                textAlign=TextAlign.End,fontWeight=FontWeight.SemiBold)
        }
        if(stack){
            Head(place,16)
            stamp()
        }else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(place,Modifier.weight(1f),color=coal,fontSize=16.sp,lineHeight=21.sp,
                fontWeight=FontWeight.SemiBold)
            Space(8)
            stamp()
        }
    }
    stop.clockZones(day,trip.defaultTimezoneId)?.let{Caption(it)}
    endpoint(view.origin ?: stop.title,view.start)
    stop.durationMinutes?.let{
        val pending=stop.travelWindow!=null && view.start==null
        Text((if(pending)"参考 " else "")+shortMinutes(it.toLong()),
            Modifier.padding(vertical=4.dp),fontSize=12.sp,lineHeight=17.sp,color=muted)
    }
    if(view.destination!=null || view.end!=null){
        if(stop.durationMinutes==null)Gap(8)
        endpoint(view.destination.orEmpty(),view.end ?: "到达待核".takeIf{stop.arrivalTimezoneId!=null})
    }
    stop.boardingLabel(day)?.let{Gap(6);Caption(it,Blue)}
}

@Composable internal fun CloudOverview(vm:MainViewModel,job:CloudJob,result:CloudResult,reading:CloudReadingState){
    val draft=result.draft ?: return
    val book=remember(draft,job.sensitive){draft.cloudMap(if(job.sensitive)"导入｜ALONG" else "ALONG")}
    var day by rememberSaveable(job.resultKey){mutableIntStateOf(reading.day.coerceIn(0,book.days.size))}
    SideEffect{reading.day=day}
    val rows=if(day==0)book.route else book.on("day-"+day)
    val current=book.days.firstOrNull{it.dayIndex==day}
    val numbers=remember(rows){rows.stationNumbers()}
    var selected by rememberSaveable(job.resultKey){mutableStateOf<String?>(null)}
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
        horizontalArrangement=Arrangement.spacedBy(7.dp)){
        AiTab("全程",day==0){day=0;selected=null}
        book.days.forEach{d->
            AiTab("D"+d.dayIndex+" "+d.primaryCity.orEmpty(),day==d.dayIndex,
                Modifier.testTag("cloud:map-day-"+d.dayIndex)){
                day=d.dayIndex;selected=null
            }
        }
    }
    if(rows.isNotEmpty()){
        Gap(6)
        Box(Modifier.fillMaxWidth().height(245.dp).clip(RoundedCornerShape(22.dp)).testTag("cloud:route-map")){
            World(vm,book,rows,245,"draft/cloud/"+job.resultKey+"/"+day){stop->
                selected=stop.id
                day=book.day(stop.dayId)?.dayIndex ?: day
            }
        }
        Gap(9)
        Caption(if(current!=null)(current.date ?: "日期待定")+" · "+rows.size+" 站"
            else "选择一天或地图上的地点查看安排。示意连线不作导航。")
    }
    val chosen=rows.firstOrNull{it.id==selected}
    if(chosen!=null){
        AiSheet(onDismissRequest={selected=null},title={
            Text(chosen.title,fontSize=20.sp,lineHeight=27.sp,fontWeight=FontWeight.SemiBold,
                color=coal,maxLines=2,overflow=TextOverflow.Ellipsis)
        },text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                val view=chosen.stationView(numbers[chosen.id],day=book.day(chosen.dayId),
                    defaultZoneId=book.trip.defaultTimezoneId)
                val ticket=view.face==StopFace.TICKET
                Caption(listOfNotNull(view.category,view.clock.takeUnless{ticket},chosen.city).joinToString("  ·  "))
                if(ticket){
                    Gap(8)
                    AiReadOnlyTicket(chosen,view,book.day(chosen.dayId),book.trip)
                }
                chosen.notes?.takeIf{it.isNotBlank() && it!="建议"}?.let{
                    Gap(8)
                    Text(it,fontSize=15.sp,lineHeight=23.sp,color=Ink)
                }
                Gap(7)
                CloudStationDetails(vm,job,book,chosen)
            }
        },confirmButton={
            TripCapsule(job.primaryAction(),JourneyIcons.route,black=true,enabled=!job.replacingDraft){
                selected=null
                vm.cloud.preview(job,(day-1).coerceAtLeast(0))
            }
        })
    }
    if(current!=null){
        Gap(12)
        rows.forEach{stop->
            key(stop.id){
                val view=remember(stop,current,book.trip.defaultTimezoneId,numbers[stop.id]){
                    stop.stationView(numbers[stop.id],day=current,defaultZoneId=book.trip.defaultTimezoneId)
                }
                // This map is read-only until the editable copy is explicitly
                // opened. Use the real journey thumbnail and station typography,
                // without advertising a pencil that would edit the wrong trip.
                Row(Modifier.fillMaxWidth().clickable(onClickLabel="查看"+stop.title){selected=stop.id}
                    .padding(vertical=7.dp),verticalAlignment=Alignment.Top){
                    StationPhoto(stop,book.trip,stop.city ?: current.primaryCity,view)
                    Space(12)
                    Column(Modifier.weight(1f)){
                        Text(view.category,color=view.tint(),fontSize=12.sp,lineHeight=18.sp,fontWeight=FontWeight.Medium)
                        Gap(3)
                        val ticket=view.face==StopFace.TICKET
                        if(ticket)AiReadOnlyTicket(stop,view,current,book.trip) else{
                            Text((view.number?.let{"$it."} ?: "")+stop.title,color=coal,
                                fontSize=16.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold)
                        }
                        val clock=view.clock.takeUnless{ticket}
                        val note=stop.notes?.takeIf{it.isNotBlank() && it!="建议"}
                        if(clock!=null || note!=null){
                            Gap(6)
                            Column(Modifier.fillMaxWidth().background(chalk,Curve).padding(10.dp)){
                                clock?.let{Text(it,fontSize=14.sp,lineHeight=19.sp,color=coal,fontWeight=FontWeight.Medium)}
                                if(note!=null){
                                    if(clock!=null)Gap(4)
                                    Text(note,color=Ink,fontSize=14.sp,lineHeight=19.sp,
                                        maxLines=3,overflow=TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                CloudStationDetails(vm,job,book,stop)
                Gap(9)
            }
        }
    }
}

@Composable internal fun CloudDetail(vm:MainViewModel){
    val cloud=vm.cloud
    val job=cloud.selectedJob
    if(job==null){
        Sheet{
            Caption("记录已移除，或授权已切换。")
            Action("查看规划记录"){vm.go("规划记录")}
        }
        return
    }
    val result=cloud.detail
    LaunchedEffect(job.key,job.resultKey,job.resultStatus,job.unread,result!=null){
        if(result==null && job.resultVersion!=null)cloud.loadDetail(job)
        if(job.unread && (job.brief==null || result!=null))cloud.read(job.key)
    }
    if(result!=null)key(job.resultKey){
        CloudReader(vm,job,result){CloudProgressPane(vm,job,result)}
    }else CloudProgressPane(vm,job,null)
}

@Composable private fun CloudProgressPane(vm:MainViewModel,job:CloudJob,result:CloudResult?){
    val cloud=vm.cloud
    val brief=job.brief
    var supplement by remember(job.key){cloud.pendingSupplement(job)}
    var events by rememberSaveable(job.key){mutableStateOf(false)}
    var through by rememberSaveable(job.key){mutableLongStateOf(0L)}
    var diagnostic by rememberSaveable(job.key){mutableStateOf(false)}
    var rawQuestion by rememberSaveable(job.key){mutableStateOf(false)}
    LazyColumn(Modifier.fillMaxSize().testTag("cloud:detail"),
        contentPadding=PaddingValues(horizontal=20.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(13.dp)){
        item {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Icon(if(brief==null)JourneyIcons.assistant else JourneyIcons.route,null,Modifier.size(22.dp),tint=coal)
                Space(10)
                Caption(if(job.legacy && job.localOnly)"旧版记录" else
                    cloudTime(job.created)+" 提交"+if(job.version>0)"   ·   第 "+job.version+" 版" else "")
            }
            Gap(11)
            Head(job.label,22)
            if(brief!=null){
                val name=job.displayTitle(vm,job.label)
                if(name!=job.label){Gap(5);Head(name,16)}
                val summary=brief.overview()
                if(summary.isNotBlank()){Gap(4);Caption(summary)}
            }
            if(job.acceptedLabel!=null && job.failure.isEmpty()){
                Gap(7)
                Text(requireNotNull(job.acceptedLabel),Modifier.testTag("cloud:accepted"),color=Blue,
                    fontSize=15.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium)
            }
            Gap(9)
            CloudStatus(vm,job,heldInEditor=job.canAdd && supplement==job.heldSupplement)
            if(cloud.warning.isNotBlank())Caption(cloud.warning,C.error)
            if(brief!=null && result==null && !job.needsResult){
                if(cloud.loadingDetail==job.resultKey)Caption("正在打开已保存的成稿…",Blue)
                else Action("重新读取成稿",Icons.Rounded.Refresh){cloud.loadDetail(job)}
            }
            Gap(7)
            CloudControls(vm,job,showPrimary=result==null)
        }
        if(job.canAdd)item{
            val enabled=cloud.canSync && !cloud.working(job.key) && job.command==null
            if(job.heldSupplement.isNotBlank() && supplement.isBlank())
                Action("取回未确认的补充"){supplement=job.heldSupplement}
            AiField(supplement,"补充要求或替换条件",Modifier.testTag("cloud:supplement"),lines=2){supplement=it}
            Gap(7)
            Row(verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Caption(if(job.status=="completed")"沿用现有资料生成新版，可能产生新费用。"
                        else "只补充这次规划，可在进展里撤回。")
                }
                Space(12)
                TripCapsule("提交补充",null,black=true,enabled=supplement.isNotBlank() && enabled){
                    val extra=supplement
                    cloud.command(job.key,"supplement",extra){if(supplement==extra)supplement=""}
                }
            }
        }
        item{
            Row(Modifier.fillMaxWidth().clip(Curve).clickable{rawQuestion=!rawQuestion}
                .heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically){
                Text(job.question,color=Sub,fontSize=14.sp,lineHeight=21.sp,maxLines=if(rawQuestion)Int.MAX_VALUE else 2,
                    overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                Icon(if(rawQuestion)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,"查看原始要求",tint=Sub)
            }
            if(rawQuestion)job.supplements.forEachIndexed{i,extra->Caption("补充 "+(i+1)+" · "+extra)}
        }
        if(job.events.isNotEmpty()){
            val newest=job.events.last().seq
            val extra=if(events)job.events.count{it.seq>through} else 0
            val recent=job.events.asReversed().distinctBy{it.message}
                .filterNot{it.message==job.progress || it.message==job.label}.take(3)
            val lines=if(events)job.events.asReversed().filter{it.seq<=through} else if(brief==null)recent else emptyList()
            item{
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    AiSection("云端进展",Modifier.weight(1f))
                    Action(if(events)"收起记录" else "最近记录",if(events)Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore){
                        events=!events
                        through=newest
                    }
                }
                if(extra>0)Action("查看新增的 "+extra+" 条进展"){through=newest}
                if(!events && recent.isEmpty() && brief==null)
                    Caption("最新进展已显示在上方，点开可看完整记录。")
            }
            itemsIndexed(lines,key={_,event->"event-"+event.seq}){i,event->
                Row(Modifier.fillMaxWidth()){
                    Text(cloudTime(event.ts).takeLast(5),color=muted,fontSize=13.sp,lineHeight=21.sp,
                        modifier=Modifier.widthIn(min=54.dp).padding(end=8.dp))
                    val prefix=if(event.version>0 && event.version!=job.version)"第 "+event.version+" 版 · " else ""
                    Text(prefix+event.message,fontSize=14.sp,lineHeight=21.sp,color=if(i==0)Ink else Sub)
                }
            }
        }
        if(result!=null){
            if(result.changes.isNotEmpty() && job.trip==null)item{
                Head("本次变化",18)
                result.changes.forEach{Gap(5);Text(it,fontSize=15.sp,lineHeight=23.sp,color=Ink)}
            }
            if(result.notices.isNotEmpty())item{
                Column(Modifier.fillMaxWidth().clip(Curve).background(chalk).padding(14.dp)){
                    Head("出发前再核对",16)
                    result.notices.forEach{Gap(4);Caption(it)}
                }
            }
            item{
                CloudStatistics(job,result)
            }
        }
        if(job.traces.isNotEmpty()){
            item{
                Menu("本机同步记录",if(diagnostic)"收起" else "查看请求与恢复情况",Icons.Outlined.Sync){diagnostic=!diagnostic}
                if(diagnostic)Caption("任务尾号 "+(job.remote ?: job.key).takeLast(8)+" · 最近事件 "+job.cursor+
                    "。进程编号随机生成。提交次数含使用同一编号重新确认回执的请求。")
            }
            if(diagnostic)items(job.traces.asReversed()){trace->
                Text(trace.event+if(trace.code!=0)" · HTTP "+trace.code else "",fontSize=14.sp,color=Ink)
                Caption(cloudTime(trace.at)+" · 进程 "+trace.worker+" · 提交 "+trace.attempt+" · 事件 "+trace.seq)
            }
        }
        item{
            Action("全部规划记录",Icons.Rounded.History){vm.go("规划记录")}
            Gap(24)
        }
    }
}

