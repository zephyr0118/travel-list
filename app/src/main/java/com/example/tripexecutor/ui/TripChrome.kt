package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Composable internal fun TripHeading(t:TripEntity,days:Int,edit:()->Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClickLabel="编辑旅行资料",onClick=edit)
        .padding(start=20.dp,end=20.dp,top=6.dp,bottom=7.dp)) {
        Text(t.name,fontWeight=FontWeight.Medium,fontSize=24.sp,lineHeight=29.sp,color=coal,
            maxLines=3,overflow=TextOverflow.Ellipsis)
        Gap(8)
        Row(Modifier.heightIn(min=24.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(t.caption(days),fontSize=14.sp,lineHeight=18.sp,color=Sub,fontWeight=FontWeight.Medium)
            Icon(Icons.Outlined.ChevronRight,null,Modifier.size(16.dp),Sub)
        }
    }
}

@Composable internal fun DateRail(days:List<DayEntity>,current:String?,overview:Boolean,addDay:()->Unit,
    selectDay:(String?)->Unit,overviewClick:()->Unit,raised:()->Boolean={false}) {
    val state=rememberLazyListState()
    val index=if(overview)0 else if(current==null)days.size+1 else days.indexOfFirst { it.id==current }+1
    LaunchedEffect(index,days.size) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
        var info=state.layoutInfo.visibleItemsInfo.firstOrNull{it.index==index}
        if(info==null) { state.scrollToItem(index.coerceAtLeast(0));withFrameNanos{};info=state.layoutInfo.visibleItemsInfo.firstOrNull {it.index==index} }
        val tab=info ?: return@LaunchedEffect
        val view=state.layoutInfo
        val center=(view.viewportEndOffset+view.viewportStartOffset)/2
        val delta=tab.offset+tab.size/2-center
        if(kotlin.math.abs(delta)>3) state.animateScrollBy(delta.toFloat(),androidx.compose.animation.core.tween(215))
    }
    val divider=Tint
    val base=chalk
    Column(Modifier.background(paper).drawBehind {
        val y=size.height-8.5.dp.toPx()
        if(raised())drawRect(base,topLeft=androidx.compose.ui.geometry.Offset(0f,y),
            size=androidx.compose.ui.geometry.Size(size.width,size.height-y))
        drawLine(divider,androidx.compose.ui.geometry.Offset(0f,y),androidx.compose.ui.geometry.Offset(size.width,y),.5.dp.toPx())
    }) {
        LazyRow(Modifier.fillMaxWidth().testTag("trip-tabs"),state=state,
            contentPadding=PaddingValues(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
            item(key="all"){ TripTab("总览",overview,overviewClick) }
            items(days,key={it.id}) { day->
                TripTab(day.tabName(),!overview && current==day.id){selectDay(day.id)}
            }
            item(key="pool"){ TripTab("待计划",!overview && current==null){selectDay(null)} }
            item(key="add-day") {
                Box(Modifier.size(48.dp).clickable(onClick=addDay),contentAlignment=Alignment.Center){
                    Icon(Icons.Outlined.Add,"添加日期",Modifier.size(18.dp),muted)
                }
            }
        }
        Spacer(Modifier.height(.5.dp))
    }
}

@Composable private fun TripTab(text:String,on:Boolean,click:()->Unit) {
    Column(Modifier.semantics{selected=on}.clickable(onClick=click,role=Role.Tab)
        .heightIn(min=42.dp).padding(horizontal=10.dp),horizontalAlignment=Alignment.CenterHorizontally){
        Box(Modifier.heightIn(min=40.dp).padding(top=11.dp,bottom=1.dp),contentAlignment=Alignment.Center) {
            Text(text,fontSize=14.sp,lineHeight=18.sp,letterSpacing=if(text.firstOrNull()?.isLetter()==true && text.first().code<128).65.sp else 0.sp,
                fontWeight=if(on) FontWeight.Bold else FontWeight.SemiBold,
                color=if(on) coal else muted)
        }
        Box(Modifier.size(22.dp,3.dp).background(if(on)cyanLine else Color.Transparent,CircleShape))
        Gap(7)
    }
}

