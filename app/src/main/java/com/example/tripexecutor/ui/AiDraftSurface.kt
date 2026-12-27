package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.stationView

/** Keep the action bar and some of the station list on screen, even when a
 * small phone needs several warnings, dates, map and generation controls. */
@Composable internal fun AiDraftViewport(
    scrollTarget:Any?,
    header:@Composable ColumnScope.(Int)->Unit,
    rail:@Composable ()->Unit,
    content:@Composable ColumnScope.()->Unit
){
    BoxWithConstraints(Modifier.fillMaxSize()){
        val mapHeight=(maxHeight.value*.23f).toInt().coerceIn(112,186)
        val limit=maxHeight*when{
            maxHeight<300.dp->.30f
            maxHeight<420.dp->.40f
            maxHeight<570.dp->.52f
            else->.58f
        }
        val scroll=rememberScrollState()
        LaunchedEffect(scrollTarget){scroll.scrollTo(0)}
        Column(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxWidth().heightIn(max=limit).verticalScroll(scroll)){
                header(mapHeight)
            }
            rail()
            content()
        }
    }
}

/** A day owns its own draw layers as well as its scroll position. Keep
 * prefetched rows outside the date rail when returning to a scrolled day. */
@Composable internal fun ColumnScope.AiDraftList(
    positions:SaveableStateHolder,page:String,rows:LazyListScope.()->Unit
){
    Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().background(paper)){
        key(page){
            positions.SaveableStateProvider(page){
                val scroll=rememberLazyListState()
                LazyColumn(Modifier.fillMaxSize().testTag("draft-stops"),state=scroll,
                    contentPadding=PaddingValues(horizontal=20.dp,vertical=12.dp),
                    verticalArrangement=Arrangement.spacedBy(17.dp),content=rows)
            }
        }
    }
}

@Composable internal fun AiDraftChoice(checked:Boolean,label:String,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().toggleable(checked,role=Role.Checkbox,onValueChange=change)
        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        AiCheck(checked)
        Space(10)
        Text(label,fontSize=15.sp,lineHeight=22.sp)
    }
}

/** Use the itinerary's own photo policy and ticket glyphs for imported
 * candidates as well as for unselected alternatives. */
@Composable internal fun AiDraftSpot(
    spot:ParsedItem,day:ParsedDay,index:Int,trip:TripEntity,
    source:String?,saved:ItemEntity?
) {
    val row=remember(spot,day.dayIndex,day.date,day.city,day.timezoneId,index,trip,source,saved){
        val parent=DayEntity("day-"+day.dayIndex,trip.id,day.dayIndex,date=day.date,
            primaryCity=day.city,timezoneId=day.timezoneId,sortOrder=day.dayIndex)
        saved ?: spot.itineraryRow("station-"+day.dayIndex+"-"+index,trip.id,parent,index,
            "",source,trip.baseCurrency,trip.defaultTimezoneId)
    }
    val view=remember(row,trip.defaultTimezoneId){row.stationView(null,defaultZoneId=trip.defaultTimezoneId)}
    StationPhoto(row,trip,row.city ?: day.city,view)
}
