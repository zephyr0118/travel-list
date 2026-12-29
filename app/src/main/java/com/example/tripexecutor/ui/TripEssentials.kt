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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*

/** Legacy tickets use TRANSIT. Cloud train and air reservations are TRANSPORT
 * and an end-of-trip deadline need not include a destination or a travel time. */
internal fun ItemEntity.ticketOrDeparture()=type==ItemType.TRANSIT || isDepartureOnly() ||
    type==ItemType.TRANSPORT && (face()==StopFace.TICKET || purchased==true || travelWindow!=null)

internal fun ItemEntity.nextTicket()=ticketOrDeparture() &&
    (status==ItemStatus.PLANNED || status==ItemStatus.ACTIVE)

@Composable private fun TicketEnd(title:String,clock:String?) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top){
        Text(title,Modifier.weight(1f),fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.SemiBold,color=coal)
        Space(6)
        Text(clock ?: "时间待核",modifier=Modifier.widthIn(max=112.dp),style=numberStyle,
            fontSize=14.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium,color=muted)
    }
}

@Composable internal fun TicketPair(b:Book,row:ItemEntity){
    val day=b.day(row.dayId)
    val model=row.stationView(null,day=day,defaultZoneId=b.trip.defaultTimezoneId)
    val start=row.boarding?.takeIf{it.isNotBlank()} ?: row.title.substringBefore("→").trim()
    val end=row.dropoff?.takeIf{it.isNotBlank()} ?: row.title.substringAfter("→","").trim()
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top){
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(17.dp))
            .background(if(paper==Color.White)Color(0xffe8e1fd) else Color(0xff38344e)),contentAlignment=Alignment.Center){
            Icon(model.icon(),null,Modifier.size(22.dp),coal)
        }
        Space(14)
        Column(Modifier.weight(1f)) {
            val purchased=when{
                row.purchased==true->"已购票"
                row.isDepartureOnly()->"固定出发"
                row.service.isNullOrBlank()->"计划班次"
                else->"待核票"
            }
            Text(listOfNotNull(row.service?.ifBlank{null} ?: model.category,purchased).joinToString("  ·  "),
                color=if(paper==Color.White)Color(0xff8565ae) else Color(0xffc8a6f6),fontWeight=FontWeight.Medium,
                fontSize=13.sp,lineHeight=18.sp)
            Gap(3)
            TicketEnd(start,row.startLocalTime?.let{row.dayLabel()+it})
            if(end.isNotEmpty() && !row.isDepartureOnly()){
                val duration=row.durationMinutes?.takeIf{it>0}
                if(duration!=null)Text(humanMinutes(duration.toLong()),color=muted,fontSize=13.sp,lineHeight=21.sp)
                else Gap(9)
                TicketEnd(end,b.ticketArrive(row))
            }
            row.boardingLabel(day)?.let{Gap(5);Caption(it,Blue)}
            row.clockZones(day,b.trip.defaultTimezoneId)?.let{Gap(5);Caption("两地当地时间  "+it)}
            if(row.service!=null && row.sourceVisit==null && row.title!=start && !row.title.contains("→")){
                Gap(5);Caption(row.title)
            }
            val foot=listOfNotNull(b.currentApproach(b.departureFor(row),row)?.displayMinutes?.takeIf{it>0}?.let{"路上约 $it 分"},
                row.gate?.takeIf{it>0}?.let{"提前 $it 分进站"},
                row.actualCostMinor?.let{"实付 "+moneyAmount(it,row.currency ?: b.trip.baseCurrency)+" "+(row.currency ?: b.trip.baseCurrency)})
            if(foot.isNotEmpty()){Gap(5);Caption(foot.joinToString("  ·  "))}
        }
    }
}

@Composable internal fun DepartureSlip(b:Book,row:ItemEntity,detail:String?=null,open:()->Unit){
    val day=b.day(row.dayId)
    val date=b.at(row)?.toLocalDate()?.let{it.monthValue.toString()+" 月 "+it.dayOfMonth+" 日"}
        ?: day?.let{"第 "+it.dayIndex+" 天"}
    PaperGroup(Modifier.clickable(role=Role.Button,onClickLabel="查看下一程",onClick=open)) {
        Row(Modifier.padding(top=11.dp,bottom=11.dp),verticalAlignment=Alignment.CenterVertically){
            Text(listOfNotNull("下一程",date).joinToString("  ·  "),Modifier.weight(1f),
                color=coal,fontWeight=FontWeight.Medium,fontSize=15.sp,lineHeight=21.sp)
            Icon(Icons.Outlined.ChevronRight,null,Modifier.size(18.dp),tint=muted)
        }
        TicketPair(b,row)
        if(!detail.isNullOrBlank()){Gap(9);Caption(detail)}
        Gap(12)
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

