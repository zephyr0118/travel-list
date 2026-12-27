package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.travelConditions
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.delay

@Composable internal fun RefreshOnce(s:Studio){
    val count=s.unresolvedCount
    if(count>0)Caption(if(s.freshOnce)"本次可重新发送 $count 项结果未知的检索，可能重复计费。"
        else "此前有 $count 项检索结果未知。默认跳过相同查询，保留待核说明。",C.error)
    Row(Modifier.fillMaxWidth().toggleable(s.freshOnce,role=Role.Checkbox){s.freshOnce=it}
        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Checkbox(s.freshOnce,null);Space()
        Column {
            Text("仅这次重新核查",fontSize=14.sp)
            Caption("跳过已查的公开资料和相同截图的导入结果，可能再次计费。")
        }
    }
}

/** Display timestamps are separate from receipt times. A reply received while
 * another screen is open is not a visible reply. Do not infer timings after a
 * process restart or when the user is paging through older conversations. */
internal class DisplayTimes(ctx:Context) {
    private val data=ctx.getSharedPreferences("along-frame-times-61",0)
    private var activeId:String?=null
    fun begin(task:PlanningTask){activeId=task.id}
    fun visible(task:PlanningTask,artifact:Boolean,editable:Boolean,verified:Boolean,
                now:Long=System.currentTimeMillis()){
        if(task.id!=activeId)return
        val delta=(now-task.startedAt).coerceAtLeast(0L)
        val update=data.edit()
        var changed=false
        fun mark(label:String,shown:Boolean){
            val key=task.id+"."+label
            if(shown && !data.contains(key)){
                update.putLong(key,delta)
                changed=true
            }
        }
        mark("feedback",true)
        mark("result",artifact)
        mark("editable",editable)
        mark("verified",verified)
        if(changed)update.apply()
    }
    fun read(id:String,label:String):Long?=data.getLong("$id.$label",-1L).takeIf{it>=0}
    fun clear(session:String?=null){
        val edit=data.edit()
        data.all.keys.filter{session==null || it.startsWith("$session-")}.forEach{edit.remove(it)}
        edit.apply()
    }
}

@Composable private fun ObserveFrame(s:Studio,j:PlanningTask,artifact:Boolean,editable:Boolean,verified:Boolean){
    LaunchedEffect(j.id,artifact,editable,verified){
        withFrameNanos { s.frames.visible(j,artifact,editable,verified) }
    }
}

/** A tall card can intersect the viewport while its result is still below the
 * fold. Measure the actual excerpt, route, draft or review control instead. */
@Composable internal fun Modifier.planningVisibility(
    s:Studio,j:PlanningTask?,result:Boolean=false,editable:Boolean=false,verified:Boolean=false
):Modifier{
    if(j==null)return this
    var visible by remember(j.id){mutableStateOf(false)}
    if(visible)ObserveFrame(s,j,result && j.firstResultMs!=null,editable && j.firstEditableMs!=null,
        verified && j.verifiedMs!=null)
    return onGloballyPositioned{
        val bounds=it.boundsInWindow()
        visible=!bounds.isEmpty && bounds.height>=minOf(it.size.height/2f,24f)
    }
}

@Composable fun PlanningDraftVisible(s:Studio){
    val t=s.thread.turns.lastOrNull()?.takeIf{it.at==s.activeProposal && it.plan!=null} ?: return
    val task=t.task ?: return
    ObserveFrame(s,task,task.firstResultMs!=null,task.firstEditableMs!=null,task.verifiedMs!=null)
}

private fun Long.elapsedLabel():String{
    val seconds=(this/1000).coerceAtLeast(0)
    return if(seconds==0L)"不足 1 秒" else if(seconds<60)"${seconds}秒" else "${seconds/60}分${seconds%60}秒"
}

