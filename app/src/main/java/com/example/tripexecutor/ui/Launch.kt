package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.outlined.*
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.*
import java.io.File

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.shadow

@Composable fun RowScope.Shortcut(name:String,icon:ImageVector,active:Boolean=false,click:()->Unit){
    val color=if(active)Blue else Ink
    Column(Modifier.weight(1f).clip(Curve).clickable(onClick=click).padding(vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally){
        Icon(icon,null,Modifier.size(24.dp),color)
        Gap(4);Text(name,fontSize=12.sp,color=color,fontWeight=if(active)FontWeight.Bold else FontWeight.Normal)
    }
}
@Composable fun Navigation(vm:MainViewModel,page:String) {
    Surface(color=C.surface) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=6.dp).selectableGroup(),
            verticalAlignment=Alignment.CenterVertically){
            val large=LocalDensity.current.fontScale>1.35f
            @Composable fun RowScope.tab(name:String,label:String,icon:ImageVector) {
                val current=name==page
                val ink=if(current)coal else Sub
                Column(Modifier.weight(1f).clip(Curve).selectable(current,role=Role.Tab){
                    when {
                        current->Unit
                        name!="助手"->vm.go(name,true)
                        vm.studio.busy->vm.studio.returnToTask()
                        vm.cloud.foreground!=null->vm.cloud.foreground?.let{vm.cloud.open(it)}
                        else->vm.openAssistant()
                    }
                }.heightIn(min=62.dp).padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.Center) {
                    Icon(icon,null,Modifier.size(23.dp),ink)
                    Gap(3)
                    Text(label,fontSize=12.sp,lineHeight=16.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=ink,
                        fontWeight=if(current)FontWeight.Bold else FontWeight.Medium)
                }
            }
            tab("旅行","计划",Icons.Rounded.Explore)
            tab("收藏","收藏",Icons.Rounded.BookmarkBorder)
            tab("助手",when{vm.cloud.active->"云端任务";vm.cloud.unread->"规划完成";large->"AI";else->"沿途 AI"},JourneyIcons.assistant)
            tab("行囊","行囊",Icons.Rounded.WorkOutline)
            tab("我的","我的",Icons.Rounded.Person)
        }
    }
}

@Composable internal fun VoiceButton(onWords:(String)->Unit){
    val ctx=LocalContext.current
    val voice=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(onWords)
    }
    IconButton(onClick={
        try{voice.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE,true))}
        catch(_:android.content.ActivityNotFoundException){android.widget.Toast.makeText(ctx,"设备未安装语音输入服务，可使用键盘输入",android.widget.Toast.LENGTH_SHORT).show()}
    }){Icon(Icons.Rounded.Mic,"语音输入",tint=Blue)}
}

@Composable fun Composer(
    text:String,hint:String,large:Boolean,busy:Boolean,update:(String)->Unit,
    allowSupplement:Boolean=false,canSend:Boolean=true,finishing:Boolean=false,
    tools:(@Composable RowScope.()->Unit)?=null,openTools:(()->Unit)?=null,send:()->Unit
){
    val supplement=busy && allowSupplement && text.isNotBlank()
    val focus=LocalFocusManager.current
    val shape=RoundedCornerShape(24.dp)
    val compact=!large && (WindowInsets.ime.getBottom(LocalDensity.current)>0 || busy || finishing)
    val enabled=!finishing && (busy || canSend)
    val editAllowed=!finishing && (!busy || allowSupplement)
    val submitLabel=when{finishing->"正在保存";supplement->"补充要求";busy->"停止";else->"发送"}
    val submitIcon=when{
        finishing->Icons.Outlined.Schedule
        busy && !supplement->Icons.Rounded.Stop
        else->Icons.Rounded.ArrowUpward
    }
    val edge=if(paper==Color.White)Color(0xFFDCEFF9) else C.outlineVariant
    @Composable fun submit(){
        IconButton(onClick={focus.clearFocus();send()},enabled=enabled){
            Box(Modifier.size(41.dp).background(if(enabled)coal else C.outlineVariant,CircleShape),
                contentAlignment=Alignment.Center){
                Icon(submitIcon,submitLabel,Modifier.size(24.dp),if(enabled)paper else muted)
            }
        }
    }
    Column(Modifier.fillMaxWidth().shadow(9.dp,shape,spotColor=cyanLine.copy(.14f),
        ambientColor=cyanLine.copy(.13f)).clip(shape).background(paper)
        .border(1.6.dp,edge,shape).padding(horizontal=8.dp,vertical=if(compact)4.dp else 8.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            if(compact && !busy && !finishing && openTools!=null){
                IconButton(onClick={focus.clearFocus();openTools()},modifier=Modifier.testTag("ai:tools")){
                    Icon(Icons.Outlined.Widgets,"工具",Modifier.size(20.dp),tint=coal)
                }
            }
            BasicTextField(text,update,Modifier.weight(1f).heightIn(
                min=when{large->96.dp;compact->40.dp;else->50.dp},max=if(compact)98.dp else 148.dp)
                .padding(horizontal=9.dp,vertical=8.dp).testTag("ai:input")
                .semantics{contentDescription=if(large)"攻略内容" else "旅行助手输入"},
                enabled=editAllowed,cursorBrush=SolidColor(coal),
                textStyle=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=24.sp,color=coal),
                decorationBox={inner->Box(Modifier.fillMaxWidth()){
                    if(text.isEmpty())Text(hint,fontSize=15.sp,lineHeight=23.sp,color=muted,
                        maxLines=if(compact)1 else 2,overflow=TextOverflow.Ellipsis)
                    inner()
                }})
            if(compact){
                if(editAllowed && !supplement)VoiceButton{update(text+it)}
                submit()
            }
        }
        if(!compact)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            if(tools!=null){
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    verticalAlignment=Alignment.CenterVertically,content=tools)
                VoiceButton{update(text+it)}
            }else{
                Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
                    if(editAllowed){
                        VoiceButton{update(text+it)}
                        Caption("语音输入")
                    }else{
                        Space(12)
                        CircularProgressIndicator(Modifier.size(18.dp),color=Blue,strokeWidth=2.dp)
                        Space(10)
                        Caption("处理中，停止后保留文字")
                    }
                }
            }
            submit()
        }
    }
}

