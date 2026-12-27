package com.example.tripexecutor.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*

internal val paper @Composable get() = if(C.surface.luminance()>.5f) Color.White else C.surface
internal val coal @Composable get() = if(C.surface.luminance()>.5f) Color.Black else Ink
internal val chalk @Composable get() = if(C.surface.luminance()>.5f) Color(0xfff9f9f9) else Tint
internal val muted @Composable get() = if(C.surface.luminance()>.5f) Color(0xff999999) else Sub
internal val quiet @Composable get() = if(C.surface.luminance()>.5f) Color(0xffb5b5b5) else Sub
internal val cyanLine = Color(0xff00bfff)

internal fun List<ItemEntity>.stationNumbers():Map<String,Int> {
    val days=mutableMapOf<String?,Int>()
    return buildMap {
        for(s in this@stationNumbers) if(s.face()==StopFace.PLACE) {
            val n=(days[s.dayId] ?: 0)+1
            days[s.dayId]=n
            put(s.id,n)
        }
    }
}

internal fun StationView.icon():ImageVector = when(kind) {
    StopLayout.RAIL -> JourneyIcons.train
    StopLayout.AIR -> Icons.Outlined.FlightTakeoff
    StopLayout.BUS -> JourneyIcons.bus
    StopLayout.METRO -> Icons.Outlined.Subway
    StopLayout.FERRY -> Icons.Outlined.DirectionsBoat
    StopLayout.STAY -> Icons.Outlined.Hotel
    StopLayout.LUGGAGE -> Icons.Outlined.Luggage
    StopLayout.MEAL -> Icons.Outlined.Restaurant
    StopLayout.RESERVATION -> Icons.Outlined.ConfirmationNumber
    StopLayout.EVENT -> Icons.Outlined.LocalActivity
    StopLayout.BREAK -> Icons.Outlined.StickyNote2
    StopLayout.LINK -> JourneyIcons.walk
    StopLayout.TRANSFER -> Icons.Outlined.Commute
    else -> Icons.Outlined.Place
}

@Composable internal fun StationView.tint():Color {
    if(C.surface.luminance()<.5f) return C.primary
    return when(category) {
        "景点","购物","市集" -> Color(0xff80ba85)
        "住宿","入住","退房","寄存","取行李" -> Color(0xff70a6d7)
        "美食","小吃","用餐片区" -> Color(0xffbf7917)
        "活动","演出" -> Color(0xffc47d91)
        else -> if(face==StopFace.TICKET) Color(0xff9b80ba) else Color(0xff666666)
    }
}

