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
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=20.dp),verticalAlignment=Alignment.CenterVertically){
            Shortcut("旅行",Icons.Rounded.Explore,page=="旅行"){vm.go("旅行",true)}
            Shortcut("沿途 AI",Icons.Rounded.AutoAwesome){vm.openAssistant()}
            Shortcut("我的",Icons.Rounded.Person,page=="我的"){vm.go("我的",true)}
        }
    }
}

@Composable private fun VoiceButton(onWords:(String)->Unit){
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

@Composable fun Composer(text:String,hint:String,large:Boolean,busy:Boolean,update:(String)->Unit,send:()->Unit){
    val shape=RoundedCornerShape(if(large)24.dp else 19.dp)
    val focus=LocalFocusManager.current
    Column(Modifier.fillMaxWidth()
        .background(C.surface,shape).border(1.dp,if(large)Blue.copy(.54f) else C.outlineVariant,shape).padding(10.dp)){
        Row(verticalAlignment=Alignment.CenterVertically) {
            BasicTextField(text,update,Modifier.weight(1f).heightIn(min=if(large)82.dp else 40.dp,max=128.dp).padding(8.dp),
                enabled=!busy,cursorBrush=SolidColor(Blue),textStyle=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=24.sp,color=Ink),
                decorationBox={inner->Box(Modifier.fillMaxWidth()){if(text.isEmpty())Text(hint,fontSize=15.sp,lineHeight=23.sp,color=Sub);inner()}})
            if(!large && !busy)VoiceButton{update(text+it)}
            if(!large)RoundIcon(if(busy)Icons.Rounded.Stop else Icons.Rounded.ArrowUpward,if(busy)"停止" else "发送",Blue,C.onPrimary,48){focus.clearFocus();send()}
        }
        if(large) Row(verticalAlignment=Alignment.CenterVertically) {
            VoiceButton{update(text+it)}
            Caption("语音输入",Blue)
            Spacer(Modifier.weight(1f))
            RoundIcon(Icons.Rounded.ArrowUpward,"发送",Blue,C.onPrimary,48){focus.clearFocus();send()}
        }
    }
}