/** This node alone ticks. The journal and list are not updated by a timer. */
@Composable private fun WaitingSince(j:PlanningTask){
    val recent=j.events.lastOrNull()?.at ?: j.startedAt
    var now by remember(j.id){mutableLongStateOf(System.currentTimeMillis())}
    LaunchedEffect(j.id){while(true){delay(1000);now=System.currentTimeMillis()}}
    val elapsed=(now-j.startedAt).elapsedLabel()
    if(now-recent<30_000L){
        Caption("已用 $elapsed")
    }else{
        val work=j.activeWork.values
        val details=when(work.size){
            0->when(j.events.lastOrNull()?.stage){
                PlanningStage.REQUEST,PlanningStage.LOCAL->"正在整理本机资料"
                PlanningStage.ROUTE->"正在核对站间交通"
                PlanningStage.SEARCH->"正在等候检索资料"
                PlanningStage.VALIDATE->"正在复核行程"
                PlanningStage.GUIDE->"正在补充分时建议"
                PlanningStage.APPLY->"正在保存调整"
                else->"仍在等待回复"
            }
            1->work.first()
            else->work.first()+"等 ${work.size} 组任务"
        }
        Caption("已用 $elapsed · $details")
        Caption(if(j.firstResultMs!=null)"成果已保留，可离开此页" else "等待期间可离开此页")
    }
}

@Composable fun PlanningResume(vm:MainViewModel) {
    val s=vm.studio
    val link=s.resumeLink ?: return
    val t=link.turn
    val task=t.task ?: return
    val status=when{
        task.running->"沿途 AI · 正在处理"
        task.resumable->"沿途 AI · "+task.state.label
        t.plan!=null->"草案可查看"
        else->"查看上次回复"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp).clip(Curve)
        .background(Tint).clickable{s.returnToTask()}.padding(start=14.dp,top=9.dp,bottom=9.dp,end=4.dp),
        verticalAlignment=Alignment.CenterVertically){
        if(task.running)CircularProgressIndicator(Modifier.size(20.dp),color=Blue,strokeWidth=2.dp)
        else Icon(Icons.Rounded.AutoAwesome,null,Modifier.size(20.dp),tint=Blue)
        Space(12)
        Column(Modifier.weight(1f)){
            Head(status,15,Blue)
            Text(task.events.lastOrNull()?.message ?: t.question,color=Sub,fontSize=13.sp,
                lineHeight=20.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(task.running)Icon(Icons.Rounded.ChevronRight,"回到任务",Modifier.padding(10.dp),tint=Blue)
        else IconButton(onClick=s::dismissResume){Icon(Icons.Rounded.Close,"隐藏任务提示",tint=Sub)}
    }
}

/** Kept outside the scrollable history. The composer hosts Stop until the
 * user types a follow-up and its send button takes that position. */
@Composable internal fun ActivePlanningBar(s:Studio,t:Exchange,jump:()->Unit){
    val task=t.task ?: return
    val draft=t.plan?.takeIf{s.owner==null}
    val typing=s.mode=="对话" && s.input.isNotBlank()
    Line()
    if(s.awaitingNetwork){
        var confirming by remember(task.id){mutableStateOf(false)}
        Row(Modifier.fillMaxWidth().padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){Caption("检索仍在等待，下一步未发出")}
            Action("联网后继续",Icons.Rounded.Refresh){confirming=true}
        }
        if(confirming)AlertDialog(onDismissRequest={confirming=false},title={Head("继续剩余安排？")},
            text={Text("保留本机已有成果，只发送尚未发出的下一步。正在等待的检索不会重发。继续生成可能产生新的费用。")},
            confirmButton={Action("确认继续",filled=true){confirming=false;s.confirmConnection()}},
            dismissButton={Action("继续等待"){confirming=false}})
    }
    val editable=draft!=null && task.firstEditableMs!=null && !s.committing
    Row(Modifier.fillMaxWidth().planningVisibility(s,task,editable,editable).padding(start=12.dp,end=10.dp,top=5.dp),
        verticalAlignment=Alignment.CenterVertically){
        if(s.committing){
            CircularProgressIndicator(Modifier.size(18.dp),color=Blue,strokeWidth=2.dp)
            Space()
            Caption("正在保存已核对的调整")
        }else{
            Row(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(12.dp))
                .background(if(draft!=null)Tint else C.surface)
                .clickable{if(draft!=null)s.preview(t) else jump()}
                .padding(horizontal=9.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(if(draft!=null)Icons.Rounded.Route else Icons.Rounded.ArrowDownward,
                    null,Modifier.size(18.dp),tint=Blue)
                Space(5)
                Text(if(draft!=null)"查看 ${draft.days.size} 天草案" else "回到当前进展",
                    Modifier.weight(1f),fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium,
                    maxLines=2,overflow=TextOverflow.Ellipsis,color=Blue)
                if(draft!=null)Icon(Icons.Rounded.ChevronRight,null,Modifier.size(18.dp),tint=Blue)
            }
            if(s.readingHistory && draft!=null)
                IconButton(onClick=jump){Icon(Icons.Rounded.ArrowDownward,"回到当前进展",tint=Blue)}
            Space(4)
            Action("暂停",Icons.Rounded.Pause){s.pause()}
            if(typing)Action("停止",Icons.Rounded.Stop){s.cancel()}
        }
    }
}