@Composable internal fun TripCapsule(label:String,icon:ImageVector?,modifier:Modifier=Modifier,
    black:Boolean=false,height:Int=48,outline:Boolean=false,perform:()->Unit) {
    val dark=if(paper==Color.White)Color(0xff202020) else Ink
    val fg=if(black)paper else coal
    Row(modifier.heightIn(min=height.dp).shadow(if(black || outline)0.dp else 2.dp,CircleShape,spotColor=Color.Black.copy(.08f))
        .clip(CircleShape).background(if(black)dark else paper).border(if(black)0.dp else if(outline)1.dp else .65.dp,
            if(black || outline)dark else C.outlineVariant,CircleShape).clickable(role=Role.Button,onClick=perform)
        .padding(horizontal=if(outline)8.dp else if(height<44)11.dp else 13.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.Center) {
        if(icon!=null){
            Icon(icon,null,Modifier.size(if(height<44)16.dp else if(icon===JourneyIcons.assistant)22.dp else 20.dp),tint=fg);Space(5)
        }
        Text(label,fontSize=if(outline)12.sp else if(height<44)13.sp else 14.sp,fontWeight=FontWeight.SemiBold,color=fg,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable internal fun FloatingTools(overview:Boolean,add:()->Unit,edit:()->Unit,
    scrolling:Boolean=false,ai:()->Unit) {
    val emphasis by androidx.compose.animation.core.animateFloatAsState(
        // The tool labels are still actionable during a slow drag.
        if (scrolling) .70f else 1f, androidx.compose.animation.core.tween(140), label = "操作栏")
    BoxWithConstraints(Modifier.fillMaxWidth()
        .background(paper)
        .navigationBarsPadding()
        .padding(start=20.dp,end=20.dp,top=6.dp,bottom=6.dp)) {
        val minimum=maxWidth
        val tight = !overview && (maxWidth < 290.dp || LocalDensity.current.fontScale > 1.28f)
        val buttonWidth = if (tight) 64.dp else 80.dp
        Row(Modifier.horizontalScroll(rememberScrollState()).widthIn(min=minimum),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            Row(Modifier.graphicsLayer { alpha = emphasis }, verticalAlignment=Alignment.CenterVertically) {
                if(!overview){
                    TripCapsule("添加", if (tight) null else JourneyIcons.add, modifier=Modifier.widthIn(min=buttonWidth),perform=add)
                    Space(if (tight) 6 else 12)
                }
                if(overview)Space(12)
                TripCapsule("编辑", if (tight) null else JourneyIcons.route, modifier=Modifier.widthIn(min=buttonWidth),perform=edit)
                Space(if (tight) 6 else 10)
            }
            TripCapsule("问AI",if (tight) null else JourneyIcons.assistant,black=true,
                modifier=Modifier.widthIn(min=if (tight) 70.dp else 89.dp),perform=ai)
        }
    }
}

/** Preserve room for the route when a short, wide screen has enlarged text. */
@Composable internal fun SideTools(
    overview: Boolean, add: () -> Unit, edit: () -> Unit, ai: () -> Unit,
) {
    Column(Modifier.width(66.dp).fillMaxHeight().navigationBarsPadding().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (!overview) {
            IconButton(onClick = add) { Icon(JourneyIcons.add, "添加", Modifier.size(22.dp), tint = coal) }
        }
        IconButton(onClick = edit) { Icon(JourneyIcons.route, "编辑", Modifier.size(22.dp), tint = coal) }
        FilledIconButton(onClick = ai) { Icon(JourneyIcons.assistant, "问 AI", Modifier.size(23.dp)) }
    }
}

internal data class DayBrief(
    val title: String, val path: String, val state: String, val cover: ItemEntity?,
)

/** Keep long journeys scannable. Each day still opens its complete list. */
internal fun DayEntity.brief(items: List<ItemEntity>): DayBrief {
    val active = items.filterNot { it.status == ItemStatus.SKIPPED }
    val places = active.filter { it.face() == StopFace.PLACE || it.face() == StopFace.TICKET }.ifEmpty { active }
    val cities = places.mapNotNull { it.city?.takeIf(String::isNotBlank) }.distinct()
    val area = cities.take(2).joinToString(" → ").ifBlank { primaryCity.orEmpty() }
    val label = listOf(tabName(), title?.takeIf(String::isNotBlank) ?: area)
        .filter(String::isNotBlank).distinct().joinToString("   ")
    val part = places.take(3)
    val extra = if (places.size > part.size) " 等 " + places.size + " 站" else ""
    val route = part.joinToString("  ›  ") {
        if (!it.boarding.isNullOrBlank() && !it.dropoff.isNullOrBlank()) it.boarding + " → " + it.dropoff else it.title
    } + extra
    val done = active.count { it.status == ItemStatus.COMPLETED }
    val summary = when {
        items.isEmpty() -> "还没安排地点"
        active.isEmpty() -> "当天安排已跳过"
        done == active.size -> "已走完 " + done + " 项"
        done > 0 -> "已完成 " + done + " / " + active.size + " 项"
        else -> listOfNotNull(active.first().startLocalTime?.let { it + " 开始" },
            active.size.toString() + " 项安排").joinToString(" · ")
    }
    return DayBrief(label, route, summary, places.firstOrNull { it.face() == StopFace.PLACE } ?: places.firstOrNull())
}

@Composable private fun OverviewDay(book: Book, day: DayEntity, brief: DayBrief, open: () -> Unit) {
    val cover = brief.cover
    Row(Modifier.fillMaxWidth().testTag("overview-day-" + day.dayIndex)
        .clickable(role = Role.Button, onClickLabel = "查看当天安排", onClick = open)
        .padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(brief.title, color = coal, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (brief.path.isNotEmpty()) {
                Gap(5)
                Text(brief.path, color = Ink, fontSize = 14.sp, lineHeight = 21.sp, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            Gap(4)
            Text(brief.state, color = muted, fontSize = 12.sp, lineHeight = 18.sp)
        }
        if (cover != null && LocalDensity.current.fontScale < 1.5f) {
            val model = remember(cover, day) { cover.stationView(null, day = day, defaultZoneId = book.trip.defaultTimezoneId) }
            Space(12)
            StationPhoto(cover, book.trip, day.primaryCity, model, Modifier.size(62.dp).clearAndSetSemantics { },
                radius = 14, frame = 0.dp)
        }
        Space(6)
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(17.dp), tint = muted)
    }
}

@Composable internal fun SummaryContent(vm: MainViewModel, b: Book, tab: (String?) -> Unit) {
    var expanded by rememberSaveable(b.trip.id) { mutableStateOf(false) }
    val days = remember(b) {
        val groups = b.route.groupBy { it.dayId }
        b.days.map { it to it.brief(groups[it.id].orEmpty()) }
    }
    val pending = b.on(null).size
    val count = b.items.count { it.actualCostMinor != null }
    val tickets = b.items.count { it.type == ItemType.HOTEL || it.type == ItemType.TRANSIT }
    val packed = b.checks.count { it.checked }
    val shortlist = if (expanded) days else days.take(2)
    val due = remember(b) { b.issues() }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 14.dp, end = 20.dp, bottom = 22.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("计划概览", Modifier.weight(1f).semantics { heading() }, fontSize = 19.sp,
                lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = coal)
            TextButton(onClick = { vm.go("总览") }, contentPadding = PaddingValues(horizontal = 3.dp)) {
                Text("全程工具", color = journeyBlue, fontSize = 14.sp)
                Space(4)
                Icon(Icons.Outlined.Tune, null, Modifier.size(16.dp), tint = journeyBlue)
            }
        }
        if (due.isNotEmpty()) Menu("需要核对的安排", due.first(), Icons.Outlined.Schedule) { vm.go("冲突") }
        shortlist.forEachIndexed { index, (day, brief) ->
            if (index > 0) HorizontalDivider(color = hairline, thickness = .7.dp)
            key(day.id) { OverviewDay(b, day, brief) { tab(day.id) } }
        }
        if (days.size > 2) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (expanded) "收起" else "展开全部", fontSize = 14.sp, color = journeyBlue)
                Space(4)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                    Modifier.size(18.dp), tint = journeyBlue)
                if (!expanded) {
                    Space(8)
                    Text("还有 " + (days.size - 2) + " 天", fontSize = 13.sp, color = muted)
                }
            }
        }
        if (expanded || pending > 0 || days.isEmpty()) {
            Menu("待计划", if (pending > 0) "$pending 个地点" else "", Icons.Outlined.Place) { tab(null) }
        }
        Gap(9)
        HorizontalDivider(color = hairline, thickness = .7.dp)
        Gap(12)
        val tools = listOf(
            Triple("旅行账本", if (count == 0) "记一笔" else "已记 $count 笔", "花费"),
            Triple("车票与住宿", if (tickets == 0) "添加安排" else "$tickets 项", "票宿"),
            Triple("行李清单", if (b.checks.isEmpty()) "整理行李" else "$packed / " + b.checks.size + " 件", "清单")
        )
        val icons = listOf(Icons.Outlined.AccountBalanceWallet, Icons.Outlined.ConfirmationNumber, Icons.Outlined.Checklist)
        if (LocalDensity.current.fontScale > 1.25f || journeyWidth() < 335.dp) {
            tools.forEachIndexed { index, (label, status, page) -> Menu(label, status, icons[index]) { vm.go(page) } }
        } else Row(Modifier.fillMaxWidth()) {
            tools.forEachIndexed { index, (label, status, page) ->
                Column(Modifier.weight(1f).clickable(role = Role.Button) { vm.go(page) }
                    .padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icons[index], null, Modifier.size(21.dp), tint = journeyBlue)
                    Gap(7)
                    Text(label, color = coal, fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
                    Gap(2)
                    Text(status, color = muted, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }
        Gap(10)
        Menu("在路上", b.current?.title ?: "回看旅行", Icons.Outlined.NearMe) {
            b.current?.let { vm.locate(it, "跟走") } ?: vm.go("回顾")
        }
    }
}

/** On short screens a fixed-height portrait card can push its action
 * behind the system bar. Give the date rail and pager separate columns
 * when the remaining height cannot accommodate both as rows. */
@Composable internal fun ShortDayDrawer(
    vm: MainViewModel, book: Book, dayId: String?, stops: List<ItemEntity>, numbers: Map<String,Int>,
    bottom: Dp, sideBySide: Boolean, tab: (String?) -> Unit, overview: () -> Unit,
    show: (ItemEntity) -> Unit, add: () -> Unit,
) {
    val dates: @Composable () -> Unit = {
        DateRail(book.days, dayId, false, { vm.edit("day") }, tab, overview)
    }
    val cards: @Composable () -> Unit = {
        key(dayId) { MapCards(vm, book, stops, numbers, show, short = true, add = add) }
    }
    val space = Modifier.fillMaxSize().padding(bottom = bottom)
    if (sideBySide) {
        Row(space, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(.40f)) { dates() }
            Box(Modifier.weight(.60f).fillMaxHeight()) { cards() }
        }
    } else {
        Column(space) { dates(); cards() }
    }
}

@Composable private fun ShortPager(
    pager: PagerState, book: Book, stops: List<ItemEntity>, numbers: Map<String, Int>,
    show: (ItemEntity) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 270.dp
        val inset = if (wide) 12.dp else 6.dp
        val imageSide = (maxHeight - 16.dp).coerceIn(30.dp, 64.dp)
        val font = LocalDensity.current.fontScale
        val secondary = maxHeight.value >= 36 * font + 20
        val count = maxWidth.value >= 150 + 55 * font
        HorizontalPager(pager, Modifier.fillMaxSize().testTag("short-day-pager"),
            contentPadding = PaddingValues(horizontal = inset, vertical = 4.dp), pageSpacing = 8.dp,
            key = { stops[it].id }) { i ->
            val s = stops[i]
            val model = remember(s, numbers, book) {
                s.stationView(numbers[s.id], day = book.day(s.dayId), defaultZoneId = book.trip.defaultTimezoneId)
            }
            val progress = "${i + 1}/${stops.size}"
            Row(Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)).background(chalk)
                .semantics { stateDescription = "第${i + 1}项，共${stops.size}项" }
                .clickable(onClickLabel = "查看${s.title}") { show(s) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (wide) {
                    StationPhoto(s, book.trip, book.day(s.dayId)?.primaryCity, model, Modifier.size(imageSide), 14, 0.dp)
                    Space(10)
                }
                Column(Modifier.weight(1f)) {
                    Text(s.title, fontSize = 16.sp, lineHeight = 20.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = coal, fontWeight = FontWeight.Bold)
                    if (secondary) {
                        Gap(2)
                        Text(listOfNotNull(model.status, model.category, model.clock).joinToString(" · "), fontSize = 11.sp,
                            lineHeight = 16.sp, color = Sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (count) {
                    Space(6)
                    Text(progress, color = Sub, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 70.dp))
                }
            }
        }
    }
}

@Composable internal fun MapCards(vm:MainViewModel,b:Book,stops:List<ItemEntity>,numbers:Map<String,Int>,
    show:(ItemEntity)->Unit,short:Boolean=false,add:()->Unit) {
    if(stops.isEmpty()) {
        val size = if (short) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(125.dp)
        Box(size,contentAlignment=Alignment.Center) {
            TripCapsule("添加地点",Icons.Outlined.Add,perform=add)
        };return
    }
    val pager=rememberPagerState(stops.indexOfFirst{it.id==vm.focus}.coerceAtLeast(0)) { stops.size }
    val current=stops.getOrNull(pager.currentPage) ?: return
    LaunchedEffect(pager,stops) {
        snapshotFlow{pager.settledPage}.collect { index->
            stops.getOrNull(index)?.let {vm.select(it.dayId,it.id)}
        }
    }
    if (short) {
        ShortPager(pager, b, stops, numbers, show)
        return
    }
    Column(Modifier.fillMaxWidth().background(Tint.copy(.4f))) {
        Spacer(Modifier.height(7.5.dp))
        HorizontalPager(pager,Modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=16.dp),pageSpacing=8.dp,key={stops[it].id}){i->
            val s=stops[i]
            val m=remember(s,numbers,b){s.stationView(numbers[s.id],day=b.day(s.dayId),defaultZoneId=b.trip.defaultTimezoneId)}
            Row(Modifier.fillMaxWidth().heightIn(min=108.dp).shadow(6.dp,RoundedCornerShape(32.dp),spotColor=Color.Black.copy(.13f))
                .background(paper).clickable{show(s)}.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                StationPhoto(s,b.trip,b.day(s.dayId)?.primaryCity,m,Modifier.size(84.dp),22,0.dp)
                Space(12)
                Column(Modifier.weight(1f)) {
                    Text(s.title,fontSize=17.sp,lineHeight=22.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=coal,fontWeight=FontWeight.Bold)
                    Gap(5)
                    Text(listOfNotNull(m.status, m.category).joinToString(" · "),fontSize=11.sp,lineHeight=15.sp,color=Sub)
                    (s.openingHoursRaw ?: m.clock ?: m.copy)?.let{ Gap(3);Text(it,Modifier.background(chalk,RoundedCornerShape(4.dp)).padding(3.dp),fontSize=10.sp,lineHeight=14.sp,color=Sub,maxLines=1,overflow=TextOverflow.Ellipsis) }
                }
            }
        }
        val nav=with(LocalDensity.current){WindowInsets.navigationBars.getBottom(this).toDp()}
        Box(Modifier.fillMaxWidth().height((52.dp-nav).coerceIn(26.dp,50.dp)),contentAlignment=Alignment.Center){
            Row(Modifier.fillMaxWidth().padding(horizontal=40.dp),verticalAlignment=Alignment.CenterVertically){
                val hue=Blue
                if(pager.currentPage>0)Box(Modifier.size(6.dp).background(hue,CircleShape))
                Spacer(Modifier.weight(1f))
                val next=stops.getOrNull(pager.currentPage+1)
                if(next!=null){
                    if (current.status != ItemStatus.SKIPPED) b.plannedApproach(next)?.let { minutes ->
                        Text("预计 " + shortMinutes(minutes.toLong()), fontSize=10.sp, color=Sub,
                            maxLines=1, overflow=TextOverflow.Ellipsis, modifier=Modifier.widthIn(max=90.dp))
                    }
                    Space(10)
                    Box(Modifier.size(6.dp).background(hue,CircleShape))
                }
            }
            Box(Modifier.size(24.dp).background(coal,CircleShape),contentAlignment=Alignment.Center) {
                val number=numbers[current.id]
                if(number!=null)Text("$number",color=paper,fontSize=12.sp)
                else Icon(current.stationView(null).icon(),null,Modifier.size(14.dp),paper)
            }
        }
    }
}
