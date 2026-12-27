package com.example.tripexecutor.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Text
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

@Composable private fun SavePlaceAction(vm:MainViewModel,b:Book,s:ItemEntity) {
    val town=s.city ?: b.day(s.dayId)?.primaryCity
    val existing=remember(b.places,s,town){s.savedPlace(b.places,town)}
    var pending by remember(s.id){mutableStateOf(false)}
    TripCapsule(if(existing!=null)"已收藏" else "收藏",if(existing==null)Icons.Outlined.BookmarkBorder else null,
        modifier=Modifier.widthIn(min=72.dp).testTag("place-bookmark"),height=40) {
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

@Composable private fun RideAction(vm:MainViewModel,b:Book,s:ItemEntity) {
    var open by rememberSaveable(s.id){mutableStateOf(false)}
    var compare by rememberSaveable(s.id){mutableStateOf(false)}
    val previous=remember(b,s) {
        if(s.dayId==null)null else b.on(s.dayId).takeWhile{it.id!=s.id}
            .lastOrNull{it.status!=ItemStatus.SKIPPED && it.face() !in setOf(StopFace.NOTE,StopFace.LINK)}
    }
    TripCapsule("打车",JourneyIcons.taxi,modifier=Modifier.widthIn(min=72.dp),height=40){open=true}
    if(compare && previous!=null) {
        LegPanel(vm,b,previous,s,initialMode="打车"){compare=false}
    }
    if(!open)return
    Panel({open=false},8) {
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
            open=false
            compare=true
        }
        Menu("在地图里确认目的地",icon=JourneyIcons.navigation){open=false;vm.navigate(s,true)}
        Menu("复制目的地",icon=Icons.Outlined.ContentCopy){
            vm.nav.copyAddress(s)
            open=false
            vm.report("已复制目的地")
        }
    }
}

@Composable internal fun DetailActions(vm:MainViewModel,b:Book,s:ItemEntity,more:()->Unit) {
    val place=s.face()==StopFace.PLACE
    BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=18.dp)) {
        val width=maxWidth
        Row(Modifier.horizontalScroll(rememberScrollState()).widthIn(min=width).heightIn(min=48.dp),
            horizontalArrangement=Arrangement.spacedBy(6.dp,Alignment.CenterHorizontally),
            verticalAlignment=Alignment.CenterVertically) {
            if(s.face()!=StopFace.NOTE) TripCapsule(if(vm.lookingUpDestination==s.id)"查找中" else "导航",JourneyIcons.navigation,
                modifier=Modifier.widthIn(min=72.dp),height=40){vm.navigate(s,true)}
            if(place) {
                RideAction(vm,b,s)
                SavePlaceAction(vm,b,s)
            } else {
                TripCapsule("编辑",Icons.Outlined.Edit,height=40){vm.edit("stop",s.id)}
                TripCapsule("更多",Icons.Outlined.MoreHoriz,height=40,perform=more)
            }
            when(s.status) {
                ItemStatus.PLANNED,ItemStatus.ACTIVE -> TripCapsule("打卡",Icons.Outlined.Done,black=true,
                    modifier=Modifier.widthIn(min=80.dp),height=40){
                    vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "COMPLETED")))){
                        vm.report("已完成本站 · 可撤销")
                    }
                }
                else->TripCapsule("恢复",Icons.Outlined.Undo,black=true,modifier=Modifier.widthIn(min=80.dp),height=40){
                    vm.change(b,listOf(Op("stop",s.id,mapOf("status" to "PLANNED"))),true)
                }
            }
        }
    }
}
