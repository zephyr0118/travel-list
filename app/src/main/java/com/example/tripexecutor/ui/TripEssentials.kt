package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

internal fun ItemEntity.nextTicket()=type==ItemType.TRANSIT &&
    (status==ItemStatus.PLANNED || status==ItemStatus.ACTIVE)

@Composable private fun DepartureEnd(clock:String?, title:String, modifier:Modifier, reverse:Boolean=false) {
    Column(modifier,horizontalAlignment=if(reverse)Alignment.End else Alignment.Start) {
        Text(clock ?: "时间待定",fontWeight=FontWeight.Bold,fontSize=if(clock==null)16.sp else 24.sp,
            lineHeight=31.sp,color=Ink)
        Text(title,fontSize=15.sp,lineHeight=21.sp,fontWeight=FontWeight.Medium,color=Ink,
            maxLines=3,overflow=TextOverflow.Ellipsis)
    }
}

/** Shares the time-zone and next-day calculation with the day drawer. */
@Composable internal fun DepartureSlip(b:Book,row:ItemEntity,detail:String?=null,open:()->Unit){
    val day=b.day(row.dayId)
    val date=b.at(row)?.toLocalDate()?.let{it.monthValue.toString()+" 月 "+it.dayOfMonth+" 日"}
        ?: day?.let{"第 "+it.dayIndex+" 天"+row.dayLabel().trimEnd()}
    val departure=row.boarding?.takeIf{it.isNotBlank()} ?: row.title.substringBefore("→").trim()
    val arrival=row.dropoff?.takeIf{it.isNotBlank()} ?: row.title.substringAfter("→","").trim()
    val arrivalTime=b.ticketArrive(row)
    val label=if(row.purchased==true)"已购票" else if(row.service.isNullOrBlank())"计划班次" else "待核票"
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.primaryContainer)
        .clickable(role=Role.Button,onClickLabel="查看下一程",onClick=open).padding(16.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(listOfNotNull("下一程",date,row.service).joinToString("  ·  "),Modifier.weight(1f),
                color=Blue,fontWeight=FontWeight.Medium,fontSize=14.sp,lineHeight=20.sp)
            Space(8)
            Caption(label,Blue)
            Icon(Icons.Outlined.ChevronRight,null,Modifier.size(17.dp),tint=Blue)
        }
        Gap(10)
        BoxWithConstraints(Modifier.fillMaxWidth()){
            if(arrival.isEmpty() || LocalDensity.current.fontScale>1.35f || maxWidth<242.dp){
                Column{
                    DepartureEnd(row.startLocalTime,departure,Modifier.fillMaxWidth())
                    if(arrival.isNotEmpty()){
                        Gap(8)
                        Icon(Icons.Outlined.South,null,Modifier.size(18.dp),tint=Blue)
                        DepartureEnd(arrivalTime,arrival,Modifier.fillMaxWidth())
                    } else if(arrivalTime!=null) Caption("预计 "+arrivalTime+" 抵达",Ink)
                }
            }else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                DepartureEnd(row.startLocalTime,departure,Modifier.weight(1f))
                Column(Modifier.padding(horizontal=6.dp).widthIn(max=82.dp),
                    horizontalAlignment=Alignment.CenterHorizontally){
                    row.durationMinutes?.takeIf{it>0}?.let{Caption(humanMinutes(it.toLong()),Blue)}
                    Icon(Icons.Outlined.East,null,Modifier.size(20.dp),tint=Blue)
                }
                DepartureEnd(arrivalTime,arrival,Modifier.weight(1f),true)
            }
        }
        row.clockZones(day,b.trip.defaultTimezoneId)?.let{Gap(6);Caption(it,Ink)}
        val check=row.boardingLabel(day)
        if(check!=null || !detail.isNullOrBlank()){
            Gap(10);HorizontalDivider(color=Blue.copy(.19f));Gap(10)
            check?.let{Caption(it,Ink)}
            detail?.takeIf{it.isNotBlank()}?.let{Caption(it,Ink)}
        }
    }
}

