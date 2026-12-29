package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import java.time.LocalDate
import java.time.ZoneId

internal fun Book.currentDay():DayEntity?=days.firstOrNull{day->
    runCatching{day.date!=null && LocalDate.now(ZoneId.of(day.timezoneId ?: trip.defaultTimezoneId)).toString()==day.date}
        .getOrDefault(false)
}

internal fun List<ItemEntity>.routeHeadline():String{
    val places=filter{it.type in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.FOOD,ItemType.SHOPPING)}
        .ifEmpty{this}.distinctBy{it.title}
    if(places.isEmpty())return ""
    val chosen=if(places.size<=3)places else listOf(places[0],places[places.size/2],places.last())
    return chosen.joinToString("  →  "){it.title}
}

internal data class DayPriority(val label:String,val urgent:Boolean=false)

/** The same verified edge, deadline and gate as the leg panel. The prose is
 * intentionally never parsed as an authoritative time or ticket. */
internal fun Book.dayPriority(rows:List<ItemEntity>,route:(ItemEntity,ItemEntity)->CloudApproach?):DayPriority?{
    val first=rows.firstOrNull() ?: return null
    var next:DayPriority?=null
    var firstRide:DayPriority?=null
    for((a,b) in rows.zipWithNext()){
        val r=route(a,b)
        val fresh=r?.takeIf{it.proof?.expired(System.currentTimeMillis())==false}
        val timing=legTiming(a,b,fresh?.line?.durationMinutes,streetOnly=r?.frontage?.isNotEmpty())
        if(timing.conflict){
            return DayPriority(b.title+" · "+(timing.margin ?: timing.limitLabel ?: "时间重叠"),true)
        }
        if(b.protected() && next==null){
            val latest=timing.latestStart?.takeIf{fresh!=null && !fresh.approximate && !timing.includesApproach}
            val limit=when{
                latest!=null -> "最晚 "+latest+" 从 "+a.title+" 动身"
                timing.target!=null && b.gate!=null -> timing.target+" 前到 "+b.title
                else -> null
            }
            val appointment=listOfNotNull(b.startLocalTime,b.title).joinToString(" ")
            next=DayPriority(listOfNotNull(appointment,limit).distinct().joinToString(" · "))
        }
        if(a==first && fresh!=null && !timing.includesApproach && !a.sameBuildingAs(b)){
            val mode=fresh.key.mode.legName(fresh.proof,false)
            val duration="约 "+roadMinutes(fresh.line.durationMinutes.toLong())
            val ride=listOfNotNull(mode,duration,"不含等车".takeIf{mode=="打车"}).joinToString(" · ")
            firstRide=DayPriority(listOfNotNull(a.startLocalTime,a.title).joinToString(" ")+"  ·  "+ride)
        }
    }
    if(first.protected())return DayPriority(listOfNotNull(first.startLocalTime,first.title,
        "已购票".takeIf{first.purchased==true}).joinToString(" · "))
    return next ?: firstRide ?: first.startLocalTime?.let{DayPriority(it+"  "+first.title)}
}

@Composable private fun CoverPhoto(photo:Photo,open:()->Unit){
    val density=LocalDensity.current
    val viewport=LocalWindowInfo.current.containerSize
    val small=viewport.height in 1 until with(density){620.dp.roundToPx()} || density.fontScale>1.35f
    val frame=Modifier.fillMaxWidth().heightIn(max=if(small)116.dp else 176.dp)
        .aspectRatio(if(small)2.6f else 2.08f).clip(RoundedCornerShape(16.dp))
        .background(chalk).testTag("cloud:cover").clickable(role=Role.Button,onClickLabel="查看大图与来源",onClick=open)
    RealImage(photo.uri,photo.label,frame,large=true)
}

