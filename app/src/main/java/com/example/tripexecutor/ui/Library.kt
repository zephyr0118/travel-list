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

@Composable fun Brand() {
    Canvas(Modifier.padding(start=10.dp,end=6.dp).size(28.dp)) {
        val w=size.width
        fun sail(c:Long,vararg pts:Pair<Float,Float>) {
            val p=Path()
            pts.forEachIndexed { i,(x,y) -> if(i==0)p.moveTo(x*w,y*w) else p.lineTo(x*w,y*w) }
            p.close();drawPath(p,Color(c))
        }
        sail(0xff1173ed,.05f to .69f,.83f to .05f,.52f to .78f)
        sail(0xff18bba9,.60f to .8f,.89f to .20f,.95f to .82f,.81f to .94f)
    }
}
@Composable fun RowScope.Dock(name:String,icon:ImageVector,main:Boolean,onClick:()->Unit) {
    Row(Modifier.weight(1f).padding(horizontal=4.dp).clip(Curve).clickable(onClick=onClick).heightIn(min=46.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
        Icon(icon,null,tint=if(main) Blue else Sub,modifier=Modifier.size(20.dp));Space(7)
        Head(name,15,if(main) Blue else Sub)
    }
}
@Composable fun Space(n:Int=8)=Spacer(Modifier.width(n.dp))
@Composable fun RoundIcon(icon:ImageVector,label:String,bg:Color=Tint,fg:Color=Ink,size:Int=48,click:()->Unit) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(bg).clickable(onClick=click),contentAlignment=Alignment.Center) {Icon(icon,label,tint=fg,modifier=Modifier.size((size*.49).dp))}
}
@Composable fun Badge(name:String,fg:Color=Blue,bg:Color=C.primaryContainer) {
    Text(name,color=fg,fontSize=12.sp,lineHeight=16.sp,fontWeight=FontWeight.Medium,modifier=Modifier.background(bg,RoundedCornerShape(7.dp)).padding(horizontal=8.dp,vertical=4.dp))
}
@Composable fun DarkFoot()=Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent,.31f to Color.Transparent,.63f to Color(0x77081524),1f to Color(0xd1081524))))
fun TripEntity.span():String {
    val a=startDate?.replace("-",".") ?: return "日期待定"
    val z=endDate?.replace("-",".") ?: return a
    return if(z==a) a else a+"  –  "+if(a.take(4)==z.take(4))z.takeLast(5) else z
}
@Composable private fun TripActions(vm:MainViewModel,trip:TripEntity,pinned:Boolean,onPinned:()->Unit) {
    var visible by remember(trip.id){mutableStateOf(false)}
    Box{
        IconButton(onClick={visible=true}){
            Icon(Icons.Rounded.MoreHoriz,"管理旅行，"+trip.name,tint=Sub)
        }
        DropdownMenu(visible,{visible=false}){
            if(!trip.archived)DropdownMenuItem(
                text={Text(if(pinned)"取消置顶" else "置顶旅行")},
                leadingIcon={Icon(Icons.Rounded.PushPin,null)},onClick={
                    visible=false
                    vm.pinTrip(trip.id.takeUnless{pinned})
                    if(!pinned){vm.choose(trip.id);onPinned()}
                })
            DropdownMenuItem(text={Text("打开行程")},leadingIcon={Icon(Icons.Rounded.NearMe,null)},
                onClick={visible=false;vm.choose(trip.id);vm.go("日程")})
            DropdownMenuItem(text={Text("删除旅行",color=C.error)},
                leadingIcon={Icon(Icons.Rounded.DeleteOutline,null,tint=C.error)},
                onClick={visible=false;vm.requestDeletion(trip)})
        }
    }
}