@Composable fun Create(vm:MainViewModel) {
    val guide=vm.guideInput
    val preferences=remember{vm.context.getSharedPreferences("travel-style",0)}
    var solo by remember { mutableStateOf(preferences.getBoolean("solo",false)) }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())vm.studio.open(null,text=vm.wish,category="导入",fresh=true,photos=uris.take(3))
    }
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=19.dp)) {
        Gap(if(typing)4 else 30)
        Head(if(guide)"把攻略变成路线" else "想去哪儿？",34)
        Gap(7);Caption(if(guide)"支持文字、图片和公开链接。受限笔记可补充截图。" else "告诉我目的地和想做的事，路上随时改。")
        Gap(18)
        Composer(vm.wish,if(guide)"粘贴攻略，用换行或 → 分隔地点" else "输入目的地、天数和愿望…",true,vm.busy,{vm.wish=it}){
            if(vm.wish.isBlank()) vm.studio.open(null)
            else if(guide)vm.request(false,true)
            else {
                val style=if(solo && !overridesSolo(vm.wish))"\n默认偏好（以本次明确要求为先）一个人特种兵旅行，早出晚归，尽量详细，保留三餐和返程余量，按片区少走回头路。" else ""
                vm.studio.open(null,text=vm.wish+style,send=true,fresh=true)
            }
        }
        var more by rememberSaveable{mutableStateOf(false)}
        if(!guide && !typing){
            Gap(12)
            if(vm.wish.isBlank()){
                listOf("周末去古城，慢慢逛，也想吃当地小吃","带父母去海边三天，少走路").forEach { example->
                    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{vm.wish=example},verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Rounded.NorthWest,null,tint=Blue,modifier=Modifier.size(17.dp));Space()
                        Text(example,fontSize=14.sp,lineHeight=21.sp,color=Sub)
                    }
                }
            }
            Gap(8);Line()
            Row{
                Shortcut("粘贴攻略",Icons.Rounded.ContentPaste){val q=vm.wish;vm.newWish(true);vm.wish=q}
                Shortcut("识别图片",Icons.Rounded.AddPhotoAlternate){pick.launch(arrayOf("image/*"))}
                Shortcut("更多方式",Icons.Rounded.MoreHoriz){more=!more}
            }
        }
        if(!guide && more){
            val terms=remember(vm.wish,solo){travelConditions(vm.wish,solo)}
            if(terms.isNotEmpty()){Gap(10); Caption(terms.joinToString("   ·   "),Blue)}
            Row(Modifier.fillMaxWidth().clip(Curve).clickable{
                if(overridesSolo(vm.wish))return@clickable
                solo=!solo
                preferences.edit().putBoolean("solo",solo).apply()
            }.padding(horizontal=6.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Rounded.DirectionsWalk,null,Modifier.size(21.dp),if(solo)Blue else Sub)
                Space(9)
                Column(Modifier.weight(1f)){
                    Head("单人特种兵",15)
                    Caption(if(overridesSolo(vm.wish))"本次按同行要求安排，不改常用偏好" else "早出晚归 · 慢游也会生成分时攻略")
                }
                Switch(checked=solo && !overridesSolo(vm.wish),onCheckedChange=null,enabled=!overridesSolo(vm.wish))
            }
        }
        if(guide && "https://" in vm.wish){
            Caption("只读取苏博、南海博物馆公开文章及中文维基导游。其他链接请补充截图或正文。")
            Action("读取公开资料",Icons.Rounded.Link,enabled=!vm.busy){vm.readArticles()}
        }
        if(vm.answer.isNotBlank())Caption(vm.answer,C.error)
        Gap(12)
        if(guide || more)Row {
            if(guide)Shortcut("识别图片",Icons.Rounded.AddPhotoAlternate){pick.launch(arrayOf("image/*"))}
            if(guide)Shortcut("AI 整理",Icons.Rounded.AutoAwesome){vm.studio.open(null,text=vm.wish,category="导入",send=true,fresh=true)}
            Shortcut("自己安排",Icons.Rounded.EditCalendar){vm.go("自己安排")}
        }
        if(!typing && (guide || more)){
            FileEntry(vm)
            if(!guide)Action("查看本地示例",Icons.Rounded.East){vm.go("看看示例")}
        }
        if(!guide && !typing && !more)Action("查看本地示例",Icons.Rounded.East){vm.go("看看示例")}
        if(guide)Caption("发送箭头只在本机拆分文字。选用 AI 时先确认发送范围。")
    }
}
@Composable fun Assistant(vm:MainViewModel,b:Book?) {
    val s=vm.studio
    val config by vm.config.collectAsState()
    if(!s.ready){LinearProgressIndicator(Modifier.fillMaxWidth());return}
    val scope=b?.takeIf{it.trip.id==s.owner}
    val stop=scope?.stop(vm.assistantTarget)
    val turns=s.thread.turns
    var history by remember {mutableStateOf(false)}
    var setting by remember {mutableStateOf(false)}
    val scroll=rememberLazyListState()
    val copy=LocalClipboardManager.current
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
        AlertDialog(onDismissRequest={editing=null},title={Head("编辑与分享")},text={
            Column(Modifier.verticalScroll(rememberScrollState())){
                Caption("保留原稿和最近 8 个版本。分享前请检查姓名、时间与订单信息。")
                Field(body,"旅行文稿",6){body=it}
                Strip {
                    Action("原稿"){body=e.answer}
                    e.revisions.forEachIndexed{i,v->Action("第 ${i+1} 版"){body=v}}
                }
                Action("复制当前稿"){copy.setText(androidx.compose.ui.text.AnnotatedString(body))}
                Action("选择分享对象"){app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,body),"分享文稿"))}
            }
        },confirmButton={Action("保存为新版",filled=true,enabled=body.isNotBlank()&&body.length<=20000){
            s.update(s.thread.copy(turns=s.thread.turns.map{if(it.at==e.at)it.copy(revisions=(e.revisions+body).takeLast(8))else it}))
            editing=null
        }})
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){list->if(list.isNotEmpty()) {s.images=list.take(3);if(scope==null)s.mode="导入"}}
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0
    LaunchedEffect(turns.size,s.busy,typing) {
        if(turns.isNotEmpty() && !scroll.isScrollInProgress)scroll.scrollToItem(if(s.busy || stop!=null && turns.last().target!=stop.id)turns.size else turns.lastIndex)
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome,null,Modifier.size(18.dp),Blue);Space()
            Column(Modifier.weight(1f).clickable(enabled=!s.busy){setting=true}){
                Text(stop?.title ?: if(scope!=null)if(vm.scope=="当天")dayLabel(scope.day(vm.dayId))+" · 当天" else vm.scope else "新旅行",fontSize=15.sp,fontWeight=FontWeight.Bold)
                if(!s.configured)Caption("连接 AI 服务",Blue)
            }
            IconButton(enabled=!s.busy,onClick={history=true}){Icon(Icons.Rounded.History,"对话记录")}
            IconButton(enabled=!s.busy,onClick={setting=true}){Icon(Icons.Rounded.Tune,"偏好与授权")}
        }
        Gap(5);Line()
        LazyColumn(Modifier.weight(1f),state=scroll,contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){
            if(turns.isEmpty())item {
                Head(if(stop!=null)"想多了解这一站？" else if(scope!=null)"一起看看怎么走" else "说说你想要的旅行",21)
                Gap()
                val ideas=when{
                    stop!=null -> stop.visitIdeas()
                    scope!=null->listOf("今天最紧的一段在哪里？","如果下雨，有哪些室内替代？","少走路版怎么安排？","午饭选一家顺路的，先别改")
                    else->listOf("想看雪，什么时候出发好？","和长辈去看园林，帮我安排三天")
                }
                if(!s.busy)ideas.forEach{q->Menu(q,icon=Icons.Rounded.NorthWest){s.input=q;s.ask()}}
            }
            itemsIndexed(turns,key={_,t->t.at}){_,t->
                Column {
                    Box(Modifier.align(Alignment.End).padding(start=28.dp).background(C.primaryContainer,RoundedCornerShape(18.dp,18.dp,3.dp,18.dp)).padding(13.dp)){
                        Text(t.question,fontSize=16.sp,lineHeight=24.sp)
                    }
                    Gap(14)
                    if(t.research.isNotEmpty()){
                        var show by remember(t.at){mutableStateOf(false)}
                        Action(if(show)"收起依据" else "查看资料与试算"){show=!show}
                        if(show)Text(t.research.replace("getOpenFacts","看点").replace("resolvePoi","地点").replace("checkSchedule","日程").replace("getForecast","天气").replace("findLicensedPhotos","图片"),fontSize=14.sp,lineHeight=22.sp)
                    }
                    t.calculation?.let { proof->
                        Column(Modifier.fillMaxWidth().background(Tint,Curve).padding(14.dp)){Caption("按你给的数值复算",Blue);Text(proof,lineHeight=23.sp)}
                        Gap(10)
                    }
                    if(t.source=="本地试算")Caption("根据已保存步骤试算",Blue)
                    if(t.answer.isNotEmpty()){
                        androidx.compose.foundation.text.selection.SelectionContainer{Text(t.answer.replace("**","").replace("### ",""),fontSize=16.sp,lineHeight=26.sp)}
                        Gap(8)
                    }
                    t.image?.let {image->
                        
                        val bmp by produceState<android.graphics.Bitmap?>(null,image){value=Album.load(app,Scene.CANAL,true,image)}
                        bmp?.let{Image(it.asImageBitmap(),"AI 生成作品",Modifier.fillMaxWidth().aspectRatio(it.width.toFloat()/it.height).clip(Curve),contentScale=ContentScale.Fit)}
                        Caption("AI 创作 · 仅作氛围参考",Blue)
                        Action("保存原图"){pictureToSave=image;saveArt.launch("沿途-AI创作-${t.at}.png")}
                        Action("分享图片"){app.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM,Uri.parse(image)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"分享 AI 创作"))}
                        if(scope?.trip?.coverValue==image)Caption("当前封面 · 在日程可撤销上次操作") else if(scope!=null)Action("设为封面"){vm.change(scope,listOf(Op("trip",scope.trip.id,mapOf("coverType" to "PHOTO","coverValue" to image))),true)}
                    }
                    if(!s.busy && t.state !in listOf("已回答","已生成"))Caption(t.state)
                    if(!s.busy && t.at==turns.lastOrNull()?.at && t.choices.size==2 &&
                        t.target==vm.assistantTarget && t.state=="已回答"){
                        Caption("先看时间和步骤的变化，确认后才更新行程")
                        Strip{
                            Action("预览方案一"){s.input="用第一个";s.ask()}
                            Action("预览方案二"){s.input="用第二个";s.ask()}
                        }
                    }
                    if(!s.busy)Strip {
                        if(t.state=="已采纳" && t.patch.isNotEmpty() && s.thread.turns.lastOrNull{it.patch.isNotEmpty() && it.state=="已采纳"}==t)Action("撤销上次调整",Icons.Rounded.Undo){vm.undo(true)}
                        if(t.state=="待确认")Action(if(t.plan!=null)"查看草案" else "看改动",Icons.Rounded.CompareArrows,true){s.preview(t)}
                        if(t.answer.isNotBlank())Action("复制"){copy.setText(androidx.compose.ui.text.AnnotatedString(t.answer))}
                        if(t.answer.isNotBlank() && t.image==null)Action("编辑分享"){editing=t}
                        Action("改写提问"){s.input=t.question;s.mode=t.category}
                        if(t.state=="待确认")Action("拒绝"){s.activeProposal=t.at;s.decision("已拒绝")}
                    }
                }
            }
            if(!s.busy && stop!=null && turns.isNotEmpty() && turns.last().target!=stop.id)item{
                Head(stop.title,17)
                stop.visitIdeas().take(2).forEach{q->Menu(q,icon=Icons.Rounded.NorthWest){s.input=q;s.ask()}}
            }
            if(s.busy)item {
                if(s.live.isBlank())Caption("正在整理这次需求…",Blue)
                LinearProgressIndicator(Modifier.fillMaxWidth());Gap()
                Text(s.live.ifBlank{if(s.mode=="绘图")"等待图片服务…" else "正在等待回复…"},lineHeight=25.sp)
                turns.lastOrNull()?.plan?.let{plan->
                    plan.days.forEach{d->
                        val sights=d.items.filter{it.type==ItemType.SIGHTSEEING}
                        Gap(8)
                        Column(Modifier.fillMaxWidth().background(Tint,Curve).padding(12.dp)){
                            Head("D${d.dayIndex}   ${d.city.orEmpty()}   ·   ${d.items.size} 段",15)
                            Text(sights.joinToString(" → "){it.title},fontSize=14.sp,lineHeight=21.sp)
                            val ready=sights.count{it.guidance.isNotEmpty()}
                            if(ready>0)Caption("已补充 $ready 站分时步骤",Blue)
                        }
                    }
                }
            }
        }
        if(!s.busy && turns.lastOrNull()?.state=="待确认" && turns.last().patch.isNotEmpty()){
            val t=turns.last()
            Row(Modifier.fillMaxWidth().padding(horizontal=15.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Caption("${t.patch.size} 处调整 · 还未写入")}
                Action("核对方案",Icons.Rounded.CompareArrows,true){s.preview(t)}
            }
        }
        if(s.lastError.isNotEmpty())Box(Modifier.padding(horizontal=16.dp)){Caption(s.lastError,C.error)}
        if(s.images.isNotEmpty() && !s.busy)Strip {
            s.images.forEach {u->Picture(Scene.CRAFT,Modifier.size(56.dp).clip(Curve),u.toString())}
            Action("移除"){s.images=emptyList()}
        }
        if(!s.busy && !typing)Strip {
            IconButton(onClick={pick.launch(arrayOf("image/*"))}){Icon(Icons.Rounded.AddPhotoAlternate,"添加图片")}
            var show by remember {mutableStateOf(false)}
            Action(if(s.mode=="对话")"工具" else s.mode,Icons.Rounded.Tune){show=true}
            if(scope!=null)Action("回到行程",Icons.Rounded.Map){vm.back();if(vm.screen!="日程")vm.toDay()}
            if(show)AlertDialog(onDismissRequest={show=false},title={Head("选择工具")},text={Column{
                (if(scope==null)listOf("对话","导入","文稿","绘图") else listOf("对话","攻略","文稿","绘图")).forEach{k->
                    Menu(k,when(k){"导入"->"识别文字和图片";"攻略"->"细化这一站的走法";"文稿"->"旅行讲解与游记";"绘图"->"封面、海报与日签";else->"讨论与调整计划"}){s.mode=k;show=false}
                }
            }},confirmButton={Action("关闭"){show=false}})
        }
        Box(Modifier.padding(horizontal=12.dp,vertical=8.dp)){
            Composer(s.input,when(s.mode){"绘图"->"封面、日签或海报，写下风格和比例";"文稿"->"写讲解、通知、游记…";else->"继续聊，或说说想改哪里"},false,s.busy,{s.input=it}){if(s.busy)s.cancel()else s.ask()}
        }
    }
    if(s.consent)AlertDialog(onDismissRequest={s.consent=false},title={Head(if(s.configured)"本次会发送什么？" else "连接个人 AI 服务")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            Caption(s.destination,Blue);Gap()
            Text(if(!s.configured)"请在设置中保存自己的服务密钥。离线可手动创建、整理攻略和编辑行程。"
                else if(s.mode=="绘图")"按图像接口请求 1 张，发送城市、上次创作提示和本次描述。可能单独收费，当前费率未核实。不会自动更换模型。"
                else "发送提问、相关对话和偏好"+if(scope!=null)"、本趟日程、日期、同伴人数、费用、进度及当前站附近的攻略与步骤。不发送私注、坐标及其他旅行。" else "。不发送已有旅行。")
            if(s.mode=="导入" && !s.input.lineSequence().all(::safeText))Caption("将跳过链接和可疑指令，保留安全正文。受限网页可用截图继续。",C.error)
            if(s.images.isNotEmpty()){
                Text("另附 ${s.images.size} 张图片，请先去除证件、订单等隐私。")
                if(s.mask)Strip{
                    s.images.forEach{u->
                        Box(Modifier.size(96.dp,124.dp)){
                            Picture(Scene.CRAFT,Modifier.matchParentSize(),u.toString())
                            Box(Modifier.align(Alignment.Center).fillMaxWidth().fillMaxHeight(.2f).background(Color.Black))
                        }
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically){Checkbox(s.mask,{s.mask=it});Text("遮住图片正中 20% 高度，保留首尾")}
            }
            if(s.mode!="绘图"){
                var online by remember{mutableStateOf(vm.context.publicInfoEnabled())}
                Row(Modifier.fillMaxWidth().clickable{
                    online=!online
                    vm.context.getSharedPreferences("layers04",0).edit().putBoolean("research",online).apply()
                    if(!online)vm.researchQueue(emptyList())
                }.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    Checkbox(online,null);Space()
                    Text("允许查询公开地点和天气，按需使用联网搜索（可能计费）",fontSize=14.sp)
                }
            }
            if(scope!=null)Caption("可按需核对资料，每轮最多 10 次请求，其中最多 2 次联网搜索。遵循地图资料开关。")
            else if(s.mode=="对话")Caption("先生成可编辑的草案，仅按缺项补充。开启公开资料后可联网搜索。受今日上限约束，可随时暂停。")
            Caption("今日已请求 ${s.count} / ${s.limit} 次 · 按服务商计费")
            if(s.configured && s.mode!="绘图" && s.mode!="导入" && s.images.isEmpty())Action("本趟持续允许",Icons.Rounded.DoneAll){s.submit(true)}
        }
    },confirmButton={Action(if(s.configured)"仅这次发送" else "去设置",filled=true){if(s.configured)s.submit(false)else{s.consent=false;vm.go("设置")}}},
    dismissButton={Action("保持离线"){s.consent=false;if(scope==null){val q=s.input;vm.newWish(true);vm.wish=q}else vm.back()}})
    if(history)AlertDialog(onDismissRequest={history=false},title={Head("会话记录")},text={Column(Modifier.verticalScroll(rememberScrollState())){
        (listOf(s.thread.row(s.owner))+s.other).distinctBy{it.id}.forEach {row->val t=row.decode()
            Menu(t.turns.firstOrNull()?.question?.take(36) ?: "新对话","${t.turns.size} 轮"){history=false;s.open(s.owner,vm.assistantTarget,selected=t.id)}
        }
    }},confirmButton={Action("新对话",filled=true){history=false;s.open(s.owner,vm.assistantTarget,fresh=true)}})
    if(setting){
        var pref by remember{mutableStateOf(s.thread.preferences)}
        var max by remember{mutableStateOf(s.limit.toString())}
        var deleting by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={setting=false},title={Head("会话偏好")},text={Column(Modifier.verticalScroll(rememberScrollState())){
            Field(pref,"本会话长期偏好",2){pref=it};Gap()
            Field(max,"每日请求上限（所有会话）",numeric=true){max=it}
            val receipts=s.ledger.rows()
            Caption("今日 · "+receipts.filter{it.date==LocalDate.now().toString()}.summary())
            s.thread.turns.lastOrNull()?.let{t->
                Caption("本次 · "+receipts.filter{it.taskId==s.thread.id+"-"+t.at}.summary())
            }
            Action("清除用量统计"){s.ledger.clear();setting=false}
            if(s.thread.consent.isNotBlank())Action("撤回持续授权"){s.update(s.thread.copy(consent=""));setting=false}
            Action(if(deleting)"确认清除此会话" else "清除会话"){if(deleting){s.erase();setting=false}else deleting=true}
        }},confirmButton={Action("完成",filled=true,enabled=safeText(pref)&&max.toIntOrNull() in 1..500){s.cap(max.toInt());s.update(s.thread.copy(preferences=pref));setting=false}})
    }
}