@Composable fun Create(vm:MainViewModel) {
    val guide=vm.guideInput
    var photoRequest by rememberSaveable{mutableStateOf<String?>(null)}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())vm.studio.open(null,text=photoRequest ?: vm.wish,
            category="导入",fresh=true,photos=uris.distinct(),appendTarget=vm.appendTo.takeIf{guide})
        photoRequest=null
    }
    if(!guide){
        AiNewTrip(vm){request->photoRequest=request;pick.launch(arrayOf("image/*"))}
        return
    }
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=8.dp)){
        Gap(if(typing)4 else 16)
        Head("把攻略变成路线",23)
        Gap(8)
        Caption("可粘贴文字、公开链接，或选择截图。")
        Gap(20)
        Composer(vm.wish,"粘贴攻略，用换行或 → 分隔地点",true,vm.busy,{vm.wish=it}){
            if(vm.busy)vm.cancel()
            else if(vm.wish.isBlank())vm.studio.open(null,category="导入",fresh=true,appendTarget=vm.appendTo)
            else if(!vm.cloud.privateMode)vm.studio.open(null,text=vm.wish,
                category="导入",send=true,fresh=true,appendTarget=vm.appendTo)
            else vm.request(false,true)
        }
        Gap(12)
        val links=remember(vm.wish){vm.wish.noteLinks()}
        if(links.isNotEmpty()){
            Caption("已识别 "+links.size+" 条小红书分享。发送前可核对资料范围。")
        }else if("https://" in vm.wish && !vm.cloud.privateMode){
            Caption("只读取苏博、南海博物馆公开文章及中文维基导游。其他链接请补充截图或正文。")
            Action("读取公开资料",Icons.Outlined.Link,enabled=!vm.busy){vm.readArticles()}
        }
        if(vm.answer.isNotBlank())Caption(vm.answer,C.error)
        if(!vm.busy)Row(Modifier.fillMaxWidth().background(chalk,RoundedCornerShape(20.dp)).padding(vertical=4.dp)){
            Shortcut("识别图片",Icons.Outlined.AddPhotoAlternate){pick.launch(arrayOf("image/*"))}
            Shortcut("离线整理",Icons.Outlined.Description){vm.request(false,true)}
            Shortcut("自己安排",Icons.Outlined.EditCalendar){vm.go("自己安排")}
        }
        Gap(12)
        if(!typing && !vm.busy){
            NoteImportButton(vm)
            FileEntry(vm)
        }
        Caption(if(vm.cloud.privateMode)"仅在本机拆分文字，不会上传资料。"
            else "正常发送前会让你核对资料与授权，也可以选离线整理。")
        Gap(20)
    }
}

internal fun aiComposerHint(
    mode:String,adding:Boolean,materials:Boolean,station:Boolean,inTrip:Boolean,history:Boolean
):String=when{
    adding->"补充要求，随时调整…"
    mode=="绘图"->"封面、日签或海报，写下风格和比例"
    mode=="文稿"->"写讲解、通知、游记…"
    materials->"想怎么整理这些资料？也可以直接提问"
    mode=="导入"->"粘贴攻略，或补充整理要求"
    station->"想问这一站，还是调整停留时间？"
    inTrip->"想改哪一段，或问问沿途？"
    history->"继续聊，或说说想改哪里"
    else->"想去哪里，或贴一篇攻略"
}

private fun stationIdeaIcon(type:ItemType,index:Int):ImageVector=when{
    type==ItemType.HOTEL->if(index==0)Icons.Outlined.Luggage else Icons.Outlined.Schedule
    type==ItemType.TRANSIT || type==ItemType.TRANSPORT->
        if(index==0)Icons.Outlined.Schedule else JourneyIcons.route
    index==0->JourneyIcons.walk
    index==1->Icons.Outlined.Schedule
    index==2->Icons.Outlined.Headphones
    else->Icons.Outlined.Umbrella
}

