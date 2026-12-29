package com.example.tripexecutor.ui

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.*
import kotlinx.coroutines.*

@Composable internal fun GroupHeading(d:DayEntity?,closed:Boolean,stay:ItemEntity?,toggle:()->Unit,edit:()->Unit,reorder:Boolean=false) {
    Column(Modifier.padding(horizontal=20.dp)) {
        if(reorder)Gap(9)
        Row(Modifier.fillMaxWidth().heightIn(min=61.dp).clickable(onClickLabel=if(closed)"展开当天" else "收起当天",onClick=toggle)
            .padding(top=if(reorder)12.dp else 8.dp,bottom=if(reorder)4.dp else 8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(d?.tabName() ?: "待计划",fontSize=20.sp,lineHeight=24.sp,fontWeight=FontWeight.SemiBold,color=coal)
            Space(6)
            if(d!=null)Text(d.title?.ifBlank{null} ?: d.primaryCity ?: "添加备注",
                Modifier.weight(1f).clickable(onClickLabel="编辑当天资料",onClick=edit).padding(vertical=10.dp),
                fontSize=14.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis,
                color=if(d.title==null && d.primaryCity==null) quiet else coal)
            else Spacer(Modifier.weight(1f))
            Icon(if(closed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,null,Modifier.size(23.dp),quiet)
        }
        if(!reorder && d!=null && d.dayIndex>1)Gap(5)
        if(stay!=null) {
            Row(Modifier.fillMaxWidth().padding(bottom=18.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.width(60.dp),contentAlignment=Alignment.Center){Icon(Icons.Outlined.Bed,"上一晚住宿",Modifier.size(18.dp),coal)}
                Space(14);Caption(stay.title,Sub)
            }
        }
    }
    if(closed)HorizontalDivider(thickness=7.dp,color=chalk)
}

@Composable internal fun AppendRow(edit:Boolean,add:()->Unit) {
    val addEdge=hairline
    Row(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=5.dp)
        .then(if(edit)Modifier.drawBehind {
            val r=18.dp.toPx()
            val inset=1.dp.toPx()
            drawRoundRect(addEdge, topLeft=androidx.compose.ui.geometry.Offset(inset,inset),
                size=androidx.compose.ui.geometry.Size(size.width-2*inset,size.height-2*inset),
                cornerRadius=androidx.compose.ui.geometry.CornerRadius(r),
                style=androidx.compose.ui.graphics.drawscope.Stroke(width=1.dp.toPx(),
                    pathEffect=PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),4.dp.toPx()))))
        } else Modifier)
        .clickable(onClick=add).heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.width(60.dp),contentAlignment=Alignment.Center){Icon(Icons.Outlined.Add,null,Modifier.size(23.dp),muted)}
        Space(14);Text("添加",fontSize=14.sp,color=if(edit)coal else quiet)
    }
    HorizontalDivider(thickness=7.dp,color=chalk)
}

internal fun shiftStop(vm:MainViewModel,b:Book,s:ItemEntity,dest:Int) {
    val day=b.on(s.dayId)
    val pos=day.indexOfFirst{it.id==s.id}
    if(dest !in day.indices || pos<0 || pos==dest)return
    val affected=day.subList(minOf(pos,dest),maxOf(pos,dest)+1)
    if(affected.any { it.protected() || it.actualCostMinor!=null }) {
        vm.report("这段有受保护的安排，不能直接换位");return
    }
    val ordered=affected.toMutableList().apply {removeAt(pos-minOf(pos,dest));add(dest-minOf(pos,dest),s)}
    val ops=ordered.mapIndexed{i,row->
        Op("stop",row.id,mapOf("sortOrder" to affected[i].sortOrder.toString(),
            "startLocalTime" to affected[i].startLocalTime.orEmpty(),
            "approach" to "", "sourceType" to row.sourceType.orEmpty().substringBefore("｜抵达")))
    }.toMutableList()
    val after=day.getOrNull(maxOf(pos,dest)+1)
    if(after?.approach!=null || after?.arrival()?.isNotEmpty()==true){
        if(after!!.protected()) {vm.report("换位会影响下一段固定接驳，请先核对");return}
        ops+=Op("stop",after.id,mapOf("approach" to "","sourceType" to after.sourceType.orEmpty().substringBefore("｜抵达")))
    }
    vm.change(b,ops,true)
}