@Composable private fun EventLine(event:PlanningEvent,fresh:Boolean,j:PlanningTask,showTime:Boolean,open:Boolean,modifier:Modifier=Modifier,onOpen:(Boolean)->Unit){
    var overflow by remember(j.id,event.seq){mutableStateOf(false)}
    val expandable=overflow || open || event.evidence.isNotEmpty()
    val click=if(!expandable)Modifier else Modifier.clip(RoundedCornerShape(10.dp))
        .clickable(onClickLabel=if(open)"收起摘要" else "展开全文和出处"){onOpen(!open)}
    Column(Modifier.fillMaxWidth()){
        Row(modifier.fillMaxWidth().then(click).padding(vertical=4.dp),verticalAlignment=Alignment.Top){
            val c=when{
                fresh && event.state==PlanningState.INTERRUPTED->C.error
                fresh->Blue
                else->Sub
            }
            Box(Modifier.padding(top=7.dp).size(7.dp).background(c,CircleShape))
            Space(10)
            val count=if(event.completed!=null && event.total!=null)"   ${event.completed} / ${event.total}" else ""
            Text(event.message+count,Modifier.weight(1f),fontSize=14.sp,lineHeight=21.sp,color=if(fresh)Ink else Sub,
                fontWeight=if(fresh)FontWeight.Medium else FontWeight.Normal,
                maxLines=if(open)Int.MAX_VALUE else 2,overflow=TextOverflow.Ellipsis,
                onTextLayout={if(!open)overflow=it.hasVisualOverflow})
            if(expandable){
                Space(4)
                Icon(if(open)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if(open)"收起这条进展" else "展开这条进展",Modifier.size(20.dp),tint=Blue)
            }
            if(showTime){Space(8);Caption((event.at-j.startedAt).elapsedLabel())}
        }
        if(open && event.evidence.isNotEmpty())Box(Modifier.padding(start=13.dp)){
            EvidenceLinks(event.evidence,event.reportId?.let{j.sourceDetails[it]}.orEmpty())
        }
    }
}

@Composable private fun LiveReply(s:Studio,j:PlanningTask){
    val text=readable(s.live)
    if(text.isNotBlank() && text !in j.events.takeLast(4).map{it.message} &&
        text.none{it=='{' || it=='[' || it=='<'} && !executionClaim.containsMatchIn(text)){
        Gap(6)
        Text(text,fontSize=14.sp,lineHeight=21.sp,color=Ink,maxLines=5,overflow=TextOverflow.Ellipsis)
    }
}