@Composable internal fun CloudLead(vm:MainViewModel,job:CloudJob,result:CloudResult,reading:CloudReadingState,
    showMedia:Boolean,openMap:(Int)->Unit){
    val draft=result.draft ?: return
    val book=remember(draft,job.sensitive){draft.cloudMap(if(job.sensitive)"导入｜ALONG" else "ALONG")}
    val today=remember(book){book.currentDay()}
    val first=book.days.firstOrNull() ?: return
    val index=book.days.find{it.dayIndex==reading.day}?.dayIndex ?: today?.dayIndex ?: first.dayIndex
    fun chooseDay(next:Int){
        if(next==reading.day)return
        reading.day=next
        reading.offsets.remove("MAP")
    }
    val day=book.days.firstOrNull{it.dayIndex==index} ?: first
    val rows=remember(day,book){book.on(day.id)}
    val photos=vm.cloud.resources
    val line=remember(rows){rows.routeHeadline()}
    val focus=book.dayPriority(rows){a,b->photos.measured(a,b,book)}
    var viewer by remember(job.resultKey,day.id){mutableStateOf<String?>(null)}
    val images=mutableListOf<Photo>()
    for(stop in rows.filter{it.type==ItemType.SIGHTSEEING || it.type==ItemType.ACTIVITY}.take(12)){
        key(stop.id){ photos.preview(job,stop,day.primaryCity,lead=true)?.let{images.add(it)} }
    }
    // A day consisting of stations or service counters cannot show a made-up
    // location. On the opening page only, use an explicitly credited trip
    // cover from a later day. Never assign this picture to today's visits.
    val borrowed=mutableMapOf<String,String>()
    if(images.isEmpty() && day.id==first.id && book.days.size>1){
        val others=remember(book,first){book.route.filter{it.dayId!=first.id && it.type==ItemType.SIGHTSEEING}.take(12)}
        for(stop in others){
            val sourceDay=book.day(stop.dayId) ?: continue
            key(stop.id){
                val photo=photos.preview(job,stop,sourceDay.primaryCity,lead=true)
                if(photo!=null && (photo.uri.isIllustration() || photo.specific && photo.width>=800 && photo.height>=450)){
                    images.add(photo)
                    borrowed.putIfAbsent(photo.uri,"行程封面 · D"+sourceDay.dayIndex+"  "+stop.title)
                }
            }
        }
    }
    val choices=images.distinctBy{it.uri}
    val recommended=choices.firstOrNull{it.specific && it.width>=800 && it.height>=450}
        ?: choices.firstOrNull{it.uri.isIllustration()} ?: choices.firstOrNull()
    // Do not insert a late picture above a paragraph the traveller is reading.
    var visibleUri by remember(job.resultKey,day.id){mutableStateOf(recommended?.uri)}
    if(showMedia)SideEffect{visibleUri=recommended?.uri}
    val hero=choices.firstOrNull{it.uri==visibleUri}
    if(book.days.size>1){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            val rail=rememberScrollState()
            Row(Modifier.weight(1f).horizontalScroll(rail).selectableGroup(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(option in book.days){
                    AiTab("D"+option.dayIndex+"  "+(option.primaryCity?.takeIf{it.isNotBlank()}
                        ?: dayLabel(option)),option.dayIndex==index,Modifier.testTag("cloud:lead-day-"+option.dayIndex)){
                        chooseDay(option.dayIndex)
                    }
                }
            }
            if(today!=null && today.dayIndex!=index)Action("今天"){chooseDay(today.dayIndex)}
        }
    }
    Row(Modifier.fillMaxWidth().clip(Curve).testTag("cloud:route-lead")
        .clickable(role=Role.Button,onClickLabel="打开当天地图"){openMap(day.dayIndex)}
        .heightIn(min=48.dp).padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f)){
            Caption(listOfNotNull(dayLabel(day),day.primaryCity?.takeIf{book.days.size==1}).joinToString(" · "),muted)
            if(line.isNotEmpty()){
                Gap(4)
                Text(line,fontSize=16.sp,lineHeight=23.sp,fontWeight=FontWeight.SemiBold,
                    color=coal,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            if(focus!=null){
                Gap(5)
                Text(focus.label,fontSize=14.sp,lineHeight=21.sp,color=if(focus.urgent)C.error else Blue)
            }
        }
        Space(8)
        Icon(Icons.Outlined.ChevronRight,null,Modifier.size(20.dp),tint=muted)
    }
    if(hero!=null){
        Gap(8)
        CoverPhoto(hero){viewer=hero.uri}
        borrowed[hero.uri]?.let{Caption(it,muted)}
        val active=choices.indexOfFirst{it.uri==viewer}
        if(active>=0)PhotoViewer(choices,active){viewer=null}
    }
    DayVisits(vm,job,book,rows)
}

internal fun CloudJob.lastFinding():String?{
    val current=events.filter{it.version==version}
    val last=current.lastOrNull{it.type in setOf("finding","confirmed") && it.message.isNotBlank()}
    if(last!=null)return last.message
    // An 8.0 receipt has no structured findings. Report only confirmed
    // successes, never infer a distance or line from the customer's words.
    return current.lastOrNull{it.type=="tool_result" && it.message.endsWith(" · 已取得数据")}?.message
}