/** The list keeps its real measurement during a drag. The floating copy
 * follows the pointer independently of the row and the traffic underneath. */
@Stable internal class StopDrag {
    var source by mutableStateOf<ItemEntity?>(null)
    var destination by mutableIntStateOf(-1)
    var y by mutableFloatStateOf(0f)
    private var indices: Map<String, Int> = emptyMap()

    fun start(item: ItemEntity, rows: List<ItemEntity>, index: Int, center: Float) {
        indices = rows.mapIndexed { i, row -> "item/" + row.id to i }.toMap()
        destination = index
        y = center
        source = item
    }

    fun nearest(state: LazyListState, height: Int): Int {
        val center = y
        val rows = state.layoutInfo.visibleItemsInfo
        var closest = destination
        var distance = Float.POSITIVE_INFINITY
        for (row in rows) {
            val key = row.key as? String ?: continue
            val position = indices[key] ?: continue
            val gap = kotlin.math.abs(row.offset + minOf(row.size, height) / 2f - center)
            if (gap < distance) {
                closest = position
                distance = gap
            }
        }
        return closest
    }

    fun end() { source = null; destination = -1; indices = emptyMap() }
}

@Composable internal fun OrderFeedback(gesture: StopDrag, coveredTop: Int) {
    val item = gesture.source ?: return
    val pos = gesture.destination
    if (pos < 0) return
    var height by remember { mutableIntStateOf(0) }
    val frame = RoundedCornerShape(15.dp)
    BoxWithConstraints(Modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        .padding(horizontal = 18.dp)) {
        val edge = constraints.maxHeight
        Row(Modifier.fillMaxWidth().offset {
            val last = (edge - height).coerceAtLeast(0)
            IntOffset(0, (gesture.y - height / 2f).toInt().coerceIn(coveredTop.coerceIn(0, last), last))
        }.onSizeChanged { height = it.height }.shadow(6.dp, frame).background(paper, frame)
            .border(1.25.dp, journeyBlue, frame).padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("第 " + (pos + 1) + " 项", color = journeyBlue, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Space(12)
            Text(item.title, Modifier.weight(1f), color = coal, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(JourneyIcons.reorder, null, Modifier.size(22.dp), tint = journeyBlue)
        }
    }
}

@Composable internal fun OrderRow(
    vm: MainViewModel, b: Book, s: ItemEntity, n: Int, chosen: Boolean,
    state: LazyListState, gesture: StopDrag, pick: () -> Unit,
) {
    val model = remember(s, n) { s.stationView(n.takeIf { it > 0 }) }
    val day = remember(b, s.dayId) { b.on(s.dayId) }
    val index = remember(day, s.id) { day.indexOfFirst { it.id == s.id } }
    val active = gesture.source
    val hover = active?.id != s.id && active != null && active.dayId == s.dayId && gesture.destination == index
    val haptic = LocalHapticFeedback.current
    var height by remember { mutableIntStateOf(0) }
    val frame = RoundedCornerShape(14.dp)
    val density = LocalDensity.current
    val pinned = LocalPinnableContainer.current
    val dragging = active?.id == s.id
    fun updateTarget() {
        val next = gesture.nearest(state, height)
        if (next != gesture.destination) {
            gesture.destination = next
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    // Keep the originating grip alive for a long drag. Scroll by real time,
    // including while the finger is held still at either visible edge.
    if (dragging) {
        DisposableEffect(pinned) {
            val handle = pinned?.pin()
            onDispose { handle?.release() }
        }
        val navigation = WindowInsets.navigationBars.getBottom(density)
        LaunchedEffect(gesture, s.id, state, density, navigation) {
            val edge = with(density) { 52.dp.toPx() }
            var prior = withFrameNanos { it }
            while (gesture.source?.id == s.id) {
                val now = withFrameNanos { it }
                val seconds = ((now - prior) / 1_000_000_000f).coerceIn(0f, .05f)
                prior = now
                val info = state.layoutInfo
                val top = info.visibleItemsInfo.firstOrNull { it.key == "dates" }
                    ?.let { it.offset + it.size } ?: info.viewportStartOffset
                val bottom = info.viewportEndOffset - navigation
                val speed = when {
                    gesture.destination > 0 && gesture.y < top + edge -> (gesture.y - top - edge) / edge
                    gesture.destination < day.lastIndex && gesture.y > bottom - edge ->
                        (gesture.y - bottom + edge) / edge
                    else -> 0f
                }
                if (speed != 0f && gesture.source?.id == s.id) {
                    state.dispatchRawDelta(speed.coerceIn(-1f, 1f) * density.density * 390f * seconds)
                    updateTarget()
                }
            }
        }
    }
    // A grip leaving composition (for example during a rotation) cannot
    // leave a floating copy behind or commit a partial drag.
    DisposableEffect(s.id, b) {
        onDispose { if (gesture.source?.id == s.id) gesture.end() }
    }
    Row(Modifier.fillMaxWidth().onSizeChanged { height = it.height }.clip(frame)
        .border(if (hover) 1.5.dp else .8.dp, if (chosen || hover) coal else Tint, frame)
        .background(if (active?.id == s.id || hover) chalk else paper)
        .heightIn(min = 50.dp).testTag("order:" + s.id),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(role = Role.RadioButton, onClick = pick)
            .semantics { selected = chosen }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            RadioButton(chosen, onClick = null, modifier = Modifier.padding(horizontal = 17.dp).size(20.dp),
                colors = RadioButtonDefaults.colors(unselectedColor = if(paper==Color.White)Color(0xffe1e1e1) else Sub, selectedColor = coal))
            StationPhoto(s, b.trip, b.day(s.dayId)?.primaryCity, model, Modifier.size(36.dp), 8)
            Space(6)
            Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
                Text(model.category, color = model.tint(), fontSize = 10.sp, lineHeight = 12.sp)
                Text((model.number?.let { "$it." } ?: "") + s.title, color = coal,
                    fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(JourneyIcons.reorder, "拖动换位", Modifier.size(48.dp).semantics {
            customActions = buildList {
                if (index > 0) add(CustomAccessibilityAction("上移一项") { shiftStop(vm, b, s, index - 1); true })
                if (index in 0 until day.lastIndex) add(CustomAccessibilityAction("下移一项") { shiftStop(vm, b, s, index + 1); true })
            }
        }.pointerInput(s.id, b) {
            detectVerticalDragGestures(onDragStart = {
                val bounds = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "item/" + s.id }
                if (bounds != null) {
                    gesture.start(s, day, index, bounds.offset + height / 2f)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }, onDragCancel = { gesture.end() }, onDragEnd = {
                val dest = if (gesture.source?.id == s.id) gesture.nearest(state, height) else -1
                gesture.end()
                if (dest >= 0 && dest != index) shiftStop(vm, b, s, dest)
            }) { change, delta ->
                change.consume()
                if (gesture.source?.id == s.id) {
                    gesture.y += delta
                    updateTarget()
                }
            }
        }.padding(12.dp), muted)
    }
}

@Composable internal fun OrderTools(vm:MainViewModel,b:Book,s:ItemEntity,clear:()->Unit){
    val rows=b.on(s.dayId)
    val i=rows.indexOfFirst{it.id==s.id}
    Row(Modifier.fillMaxWidth().background(paper).navigationBarsPadding().horizontalScroll(rememberScrollState()).padding(12.dp),
        verticalAlignment=Alignment.CenterVertically){
        Action("上移",Icons.Outlined.ArrowUpward,enabled=i>0){shiftStop(vm,b,s,i-1)}
        Action("下移",Icons.Outlined.ArrowDownward,enabled=i<rows.lastIndex){shiftStop(vm,b,s,i+1)}
        Action("编辑地点",Icons.Outlined.Edit){vm.edit("stop",s.id)}
        Action("取消"){clear()}
    }
}

@Composable internal fun Panel(
    close:()->Unit,inset:Int=0,leg:Boolean=false,
    previous:(()->Unit)?=null,footer:(@Composable ColumnScope.()->Unit)?=null,
    content:@Composable ColumnScope.()->Unit
) {
    val reveal=remember{Animatable(0f)}
    val job=rememberCoroutineScope()
    var dismissing by remember{mutableStateOf(false)}
    val onClose by rememberUpdatedState(close)
    val stepBack by rememberUpdatedState(previous)
    fun dismiss(){
        if(dismissing)return
        // An inner page consumes Back without hiding the dialog window.
        stepBack?.let { it(); return }
        dismissing=true
        job.launch {
            reveal.animateTo(0f,tween(if(leg)100 else 80,easing=FastOutLinearInEasing))
            onClose()
        }
    }
    Dialog(::dismiss,DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        val window=(LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        LaunchedEffect(Unit) {
            reveal.animateTo(1f,tween(if(leg)115 else if(inset>0)80 else 140,easing=LinearOutSlowInEasing))
        }
        val dim=if(inset>0).50f else .40f
        Box(Modifier.fillMaxSize().drawBehind{drawRect(Color.Black,alpha=dim*reveal.value)}
            .statusBarsPadding().windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .imePadding(),contentAlignment=Alignment.BottomCenter) {
            // The dismiss action is a sibling. A clickable parent would merge
            // the sheet's static text into its own accessibility description.
            Box(Modifier.matchParentSize()
                .clickable(interactionSource=null,indication=null,role=Role.Button,
                    onClickLabel="返回上层",onClick=::dismiss)
                .semantics { contentDescription="关闭弹层"; traversalIndex=1f })
            val shape=RoundedCornerShape(22.dp,22.dp,if(inset==0)0.dp else 20.dp,if(inset==0)0.dp else 20.dp)
            val margin=if(inset>0)16.dp else 0.dp
            val inner=if(inset>0 || leg)20.dp else 16.dp
            Column(Modifier.widthIn(max=600.dp).fillMaxWidth().padding(horizontal=inset.dp)
                .graphicsLayer{translationY=(1f-reveal.value)*size.height}
                .padding(bottom=margin).consumeWindowInsets(PaddingValues(bottom=margin)).clip(shape).background(paper)
                // Consume blank-space taps without creating a no-op clickable
                // semantic node or swallowing text from child controls.
                .pointerInput(Unit) { detectTapGestures { } }
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).union(WindowInsets(bottom=inner+margin)))
                .padding(horizontal=20.dp)) {
                Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState())
                    .padding(top=if(leg)12.dp else inner),content=content)
                footer?.invoke(this)
            }
        }
    }
}

@Composable internal fun TripTools(vm:MainViewModel,b:Book,canUndo:Boolean,close:()->Unit,layers:()->Unit) {
    Panel(close){
        Head("行程工具",22);Gap()
        Menu("地图图层","底图、公开资料与路网",Icons.Outlined.Layers){close();layers()}
        Menu("在路上",b.current?.title.orEmpty(),Icons.Outlined.Flag){close();b.current?.let {vm.locate(it,"跟走")} ?: vm.go("回顾")}
        if(canUndo)Menu("撤销上次修改",icon=Icons.Outlined.Undo){close();vm.undo()}
        Menu("行程总览",icon=Icons.Outlined.CalendarMonth){close();vm.go("总览")}
        Menu("车票与住宿",icon=Icons.Outlined.ConfirmationNumber){close();vm.go("票宿")}
        Menu("旅行资料",icon=Icons.Outlined.Tune){close();vm.edit("trip",b.trip.id)}
        Menu("调整行程",icon=Icons.Outlined.Route){close();vm.go("改计划")}
        Menu("添加日期",icon=Icons.Outlined.Add){close();vm.edit("day")}
    }
}

@Composable internal fun StationTools(vm:MainViewModel,b:Book,s:ItemEntity,close:()->Unit,notes:()->Unit) {
    var ride by rememberSaveable(s.id) { mutableStateOf(false) }
    if (ride) {
        RidePanel(vm, b, s, close)
        return
    }
    val place = s.face() == StopFace.PLACE
    val pinned = s.face() != StopFace.NOTE
    Panel(close) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(s.title, Modifier.weight(1f), fontSize = 20.sp, lineHeight = 27.sp, color = coal,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = close) { Icon(Icons.Outlined.Close, "关闭更多操作", tint = coal) }
        }
        Gap(6)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (pinned) {
                if (place) TripCapsule("打车", JourneyIcons.taxi, height = 48) { ride = true }
                SavePlaceAction(vm, b, s, accessory=true)
            }
            StationProgress(vm, b, s, close)
        }
        Gap(10)
        HorizontalDivider(color = hairline)
        Menu("编辑地点",icon=Icons.Outlined.Edit){close();vm.edit("stop",s.id)}
        Menu("修改时间和备注",icon=Icons.Outlined.Schedule){close();notes()}
        if (pinned) {
            Menu("问 AI", icon = Icons.Outlined.AutoAwesome) {
                close()
                val prompt = when (s.type) {
                    ItemType.FOOD -> mealPrompt(b,s)
                    ItemType.TRANSPORT, ItemType.TRANSIT -> "这段换地铁可行吗？比较换乘、出入口和时间余量，先别改行程。"
                    else -> "时间不够怎么逛？结合下一站，比较 45 分钟和 90 分钟的走法、取舍和雨备，不确定的入口和开放信息请说明核实途径。"
                }
                vm.studio.open(b.trip.id, s.id, prompt, "攻略")
            }
            if (place) Menu("比较替代地点", icon = Icons.Outlined.SwapHoriz) {
                close()
                vm.studio.open(b.trip.id, s.id, if(s.type==ItemType.FOOD)mealPrompt(b,s) else "如果不去这里，比较两处顺路替代，先别修改。")
            }
            if (s.status != ItemStatus.PLANNED || s.missingStopAction(b.day(s.dayId)?.primaryCity) != null) {
                Menu("导航", icon = JourneyIcons.navigation) {
                    close(); vm.navigate(s,true)
                }
            }
            if (vm.screen != "日程") Menu("查看当天路线", icon = Icons.Outlined.Map) {
                close(); vm.openMap = true; vm.anchor++; vm.toDay()
            }
            Menu("到达和打卡",icon=Icons.Outlined.Flag){close();vm.locate(s,"跟走")}
        }
        if(s.status==ItemStatus.PLANNED) Menu("跳过本站",icon=Icons.Outlined.SkipNext) {
            close();vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "SKIPPED"))),true)
        }
    }
}