@Composable internal fun PackingStatus(b:Book, open:()->Unit){
    val total=b.checks.size
    val done=remember(b.checks){b.checks.count{it.checked}}
    Column(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="打开行李清单",onClick=open)
        .padding(vertical=14.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){Head("行李与证件",19)}
            Caption(when{
                total==0->"创建清单"
                done==total->"全部备齐"
                else->"已备 "+done+" / "+total
            },Blue)
            Icon(Icons.Outlined.ChevronRight,null,tint=Blue,modifier=Modifier.size(22.dp))
        }
        if(total>0){
            Gap(12)
            LinearProgressIndicator(progress={done.toFloat()/total},modifier=Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(4.dp)),color=Blue,trackColor=C.primaryContainer)
        }
    }
}


@Composable internal fun DayPreview(b:Book,day:DayEntity,open:()->Unit) {
    val entries=remember(b,day.id){b.on(day.id).filterNot{it.status==ItemStatus.SKIPPED}}
    val photo=remember(entries){entries.firstOrNull{it.type==ItemType.SIGHTSEEING || it.type==ItemType.ACTIVITY}
        ?: entries.firstOrNull{it.type==ItemType.FOOD || it.type==ItemType.SHOPPING}}
    val label=day.title?.takeIf{it.isNotBlank()} ?: day.primaryCity?.takeIf{it.isNotBlank()}
    val route=remember(entries){
        entries.filter{it.type !in setOf(ItemType.NOTE,ItemType.BUFFER,ItemType.FREE_TIME)}
            .map{if(it.boarding!=null && it.dropoff!=null)it.boarding+" → "+it.dropoff else it.title}
            .distinct()
    }
    val depart=entries.firstOrNull{it.startLocalTime!=null}
    val ticket=entries.firstOrNull{it.nextTicket()}
    val hotel=entries.firstOrNull{it.type==ItemType.HOTEL}
    val narrow=LocalDensity.current.fontScale>1.35f
    Column(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="打开第 "+day.dayIndex+" 天",onClick=open)
        .padding(vertical=15.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("DAY "+day.dayIndex,fontSize=14.sp,lineHeight=20.sp,color=Blue,fontWeight=FontWeight.Bold)
            Spacer(Modifier.width(12.dp))
            val brief=listOfNotNull(day.date?.takeLast(5)?.replace("-","/"),depart?.let{it.startLocalTime+" 开始"},
                entries.size.takeIf{it>0}?.let{"共 "+it+" 站"}).joinToString("  ·  ")
            Text(brief,Modifier.weight(1f),fontSize=13.sp,lineHeight=19.sp,color=Sub)
            Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),Sub)
        }
        Gap(8)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
            if(photo!=null && !narrow){
                StationPhoto(photo,b.trip,photo.city ?: day.primaryCity,photo.stationView(null),
                    Modifier.size(70.dp),radius=14,frame=0.dp)
                Space(13)
            }
            Column(Modifier.weight(1f)) {
                Text(label ?: if(entries.isEmpty())"安排第一站" else entries.first().title,
                    fontSize=18.sp,lineHeight=24.sp,color=Ink,fontWeight=FontWeight.SemiBold,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                if(route.isNotEmpty()){
                    Gap(4)
                    val show=if(route.size<=4)route else route.take(2)+listOf("…",route.last())
                    Text(show.joinToString(" → "),fontSize=14.sp,lineHeight=21.sp,color=Sub,
                        maxLines=if(narrow)4 else 3,overflow=TextOverflow.Ellipsis)
                } else if(entries.isEmpty() && label!=null)Caption("安排第一站",Blue)
                ticket?.let{
                    Gap(5)
                    Text(listOfNotNull(it.startLocalTime,it.service ?: it.boarding ?: it.title,
                        if(it.purchased==true)"已购票" else "待核票").joinToString("  ·  "),
                        fontSize=13.sp,lineHeight=19.sp,color=Blue)
                }
                hotel?.let{
                    Gap(3)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Icon(Icons.Outlined.Hotel,null,Modifier.size(16.dp),Sub); Space(6)
                        Text(it.title,fontSize=13.sp,lineHeight=19.sp,color=Sub,maxLines=2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    Line()
}