/** Display-only excerpts. No execution or tool decision depends on them. */
internal fun constraintEcho(q:String):String{
    val stated=q.substringBefore("\n默认偏好")
    val clauses=stated.split(Regex("""[，。；,;\n]""")).map{it.trim()}.filter(String::isNotEmpty)
    val timed=Regex("""\d{1,2}[:：点时]|[一二三四五六七八九十两]+点""")
    val exact=clauses.filter{it.length<=36 && timed.containsMatchIn(it)}
    val length=Regex("""(?<![第0-9一二两三四五六七八九十])[0-9一二两三四五六七八九十]+[天日]""")
    val duration=length.find(stated)?.value
    val opening=clauses.firstOrNull()?.takeIf{it.length<=30 &&
        (length.containsMatchIn(it) || '、' in it) && it !in exact}
    val preferences=clauses.filter{it.length<=22 &&
        (it.startsWith("别把") || it.startsWith("不要") || it.startsWith("不去") ||
            it.startsWith("少走") || "公交" in it || "火车" in it)}
    val known=travelConditions(stated,false).filterNot{it=="按本次节奏" || it=="少步行 · 留休息" ||
        it.endsWith("天") || it.endsWith("日") || it in opening.orEmpty()}
    val separate=duration?.takeUnless{it in opening.orEmpty()}
    return (listOfNotNull(opening,separate)+known+exact+preferences).distinct().joinToString(" · ").take(128)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun TaskCard(s:Studio,t:Exchange,latest:Boolean,book:Book?=null){
    val j=t.task ?: return
    val running=latest && j.running && s.busy
    var expanded by rememberSaveable(j.id){mutableStateOf(false)}
    var moreRoute by rememberSaveable(j.id){mutableStateOf(false)}
    var pinned by rememberSaveable(j.id){mutableStateOf<Long?>(null)}
    var showThrough by rememberSaveable(j.id){mutableLongStateOf(0L)}
    var historySize by rememberSaveable(j.id){mutableIntStateOf(20)}
    LaunchedEffect(running,s.readingHistory){
        if(running && !s.readingHistory){
            expanded=false
            moreRoute=false
            pinned=null
        }
    }
    val current=j.takeIf{latest}
    val fresh=latest && t.state !in setOf("已采纳","已拒绝","已撤销")
    val draft=t.plan?.takeIf{fresh && s.owner==null}
    val allEvents=j.events.asReversed()
    // Freeze the piece of the journal the user opened. New entries remain
    // reachable from the top without moving the passage being read.
    val events=if(expanded && showThrough>0L)allEvents.dropWhile{it.seq>showThrough} else allEvents
    // Fold transient waiting states after they have ended. The expanded
    // journal preserves every event, including unsuccessful attempts.
    val recentLines=when{
        expanded->events.take(historySize)
        !latest->events.take(1)
        else->events.asSequence().filterIndexed{i,event->
            i==0 || event.artifactId!=null && event.artifactId !in setOf("route","draft","answer")
        }.distinctBy{it.message}.take(3).toList()
    }
    val reading=if(!expanded && latest)events.firstOrNull{it.seq==pinned} else null
    val lines=if(reading!=null && reading !in recentLines)recentLines.take(2)+reading else recentLines
    val highlight=lines.firstOrNull()?.takeIf{!expanded &&
        (running || j.state==PlanningState.INTERRUPTED || j.state==PlanningState.INCOMPLETE)}
    @Composable fun progressLine(event:PlanningEvent){
        key(event.seq){
            val evidence=event.artifactId!=null && event.artifactId !in setOf("route","draft","changes","answer")
            val marker=Modifier.planningVisibility(s,current?.takeIf{evidence},result=true)
            EventLine(event,event.seq==j.lastSeq,j,expanded,event.seq==pinned,marker){open->
                if(open){
                    pinned=event.seq
                    if(running)s.readingHistory=true
                }else if(pinned==event.seq)pinned=null
            }
        }
    }
    val planVisible=draft!=null && (running || !s.busy)
    // A restored card may display an inherited route or draft before this
    // task has contributed anything. Do not count it as freshly produced.
    val routeNew=j.events.any{it.artifactId=="route"}
    val draftNew=j.firstEditableMs!=null
    val shape=RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxWidth().background(Tint,shape).padding(horizontal=14.dp,vertical=10.dp)){
        Row(Modifier.fillMaxWidth().planningVisibility(s,current,verified=!j.running).heightIn(min=48.dp).clickable{
            expanded=!expanded
            if(expanded){
                showThrough=j.lastSeq
                historySize=20
                if(running)s.readingHistory=true
            }
        },
            verticalAlignment=Alignment.CenterVertically){
            if(running)CircularProgressIndicator(Modifier.size(18.dp),color=Blue,strokeWidth=2.dp)
            else Icon(if(j.resumable)Icons.Rounded.PauseCircle else Icons.Rounded.AutoAwesome,null,Modifier.size(18.dp),tint=Blue)
            Space()
            Column(Modifier.weight(1f)){
                Head(if(running)"沿途 AI · 处理中" else j.state.label,15,Blue)
                if(running)WaitingSince(j)
            }
            if(events.size>lines.size || expanded)Caption(if(expanded)"收起" else "${events.size} 条进展")
            Icon(if(expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                if(expanded)"收起进展" else "展开进展",tint=Sub)
        }
        if(running && t.category=="对话"){
            val requested=remember(t.question){constraintEcho(t.question)}
            if(requested.isNotBlank())Row(Modifier.fillMaxWidth()){
                Caption("本次要求",Blue)
                Space()
                FlowRow(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    requested.split(" · ").forEach{part->Caption(part,Blue)}
                }
            }
        }
        if(highlight!=null)progressLine(highlight)
        if(fresh && !running && !s.busy && !expanded && s.mode=="对话" &&
            t.state !in setOf("已采纳","已拒绝","已撤销") && s.images.isEmpty() && s.input.isBlank()){
            val choices=remember(s.thread.id,t.at,j.lastSeq,book){if(book==null)emptyList() else s.choicesFor(t)}
            if(choices.isNotEmpty()){
                Caption("以下安排需要另选调整范围。切换后先预览。",Blue)
                choices.forEach{choice->
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(choice.note,Modifier.weight(1f),fontSize=14.sp,lineHeight=20.sp,
                            color=Ink,maxLines=3,overflow=TextOverflow.Ellipsis)
                        Space()
                        Action("改到第 ${choice.number} 天"){s.switchPreview(t,choice)}
                    }
                }
            }
        }
        if(expanded && allEvents.size>events.size){
            Action("查看新增的 ${allEvents.size-events.size} 条进展",Icons.Rounded.ArrowUpward){
                showThrough=j.lastSeq
            }
        }
        if(j.route.isNotEmpty() && (latest || expanded)){
            Gap(6)
            var clipped by remember(j.id,j.route){mutableStateOf(false)}
            val fold=!expanded && (moreRoute || clipped)
            val routeClick=if(!fold)Modifier else Modifier.clickable {
                moreRoute=!moreRoute
                if(moreRoute && running)s.readingHistory=true
            }
            Column(Modifier.fillMaxWidth().planningVisibility(s,current,result=routeNew).then(routeClick)){
                Text(j.route.joinToString(" → "),fontSize=15.sp,lineHeight=23.sp,color=Ink,fontWeight=FontWeight.Medium,
                    maxLines=if(expanded || moreRoute)Int.MAX_VALUE else 2,overflow=TextOverflow.Ellipsis,
                    onTextLayout={if(!expanded && !moreRoute)clipped=it.hasVisualOverflow})
                val title=if(j.running)"候选路线 · 可调整" else "规划时的候选路线"
                Row(Modifier.fillMaxWidth()){
                    Caption(title)
                    if(fold){Space();Caption(if(moreRoute)"收起路线" else "查看完整路线",Blue)}
                }
            }
        }
        if(planVisible){
            Gap(6)
            Column(Modifier.fillMaxWidth().planningVisibility(s,current,result=draftNew,editable=draftNew)
                .clip(RoundedCornerShape(12.dp)).background(C.surface)
                .padding(horizontal=12.dp,vertical=4.dp)){
                Row(Modifier.fillMaxWidth().clickable(enabled=!s.committing){s.preview(t)}
                    .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Head(if(j.running)"先看已排好的 ${draft.days.size} 天" else "查看草案 · ${draft.days.size} 天",15,Blue)
                        if(j.running)Caption("未定稿 · 编辑时将暂停补充")
                    }
                    Icon(Icons.Rounded.ChevronRight,null,tint=Blue)
                }
                val dates=when{
                    expanded->draft.days
                    running->draft.days.takeLast(1)
                    else->draft.days.take(2)
                }
                dates.forEach { d->
                    val names=remember(d){d.compactRoute()}
                    Row(Modifier.fillMaxWidth().clickable(enabled=!s.committing,onClickLabel="查看第 ${d.dayIndex} 天"){
                        s.preview(t,d.dayIndex)
                    }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("D${d.dayIndex}  $names",Modifier.weight(1f),fontSize=14.sp,lineHeight=20.sp,
                            color=Ink,maxLines=if(expanded)Int.MAX_VALUE else 2,overflow=TextOverflow.Ellipsis)
                        if(draft.days.size>1)Icon(Icons.Rounded.ChevronRight,null,Modifier.size(17.dp),tint=Sub)
                    }
                }
            }
            Gap(5)
        }
        lines.forEach{if(it!=highlight)progressLine(it)}
        if(expanded && events.size>lines.size){
            val step=minOf(20,events.size-lines.size)
            Action("查看更早的 $step 条进展",Icons.Rounded.ExpandMore){historySize+=step}
        }
        if(running || fresh && !s.busy && (j.resumable || j.state==PlanningState.STOPPED || draft!=null))Gap(6)
        if(running){
            LiveReply(s,j)
        }else if(fresh && !s.busy && (j.resumable || j.state==PlanningState.STOPPED || draft!=null)){
            Strip{
                if(j.resumable || j.state==PlanningState.STOPPED)
                    Action(when{
                        j.resumeGuide && draft!=null->"继续补齐"
                        j.reviewing && draft!=null->"继续复核"
                        else->"继续处理"
                    },Icons.Rounded.PlayArrow,true){s.resume(t)}
                if(t.category=="对话")Action("重新规划",Icons.Rounded.Refresh){s.resume(t,true)}
            }
        }
    }
    Gap(10)
}