@Composable internal fun AddPanel(vm:MainViewModel,b:Book,initial:String?,close:()->Unit) {
    var day by remember{mutableStateOf(initial)}
    var choose by remember{mutableStateOf(false)}
    var query by rememberSaveable{mutableStateOf("")}
    val dayPlaces=remember(b,day){b.on(day).mapNotNull{it.city}+listOfNotNull(b.day(day)?.primaryCity)}
    val towns=remember(dayPlaces,b.days){dayPlaces.distinct().ifEmpty {b.days.mapNotNull{it.primaryCity}.distinct()}}
    val nearby by produceState(emptyList<Pair<String,Site>>(),query,towns) {
        value=emptyList()
        val word=query.trim()
        if(word.length<2)return@produceState
        delay(175)
        value=withContext(Dispatchers.IO) {
            val result=mutableListOf<Pair<String,Site>>()
            for(label in towns){
                val city=CityAtlas.city(label) ?: label.removeSuffix("市")
                val layers=loadForRoute(vm.context,listOf(city))
                PoiCatalogue.load(vm.context,city)
                val rows=listOfNotNull(layers.firstOrNull()?.names,Districts.names(city),PoiCatalogue.names(city))
                for(names in rows) {
                    ensureActive()
                    names.asSequence().filter{(k,_)->k.contains(word,true)}
                        .flatMap{it.value.asSequence()}.distinctBy{it.id}
                        .filter{it.name.contains(word,true) || it.aliases.any{alias->alias.equals(word,true)}}
                        .mapTo(result){city to it}
                }
            }
            result.distinctBy{it.second.id}.sortedWith(compareBy({!it.second.name.equals(word,true)},
                {!it.second.name.startsWith(word,true)},{it.second.name.length},{it.second.rank})).take(12)
        }
    }
    fun create(type:ItemType,title:String=query){
        close();vm.edit("stop",seed=mapOf("dayId" to day.orEmpty(),"type" to type.name,"title" to title))
    }
    Panel(close){
        Box{
            Action("添加至  "+(b.day(day)?.tabName() ?: "待计划"),Icons.Outlined.ExpandMore){choose=true}
            DropdownMenu(choose,{choose=false}) {
                (b.days+listOf(null)).forEach{d->DropdownMenuItem(
                    text={Text(d?.tabName() ?: "待计划")},onClick={day=d?.id;choose=false})}
            }
        }
        Strip{
            val buttons=listOf("导入地点" to Icons.Outlined.Link,"添加住宿" to Icons.Outlined.Bed,
                "添加交通" to Icons.Outlined.FlightTakeoff,"从收藏夹" to Icons.Outlined.BookmarkBorder,
                "自定义" to Icons.Outlined.StickyNote2)
            buttons.forEachIndexed { index,(label,icon)->
                Column(Modifier.width(74.dp).clip(Curve).background(chalk).clickable{
                    when(index){
                        0->{close();vm.newWish(true,true)}
                        1->create(ItemType.HOTEL)
                        2->create(ItemType.TRANSIT)
                        3->{close();vm.go("收藏")}
                        else->create(ItemType.NOTE)
                    }
                }.padding(vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Icon(icon,null,Modifier.size(20.dp),coal)
                    Gap(4);Text(label,fontSize=12.sp,lineHeight=16.sp)
                }
                Space(7)
            }
        }
        Gap(14)
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),placeholder={Text("搜索地点")},
            singleLine=true,shape=RoundedCornerShape(18.dp),leadingIcon={Icon(Icons.Outlined.Search,null)})
        val found=remember(query,b.places){if(query.isBlank())emptyList() else b.places.filter{query in it.name || query in it.address.orEmpty()}}
        found.forEach{p->
            Menu(p.name,p.address.orEmpty()){close();vm.edit("stop",seed=mapOf("dayId" to day.orEmpty(),
                "title" to p.name,"city" to p.city.orEmpty(),"address" to p.address.orEmpty()))}
        }
        nearby.forEach{(city,site)->
            Menu(site.name,listOf(city,site.area,site.option().source).filter(String::isNotBlank).distinct().joinToString(" · ")){
                val type=when(site.kind){
                    "restaurant","fast_food","cafe"->ItemType.FOOD
                    "hotel","hostel"->ItemType.HOTEL
                    "station","stop"->ItemType.TRANSPORT
                    else->ItemType.SIGHTSEEING
                }
                close()
                vm.edit("stop",seed=mapOf("dayId" to day.orEmpty(),"type" to type.name,
                    "title" to site.name,"city" to city,"latitude" to site.point.latitude.toString(),
                    "longitude" to site.point.longitude.toString(),"datum" to "WGS84","sourceType" to site.option().source))
            }
        }
        if(query.isNotBlank())Menu("让 AI 查找并安排",query,Icons.Outlined.AutoAwesome){
            close()
            val label=b.day(day)?.tabName() ?: "待计划"
            vm.studio.open(b.trip.id,text="帮我确认「$query」的具体地点、开放时间和路程，比较后加入$label，先预览。")
        }
        Gap(10)
        Row(verticalAlignment=Alignment.CenterVertically) {
            Action("取消"){close()};Spacer(Modifier.weight(1f))
            TripCapsule(if(query.isBlank())"手动添加" else "添加此地点",Icons.Outlined.Add,black=true){create(ItemType.SIGHTSEEING)}
        }
    }
}


