package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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

@Composable internal fun SavePlaceAction(vm:MainViewModel,b:Book,s:ItemEntity) {
    val town=s.city ?: b.day(s.dayId)?.primaryCity
    val existing=remember(b.places,s,town){s.savedPlace(b.places,town)}
    var pending by remember(s.id){mutableStateOf(false)}
    TripCapsule(if(existing!=null)"已收藏" else "收藏",if(existing==null)Icons.Outlined.BookmarkBorder else null,
        modifier=Modifier.widthIn(min=72.dp).testTag("place-bookmark"),height=48) {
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

@Composable internal fun RidePanel(vm:MainViewModel,b:Book,s:ItemEntity,close:()->Unit) {
    var compare by rememberSaveable(s.id){mutableStateOf(false)}
    val previous=remember(b,s) {
        if(s.dayId==null || s.status==ItemStatus.SKIPPED)null else b.on(s.dayId).takeWhile{it.id!=s.id}
            .lastOrNull{it.status!=ItemStatus.SKIPPED && it.face() !in setOf(StopFace.NOTE,StopFace.LINK)}
    }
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
        modifier = Modifier.widthIn(min = 78.dp), height = 48) {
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
            note || missing != null -> vm.edit("stop", s.id)
            else -> vm.navigate(s, true)
        }
    }
    if (compact) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(more, modifier = Modifier.testTag("station-more")) {
                Icon(Icons.Outlined.MoreHoriz, "更多", Modifier.size(22.dp), tint = coal)
            }
            Button(perform, enabled = !loading && !vm.saving, modifier = Modifier.testTag("station-primary")
                .heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(containerColor = journeyBlue, contentColor = C.onPrimary)) {
                Text(label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().background(paper).navigationBarsPadding()) {
        HorizontalDivider(color = hairline, thickness = .65.dp)
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = more, modifier = Modifier.testTag("station-more").heightIn(min = 48.dp)) {
                Icon(Icons.Outlined.MoreHoriz, null, Modifier.size(21.dp), tint = coal)
                Spacer(Modifier.width(6.dp))
                Text("更多", fontSize = 15.sp, lineHeight = 22.sp, color = coal)
            }
            Button(onClick = perform, enabled = !loading && !vm.saving, modifier = Modifier.testTag("station-primary").weight(1f).heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = journeyBlue, contentColor = C.onPrimary)) {
                Icon(icon, null, Modifier.size(20.dp))
                Spacer(Modifier.width(7.dp))
                Text(label, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
