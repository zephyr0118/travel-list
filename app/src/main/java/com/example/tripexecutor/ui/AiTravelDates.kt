package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.*
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.launch

internal fun aiDayCount(start:LocalDate,end:LocalDate):Int?=
    ChronoUnit.DAYS.between(start,end).takeIf{it in 0L..365L}?.toInt()?.plus(1)

@Composable internal fun AiTravelDates(
    start:String?,count:Int?,zone:String?,dismiss:()->Unit,choose:(String?,Int?)->Unit
){
    val initial=start?.let(LocalDate::parse)
    val today=remember(zone){LocalDate.now(zone?.let(ZoneId::of) ?: ZoneId.systemDefault())}
    var first by rememberSaveable{mutableStateOf(initial)}
    var last by rememberSaveable{mutableStateOf(initial?.plusDays((count ?: 1)-1L))}
    var month by rememberSaveable{mutableStateOf(YearMonth.from(initial ?: today))}
    var flexible by rememberSaveable{mutableStateOf(count!=null && start==null)}
    var days by rememberSaveable{mutableIntStateOf(count ?: 3)}
    var scrolling by remember{mutableStateOf(false)}
    val origin=first
    val chosen=origin?.let{aiDayCount(it,last ?: it)}
    @Composable fun toggleLength(){
        Row(Modifier.clip(CircleShape).background(chalk).toggleable(flexible,role=Role.Switch){flexible=it}
            .heightIn(min=48.dp).padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.size(39.dp,22.dp).background(if(flexible)cyanLine else quiet,CircleShape)
                .padding(2.dp),contentAlignment=if(flexible)Alignment.CenterEnd else Alignment.CenterStart){
                Box(Modifier.size(18.dp).background(Color.White,CircleShape))
            }
            Space(6)
            Caption("灵活天数",if(flexible)coal else muted)
        }
    }
    AiSheet(onDismissRequest=dismiss,title={
        BoxWithConstraints(Modifier.fillMaxWidth()){
            if(maxWidth<(88+157*LocalDensity.current.fontScale).dp){
                Column{Head("你想去多久？",19);Gap(4);toggleLength()}
            }else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("你想去多久？",21)}
                toggleLength()
            }
        }
    },text={
        if(flexible)AiDayWheel(days,{days=it},{scrolling=it})
        else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())){
            if(zone!=null)Caption("时区  "+zone)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head(month.year.toString()+"年"+month.monthValue+"月",19)}
                IconButton(onClick={month=month.minusMonths(1)}){
                    Icon(Icons.Outlined.ChevronLeft,"上一月",tint=coal)
                }
                IconButton(onClick={month=month.plusMonths(1)}){
                    Icon(Icons.Outlined.ChevronRight,"下一月",tint=coal)
                }
            }
            Row(Modifier.fillMaxWidth()){
                "日一二三四五六".forEach{weekday->
                    Box(Modifier.weight(1f).height(36.dp),contentAlignment=Alignment.Center){
                        Caption(weekday.toString())
                    }
                }
            }
            val offset=month.atDay(1).dayOfWeek.value%7
            repeat((offset+month.lengthOfMonth()+6)/7){week->
                Row(Modifier.fillMaxWidth()){
                    repeat(7){column->
                        val day=week*7+column-offset+1
                        Box(Modifier.weight(1f).heightIn(min=48.dp),contentAlignment=Alignment.Center){
                            if(day in 1..month.lengthOfMonth()){
                                val date=month.atDay(day)
                                val on=date==first || date==last
                                val middle=origin!=null && date>origin && last?.isAfter(date)==true
                                val shape=if(middle)androidx.compose.ui.graphics.RectangleShape else CircleShape
                                Box(Modifier.fillMaxWidth().heightIn(min=46.dp).clip(shape)
                                    .background(when{
                                        on->coal
                                        middle || date==today->C.primaryContainer
                                        else->Color.Transparent
                                    })
                                    .selectable(on || middle,role=Role.Button){
                                        if(origin==null || last!=null || date<origin){
                                            first=date
                                            last=null
                                        }else last=date
                                    }.semantics{contentDescription=date.toString()},
                                    contentAlignment=Alignment.Center){
                                    Text(day.toString(),fontSize=15.sp,lineHeight=21.sp,
                                        color=if(on)paper else if(date==today)Blue else coal)
                                }
                            }
                        }
                    }
                }
            }
            Gap(9)
            when{
                origin==null->Caption("选出发和结束日期，或只选一天。")
                chosen==null->Caption("一次最多选择 366 天，请重新选择日期。",C.error)
                else->Caption(origin.toString()+(last?.let{"  至  "+it} ?: "")+"  ·  "+chosen+" 天")
            }
        }
    },confirmButton={
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=if(count==null)Arrangement.Center else Arrangement.SpaceBetween){
            if(count!=null)Box(Modifier.weight(1f)){Action("清除日期"){choose(null,null)}}
            TripCapsule("确定",null,Modifier.widthIn(min=136.dp),black=true,
                enabled=if(flexible)!scrolling else chosen!=null){
                if(flexible)choose(null,days)else choose(origin?.toString(),chosen)
            }
        }
    })
}

@Composable private fun AiDayWheel(initial:Int,choose:(Int)->Unit,moving:(Boolean)->Unit){
    // The first and last blanks let both boundary values reach the middle.
    val state=rememberLazyListState(initialFirstVisibleItemIndex=(initial-1).coerceIn(0,365))
    val scope=rememberCoroutineScope()
    val fontScale=LocalDensity.current.fontScale
    val scale=fontScale.coerceIn(1f,1.4f)
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val height=minOf((108*scale).dp,maxHeight/3).coerceAtLeast(30.dp)
        val half=with(LocalDensity.current){height.toPx()/2}
        val available=height.value/fontScale
        val small=available<66f
        val selected by remember(state,half){derivedStateOf{
            (state.firstVisibleItemIndex+1+if(state.firstVisibleItemScrollOffset>=half)1 else 0).coerceIn(1,366)
        }}
        LaunchedEffect(selected,state.isScrollInProgress){choose(selected);moving(state.isScrollInProgress)}
        Box(Modifier.fillMaxWidth().height(height*3),contentAlignment=Alignment.Center){
            Box(Modifier.fillMaxWidth().height(height).background(chalk,Curve))
            LazyColumn(Modifier.fillMaxSize().testTag("ai:day-wheel").semantics{
                contentDescription="行程天数"
                stateDescription=selected.toString()+" 天"
            },state=state,flingBehavior=rememberSnapFlingBehavior(state)){
                items(368){number->
                    val active=number==selected
                    Box(Modifier.fillMaxWidth().height(height),contentAlignment=Alignment.Center){
                        if(number in 1..366)Text(number.toString(),
                            Modifier.fillMaxWidth().height(height).selectable(active,role=Role.RadioButton){
                                scope.launch{state.animateScrollToItem(number-1)}
                            }.wrapContentSize(Alignment.Center),
                            color=if(active)coal else quiet,
                            fontSize=minOf(available*.65f,if(small)24f else if(active)54f else 41f).sp,
                            lineHeight=minOf(available*.85f,if(small)31f else 63f).sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