@Composable internal fun NotePanel(vm:MainViewModel,b:Book,s:ItemEntity,close:()->Unit) {
    var text by rememberSaveable(s.id){ mutableStateOf(s.notes.orEmpty()) }
    var time by rememberSaveable(s.id){mutableStateOf(s.startLocalTime)}
    var mins by rememberSaveable(s.id){mutableStateOf(s.durationMinutes)}
    var wheel by rememberSaveable{mutableStateOf(false)}
    var attachments by rememberSaveable {mutableStateOf(s.attachments())}
    var inspecting by remember{mutableStateOf<Int?>(null)}
    val ctx=LocalContext.current
    val focusManager=LocalFocusManager.current
    val images=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list->
        if(list.size+attachments.size>5)vm.report("每站最多添加 5 张备注图")
        list.take(5-attachments.size).forEach { uri->
            runCatching{
                require(uri.scheme=="content" && ctx.contentResolver.getType(uri)?.startsWith("image/")==true)
                ctx.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                attachments=(attachments+uri.toString()).distinct()
            }.onFailure{vm.report("这张图无法保留读取权限，请换一张")}
        }
    }
    fun save() {
        val changes=buildMap {
            if(text!=s.notes.orEmpty())put("notes",text)
            if(time!=s.startLocalTime)put("startLocalTime",time.orEmpty())
            if(mins!=s.durationMinutes)put("durationMinutes",mins?.toString().orEmpty())
            if(attachments!=s.attachments())put("notePhotos",attachments.asPhotos().orEmpty())
        }
        if(changes.isNotEmpty())vm.change(b,listOf(Op("stop",s.id,changes)),s.protected() || time!=s.startLocalTime || mins!=s.durationMinutes)
        close()
    }
    Panel(close,8){
        Head(s.title,22);Gap(10)
        BasicTextField(text,{text=it},Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)).background(chalk)
            .border(.75.dp,C.outlineVariant,RoundedCornerShape(15.dp)).padding(14.dp).heightIn(min=68.dp,max=154.dp),
            textStyle=TextStyle(color=coal,fontSize=14.sp,lineHeight=18.sp),cursorBrush=SolidColor(coal),
            decorationBox={field->if(text.isEmpty())Caption("写下行程备注",muted);field()})
        if(attachments.isNotEmpty()){
            Gap(10)
            Strip{
                attachments.forEachIndexed{i,uri->
                    Box(Modifier.size(76.dp).clip(Curve)){
                        RealImage(uri,"查看备注照片",Modifier.matchParentSize().clickable{inspecting=i})
                        Box(Modifier.align(Alignment.TopEnd).size(26.dp).background(Color.Black.copy(.7f),CircleShape)
                            .clickable{attachments=attachments-uri},contentAlignment=Alignment.Center){
                            Icon(Icons.Outlined.Close,"移除照片",Modifier.size(15.dp),Color.White)
                        }
                    };Space(6)
                }
            }
        }
        Gap(12)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
            TripCapsule("记一笔",Icons.Outlined.Add,black=true,modifier=Modifier.widthIn(min=86.dp)
                .semantics {contentDescription="保存备注"},height=40,outline=true,perform=::save)
            Space(6)
            val span=s.copy(startLocalTime=time,durationMinutes=mins,endLocalTime=null)
            TripCapsule(listOfNotNull(time,b.ticketArrive(span)).joinToString("-").ifBlank{"设置时间"},icon=null,
                modifier=Modifier.widthIn(min=if(mins==null && time!=null)60.dp else 101.dp).testTag("note-time"),height=40,outline=true){focusManager.clearFocus();wheel=true}
            Space(6)
            if(attachments.size<5)TripCapsule("添加图片 ${attachments.size}/5",icon=null,modifier=Modifier.widthIn(min=100.dp),
                height=40,outline=true){images.launch(arrayOf("image/*"))}
        }
    }
    if(wheel)TimeWheels(b,s,time,mins,{wheel=false}){start,duration->time=start;mins=duration;wheel=false}
    inspecting?.let{index->PhotoViewer(attachments.map{Photo(it,"个人备注照片")},index){inspecting=null}}
}