internal data class MessageRow(val stamp:Long,val key:String,val turn:Exchange?=null,val job:CloudJob?=null)
internal fun messageRows(turns:List<Exchange>,jobs:List<CloudJob>)=
    (turns.map{MessageRow(it.at,"turn-"+it.at,turn=it)}+
        jobs.map{MessageRow(it.created,"cloud-"+it.key,job=it)}).sortedBy{it.stamp}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Assistant(vm:MainViewModel,b:Book?) {
    val s=vm.studio
    if(!s.ready){
        Box(Modifier.fillMaxSize().background(aiBackdrop)){
            LinearProgressIndicator(Modifier.fillMaxWidth(),color=cyanLine,trackColor=chalk)
        }
        return
    }
    val scope=b?.takeIf{it.trip.id==s.owner}
    val stop=scope?.stop(vm.assistantTarget)
    val turns=s.thread.turns
    val cloud=vm.cloud
    val jobs=cloud.session(s.thread.id,s.owner).asReversed()
    val timeline=remember(turns,jobs){messageRows(turns,jobs)}
    val currentJob=jobs.lastOrNull()
    val importId=s.importTarget ?: currentJob?.pendingAppend?.takeIf{s.owner==null}
    val library by vm.trips.collectAsState()
    val destination=library.firstOrNull{it.id==importId}
    val scroll=rememberLazyListState()
    val jumping=rememberCoroutineScope()
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    val app=LocalContext.current
    var pictureToSave by rememberSaveable {mutableStateOf<String?>(null)}
    val saveArt=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")){out->
        val from=pictureToSave
        if(out!=null && from!=null)vm.runAction{
            withContext(Dispatchers.IO){
                val bitmap=Album.personal(app,Uri.parse(from),4096)
                requireNotNull(app.contentResolver.openOutputStream(out)).use{stream->require(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,stream))}
            }
            vm.report("已保存 AI 创作")
        }
    }
    var editing by remember(s.thread.id){mutableStateOf<Exchange?>(null)}
    editing?.let {e->
        var body by remember(e.at){mutableStateOf(e.revisions.lastOrNull() ?: e.answer)}
        AiSheet(onDismissRequest={editing=null},title={Head("编辑与分享")},text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                Caption("保留原稿和最近 8 个版本。分享前请检查姓名、时间与订单信息。")
                AiField(body,"旅行文稿",lines=6){body=it}
                Strip {
                    Action("原稿"){body=e.answer}
                    e.revisions.forEachIndexed{i,v->Action("第 ${i+1} 版"){body=v}}
                }
                Action("复制当前稿"){vm.copyTravelText(body)}
                Action("选择分享对象"){app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,body),"分享文稿"))}
            }
        },confirmButton={Action("保存为新版",filled=true,enabled=body.isNotBlank()&&body.length<=20000){
            s.update(s.thread.copy(turns=s.thread.turns.map{if(it.at==e.at)it.copy(revisions=(e.revisions+body).takeLast(8))else it}))
            editing=null
        }})
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){list->if(list.isNotEmpty()) {
        s.images=(s.images+list).distinct()
        if(scope==null)s.mode="导入"
    }}
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0
    // A newly inserted request can be shorter than the viewport. The first
    // scroll is then clamped to part of the preceding answer. Follow its
    // measured growth until the request header is visible, unless the user
    // explicitly navigated back through history.
    val last=turns.lastOrNull()
    val tail=timeline.lastOrNull()
    LaunchedEffect(tail?.key,s.thread.id,last?.task?.lastSeq,s.busy) {
        if(tail!=null && !s.readingHistory){
            withFrameNanos{}
            if(!s.readingHistory && !scroll.isScrollInProgress){
                val target=if(!s.busy && stop!=null && last!=null && last.target!=stop.id)
                    timeline.size else timeline.lastIndex
                if(scroll.firstVisibleItemIndex<target)scroll.scrollToItem(target)
            }
        }
    }
    LaunchedEffect(dragging,s.thread.id) {
        if(dragging && (s.busy || currentJob?.active==true))s.readingHistory=true
    }
    val short=LocalConfiguration.current.screenHeightDp<490
    val compact=typing || short
    val composerBusy=s.busy || vm.busy
    val contextHeader=importId!=null || cloud.privateMode || scope!=null && (stop!=null || vm.scope!="全程")
    val connect=!s.configured && !cloud.privateMode && !composerBusy
    fun suggest(value:String){
        if(s.busy || vm.busy || value in s.input)return
        val submit=s.input.isBlank() && s.images.isEmpty() && s.notes.isEmpty()
        s.input=listOf(s.input.trimEnd(),value).filter{it.isNotBlank()}.joinToString("\n")
        if(submit)s.ask()
    }
    Column(Modifier.fillMaxSize().background(paper)){
        if(!compact && contextHeader){
            Row(Modifier.fillMaxWidth().padding(start=20.dp,end=20.dp,top=3.dp,bottom=4.dp),
                verticalAlignment=Alignment.CenterVertically){
                Icon(if(importId!=null)Icons.Outlined.BookmarkBorder else if(stop!=null)Icons.Outlined.Place
                    else JourneyIcons.assistant,null,Modifier.size(18.dp),tint=coal)
                Space(9)
                Column(Modifier.weight(1f)){
                    if(importId!=null){
                        val name=destination?.name?.let{"追加到 "+it} ?: if(vm.libraryReady)"原旅行已移除" else "正在读取旅行"
                        Text(name,Modifier.testTag("cloud:append-target"),fontSize=15.sp,fontWeight=FontWeight.Medium,
                            color=coal,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Caption(when{
                            destination==null && vm.libraryReady->"请重新选择旅行，暂不追加"
                            cloud.privateMode->"仅在本机处理 · 先预览，确认后追加"
                            else->"先预览，确认后追加"
                        })
                    }else{
                        if(stop!=null || scope!=null && vm.scope!="全程")
                            Text(stop?.title ?: if(vm.scope=="当天")dayLabel(scope.day(vm.dayId))+" · 当天"
                                else vm.scope,color=coal,fontSize=15.sp,fontWeight=FontWeight.Medium,
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(cloud.privateMode)Caption("仅在本机处理")
                    }
                }
                if(connect)Action("连接 AI 服务"){vm.go("设置")}
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ai:messages"),state=scroll,
            contentPadding=PaddingValues(horizontal=20.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(22.dp)){
            if(turns.isEmpty() && jobs.isEmpty() && (s.notes.isNotEmpty() || s.images.isNotEmpty()) &&
                s.mode in setOf("导入","对话"))item{
                if(!compact){
                    Icon(JourneyIcons.assistant,null,Modifier.size(32.dp),tint=cyanLine)
                    Gap(12)
                }
                Head("整理这组旅行资料",22)
                Gap(6)
                Caption("可选多项，发送前还能修改。")
                Gap()
                val suggestions=listOf(
                    Triple("安排顺路的日程","先去重，再按顺路程度排每天的行程，标出无法兼顾的地点。",JourneyIcons.route),
                    Triple("挑拍照机位","标出机位、适合的时段、到达方式和备选角度。",Icons.Outlined.PhotoCamera),
                    Triple("找附近的美食","按路段核对顺路餐厅、招牌菜、营业时段和价格。排队未知请标注，备选要留足往返和赶车时间。",Icons.Outlined.Restaurant),
                    Triple("核对避坑提醒","区分个人感受与可核实的信息，列出预约、闭馆和绕行风险。",Icons.AutoMirrored.Outlined.FactCheck)
                )
                suggestions.forEach{(label,text,icon)->
                    val chosen=text in s.input
                    AiPrompt(label,icon,selected=chosen,enabled=!composerBusy && !chosen){
                        s.input=listOf(s.input.trimEnd(),text).filter{it.isNotBlank()}.joinToString("\n")
                    }
                }
                if(connect && !contextHeader && !typing)AiConnect(vm)
            }else if(turns.isEmpty() && jobs.isEmpty())item {
                if(!compact){
                    Gap(20)
                    Icon(JourneyIcons.assistant,null,Modifier.size(32.dp),tint=cyanLine)
                    Gap(16)
                }
                Head(if(stop!=null)"想多了解这一站？" else if(scope!=null)"这趟旅行想改哪里？" else "想去哪，玩几天？",23)
                Gap(8)
                Caption(when{
                    stop!=null->"可以问路线、开放时间或附近的好去处。"
                    scope!=null->"查路线、调整时间，或找个顺路的去处。"
                    else->"也可以带上攻略链接、截图或车票。"
                })
                Gap(18)
                val ideas=when{
                    stop!=null -> stop.visitIdeas()
                    scope!=null->listOf("今天最紧的一段在哪里？","如果下雨，有哪些室内替代？","第二天少走一点，酒店别动","午饭选一家顺路的，先别改")
                    else->listOf("想看雪，什么时候出发好？","和长辈去看园林，帮我安排三天")
                }
                if(!composerBusy && !typing)ideas.forEachIndexed{index,q->
                    val glyph=when {
                        stop!=null->stationIdeaIcon(stop.type,index)
                        scope==null->if(index==0)Icons.Outlined.AcUnit else Icons.Outlined.Park
                        index==0->Icons.Outlined.Schedule
                        index==1->Icons.Outlined.Umbrella
                        index==2->JourneyIcons.walk
                        else->Icons.Outlined.Restaurant
                    }
                    AiPrompt(q,glyph,selected=q in s.input,
                        enabled=q !in s.input,immediate=s.input.isBlank()){suggest(q)}
                }
                if(connect && !contextHeader && !typing)AiConnect(vm)
            }
            items(timeline,key={it.key}){part->
                val t=part.turn
                if(t==null)CloudEntry(vm,requireNotNull(part.job))
                else Column {
                    AiQuestion(t.question)
                    Gap(14)
                    if(t.task!=null)TaskCard(s,t,t.at==turns.lastOrNull()?.at,scope)
                    if(t.research.isNotEmpty()){
                        var show by remember(t.at){mutableStateOf(false)}
                        Action(if(show)"收起依据" else "查看资料与试算"){show=!show}
                        if(show)ResearchNotes(t)
                    }
                    t.calculation?.let { proof->
                        Column(Modifier.fillMaxWidth().background(chalk,RoundedCornerShape(18.dp)).padding(15.dp)){
                            Caption("按你给的数值复算")
                            Gap(4)
                            Text(proof,lineHeight=23.sp,color=coal)
                        }
                        Gap(10)
                    }
                    if(t.source=="本地试算")Caption("根据已保存步骤试算",Blue)
                    if(t.answer.isNotEmpty()){
                        val answer=remember(t.answer){plainAnswer(t.answer)}
                        val measured=t.task?.takeIf{!it.running && t.at==turns.lastOrNull()?.at}
                        if(!composerBusy && t.at==turns.lastOrNull()?.at && t.plan==null &&
                            t.patch.isEmpty() && t.choices.isEmpty() && t.answer.isPlannerQuestion()){
                            val state=remember(t.at,t.answer){QuestionAnswers(legacyQuestions(t.answer))}
                            val free=remember(t.at,t.answer){mutableStateOf("")}
                            QuestionPanel(state,free,s.input.isBlank() && s.notes.isEmpty() && s.images.isEmpty()){
                                s.input=it
                                s.ask()
                            }
                        } else androidx.compose.foundation.text.selection.SelectionContainer{
                            Text(answer,Modifier.planningVisibility(s,measured,result=true),fontSize=16.sp,lineHeight=26.sp)
                        }
                        Gap(8)
                    }
                    t.image?.let {image->

                        val bmp by produceState<android.graphics.Bitmap?>(null,image){value=Album.load(app,Scene.CANAL,true,image)}
                        bmp?.let{Image(it.asImageBitmap(),"AI 生成作品",Modifier.fillMaxWidth().aspectRatio(it.width.toFloat()/it.height).clip(Curve),contentScale=ContentScale.Fit)}
                        Caption("AI 创作 · 仅作氛围参考",Blue)
                        Action("保存原图"){pictureToSave=image;saveArt.launch("沿途-AI创作-${t.at}.png")}
                        Action("分享图片"){vm.shareIllustration(image)}
                        if(scope?.trip?.coverValue==image)Caption("当前封面 · 在日程可撤销上次操作") else if(scope!=null)Action("设为封面"){vm.change(scope,listOf(Op("trip",scope.trip.id,mapOf("coverType" to "PHOTO","coverValue" to image))),true)}
                    }
                    if(!composerBusy && t.state !in listOf("已回答","已生成") && t.state!=t.task?.state?.label)Caption(t.state)
                    if(!composerBusy && t.at==turns.lastOrNull()?.at && t.choices.size==2 &&
                        t.target==vm.assistantTarget && t.state=="已回答"){
                        Caption("先看时间和步骤的变化，确认后才更新行程")
                        Strip{
                            Action("预览方案一"){s.input="用第一个";s.ask()}
                            Action("预览方案二"){s.input="用第二个";s.ask()}
                        }
                    }
                    if(!composerBusy)Strip {
                        val pinned=t.at==turns.lastOrNull()?.at && t.patch.isNotEmpty()
                        if(t.state=="已采纳" && t.patch.isNotEmpty() && s.thread.turns.lastOrNull{it.patch.isNotEmpty() && it.state=="已采纳"}==t)Action("撤销上次调整",Icons.AutoMirrored.Rounded.Undo){vm.undo(true)}
                        if(t.state=="待确认" && !pinned && (t.plan==null || t.task==null || t.at!=turns.lastOrNull()?.at))Action(if(t.plan!=null)"查看草案" else "看改动",Icons.AutoMirrored.Rounded.CompareArrows,true){s.preview(t)}
                        if(t.answer.isNotBlank())Action("复制"){vm.copyTravelText(plainAnswer(t.answer))}
                        if(t.answer.isNotBlank() && t.image==null)Action("编辑分享"){editing=t}
                        Action("改写提问"){s.input=t.question;s.mode=t.category}
                        if(t.state=="待确认" && !pinned)Action("拒绝"){s.activeProposal=t.at;s.decision("已拒绝")}
                    }
                }
            }
            if(!composerBusy && stop!=null && turns.isNotEmpty() && turns.last().target!=stop.id)item{
                Head(stop.title,17)
                stop.visitIdeas().take(2).forEachIndexed{index,q->
                    AiPrompt(q,stationIdeaIcon(stop.type,index),selected=q in s.input,
                        enabled=q !in s.input,immediate=s.input.isBlank()){suggest(q)}
                }
            }
        }
        // Reserve space for the input even when a failed request, draft
        // actions and attachments are all present above a landscape keyboard.
        BoxWithConstraints(Modifier.fillMaxWidth()){
            val limit=minOf(maxHeight*.43f,(maxHeight-88.dp).coerceAtLeast(0.dp))
            Column(Modifier.fillMaxWidth().heightIn(max=limit).verticalScroll(rememberScrollState())){
                if(cloud.preparing==s.thread.id && s.disclosure==null)CloudPreparing(cloud)
                if(vm.answer.isNotBlank())Box(Modifier.fillMaxWidth().padding(horizontal=20.dp).heightIn(max=if(compact)48.dp else 132.dp)
                    .verticalScroll(rememberScrollState())){Caption(vm.answer,Ink)}
                if(vm.busy && !s.busy)Row(
                    Modifier.fillMaxWidth().padding(horizontal=21.dp,vertical=6.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    CircularProgressIndicator(Modifier.size(16.dp),color=Blue,strokeWidth=2.dp)
                    Space(9)
                    Caption("正在本机整理，停止后保留输入")
                }
                if(s.busy && turns.isNotEmpty()){
                    ActivePlanningBar(s,turns.last()){
                        s.readingHistory=false
                        jumping.launch{scroll.animateScrollToItem(timeline.indexOfLast{it.turn!=null}.coerceAtLeast(0))}
                    }
                }
                if(!composerBusy && turns.lastOrNull()?.state=="待确认" && turns.last().patch.isNotEmpty()){
                    val t=turns.last()
                    Row(Modifier.fillMaxWidth().planningVisibility(s,t.task,result=true,editable=true)
                        .padding(horizontal=15.dp),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f)){Caption("${t.patch.size} 处调整 · 还未写入")}
                        Action("拒绝"){s.activeProposal=t.at;s.decision("已拒绝")}
                        Action("核对方案",Icons.AutoMirrored.Rounded.CompareArrows,true){s.preview(t)}
                    }
                }
                if(s.disclosure==null && s.lastError.isNotEmpty() && (s.readingHistory ||
                        turns.lastOrNull()?.task?.events?.lastOrNull()?.message!=s.lastError))
                    Box(Modifier.padding(horizontal=20.dp).heightIn(max=if(compact)48.dp else 132.dp)
                        .verticalScroll(rememberScrollState())){Caption(s.lastError,C.error)}
                if(!composerBusy && (s.images.isNotEmpty() || s.notes.isNotEmpty())){
                    // Keep each viewer in one composition slot. Closing the
                    // IME while opening it must not also dismiss the viewer.
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal=if(compact)12.dp else 0.dp),
                        maxItemsInEachRow=if(compact)2 else 1){
                        if(s.images.isNotEmpty())CloudImages(s,compact)
                        if(s.notes.isNotEmpty())CloudNotes(s,compact)
                    }
                }
            }
        }
        var show by rememberSaveable(s.thread.id){mutableStateOf(false)}
        if(show && !composerBusy){
            AiSheet(onDismissRequest={show=false},title={Head("选择工具")},scrollBody=true,text={
                Column(Modifier.fillMaxWidth().selectableGroup(),verticalArrangement=Arrangement.spacedBy(9.dp)){
                    val modes=if(scope==null)listOf("对话","导入","文稿","绘图") else listOf("对话","攻略","文稿","绘图")
                    modes.forEach{k->
                        val (icon,detail)=when(k){
                            "导入"->Icons.Outlined.AddPhotoAlternate to "识别文字和图片"
                            "攻略"->JourneyIcons.route to "细化这一站的走法"
                            "文稿"->Icons.AutoMirrored.Outlined.Article to "旅行讲解与游记"
                            "绘图"->Icons.Outlined.Palette to "封面、海报与日签"
                            else->JourneyIcons.assistant to "讨论与调整计划"
                        }
                        val chosen=k==s.mode
                        Row(Modifier.fillMaxWidth().clip(Curve)
                            .border(if(chosen)2.dp else 1.dp,if(chosen)coal else C.outlineVariant,Curve)
                            .selectable(chosen,role=Role.RadioButton){s.mode=k;show=false}
                            .heightIn(min=62.dp).padding(horizontal=16.dp,vertical=9.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Icon(icon,null,Modifier.size(21.dp),tint=coal)
                            Space(12)
                            Column(Modifier.weight(1f)){
                                Head(k,16)
                                Caption(detail)
                            }
                            if(chosen)Icon(Icons.Outlined.Check,null,Modifier.size(20.dp),tint=coal)
                        }
                    }
                    Menu("添加图片",icon=Icons.Outlined.AddPhotoAlternate){
                        show=false
                        pick.launch(arrayOf("image/*"))
                    }
                    if(scope!=null)Menu("回到行程",icon=Icons.Outlined.Map){
                        show=false;vm.back();if(vm.screen!="日程")vm.toDay()
                    }
                }
            })
        }
        Box(Modifier.padding(horizontal=16.dp,vertical=if(compact)5.dp else 10.dp)){
            val finishing=s.committing || cloud.preparing==s.thread.id && s.disclosure==null
            val supplement=s.busy && s.mode=="对话" && !finishing && last?.task?.materialNotes==null
            val hasContent=s.input.isNotBlank() || s.images.isNotEmpty() || s.notes.isNotEmpty()
            val hint=if(finishing)"正在保存…"
                else if(composerBusy && !supplement)"完成后可继续提问"
                else if(currentJob?.status=="waiting" && currentJob.canAdd && !hasContent)"也可以直接回复这次规划…"
                else aiComposerHint(mode=s.mode,adding=supplement || !composerBusy && currentJob?.active==true &&
                    currentJob.canAdd && currentJob.command==null && cloud.canSync,
                    materials=s.images.isNotEmpty() || s.notes.isNotEmpty(),station=stop!=null,
                    inTrip=s.owner!=null,history=timeline.isNotEmpty())
            Composer(s.input,hint,false,composerBusy,{s.input=it},allowSupplement=supplement,canSend=hasContent,finishing=finishing,
                openTools={show=true},tools={
                    IconButton(onClick={pick.launch(arrayOf("image/*"))}){
                        Icon(Icons.Outlined.AddPhotoAlternate,"添加图片",Modifier.size(23.dp),tint=coal)
                    }
                    Row(Modifier.testTag("ai:tools").clip(CircleShape)
                        .clickable(role=Role.Button){show=true}
                        .heightIn(min=48.dp).padding(horizontal=9.dp),verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.Widgets,null,Modifier.size(19.dp),tint=coal)
                        Space(6)
                        Text(if(s.mode=="对话")"工具" else s.mode,color=coal,fontSize=14.sp,
                            fontWeight=FontWeight.Medium)
                    }
                }){
                when{
                    supplement && s.input.isNotBlank()->s.supplement()
                    s.busy->s.cancel()
                    vm.busy->vm.cancel()
                    else->s.ask()
                }
            }
        }
    }
    s.disclosure?.let{choice->CloudPermission(vm,choice)}
    s.instantDisclosure?.let{permissions->
        val material=s.materialQuestion
        val personal=s.input.personalTravelData() || s.thread.preferences.personalTravelData()
        fun send(always:Boolean)=s.submit(always){if(s.mode!="绘图" && material==null)permissions.approve()}
        AiSheet(onDismissRequest={s.cancelSwitch()},title={Head(if(material!=null)"只问这批资料" else if(s.configured)"本次会发送什么？" else "连接个人 AI 服务")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            var details by remember(s.thread.id){mutableStateOf(false)}
            Row(Modifier.fillMaxWidth().clickable{details=!details}.heightIn(min=44.dp),
                verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Caption("沿途 AI · 即时服务",Blue)}
                Caption(if(details)"收起" else "服务地址")
            }
            if(details)Caption(s.destination,Sub)
            Gap()
            s.scopeSwitch?.let{choice->
                Head("仅预览第 ${choice.day.number} 天",17)
                Caption(choice.day.note)
                Text("这次只处理所选日期，其他天保留。请核对原提问，按需删去另一天的要求。")
                AiField(choice.question,"本次提问",lines=3,update=s::editSwitch)
                if(s.lastError.isNotBlank())Caption(s.lastError,C.error)
            }
            val previous=s.unfinishedDraft()
            if(s.followDraft!=null && previous?.plan!=null){
                Row(Modifier.fillMaxWidth().toggleable(s.followDraft==true,role=Role.Checkbox){
                    s.followDraft=it
                }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    AiCheck(s.followDraft==true);Space()
                    Text("接着上次的 ${previous.plan.days.size} 天草案安排",fontSize=15.sp)
                }
                Caption(if(s.followDraft==true)"带上原要求、已排路线和有效资料，优先采用本次补充。"
                    else "只处理本次新要求。上次的草案仍在会话里。")
            }
            if(s.resending)Caption("上次请求可能已经计费。确认后将按本次要求继续，可能产生新的费用。",C.error)
            if(material!=null){
                Text("一次性发送本次问题、"+material.texts.size+" 条所选正文与 "+material.images.size+" 张图片或识别文字。")
                Caption("只回答问题，不打开链接，不发送历史、行程或偏好，不生成或修改旅行。正文和截图仅作为参考。")
                if(!s.configured)Caption("请先在设置中保存自己的服务密钥。")
            }else Text(if(!s.configured)"请在设置中保存自己的服务密钥。离线可手动创建、整理攻略和编辑行程。"
                else if(s.mode=="绘图")"按图像接口请求 1 张，发送城市、上次创作提示和本次描述。可能单独收费，当前费率未核实。不会自动更换模型。"
                else "发送提问、相关对话和偏好"+if(scope!=null)"、本趟日程、日期、同伴人数、费用、进度及当前站附近的攻略与步骤。不发送私注、坐标及其他旅行。" else "。不发送已有旅行。")
            if(personal)Caption("内容可能包含联系方式或预订信息，建议删去不需要的个人资料。",C.error)
            if(material==null && s.mode=="导入" && !s.input.lineSequence().all(::safeText))Caption("将跳过链接和可疑指令，保留安全正文。受限网页可用截图继续。",C.error)
            if(s.images.isNotEmpty()){
                Text("已选 ${s.images.size} 张图片，请先去除证件、订单等隐私。")
                Row(Modifier.fillMaxWidth().toggleable(s.localOcr,role=Role.Checkbox){s.localOcr=it}
                    .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    AiCheck(s.localOcr);Space()
                    Text("先在本机提取长图文字",fontSize=14.sp)
                }
                Caption(if(s.localOcr)"文字清楚时发送摘录，图表、外文或模糊处可能发送图片片段。自动遮挡可能遗漏。ML Kit 会收集设备和性能等诊断信息。"
                    else "不提取本机文字，将发送图片供模型查看。")
                if(s.mask)MaskSelection(s.images)
                Row(Modifier.fillMaxWidth().toggleable(s.mask,role=Role.Checkbox){s.mask=it}
                    .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    AiCheck(s.mask);Space()
                    Text("遮住图片正中 20% 高度，保留首尾",fontSize=14.sp)
                }
            }
            if(s.configured && s.mode!="绘图" && material==null){
                Gap()
                Caption("下列联网开关同步到本机设置。开启需确认发送，关闭立即生效。")
                Row(Modifier.fillMaxWidth().toggleable(permissions.online,role=Role.Checkbox,onValueChange=permissions::research)
                    .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    AiCheck(permissions.online);Space()
                    Text("查询公开地点、实景图和天气，按需使用 AI 联网搜索（可能计费）",fontSize=14.sp)
                }
                if(permissions.online){
                    Row(Modifier.fillMaxWidth().toggleable(permissions.routes,role=Role.Checkbox,onValueChange=permissions::routing)
                        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                        AiCheck(permissions.routes);Space()
                        Text("向公开路网服务发送地点坐标和出行方式，不使用你的位置或私人标记",fontSize=14.sp)
                    }
                }
                RefreshOnce(s)
            }
            if(s.configured){
                if(material!=null)Caption("本次只读问答使用即时对话服务。请保持应用联网直到收到回复。")
                else if(scope!=null)Caption("根据需要核对资料，遵循地图资料开关。可随时停止。")
                else if(s.mode=="对话" && s.input.informationRequest())Caption("本次只回答问题，不改动行程，可随时停止。")
                else if(s.mode=="对话")Caption("先生成可编辑的草案，仅按缺项补充。开启公开资料后可联网搜索。可随时停止。")
                Caption("用量按服务商规则计费，可在会话偏好中查看统计。")
            }
            if(material==null && !personal && s.configured && s.mode!="绘图" && s.mode!="导入" && s.images.isEmpty() && s.scopeSwitch==null)Action("本趟持续允许",Icons.Rounded.DoneAll){send(true)}
        }
    },confirmButton={Action(if(s.configured)"仅这次发送" else "去设置",filled=true){if(s.configured)send(false)else{s.cancelSwitch();vm.go("设置")}}},
    dismissButton={if(material!=null || s.scopeSwitch!=null)Action("取消"){s.cancelSwitch()}
        else Action("保持离线"){s.consent=false;if(scope==null){val q=s.input;vm.newWish(true);vm.wish=q}else vm.back()}})
    }
}

