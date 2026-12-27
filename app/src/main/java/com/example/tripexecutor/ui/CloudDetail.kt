package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    LazyColumn(Modifier.fillMaxSize().testTag("cloud:history"),
        contentPadding=PaddingValues(17.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        item{
            Head("沿途为你规划",25)
            Caption("云端结果保留 7 天，取回后可在本机继续阅读和编辑。")
            Strip {
                listOf("全部","进行中","未读","有成稿").forEachIndexed{i,title->
                    Action(title,filled=i==filter){filter=i}
                }
                Action("同步",Icons.Rounded.Refresh,enabled=cloud.canSync){cloud.synchronize()}
            }
            if(cloud.warning.isNotBlank())Caption(cloud.warning,C.error)
            if(cloud.privateMode)Caption("本机模式中，暂不连接云端。")
        }
        if(displayed.isEmpty())item{
            Gap(28)
            Head(if(!cloud.ready)"正在读取本机记录" else if(filter==0)"还没有规划" else "暂无符合条件的记录",19)
            if(filter==0){
                Caption("在沿途 AI 里说出想去的地方，收到回执就能关机。")
                Action("开始新旅行",Icons.Rounded.Add,true){vm.newWish()}
            }
        }
        items(displayed,key={it.key}){job->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Tint)
                .clickable{cloud.open(job)}.padding(16.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    if(job.unread){
                        Box(Modifier.size(8.dp).clip(CircleShape).background(Blue));Space(7)
                    }
                    Text(job.label,color=if(job.failure.isNotBlank())C.error else Blue,
                        fontWeight=FontWeight.SemiBold,fontSize=14.sp,modifier=Modifier.weight(1f))
                    Caption(if(job.legacy && job.localOnly)"旧版记录" else cloudTime(job.updated.takeIf{it>0} ?: job.created))
                }
                Gap(7)
                Text(job.displayTitle(vm,job.question),maxLines=2,overflow=TextOverflow.Ellipsis,
                    color=Ink,fontWeight=FontWeight.Bold,fontSize=18.sp,lineHeight=25.sp)
                if(job.brief!=null)Caption(job.brief.overview())
                if(job.legacy)Caption("早期版本的规划")
                val hint=job.failure.ifBlank{job.progress}
                if(hint.isNotBlank()){
                    Gap(6)
                    Text(hint,color=Sub,fontSize=14.sp,lineHeight=21.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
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

@Composable internal fun CloudOverview(vm:MainViewModel,job:CloudJob,result:CloudResult,reading:CloudReadingState){
    val draft=result.draft ?: return
    val book=remember(draft,job.sensitive){draft.cloudMap(if(job.sensitive)"导入｜ALONG" else "ALONG")}
    var day by rememberSaveable(job.resultKey){mutableIntStateOf(reading.day.coerceIn(0,book.days.size))}
    SideEffect{reading.day=day}
    val rows=if(day==0)book.route else book.on("day-"+day)
    val current=book.days.firstOrNull{it.dayIndex==day}
    Strip{
        Action("全程",filled=day==0){day=0}
        book.days.forEach{d->
            Action("D"+d.dayIndex+" "+d.primaryCity.orEmpty(),filled=day==d.dayIndex){day=d.dayIndex}
        }
    }
    if(rows.isNotEmpty()){
        Box(Modifier.fillMaxWidth().height(245.dp).clip(Curve).testTag("cloud:route-map")){
            World(vm,book,rows,245,"draft/cloud/"+job.resultKey+"/"+day){stop->
                val d=book.day(stop.dayId)?.dayIndex ?: 1
                if(job.trip==null)vm.cloud.preview(job,d-1)
            }
        }
        Gap(5)
        Caption(if(current!=null)(current.date ?: "日期待定")+" · "+rows.size+" 站"
            else "全程按天呈现。实线按路网绘制，示意连线不作导航。")
    }
    if(current!=null){
        rows.forEach{stop->
            Row(Modifier.fillMaxWidth().heightIn(min=38.dp).padding(vertical=5.dp)){
                Text(stop.startLocalTime ?: "待定",color=Blue,fontSize=14.sp,modifier=Modifier.width(59.dp))
                Column(Modifier.weight(1f)){
                    Text(stop.title,color=Ink,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                    stop.notes?.takeIf{it.isNotBlank() && it!="建议"}?.let{Caption(it)}
                }
            }
            CloudStationDetails(vm,job,book,stop)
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
    var diagnostic by rememberSaveable(job.key){mutableStateOf(false)}
    var rawQuestion by rememberSaveable(job.key){mutableStateOf(false)}
    LazyColumn(Modifier.fillMaxSize().testTag("cloud:detail"),
        contentPadding=PaddingValues(horizontal=18.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item {
            Caption(if(job.legacy && job.localOnly)"旧版记录" else
                cloudTime(job.created)+" 提交"+if(job.version>0)"   ·   第 "+job.version+" 版" else "")
            Gap(5)
            Head(job.displayTitle(vm,job.label),25)
            if(brief!=null){
                val summary=brief.overview()
                if(summary.isNotBlank()){Caption(summary);Gap(7)}
                Head(job.label,16,Blue)
            }
            if(job.acceptedLabel!=null && job.failure.isEmpty())
                Text(requireNotNull(job.acceptedLabel),Modifier.testTag("cloud:accepted"),color=Blue,
                    fontSize=16.sp,fontWeight=FontWeight.Bold)
            Gap(9)
            CloudStatus(vm,job)
            if(cloud.warning.isNotBlank())Caption(cloud.warning,C.error)
            if(brief!=null && result==null && !job.needsResult){
                if(cloud.loadingDetail==job.resultKey)Caption("正在打开已保存的成稿…",Blue)
                else Action("重新读取成稿",Icons.Rounded.Refresh){cloud.loadDetail(job)}
            }
            CloudControls(vm,job,showPrimary=result==null)
        }
        if(job.canAdd)item{
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Tint).padding(12.dp)){
                if(job.heldSupplement.isNotBlank() && supplement.isBlank())
                    Action("取回未确认的补充"){supplement=job.heldSupplement}
                Field(supplement,"补充要求或替换条件",2){supplement=it}
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Caption(if(job.status=="completed")"沿用本次资料和查询范围生成新版，可能产生新的费用。"
                            else "追加到本次规划，在进度里可以撤回。")
                    }
                    Action("提交补充",filled=true,enabled=supplement.isNotBlank() && cloud.canSync &&
                        !cloud.working(job.key) && job.command==null){
                        val extra=supplement
                        cloud.command(job.key,"supplement",extra){if(supplement==extra)supplement=""}
                    }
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
        if(job.events.isNotEmpty())item {
            val show=events || job.brief==null
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("云端进展",18)}
                Action(if(events)"收起记录" else "最近记录"){events=!events}
            }
            if(show){
                val lines=if(events)job.events else job.events.takeLast(5)
                lines.asReversed().forEachIndexed{i,event->
                    Row(Modifier.fillMaxWidth().padding(vertical=6.dp)){
                        Text(cloudTime(event.ts).takeLast(5),color=if(i==0)Blue else Sub,fontSize=13.sp,
                            modifier=Modifier.width(56.dp))
                        val prefix=if(event.version>0 && event.version!=job.version)"第 "+event.version+" 版 · " else ""
                        Text(prefix+event.message,fontSize=14.sp,lineHeight=22.sp,color=if(i==0)Ink else Sub)
                    }
                }
            }
        }
        if(result!=null){
            if(result.changes.isNotEmpty() && job.trip==null)item{
                Head("本次变化",18)
                result.changes.forEach{Gap(5);Text(it,fontSize=15.sp,lineHeight=23.sp,color=Ink)}
            }
            if(result.notices.isNotEmpty())item{
                Column(Modifier.fillMaxWidth().clip(Curve).background(Tint).padding(14.dp)){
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
                Menu("本机同步记录","任务尾号 "+(job.remote ?: job.key).takeLast(8)+" · 最近事件 "+job.cursor+
                    if(diagnostic)" · 收起" else " · 展开"){diagnostic=!diagnostic}
                if(diagnostic)Caption("进程编号随机生成。提交次数含使用同一编号重新确认回执的请求。")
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

