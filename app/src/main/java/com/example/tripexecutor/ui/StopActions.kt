package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

/** An itinerary stop and the user's saved place have different lifetimes.
 * Match by address too so two branches can be kept independently. */
internal fun ItemEntity.savedPlace(places:List<PlaceEntity>,town:String?) = places.firstOrNull {
    it.name.trim()==title.trim() && it.city.orEmpty().trim()==town.orEmpty().trim() &&
        it.address.orEmpty().trim()==address.orEmpty().trim() &&
        (countryCode.isNullOrBlank() || it.countryCode.isNullOrBlank() || countryCode==it.countryCode)
}

@Composable internal fun SavePlaceAction(vm:MainViewModel,b:Book,s:ItemEntity,accessory:Boolean=false,
    textOnly:Boolean=false) {
    val town=s.city ?: b.day(s.dayId)?.primaryCity
    val existing=remember(b.places,s,town){s.savedPlace(b.places,town)}
    var pending by remember(s.id){mutableStateOf(false)}
    TripCapsule(if(existing!=null)"已收藏" else "收藏",if(existing==null && !textOnly)Icons.Outlined.BookmarkBorder else null,
        modifier=Modifier.widthIn(min=72.dp).testTag(if(accessory)"place-bookmark-tools" else "place-bookmark"),height=48) {
        if(existing!=null) vm.edit("place",existing.id)
        else if(!pending){
            pending=true
            vm.runAction {
                try {
                    if(s.savedPlace(vm.store.read(s.tripId).places,town)==null) {
                        vm.repo.newPlace(s.title,s.countryCode,town,localName=s.localName,address=s.address,
                            suggestedDuration=s.durationMinutes,openingHours=s.openingHoursRaw,priceNote=s.priceNote)
                    }
                    vm.report("已收藏")
                } finally { pending=false }
            }
        }
    }
}

/** Keep the actual adjacent drop-off, including a confirmed station
 * represented by a note. Unbound note cards are still not pickup pins. */
internal fun Book.rideOrigin(target:ItemEntity,bound:(ItemEntity)->Boolean):ItemEntity? {
    val prior=departureFor(target) ?: return null
    if(bound(prior))return prior
    return on(target.dayId).takeWhile{it.id!=target.id}.lastOrNull{
        it.status!=ItemStatus.SKIPPED && it.face() !in setOf(StopFace.NOTE,StopFace.LINK)
    }
}

@Composable internal fun RidePanel(vm:MainViewModel,b:Book,s:ItemEntity,close:()->Unit) {
    var compare by rememberSaveable(s.id){mutableStateOf(false)}
    val previous=remember(vm,b,s){derivedStateOf{
        b.rideOrigin(s){from->vm.cloud.resources.segment(b,from,s)!=null}
    }}.value
    if (compare && previous != null) {
        LegPanel(vm,b,previous,s,initialMode="打车",close=close)
        return
    }
    Panel(close, 8) {
        Head("打车去这里",21)
        Gap(12)
        Text(s.title,fontSize=17.sp,color=coal)
        val town=s.city ?: b.day(s.dayId)?.primaryCity
        val detail=listOfNotNull(town,s.address?.takeUnless{it==s.title}).distinct().joinToString("  ")
        if(detail.isNotBlank()) Caption(detail)
        Gap(10)
        Caption("核对下车入口后，在叫车应用里确认价格和订单。沿途不会下单。")
        Gap(8)
        if(previous!=null)Menu("从上一站出发",previous.dropoff ?: previous.title,Icons.Outlined.Route){
            compare=true
        }
        Menu("在地图里确认目的地",icon=JourneyIcons.navigation){close();vm.navigate(s,true)}
        Menu("复制目的地",icon=Icons.Outlined.ContentCopy){
            vm.nav.copyAddress(s)
            close()
            vm.report("已复制目的地")
        }
    }
}

@Composable internal fun StationProgress(vm: MainViewModel, b: Book, s: ItemEntity, close: () -> Unit) {
    val undo = s.status == ItemStatus.COMPLETED || s.status == ItemStatus.SKIPPED
    var changing by remember(s.id, s.status) { mutableStateOf(false) }
    TripCapsule(if (undo) "恢复" else "打卡", if (undo) Icons.Outlined.Undo else Icons.Outlined.Done,
        modifier = Modifier.widthIn(min = 78.dp).testTag("station-progress-tools"), height = 48) {
        if (!changing) {
            changing = true
            close()
            vm.change(b, listOf(Op("stop", s.id, mapOf("status" to if (undo) "PLANNED" else "COMPLETED"))), undo) {
                if (!undo) vm.report("已完成本站 · 可撤销")
                changing = false
            }
        }
    }
}

/** A generic luggage task or visit without a destination cannot
 * identify the place to navigate to. Keep name search in More. */
