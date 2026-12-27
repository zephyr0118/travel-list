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

@Composable fun TripExecutorRoot(vm:MainViewModel) {
    val trips by vm.trips.collectAsState()
    val book by vm.book.collectAsState()
    val id by vm.chosen.collectAsState()
    val b=book?.takeIf { it.trip.id==id }
    val page=vm.screen
    val rootTab=vm.atHomeTab
    val snack=remember { SnackbarHostState() }
    val state=rememberSaveableStateHolder()
    val ctx=LocalContext.current
    BackHandler(page!="旅行" || vm.busy) { if(vm.busy) vm.cancel() else vm.back() }
    LaunchedEffect(vm,id) {
        vm.messages.collectLatest { text ->
            if(snack.showSnackbar(text,actionLabel=if("可撤销" in text) "撤销" else null,duration=SnackbarDuration.Short)==SnackbarResult.ActionPerformed && vm.chosen.value==id) vm.undo()
        }
    }
    vm.deletion?.let { removed ->
        LaunchedEffect(removed) {
            snack.currentSnackbarData?.dismiss()
            val response=snack.showSnackbar("已删除「"+removed.snapshot.data.trip.name.take(30)+"」",
                actionLabel="撤销",duration=SnackbarDuration.Long)
            vm.finishDeletion(removed,response==SnackbarResult.ActionPerformed)
        }
    }
    LaunchedEffect(vm) {
        vm.files.collectLatest { f ->
            runCatching {
                val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".files",f)
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type=when(f.extension) { "png"->"image/png";"html"->"text/html";"zip"->"application/zip";else->"application/json" }
                    putExtra(Intent.EXTRA_STREAM,uri);addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },"发送本地副本"))
            }.onFailure { vm.report("无法打开分享面板") }
        }
    }
    val title=when(page) {
        "旅行" -> "沿途"
        "行囊" -> "旅行行囊"
        "收藏" -> "我的收藏"
        "跟走" -> "在路上"
        "票宿" -> "车票与住宿"
        "出发灵感" -> if(vm.guideInput)"从攻略挑地点" else "新旅行"
        "助手" -> if(vm.studio.owner==null)"沿途 AI" else b?.trip?.name ?: "沿途 AI"
        "导入预览" -> if(vm.picking)"想去哪些地方？" else "旅行草案"
        "变更预览" -> "看看有什么变化"
        "总览" -> "全程"
        "编辑" -> when(vm.editor.kind) { "day"->"安排日期";"trip"->"旅行资料";"place"->"收藏地点";"check"->"清单";else->if(vm.editor.id.isEmpty())"添加地点" else "编辑地点" }
        "待安排" -> "稍后安排"
        "详情" -> "地点详情"
        "日程" -> b?.trip?.name ?: "行程"
        else -> page
    }
    Scaffold(modifier=Modifier.imePadding(),snackbarHost={ SnackbarHost(snack,Modifier.padding(bottom=if(page in listOf("日程","编辑","导入预览","变更预览"))72.dp else 0.dp)) },topBar={
        if(page!="日程")Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min=55.dp).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
            if(!rootTab && page !in listOf("旅行","我的")) IconButton(onClick=vm::back) { Icon(Icons.Rounded.ArrowBack,"返回") }
            else if(page=="旅行") Brand() else Space(14)
            Text(title,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=if(page=="旅行") 21.sp else 17.sp,maxLines=if(page=="总览") 2 else 1,overflow=TextOverflow.Ellipsis)
            if(page=="旅行") {
                IconButton(onClick={vm.go("设置")}){Icon(Icons.Rounded.Settings,"设置",tint=Sub)}
                NewMenu(vm);Space()
            } else if(page=="助手") {
                IconButton(onClick={vm.go("设置")}){Icon(Icons.Rounded.Settings,"设置")}
            } else if(page=="日程") {
                Action("全程"){vm.go("总览")}
                Action("票宿"){vm.go("票宿")}
            } else if(page in listOf("跟走","总览","清单","收藏","票宿","待安排","花费") && b!=null) {
                val stop=page in setOf("详情","跟走")
                Action("问 AI"){vm.openAssistant(if(stop) vm.focus else null,if(stop)"此项" else if(page=="票宿")"票宿" else "全程")}
            } else if(page=="编辑" && vm.editor.id.isNotBlank()) Action("问 AI") { vm.openAssistant(vm.editor.id,"此项") }
        }
    },bottomBar={
        if(rootTab || page in listOf("旅行","我的")) Navigation(vm,page)
        if(b!=null && page in listOf("跟走","详情")) Column(Modifier.navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly) {
                when(page) {
                    "详情" -> b.stop(vm.focus)?.let { s ->
                        Action("编辑地点",Icons.Rounded.Edit) { vm.edit("stop",s.id) }
                        Action("问这站",Icons.Rounded.AutoAwesome,true){vm.openAssistant(s.id,"此项")};Action("导航",Icons.Rounded.NearMe) { vm.navigate(s) }
                    }
                    "跟走" -> JourneyActions(vm,b)
                }
            }
        }
    }) { pad ->
        val enter=remember(page){androidx.compose.animation.core.Animatable(if(page=="旅行")1f else 0f)}
        LaunchedEffect(page){enter.animateTo(1f,androidx.compose.animation.core.tween(165))}
        Box(Modifier.then(if(page=="日程") Modifier else Modifier.padding(pad)).fillMaxSize().graphicsLayer {translationX=7.dp.toPx()*(1-enter.value)}) {
            val saved=page in listOf("旅行","日程","总览","收藏","票宿","待安排")
            val content:@Composable ()->Unit = {
                when(page) {
                    "旅行" -> Library(vm,trips,b)
                    "出发灵感" -> Create(vm)
                    "看看示例" -> Samples(vm)
                    "示例预览" -> SamplePreview(vm)
                    "自己安排" -> Manual(vm)
                    "我的" -> Sheet {
                        UpdatePanel(vm.updates)
                        if(b!=null){
                            Menu("旅行回顾",b.trip.name,Icons.Rounded.History){vm.go("回顾")}
                            Menu("旅行费用","预算、实付和汇率",Icons.Rounded.AccountBalanceWallet){vm.go("花费")}
                        }
                        Menu("导入行程","从攻略、文本或截图开始",Icons.Rounded.DocumentScanner){vm.newWish(true)}
                        Menu("本地示例","试用旅行与出发提醒",Icons.Rounded.Book){vm.go("看看示例")}
                        Menu("设置","在线更新、AI、地图和备份",Icons.Rounded.Settings){vm.go("设置")}
                    }
                    "设置" -> Settings(vm)
                    "导入预览" -> Draft(vm,b)
                    "助手" -> Assistant(vm,b)
                    "变更预览" -> Diff(vm)
                    "收藏" -> Places(vm,b)
                    "行囊" -> Bag(vm,b,trips)
                    "核对攻略" -> ImportCheck(vm)
                    "离线资料" -> ArchiveGuide(vm,b)
                    "编辑" -> EditorPage(vm,b)
                    else -> if(b==null) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){ CircularProgressIndicator() }
                    else when(page) {
                        "总览" -> Overview(vm,b)
                        "日程" -> Schedule(vm,b)
                        "跟走" -> Now(vm,b,true)
                        "详情"->key(vm.focus){Guide(vm,b)}
                        "改计划" -> Replan(vm,b)

                        else -> Toolkit(vm,b,page)
                    }
                }
            }
            if(saved) state.SaveableStateProvider(if(page=="旅行") page else "$id/$page") { content() } else key(page) { content() }
        }
    }
    vm.deleteTarget?.let { trip ->
        AlertDialog(
            onDismissRequest={if(!vm.saving)vm.requestDeletion(null)},
            containerColor=C.surface,
            icon={Icon(Icons.Rounded.DeleteOutline,null,tint=C.error)},
            title={Text("删除旅行？")},
            text={Column(Modifier.verticalScroll(rememberScrollState())){
                Head(trip.name,18)
                Caption(trip.span())
                Gap(12)
                Text("这趟旅行的行程、打卡、清单和旅行对话将一起删除。其他旅行和收藏不受影响。")
            }},
            dismissButton={TextButton(enabled=!vm.saving,onClick={vm.requestDeletion(null)}){Text("取消")}},
            confirmButton={Button(enabled=!vm.saving,onClick=vm::confirmDeletion,
                colors=ButtonDefaults.buttonColors(containerColor=C.error,contentColor=C.onError)){
                Text(if(vm.saving)"正在删除…" else "确认删除")
            }}
        )
    }
    vm.routeChoice?.let { request->
        Panel({vm.selectedNav=null},8) {
            val end=request.end
            val start=request.start
            val apps=remember(request){vm.nav.availableApps()}
            Head(if(request.isRoute)"查看${request.mode}路线" else "打开地图",21)
            Gap(10)
            if(start!=null)Caption("起点    "+(start.dropoff ?: start.title))
            Text((if(start==null)"" else "终点    ")+request.label,fontSize=16.sp,color=Ink)
            if(end.destination()!=request.label)Caption(end.destination())
            Gap(10)
            if(!request.exact)Caption("地点或入口尚未唯一确定，打开地图后请按名称核对。")
            if(apps.isEmpty())Caption("本机没有可用地图，可复制目的地到其他设备查找。")
            for(app in apps) {
                val directions=request.exact && app.id!="system" && (app.id!="google" || end.datum=="WGS84")
                val detail=when{
                    !request.exact->"搜索目的地"
                    request.isRoute && !directions->"仅显示终点"
                    request.isRoute && request.mode=="打车"->"查看驾车路线，不发起叫车"
                    request.isRoute->"查看两站之间的路线"
                    !directions->"查看目的地"
                    else->"从当前位置出发"
                }
                Menu(app.label,detail){vm.chooseNavigation(app,request)}
            }
            Gap(10)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Action("取消"){vm.selectedNav=null}
                Spacer(Modifier.weight(1f))
                TripCapsule("复制目的地",Icons.Rounded.ContentCopy,black=true){
                    vm.nav.copyAddress(end);vm.selectedNav=null;vm.report("已复制")
                }
            }
        }
    }
}

