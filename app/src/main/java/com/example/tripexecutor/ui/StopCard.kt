package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.LocalDate

@Composable private fun Hint(value:String?,lines:Int=2){
    if(!value.isNullOrBlank()) Text(value,fontSize=13.sp,lineHeight=19.sp,color=Sub,maxLines=lines,overflow=TextOverflow.Ellipsis)
}
@Composable internal fun StopCard(s:ItemEntity,t:TripEntity,d:DayEntity,n:Int,active:Boolean,open:()->Unit,time:()->Unit){
    val kind=remember(s){s.layout()}
    val v=remember(s){s.visit()?.takeIf{it.title==s.title}}
    val note=s.displayNote() ?: v?.intro ?: atlas.firstOrNull{it.city==(s.city ?: d.primaryCity) && it.name==s.title}?.why
    val duration=s.durationMinutes?.let{humanMinutes(it.toLong())}
    val start=s.startLocalTime?.let{s.dayLabel()+it}
    val end=s.finishLabel()
    val from=s.boarding ?: s.title.substringBefore("→","").trim().ifBlank{null}
    val to=s.dropoff ?: s.title.substringAfter("→","").trim().ifBlank{null}
    val clock=listOfNotNull(start?.let{it+(end?.let{a->" – $a"} ?: "")} ?: "时间待定",duration).joinToString("  ·  ")
    val flag=listOfNotNull(if(s.purchased==true)"已购" else if(s.protected())"锁定" else null,s.progress().takeUnless{it=="计划"}).joinToString(" · ")
    val accent=if(C.surface.luminance()>.5f)Color(0xff685199) else Color(0xffc5b1fc)
    val base=when{
        active->C.primaryContainer
        kind==StopLayout.RAIL->accent.copy(.085f)
        kind==StopLayout.STAY->Tint
        else->C.surface
    }
    if(kind in setOf(StopLayout.MEAL,StopLayout.VISIT,StopLayout.EVENT,StopLayout.BREAK,StopLayout.LINK,StopLayout.TRANSFER)){
        val ctx=androidx.compose.ui.platform.LocalContext.current
        val revision by com.example.tripexecutor.provider.PublicData.revision.collectAsState()
        val image=remember(s,d,t,revision){s.gallery(ctx,t,d.primaryCity).firstOrNull{photo->
            listOf("AI 创作","通用素材","片区参考","氛围").none{it in photo.label}
        }}
        val current=s.status==ItemStatus.ACTIVE
        val tint=if(current)C.error else Blue
        Row(Modifier.fillMaxWidth().clip(Curve).background(if(active)C.primaryContainer else C.surface)
            .clickable(onClick=open).heightIn(min=64.dp).padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.widthIn(min=54.dp).heightIn(min=48.dp).clickable(onClick=time),contentAlignment=Alignment.CenterStart){
                Text(start ?: "待定",fontSize=15.sp,fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,fontWeight=FontWeight.Bold,color=Ink)
            }
            Box(Modifier.size(26.dp).background(if(current)tint else C.primaryContainer,CircleShape),contentAlignment=Alignment.Center){
                Text(n.toString(),fontSize=12.sp,color=if(current)C.onError else tint,fontWeight=FontWeight.Bold)
            }
            Space(10)
            Column(Modifier.weight(1f)){
                Text(s.title,fontSize=17.sp,lineHeight=23.sp,fontWeight=FontWeight.SemiBold)
                Caption(listOfNotNull(types[s.type],duration,flag.ifBlank{null}).joinToString(" · "),if(flag.isBlank())Sub else tint)
                s.lastEntry?.let{Caption("最晚入场 "+it,C.error)}
                s.closingTime?.let{Caption("闭馆 "+it,C.error)}
            }
            if(image!=null){
                Space(8)
                Picture(s.art(t),Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),image.uri)
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(vertical=5.dp).clip(RoundedCornerShape(17.dp)).background(base)
        .clickable(onClick=open).padding(horizontal=if(kind in listOf(StopLayout.STAY,StopLayout.RAIL))13.dp else 5.dp,vertical=10.dp)){
        when(kind){
            StopLayout.RAIL->{
                Row(verticalAlignment=Alignment.CenterVertically){
                    Icon(Icons.Rounded.Train,null,tint=accent,modifier=Modifier.size(19.dp)); Space(6)
                    Head("$n   "+(s.service ?: s.title),15,accent)
                    Spacer(Modifier.weight(1f))
                    Caption(flag.ifBlank{"计划车次"},accent)
                }
                Gap(9)
                if(from==null || to==null){
                    Head(clock,17)
                    Caption(listOfNotNull(from,to,"点开核对车站与票面").joinToString("  ·  "))
                } else Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){Head(start ?: "待定",20);Head(from,15)}
                    Column(Modifier.weight(.88f),horizontalAlignment=Alignment.CenterHorizontally){
                        Hint(duration);Icon(Icons.Rounded.East,null,tint=accent)
                    }
                    Column(Modifier.weight(1f),horizontalAlignment=Alignment.End){Head(end ?: "待定",20);Head(to,15)}
                }
                if(note!=null){Gap(10);HorizontalDivider(color=accent.copy(.2f));Gap(7);Hint(note)}
            }
            StopLayout.METRO,StopLayout.BUS->{
                val bus=kind==StopLayout.BUS
                val lines=s.service ?: v?.type ?: s.title
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.background(if(bus)Color(0xff107569) else Color(0xff3655a2),RoundedCornerShape(9.dp)).padding(8.dp)){
                        Icon(if(bus)Icons.Rounded.DirectionsBus else Icons.Rounded.Subway,null,tint=Color.White)
                    }
                    Space(10)
                    Column(Modifier.weight(1f)){Head("$n  $lines",16);Caption(clock)}
                }
                Gap(9)
                val waypoints=if(bus) listOfNotNull(from,to) else listOfNotNull(from)+lines.split("换乘","转乘","→").filter{it!=lines}+listOfNotNull(to)
                if(bus && waypoints.size==2)Head("$from   →   $to",16)
                else waypoints.forEachIndexed{i,p->Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.width(40.dp),contentAlignment=Alignment.Center){
                        Box(Modifier.size(2.dp,27.dp).background(Blue.copy(.35f)))
                        Box(Modifier.size(10.dp).background(C.surface,CircleShape).border(2.dp,Blue,CircleShape))
                    }
                    Head((if(i>0 && i<waypoints.lastIndex)"换乘  " else "")+p,15)
                }}
                if(from==null && lines!=s.title)Head(s.title,15)
                Hint(note ?: if(bus)"核对行驶方向与下车站" else "出站口与换乘步行待核")
            }
            StopLayout.AIR,StopLayout.FERRY->{
                val air=kind==StopLayout.AIR
                Row(verticalAlignment=Alignment.CenterVertically){
                    Icon(if(air)Icons.Rounded.FlightTakeoff else Icons.Rounded.DirectionsBoat,null,tint=Blue)
                    Space();Head("$n   "+(s.service ?: if(air)"航班" else "轮渡"),16)
                    Spacer(Modifier.weight(1f)); Hint(duration)
                }
                Gap(6)
                listOf(start to from,end to to).forEach{(a,z)->Row(Modifier.padding(vertical=4.dp)){
                    Box(Modifier.widthIn(min=78.dp)){Head(a ?: "待定",17)}
                    Head(z ?: if(a==start)s.title else "抵达地点待核",16)
                }}
                Hint(s.gate?.let{"提前 $it 分钟到达"} ?: if(air)"核对航站楼及值机截止时间" else "核对码头、登船时间及停航公告")
            }
            StopLayout.LUGGAGE->{
                val stay=remember(s){s.stayWindow()}
                Row(Modifier.fillMaxWidth().background(Tint,Curve).padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.widthIn(max=80.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Icon(if(stay.action==StayAction.CHECK_OUT)Icons.Rounded.Logout else Icons.Rounded.Luggage,null,tint=Blue)
                        start?.let{Head(it,14,Blue)}
                    }
                    Space(14)
                    Column(Modifier.weight(1f)){
                        Head(s.title,15)
                        Caption(listOfNotNull(duration,when(stay.action){
                            StayAction.DROP -> "先确认寄存条件"
                            StayAction.PICKUP -> "取回后清点随身物品"
                            StayAction.CHECK_OUT -> stay.summary
                            else -> null
                        }).joinToString(" · "))
                        Hint(note?.takeIf{it!=s.title},2)
                    }
                }
            }
            StopLayout.RESERVATION->{
                Row(Modifier.fillMaxWidth().border(1.dp,Blue.copy(.36f),Curve).padding(12.dp)){
                    Icon(Icons.Rounded.ConfirmationNumber,null,tint=Blue)
                    Space(12)
                    Column(Modifier.weight(1f)){
                        Caption(clock,Blue)
                        Head(s.title,16)
                        Hint(note ?: "核对凭证上的时段与入场要求")
                    }
                }
            }
            StopLayout.STAY->{
                Row(verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){Caption("住宿   /   $n");Head(s.title,17)}
                    Space();StopPicture(s,t,d.primaryCity,Modifier.size(110.dp,66.dp).clip(Curve))
                }
                Gap(9);Line();Gap(9)
                val stay=remember(s){s.stayWindow()}
                Head(stay.summary,15)
                val date=d.date?.let{LocalDate.parse(it)}
                stay.nights?.let{n->Caption("$n 晚"+(date?.let{"  ·  预计 "+it.plusDays(n.toLong())+" 退房"} ?: ""))}
                if(stay.action==StayAction.ARRIVAL)Caption("出站、接驳与步行约 ${s.durationMinutes} 分钟")
                Hint(note)
            }
            else->Unit
        }
        if(flag.isNotBlank() && kind!=StopLayout.RAIL)Caption(flag,Blue)
    }
}