internal fun ItemEntity.missingStopAction(dayCity: String?): String? {
    if (!address.isNullOrBlank() || latitude != null || longitude != null ||
        !sourceVisit.isNullOrBlank() || face() == StopFace.NOTE || face() == StopFace.TICKET) return null
    return when {
        type == ItemType.HOTEL && subtype in setOf("luggage_drop", "luggage_pickup") &&
            title.trim() in setOf("寄存行李", "取回行李", "取行李", "行李寄存") -> "补充寄存点"
        city.isNullOrBlank() && dayCity.isNullOrBlank() && boarding.isNullOrBlank() &&
            dropoff.isNullOrBlank() -> "补充地点"
        else -> null
    }
}

// The standalone detail page draws its own action bar inside Guide.
// Keep transient feedback above both the one- and two-line layouts.
internal val LocalDetailBarHeight=staticCompositionLocalOf<MutableIntState?>{null}

@Composable internal fun DetailSnackbar(state:SnackbarHostState,height:MutableIntState) {
    SnackbarHost(state,Modifier.padding(bottom=with(LocalDensity.current){height.intValue.toDp()}))
}

@Composable internal fun DetailActions(
    vm: MainViewModel, b: Book, s: ItemEntity, compact: Boolean = false, more: () -> Unit,
) {
    val done = s.status == ItemStatus.COMPLETED || s.status == ItemStatus.SKIPPED
    val checkIn = !done && (s.arrivedAt != null || s.status == ItemStatus.ACTIVE)
    val note = s.face() == StopFace.NOTE
    val timeBlock = s.type == ItemType.BUFFER || s.type == ItemType.FREE_TIME
    val missing = s.missingStopAction(b.day(s.dayId)?.primaryCity)
    val loading = vm.lookingUpDestination == s.id
    val label = when {
        done -> "恢复此站"
        checkIn -> "打卡"
        timeBlock -> "调整时间"
        note -> "编辑笔记"
        missing != null -> missing
        loading -> "查找中"
        else -> "导航"
    }
    val icon = when {
        done -> Icons.Outlined.Undo
        checkIn -> Icons.Outlined.Done
        timeBlock -> Icons.Outlined.Schedule
        note -> Icons.Outlined.Edit
        missing != null -> Icons.Outlined.EditLocation
        else -> JourneyIcons.navigation
    }
    val perform: () -> Unit = {
        when {
            done -> vm.change(b, listOf(Op("stop", s.id, mapOf("status" to "PLANNED"))), true)
            checkIn -> vm.change(b, listOf(Op("stop", s.id, mapOf("status" to "COMPLETED")))) {
                vm.report("已完成本站 · 可撤销")
            }
            note || timeBlock || missing != null -> vm.edit("stop", s.id)
            else -> vm.navigate(s, true)
        }
    }
    if (compact) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(more, modifier = Modifier.testTag("station-more")) {
                Icon(Icons.Outlined.MoreHoriz, "更多", Modifier.size(22.dp), tint = coal)
            }
            TripCapsule(label, null, Modifier.testTag("station-primary"),
                black = true, enabled = !loading && !vm.saving, perform = perform)
        }
        return
    }
    val measured=LocalDetailBarHeight.current
    Column(Modifier.fillMaxWidth().background(paper).navigationBarsPadding()
        .onSizeChanged{measured?.intValue=it.height}) {
        HorizontalDivider(color = hairline, thickness = .65.dp)
        val place = s.face() == StopFace.PLACE && !timeBlock && missing == null
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val density=LocalDensity.current
            val narrow=density.fontScale>1.16f || maxWidth<355.dp
            val canFinish=place && !done && !checkIn
            // Budget the live primary label, 已收藏 and 打卡 at the user's
            // text scale. Extra-large labels get a second row instead of clipping.
            val stacked=canFinish && maxWidth < 178.dp+with(density){14.sp.toDp()*(label.length+5).toFloat()}
            val row=Modifier.fillMaxWidth().padding(horizontal=if(narrow)12.dp else 16.dp)
            val spacing=Arrangement.spacedBy(if(narrow)6.dp else 7.dp)
            val extras:@Composable RowScope.()->Unit={
                if(place)SavePlaceAction(vm,b,s,textOnly=narrow)
                if(canFinish){
                    TripCapsule("打卡",if(narrow)null else Icons.Outlined.Done,
                        modifier=Modifier.testTag("station-finish").then(if(stacked)Modifier.weight(1f) else Modifier),
                        black=true,enabled=!vm.saving){
                        vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "COMPLETED")))){
                            vm.report("已完成本站 · 可撤销")
                        }
                    }
                }
            }
            Column(Modifier.padding(vertical=8.dp)){
                Row(row,horizontalArrangement=spacing,verticalAlignment=Alignment.CenterVertically){
                    TripCapsule(label,if(narrow)null else icon,Modifier.weight(1f).testTag("station-primary"),
                        black=!place || done || checkIn,enabled=!loading && !vm.saving,perform=perform)
                    if(!stacked)extras()
                    IconButton(more,modifier=Modifier.testTag("station-more")){
                        Icon(Icons.Outlined.MoreHoriz,"更多",Modifier.size(22.dp),tint=coal)
                    }
                }
                if(stacked){
                    Gap(6)
                    Row(row,horizontalArrangement=spacing,verticalAlignment=Alignment.CenterVertically,content=extras)
                }
            }
        }
    }
}