@Composable internal fun StationPhoto(s:ItemEntity,t:TripEntity,city:String?,model:StationView,
    modifier:Modifier=Modifier,radius:Int=16,frame:Dp=2.dp) {
    val context=LocalContext.current.applicationContext
    val ticket=model.face==StopFace.TICKET
    // Notes are drawn separately. With no city, guide or attachment source
    // there is no photo to decode or cache to observe.
    val canLoad=!ticket && (s.photoUri!=null || s.sourceVisit!=null || !city.isNullOrBlank() || !s.city.isNullOrBlank())
    val lookup=remember(s,city,canLoad){if(canLoad)s.lookupKey(city) else null}
    val revision=if(lookup!=null)remember(lookup){PublicData.revisionFor(lookup)}.collectAsState(initial=0L).value else 0L
    // Switching the entity must also switch the remembered bitmap immediately.
    // A refresh of the same gallery can retain its cover until the next decode.
    var photo by remember(s.id,s.title,s.photoUri,s.sourceVisit,s.type,s.latitude,s.longitude,city,ticket){
        // Only reuse an in-memory, credited asset. Personal and online images
        // go through the current permission and cache checks on every bind.
        val bundled=if(!canLoad || s.photoUri!=null)null else {
            s.landmark(city)?.source?.takeIf{it in credits}?.let{"asset://landmarks/$it.jpg"}
                ?: waySubject(s.title,city)?.let{"asset://ways/$it.jpg"}
        }
        mutableStateOf(bundled?.let{Album.peek("$it-false")?.asImageBitmap()})
    }
    if(canLoad) LaunchedEffect(s,t,city,revision) {
        val options=withContext(Dispatchers.IO) {
            val notes=s.attachments().toSet()
            s.loadGallery(context,t,city).filter { it.specific && it.uri !in notes }
        }
        var loaded:ImageBitmap?=null
        for(option in options) {
            loaded=Album.load(context,s.art(t),false,option.uri)?.asImageBitmap()
            if(loaded!=null)break
        }
        photo=loaded
    }
    val shape=RoundedCornerShape(radius.dp)
    Box(modifier.size(60.dp).shadow(4.dp,shape,ambientColor=Color.Black.copy(.32f),spotColor=Color.Black.copy(.16f))
        .background(paper,shape).padding(frame).clip(shape)
        .background(if(ticket && paper==Color.White) Color(0xffe8e1fd) else Tint),contentAlignment=Alignment.Center) {
        photo?.let{ Image(it,s.title,Modifier.matchParentSize(),contentScale=ContentScale.Crop) }
            ?: Icon(model.icon(),s.title,Modifier.size(20.dp),if(ticket || model.face==StopFace.NOTE) coal else Sub)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun StopCard(s:ItemEntity,t:TripEntity,d:DayEntity,n:Int,active:Boolean,
    open:()->Unit,time:()->Unit,more:(()->Unit)?=null,openPhotos:((Int)->Unit)?=null) {
    val model=remember(s,n,d,t.defaultTimezoneId) {
        val city=s.city ?: d.primaryCity
        val fact=s.visitSource(city)?.why ?: atlas.firstOrNull { it.city==city && it.name==s.title }?.why
        s.stationView(n.takeIf { it>0 },fact,d,t.defaultTimezoneId)
    }
    val click=Modifier.combinedClickable(onClickLabel=model.action,onClick=open,
        onLongClickLabel=if(more!=null)"更多操作" else null,onLongClick=more)
    val photos=remember(s){s.attachments()}
    val zone=s.clockZones(d,t.defaultTimezoneId)
        ?: (s.timezoneId ?: d.timezoneId)?.takeIf { model.start!=null && it!=t.defaultTimezoneId }
    Box(Modifier.fillMaxWidth().testTag("station:${s.id}")) {
        // Underlay handles only the unoccupied part of the station (below
        // the thumbnail, beside a short note). It never wraps a child action.
        Box(Modifier.matchParentSize().clearAndSetSemantics { }.then(click))
        StationContents(s,t,d,model,photos,active,zone,click,time,openPhotos)
    }
}

@Composable private fun StationContents(s:ItemEntity,t:TripEntity,d:DayEntity,model:StationView,
    photos:List<String>,active:Boolean,zone:String?,modifier:Modifier,time:()->Unit,openPhotos:((Int)->Unit)?) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
        Box(modifier) { StationPhoto(s,t,s.city ?: d.primaryCity,model) }
        Space(6)
        Column(Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().then(modifier).heightIn(min=48.dp).padding(start=8.dp,end=8.dp,top=1.dp,bottom=2.5.dp)){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(model.category,Modifier.weight(1f,fill=false),fontSize=12.sp,lineHeight=18.sp,color=model.tint(),
                        fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    val state=model.status ?: if(active)"已调整" else null
                    if(state!=null)Text("  ·  $state",fontSize=11.sp,lineHeight=16.sp,color=Blue)
                }
                if(zone!=null)Text(zone,fontSize=12.sp,color=Sub,lineHeight=17.sp)
                if(model.face==StopFace.TICKET) {
                    Gap(2)
                    TicketLine(model.origin ?: s.title,model.start,time)
                    s.durationMinutes?.let {
                        val pending=s.travelWindow!=null && model.start==null
                        Text((if(pending)"参考 " else "")+shortMinutes(it.toLong()),Modifier.padding(vertical=3.dp),color=if(paper==Color.White)Color(0xffa9bac9) else Sub,fontSize=12.sp,lineHeight=17.sp)
                    }
                    if(model.destination!=null || model.end!=null) TicketLine(model.destination.orEmpty(),
                        model.end ?: "到达待核".takeIf{ s.arrivalTimezoneId!=null },time)
                    Gap(3)
                } else {
                    Gap(3)
                    Text((model.number?.let { "$it." } ?: "")+s.title,
                        fontSize=16.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold,color=coal)
                }
            }
            val window=remember(s.travelWindow,s.type,s.subtype,s.fixedLevel,s.service,s.purchased,d.date){s.boardingLabel(d)}
            val clock=model.clock.takeUnless { model.face==StopFace.TICKET }
            if(clock==null && window==null && model.copy==null && photos.isEmpty()){
                Row(Modifier.widthIn(min=64.dp).clip(CircleShape).background(chalk).clickable(onClickLabel="编辑备注",onClick=time)
                    .padding(horizontal=8.dp,vertical=7.5.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("备注",fontSize=14.sp,lineHeight=17.sp,color=quiet)
                    Space(6);Icon(JourneyIcons.note,null,Modifier.size(14.dp),quiet)
                }
            }else{
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(chalk)
                    .clickable(onClickLabel="修改时间和备注",onClick=time).animateContentSize(tween(185))
                    .padding(horizontal=8.dp,vertical=11.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            if(clock!=null) Text(clock,fontSize=14.sp,lineHeight=18.sp,color=coal,fontWeight=FontWeight.Medium)
                            if(window!=null){
                                if(clock!=null)Gap(4)
                                Text(window,fontSize=13.sp,lineHeight=18.sp,color=Blue,fontWeight=FontWeight.Medium)
                            }
                            if(model.copy!=null) {
                                if(clock!=null || window!=null)Gap(6)
                                FoldingText(model.copy,s.id)
                            }
                        }
                        Space(6)
                        Icon(JourneyIcons.note,null,Modifier.padding(top=1.dp).size(14.dp),quiet)
                    }
                    if(photos.isNotEmpty()){
                        if(clock!=null || window!=null || model.copy!=null)Gap(8)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                            photos.take(3).forEachIndexed { i,uri ->
                                Box(Modifier.weight(1f).aspectRatio(if(photos.size==1)1.68f else 1f)
                                    .clip(RoundedCornerShape(9.dp)).clickable(onClickLabel="全屏查看第 ${i+1} 张照片"){openPhotos?.invoke(i) ?: time()}){
                                    RealImage(uri,"备注图 ${i+1}",Modifier.matchParentSize())
                                    if(i==2 && photos.size>3)Text("+${photos.size-3}",Modifier.align(Alignment.Center)
                                        .background(Color.Black.copy(.58f),CircleShape).padding(6.dp),color=Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun TicketLine(place:String,clock:String?,time:()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
        Text(place,Modifier.weight(1f),fontSize=16.sp,lineHeight=21.sp,color=coal,fontWeight=FontWeight.SemiBold)
        if(clock!=null)Text(clock,Modifier.widthIn(min=48.dp,max=94.dp).clickable(onClickLabel="调整时间",onClick=time)
            .padding(start=4.dp),fontSize=14.sp,lineHeight=20.sp,
            fontWeight=FontWeight.SemiBold,color=if(clock.any{it.isDigit()})muted else quiet,textAlign=androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable private fun FoldingText(body:String,id:String) {
    var expanded by rememberSaveable(id,body){mutableStateOf(false)}
    val measurer=rememberTextMeasurer()
    val ink=coal
    val suffixColor=muted
    val style=LocalTextStyle.current.copy(color=ink,fontSize=14.sp,lineHeight=17.sp,letterSpacing=0.sp,
        lineBreak=androidx.compose.ui.text.style.LineBreak.Simple)
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val width=constraints.maxWidth
        val cut=remember(body,width,style,measurer) {
            val constraint=Constraints(maxWidth=width)
            val measured=measurer.measure(body,style,maxLines=3,constraints=constraint)
            if(!measured.hasVisualOverflow) null else {
                var end=measured.getLineEnd((measured.lineCount-1).coerceAtMost(2),true)
                val boundaries=android.icu.text.BreakIterator.getCharacterInstance().apply { setText(body) }
                if(!boundaries.isBoundary(end))end=boundaries.preceding(end).coerceAtLeast(0)
                while(end>0 && measurer.measure(body.take(end).trimEnd()+"…展开",style,maxLines=3,constraints=constraint).hasVisualOverflow) {
                    end=boundaries.preceding(end).coerceAtLeast(0)
                }
                body.take(end).trimEnd()
            }
        }
        if(cut==null)Text(body,style=style) else {
            val suffix=if(expanded)" 收起" else "…展开"
            val visible=if(expanded)body else cut
            val text=buildAnnotatedString {
                append(visible)
                withLink(LinkAnnotation.Clickable("expand", TextLinkStyles(SpanStyle(color=suffixColor))) { expanded=!expanded }){append(suffix)}
            }
            Text(text,style=style,modifier=Modifier.semantics {
                customActions=listOf(CustomAccessibilityAction(suffix){expanded=!expanded;true})
            })
        }
    }
}