@Composable private fun TimeWheels(b:Book,s:ItemEntity,start:String?,duration:Int?,close:()->Unit,result:(String?,Int?)->Unit) {
    val first=runCatching{LocalTime.parse(start)}.getOrDefault(LocalTime.of(9,0))
    val source=remember(s,start,duration){s.copy(startLocalTime=first.toString(),durationMinutes=duration,endLocalTime=null)}
    val elapsed=remember(b,source){b.durationWheel(source)}
    val span=duration ?: 60
    val last=source.clockStart(b.day(s.dayId),b.trip.defaultTimezoneId)?.plusMinutes(span.toLong())?.toLocalTime()
        ?: first.plusMinutes(span.toLong())
    var ticks by rememberSaveable(start,duration,elapsed){mutableStateOf(intArrayOf(first.hour,first.minute,
        if(elapsed)span/60 else last.hour,if(elapsed)span%60 else last.minute))}
    val values=ticks
    val from=values[0]*60+values[1]
    val until=values[2]*60+values[3]
    var end by rememberSaveable(start,duration){mutableStateOf(duration!=null)}
    val edited=source.copy(startLocalTime=LocalTime.of(values[0],values[1]).toString())
    val mins=if(end)b.wheelMinutes(edited,until,elapsed) else null
    val warning=when {
        edited.clockStart(b.day(s.dayId),b.trip.defaultTimezoneId)==null->"当地时间不存在或重复，请核对日期与时区"
        !end || mins!=null->null
        elapsed->"请把实际历时设在 1 分钟到 7 天之间"
        until==from->"开始和结束时间相同，请调整"
        else->"这个时刻处于当地时间切换期间，请核对"
    }
    val enabled=warning==null
    fun accept(){
        if(enabled)result(edited.startLocalTime,mins)
    }
    Dialog(close,DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        val window=(LocalView.current.parent as? DialogWindowProvider)?.window
        // Let the note dialog keep its dim behind both layers. A zero-dim
        // top window suppresses the previous layer's dim on Android.
        SideEffect {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().imePadding()
            .clickable(interactionSource=null,indication=null,onClickLabel="确认时间",onClick=::accept),
            contentAlignment=Alignment.BottomCenter) {
            val scale=LocalDensity.current.fontScale.coerceIn(1f,1.6f)
            val extra=if(maxHeight>340.dp)80.dp else 0.dp
            Box(Modifier.widthIn(max=600.dp).fillMaxWidth().padding(bottom=extra),contentAlignment=Alignment.CenterEnd) {
                Column(Modifier.widthIn(max=(284*scale).dp).fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp)).background(Color.Black)
                    .clickable(interactionSource=null,indication=null){}.verticalScroll(rememberScrollState())
                    .padding(start=16.dp,end=16.dp,top=10.dp,bottom=8.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("设置时间",Modifier.weight(1f).semantics{
                            customActions=listOf(CustomAccessibilityAction("确认时间"){if(enabled)accept();enabled})
                        },fontSize=20.sp,fontWeight=FontWeight.Medium,color=Color.White)
                        Text("清除时间",Modifier.clickable(role=Role.Button){result(null,null)}
                            .padding(vertical=14.dp),fontSize=14.sp,lineHeight=20.sp,color=Color.White)
                    }
                    if(elapsed){
                        val arrival=mins?.let{b.ticketArrive(edited.copy(durationMinutes=it))} ?: "待核"
                        Text(if(end)"右侧为实际历时，预计到达 $arrival" else "滑动右侧，设置实际历时",
                            color=Color.LightGray,fontSize=13.sp,lineHeight=18.sp)
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        repeat(4){i->
                            if(i==2){
                                Text(if(!end)"加" else if(elapsed)"历时" else if(until<from)"翌日" else "至",
                                    Modifier.clickable(onClickLabel=if(end)"去掉结束时间" else "设置结束时间"){end=!end}
                                        .widthIn(min=50.dp).padding(horizontal=11.dp,vertical=14.dp),
                                    textAlign=TextAlign.Center,color=if(end && !enabled)Color(0xfffcad94) else Color.White,fontSize=13.sp)
                            }
                            val range=if(elapsed && i==2)169 else if(i%2==0)24 else 60
                            val state=rememberLazyListState(range*200+values[i]-1)
                            val job=rememberCoroutineScope()
                            val itemHeight=(39*scale).dp
                            val half=with(LocalDensity.current){itemHeight.toPx()/2}
                            LaunchedEffect(state,half){
                                snapshotFlow{(state.firstVisibleItemIndex+1+
                                    if(state.firstVisibleItemScrollOffset>=half)1 else 0)%range}.collect {v->
                                    if(i>=2 && ticks[i]!=v)end=true
                                    if(ticks[i]!=v)ticks=ticks.copyOf().also{it[i]=v}
                                }
                            }
                            val label=listOf("开始小时","开始分钟",if(elapsed)"历时小时" else "结束小时",if(elapsed)"历时分钟" else "结束分钟")[i]
                            LazyColumn(Modifier.weight(1f).height(itemHeight*3)
                                .semantics{contentDescription=label;stateDescription=values[i].toString()},state=state,
                                flingBehavior=androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior(state),
                                horizontalAlignment=Alignment.CenterHorizontally) {
                                items(range*400){idx->
                                    val v=idx%range
                                    val on=values[i]==v
                                    Box(Modifier.fillMaxWidth().height(itemHeight)
                                        .background(if(on)Color(0xff0d0d0d) else Color.Black)
                                        .clickable{
                                            if(i>=2)end=true
                                            job.launch{state.animateScrollToItem((idx-1).coerceAtLeast(0))}
                                        },contentAlignment=Alignment.Center){
                                        Text(v.toString().padStart(2,'0'),fontSize=if(v>=100)17.sp else if(on)25.sp else 19.sp,
                                            fontWeight=if(on)FontWeight.Medium else FontWeight.Normal,
                                            modifier=Modifier.graphicsLayer { scaleX=if(v>=100)1f else if(on)1.08f else 1.26f;scaleY=if(on)1f else .87f },
                                            color=when {i>=2 && !end->Color.Gray;on->Color.White;else->Color.LightGray})
                                    }
                                }
                            }
                        }
                    }
                    if(warning!=null)Text(warning,color=Color(0xffffb69a),fontSize=13.sp)
                }
            }
        }
    }
}