@Composable fun Library(vm:MainViewModel,trips:List<TripEntity>,b:Book?) {
    var archive by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf(false) }
    var q by rememberSaveable { mutableStateOf("") }
    val pinned=vm.pinnedTrip
    val todayKey=vm.journeyClock.instant().atZone(ZoneId.systemDefault()).toLocalDate().toString()
    val primary=remember(trips,pinned,todayKey){
        val active=trips.filterNot{it.archived}
        active.find{it.id==pinned} ?: active.filter{it.startDate!=null && (it.endDate ?: it.startDate)>=todayKey}
            .minByOrNull{it.startDate.orEmpty()} ?: active.firstOrNull()
    }
    val main=b?.trip?.takeIf { row -> !row.archived && trips.any{it.id==row.id} }
    val places=remember(trips,archive,main,q,search,todayKey,pinned){
        trips.filter { it.archived==archive && (if(search) ("${it.name} ${it.cities} ${it.startDate.orEmpty()}").contains(q.trim(),true) else it.id!=main?.id) }
            .sortedWith(compareBy<TripEntity>{
                when {it.id==pinned->0;it.startDate==null->2;(it.endDate ?: it.startDate)<todayKey->3;else->1}
            }.thenBy{if((it.endDate ?: it.startDate.orEmpty())>=todayKey)it.startDate else null}
             .thenByDescending{it.startDate})
    }
    val homeState=rememberLazyListState()
    val searchState=rememberLazyListState()
    val navigation=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    var anchor by rememberSaveable { mutableIntStateOf(0) }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var restoring by rememberSaveable { mutableStateOf(false) }
    fun rememberHome(fromCover:Boolean=false){
        anchor=if(fromCover)0 else homeState.firstVisibleItemIndex
        offset=if(fromCover)0 else homeState.firstVisibleItemScrollOffset
    }
    fun leaveResults(){
        keyboard?.hide()
        focus.clearFocus(force=true)
        restoring=true
        archive=false;search=false;q=""
    }
    androidx.activity.compose.BackHandler(archive || search) {
        if(archive && search)archive=false else leaveResults()
    }
    LaunchedEffect(q,archive,search){
        if(search || archive)searchState.scrollToItem(0)
        else if(restoring){
            homeState.scrollToItem(anchor,offset)
            restoring=false
        }
    }
    LaunchedEffect(primary?.id,archive,search){
        if(!archive && !search && primary!=null && primary.id!=vm.chosen.value)vm.choose(primary.id)
    }
    if(!vm.libraryReady || primary!=null && b==null){
        Column(Modifier.fillMaxWidth().padding(20.dp)){
            Head("我的计划",23)
            Gap(18)
            Box(Modifier.fillMaxWidth().height(178.dp).background(Tint,Curve),contentAlignment=Alignment.Center){
                Column(horizontalAlignment=Alignment.CenterHorizontally){
                    primary?.let{Head(it.name,18);Gap(8)}
                    Caption("正在读取本机行程…")
                }
            }
        }
        return
    }
    if(trips.isEmpty()) {
        Column(Modifier.fillMaxSize()) { PlanningResume(vm); Box(Modifier.weight(1f)) { Create(vm) } }
        return
    }
    // A result shelf and the home cover have different scroll anchors. Reusing
    // the lazy layout keeps its last key at the top even after switching states.
    key(search || archive) {
    LazyColumn(Modifier.fillMaxSize(),state=if(search || archive)searchState else homeState,
        contentPadding=PaddingValues(bottom=28.dp)) {
        if(!archive && !search) item("planning") {
            PlanningResume(vm)
            NextTripInput(vm)
        }
        if(!archive && !search && main!=null) item("cover") {
            val now by produceState(vm.journeyClock.instant(),main.id) {while(true){delay(30000);value=vm.journeyClock.instant()}}
            val current=b.current
            val day=b.day(current?.dayId)
            val today=now.atZone(runCatching { ZoneId.of(day?.timezoneId ?: main.defaultTimezoneId) }.getOrDefault(ZoneId.systemDefault())).toLocalDate()
            val live=current!=null && (current.status==ItemStatus.ACTIVE || (b.at(current)?.toLocalDate() ?: day?.date?.let{runCatching{LocalDate.parse(it)}.getOrNull()})==today)
            Column(Modifier.padding(horizontal=20.dp)) {
                Gap(6)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){
                        Head(when{
                            live->"今天的行程"
                            main.id==pinned->"置顶旅行"
                            (main.endDate ?: main.startDate)?.let{it<todayKey}==true->"旅行手记"
                            else->"下一趟旅行"
                        },22)
                    }
                    Action("全部",Icons.Rounded.Sort){rememberHome(fromCover=true);search=true}
                }
                Gap(5)
                TripHero(vm,b,today,live,pinned==main.id)
                TravelHint(vm,b)
                if(live) {
                    val ticket=b.route.dropWhile{it.id!=current.id}.firstOrNull { it.type in setOf(ItemType.TRANSIT,ItemType.TRANSPORT) && it.status in setOf(ItemStatus.ACTIVE,ItemStatus.PLANNED) }
                    val guide=ticket?.let { b.guide(current,it,now) }
                    Row(Modifier.fillMaxWidth().clickable { vm.locate(current,"跟走") }.padding(vertical=15.dp),verticalAlignment=Alignment.CenterVertically) {
                        StationPhoto(current,main,day?.primaryCity,current.stationView(0),Modifier.size(66.dp))
                        Space(14)
                        Column(Modifier.weight(1f)){
                            Caption(if(current.status==ItemStatus.ACTIVE)"正在这里" else "今天的下一站    "+current.startLocalTime.orEmpty(),Blue)
                            Head(current.title,18)
                        }
                        Icon(Icons.Rounded.ChevronRight,null,tint=Blue)
                    }
                    if(ticket!=null) Row(Modifier.fillMaxWidth().background(C.primaryContainer,Curve).clickable {vm.locate(ticket,"票宿")}.padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Head(guide?.margin?.let {"最晚 "+guide.clock(it.leave)+" 出发"} ?: "确认出发时间",18,Blue)
                            Caption(listOfNotNull(ticket.startLocalTime,ticket.boarding ?: ticket.title).joinToString("   "),Ink)
                            guide?.margin?.takeIf {guide.live}?.let { Caption(if(it.slack>=0)"可用 "+humanMinutes(it.slack) else "缓冲不足，请核对检票时间",if(it.slack<0)C.error else Ink) }
                        }
                        Caption("看票",Blue)
                    }
                }
                Gap(13)
                Line()
            }
        }
        if(!archive && !search && vm.updates.showHint)item("update"){
            Box(Modifier.padding(horizontal=20.dp)){UpdatePanel(vm.updates)}
        }
        item(if(search || archive)"shelf-query" else "shelf-home") {
            Column(Modifier.padding(horizontal=20.dp)){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)){Head(if(archive)"已归档" else if(search)"我的旅行" else if(places.isEmpty())"" else "其他旅行",19)}
                    if(trips.size>1 || search) IconButton(onClick={
                        if(search && !archive) leaveResults() else {
                            if(!archive)rememberHome()
                            search=!search;q=""
                        }
                    }) {Icon(if(search)Icons.Rounded.Close else Icons.Rounded.Search,if(search)"结束搜索" else "搜索旅行")}
                    if(archive || trips.any{it.archived}) Action(if(archive)"返回" else "已归档"){
                        if(archive && !search) leaveResults() else {
                            if(!search)rememberHome()
                            archive=!archive
                        }
                    }
                }
                if(search)Field(q,"旅行名、城市或出发日"){q=it}
            }
        }
        items(places,key={it.id}) { t->
            Row(Modifier.fillMaxWidth().clickable(onClickLabel="打开"+t.name) {vm.choose(t.id);vm.go("日程")}.padding(start=20.dp,end=8.dp,top=10.dp,bottom=10.dp),verticalAlignment=Alignment.CenterVertically) {
                ShelfPicture(vm,t)
                Space(12)
                Column(Modifier.weight(1f)){
                    if(t.id==pinned)Caption("已置顶",Blue)
                    Text(t.name,color=Ink,fontSize=17.sp,lineHeight=23.sp,fontWeight=FontWeight.SemiBold,
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                    Gap(4)
                    Caption((if(t.theme=="虚构演练")"示例  ·  " else "")+t.span())
                    if(t.cities.isNotBlank() && !t.name.contains(t.cities))Text(t.cities,color=Sub,fontSize=13.sp,
                        lineHeight=19.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                TripActions(vm,t,t.id==pinned){
                    rememberHome(fromCover=true);leaveResults();navigation.launch{homeState.scrollToItem(0)}
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal=18.dp)){
                if(places.isEmpty() && (archive || search)) Menu("没有找到旅行","返回全部行程"){leaveResults()}
                if(!archive && !search) {
                    Action("本地示例",Icons.Rounded.Book){vm.go("看看示例")}
                }
            }
        }
    }
    }
}

@Composable fun Track(names:List<String>,color:Color=Ink) {
    Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
        names.forEachIndexed { i,name->
            if(i>0) {Space();Box(Modifier.size(19.dp,1.dp).background(color));Box(Modifier.size(6.dp).background(color,CircleShape));Space()}
            Text(name,color=color,fontWeight=FontWeight.Medium,fontSize=15.sp)
        }
    }
}