@Composable private fun Overview(vm:MainViewModel,b:Book) {
    val t=b.trip
    val groups=remember(b) { b.items.groupBy { it.dayId } }
    val issues=remember(b) { b.issues() }
    fun day(d:DayEntity) {
        vm.select(d.id,vm.focus.takeIf {b.stop(it)?.dayId==d.id})
        vm.anchor++;vm.toDay()
    }
    LazyColumn(contentPadding=PaddingValues(horizontal=17.dp,vertical=6.dp)) {
        item {
            val pending=b.route.count {it.type==ItemType.TRANSIT && it.purchased!=true}
            val names=b.days.flatMap { it.primaryCity.orEmpty().split("、","→") }.map {it.trim()}.filter {it.isNotBlank()}.fold(listOf<String>()){a,n->if(a.lastOrNull()==n)a else a+n}
            Gap(6)
            Caption((if(t.theme=="虚构演练") "示例   /   " else "")+"${t.span()}    /    ${b.days.size} 天  ${t.people ?: 1} 人")
            Gap(7)
            Head(names.joinToString(" → ").ifBlank {t.cities.ifBlank {t.name}},23)
            Gap(14)
            val next=b.route.firstOrNull { it.type==ItemType.TRANSIT && it.status in listOf(ItemStatus.PLANNED,ItemStatus.ACTIVE) }
            if(next!=null) {
                Row(Modifier.fillMaxWidth().background(Tint,Curve).clickable {vm.locate(next,"票宿")}.padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column {
                        val day=b.day(next.dayId)
                        val date=b.at(next)?.toLocalDate()
                        Caption(if(date!=null)"${date.monthValue}月${date.dayOfMonth}日"
                            else "第${day?.dayIndex}天"+next.dayLabel().trimEnd())
                        Head(next.startLocalTime ?: "待定",22,Blue)
                    }
                    Space(14)
                    Column(Modifier.weight(1f)){
                        Head(next.service ?: next.title,16)
                        Caption(listOfNotNull(next.boarding ?: next.title,next.dropoff).joinToString(" → "),Ink)
                    }
                    Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
                }
            }
            if(pending>0 || issues.isNotEmpty()) Row(Modifier.clickable {vm.go(if(issues.isEmpty())"票宿" else "冲突")}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                Icon(Icons.Rounded.Info,null,Modifier.size(17.dp),C.error);Space()
                Caption(listOfNotNull(if(pending>0)"$pending 张票待核" else null,if(issues.isEmpty()) null else "${issues.size} 处冲突").joinToString("    "),C.error)
            }
            Gap(6)
            Row(verticalAlignment=Alignment.CenterVertically) {
                Head("每日路线",19);Spacer(Modifier.weight(1f))
                Action("加一天",Icons.Rounded.Add){vm.edit("day")}
            }
        }
        itemsIndexed(b.days,key={_,d->d.id}) { i,d ->
            val entries=groups[d.id].orEmpty().sortedBy{it.sortOrder}
            val hotel=entries.firstOrNull { it.type==ItemType.HOTEL }
            val tickets=entries.filter { it.type==ItemType.TRANSIT }
            val title=d.title?.takeIf {it.isNotBlank()} ?: d.primaryCity?.takeIf {it.isNotBlank()} ?: "第 ${i+1} 天"
            Row(Modifier.fillMaxWidth().clickable {day(d)}.padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(96.dp,108.dp).clip(Curve)) {
                    val g=remember(t){t.guide()}
                    val key=g?.headers?.getOrNull(i)?.getOrNull(3)
                    val cover=entries.firstOrNull{it.photoUri!=null}?.photoUri ?: g?.assets?.get(key)?.let{vm.context.photoLink(it)}
                    if(cover!=null)RealImage(cover,title,Modifier.matchParentSize())
                    else Box(Modifier.matchParentSize().background(C.primaryContainer),contentAlignment=Alignment.TopCenter) {
                        TravelRibbon(Modifier.padding(top=8.dp).size(80.dp,68.dp))
                    }
                    DarkFoot()
                    Row(Modifier.align(Alignment.BottomStart).padding(9.dp),verticalAlignment=Alignment.CenterVertically) {
                        Head("第${i+1}天",16,Color.White)
                    }
                }
                Space(14)
                Column(Modifier.weight(1f)) {
                    Caption(listOfNotNull(d.date?.takeLast(5)?.replace("-","/"),d.primaryCity?.takeUnless {it==title}).joinToString("    ").ifBlank {"第 ${i+1} 天"})
                    Head(title,17)
                    if(entries.isEmpty()) Caption("安排第一站",Blue)
                    tickets.firstOrNull()?.let { z->
                        Gap(5)
                        Row {Icon(if(z.art(t)==Scene.FERRY)Icons.Rounded.DirectionsBoat else Icons.Rounded.Train,null,Modifier.size(17.dp),Sub);Space(5);Caption(listOfNotNull(z.startLocalTime,z.service ?: z.title).joinToString("  "))}
                    }
                    if(hotel!=null){Gap(4);Row{Icon(Icons.Rounded.Bed,null,Modifier.size(17.dp),Sub);Space(5);Caption(hotel.title,Ink)}}
                }
            }
        }
        item {
            Menu("迟到与临时调整","检查下一程的余量、闭馆与备选",Icons.Rounded.Schedule){vm.go("改计划")}
            Menu("从攻略添加地点",icon=Icons.Rounded.PlaylistAdd){vm.newWish(true,true)}
            if(b.route.isNotEmpty()) Menu(if(b.current==null)"旅行回顾" else "查看下一步",b.current?.title.orEmpty(),Icons.Rounded.NearMe) {
                b.current?.let {vm.locate(it,"跟走")} ?: vm.go("回顾")
            }
        }
        item {
            Gap();Line();Gap()
            listOf("待安排" to Icons.Rounded.Layers,"清单" to Icons.Rounded.Checklist,"花费" to Icons.Rounded.AccountBalanceWallet,"行囊" to Icons.Rounded.WorkOutline,"回顾" to Icons.Rounded.History).forEach { (l,icon)->
                Menu(if(l=="待安排")"稍后安排 · ${groups[null].orEmpty().size} 站" else l,icon=icon){vm.go(l)}
            }
        }

        item {
            Gap()
            Menu("旅行资料",listOfNotNull(t.theme,t.pace,t.preferences).joinToString(" · "),Icons.Rounded.Edit) { vm.edit("trip",t.id) }
            Menu("另开一份比较","保留安排，清除完成、购票和实付状态") { vm.runAction { vm.choose(vm.repo.copyTrip(t.id,true)); vm.go("总览",true) } }
            Strip {
                Action(if(t.archived) "取消归档" else "归档") { vm.change(b,listOf(Op("trip",t.id,mapOf("archived" to (!t.archived).toString()))),true) }
                Action("删除旅行",Icons.Rounded.DeleteOutline) { vm.requestDeletion(t) }
            }
        }
    }
}