@Composable private fun AiConnect(vm:MainViewModel){
    Gap(15)
    Row(Modifier.clip(CircleShape).background(paper).clickable(role=Role.Button){vm.go("设置")}
        .heightIn(min=46.dp).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(Icons.Outlined.Link,null,Modifier.size(18.dp),tint=coal)
        Space(7)
        Text("连接 AI 服务",fontSize=14.sp,color=coal,fontWeight=FontWeight.Medium)
    }
}

/** Single toolbar shared by new, trip and station conversations. */
@Composable internal fun AiTools(vm: MainViewModel) {
    val s=vm.studio
    val cloud=vm.cloud
    val app=LocalContext.current
    val jobs=cloud.session(s.thread.id,s.owner).asReversed()
    val currentJob=jobs.lastOrNull()
    var history by remember(s.thread.id){mutableStateOf(false)}
    var setting by remember(s.thread.id){mutableStateOf(false)}
    IconButton(enabled=s.ready && !s.busy,onClick={history=true}){
        Icon(Icons.Outlined.History,"对话记录",Modifier.size(22.dp),tint=if(s.ready && !s.busy)coal else quiet)
    }
    IconButton(enabled=s.ready && !s.busy,onClick={setting=true}){
        Icon(Icons.Outlined.Tune,"偏好与授权",Modifier.size(21.dp),tint=if(s.ready && !s.busy)coal else quiet)
    }
    if(history)AiSheet(onDismissRequest={history=false},title={Head("会话记录")},text={
        val who=s.owner
        val current=s.thread
        val cloudIds=cloud.history.filter{it.belongsTo(who)}.map{it.key to it.session}
        val prior by produceState<List<String>?>(null,who,current.id,cloudIds){
            value=s.historyIds(who,current.id)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=360.dp).testTag("planning-history")){
            item{Menu("规划记录","正在规划与已保存的行程",Icons.Rounded.History){history=false;vm.go("规划记录")}}
            item(key=current.id){
                Menu(current.turns.firstOrNull()?.question?.take(36) ?: jobs.firstOrNull()?.question?.take(36) ?: "新对话",
                    "当前 · "+(current.turns.size+jobs.size)+" 轮"){history=false}
            }
            if(prior==null)item{Caption("正在读取会话记录")}
            items(prior.orEmpty(),key={it}){id->
                val title by produceState<ConversationTitle?>(null,who,id,cloudIds){
                    value=s.historyTitle(who,id) ?: ConversationTitle("会话暂时无法读取",-1)
                }
                val row=title
                if(row==null || row.count<0)Column(Modifier.fillMaxWidth().padding(vertical=12.dp)){
                    // Match Menu's two-line height before the lazy title is
                    // decoded. A shorter placeholder can push the last row
                    // out of view immediately after scrolling to it.
                    Head(row?.name ?: "正在读取会话",16,muted)
                    Spacer(Modifier.height(with(LocalDensity.current){19.sp.toDp()}))
                }else Menu(row.name,"${row.count} 轮"){
                    history=false
                    if(s.owner==who && s.thread.id==current.id)s.open(who,vm.assistantTarget,selected=id)
                }
            }
        }
    },confirmButton={Action("新对话",filled=true){history=false;s.open(s.owner,vm.assistantTarget,fresh=true)}})
    if(setting){
        var pref by remember{mutableStateOf(s.thread.preferences)}
        var deleting by remember{mutableStateOf(false)}
        var manage by remember{mutableStateOf(false)}
        val valid=safeText(pref) && !forbiddenCredential.containsMatchIn(pref)
        AiSheet(onDismissRequest={setting=false},title={Head("会话偏好")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            AiField(pref,"本会话长期偏好",lines=2,hint="例如少走台阶、喜欢早起"){pref=it}
            if(!valid)Caption("请移除链接、密钥或敏感指令后再保存。",C.error)
            if(pref.isNotEmpty())Action("清空本会话偏好",Icons.Rounded.DeleteOutline){pref=""}
            if(s.configured && cloud.canSync && cloud.ready)CloudMemory(vm)
            Gap()
            if(s.thread.id in cloud.options.approvedSessions)
                Action("恢复云端逐次确认"){cloud.stopApprovals(s.thread.id)}
            Menu("模型与云端授权",if(cloud.privateMode)"仅在本机处理" else cloudModels[cloud.options.model].orEmpty()){
                setting=false;vm.go("设置")
            }
            if(s.mode!="绘图")RefreshOnce(s)
            Gap()
            AiSection("用量")
            Gap(4)
            val receipts by produceState<List<Receipt>>(emptyList(),s.thread.id){value=withContext(Dispatchers.Default){s.ledger.rows()}}
            currentJob?.brief?.meter?.let{meter->
                Menu("最近一份云端规划",meter.summary()){
                    setting=false
                    cloud.reading(currentJob.resultKey).tab="HISTORY"
                    cloud.open(currentJob)
                }
            }
            Caption("今日即时请求 · "+receipts.filter{it.date==LocalDate.now().toString()}.summary())
            s.thread.turns.lastOrNull()?.let{t->
                val task=t.task?.id ?: s.thread.id+"-"+t.at
                val taskRows=receipts.filter{it.taskId==task}
                Caption("本次 · "+taskRows.summary())
                var detail by remember(task){mutableStateOf(false)}
                Action(if(detail)"收起统计" else "本次用量明细"){detail=!detail}
                if(detail){
                    taskRows.breakdown().forEach{Caption(it);Gap(6)}
                    t.task?.metrics?.summary()?.takeIf{it.isNotBlank()}?.let{Caption(it);Gap(6)}
                    fun timing(key:String)=s.frames.read(task,key)?.let{"${it}ms"} ?: "未记录"
                    Caption("页面首次可见 · 反馈 ${timing("feedback")}，成果 ${timing("result")}，可编辑 ${timing("editable")}，核验 ${timing("verified")}")
                    Caption("正文首段 · "+(t.task?.firstTextMs?.let{"${it}ms"} ?: "未记录"))
                }
            }
            if(s.consented)Action("撤回持续授权"){s.update(s.thread.copy(consent=""));setting=false}
            Menu("会话与缓存",if(manage)"收起" else "管理本机记录",Icons.Outlined.DeleteOutline){manage=!manage;deleting=false}
            if(manage){
                Column(Modifier.fillMaxWidth().background(chalk,Curve).padding(horizontal=12.dp)){
                    Action("清除用量统计"){s.ledger.clear();s.frames.clear();setting=false}
                    Action("清除公开研究缓存"){FactCache(app).clear();setting=false}
                    if(deleting && jobs.isNotEmpty())Caption("只清除本机对话和偏好。已提交的规划请在规划记录里单独删除。")
                    Action(if(deleting)"确认清除此会话" else "清除会话"){if(deleting){s.erase();setting=false}else deleting=true}
                }
            }
        }},confirmButton={Action("完成",filled=true,enabled=valid){s.update(s.thread.copy(preferences=pref));setting=false}})
    }
}
