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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*

internal val paper @Composable get() = if(C.surface.luminance()>.5f) Color.White else C.surface
internal val coal @Composable get() = if(C.surface.luminance()>.5f) Color.Black else Ink
internal val chalk @Composable get() = if(C.surface.luminance()>.5f) Color(0xfff9f9f9) else Tint
internal val muted @Composable get() = if(C.surface.luminance()>.5f) Color(0xff707070) else Sub
internal val quiet @Composable get() = if(C.surface.luminance()>.5f) Color(0xffb5b5b5) else Sub
internal val journeyBlue @Composable get() = Blue
internal val hairline @Composable get() = C.outlineVariant
internal val numberStyle @Composable get() = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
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
    modifier:Modifier=Modifier,radius:Int=16,frame:Dp=2.dp,preview:Photo?=null) {
    val context=LocalContext.current.applicationContext
    val ticket=model.face==StopFace.TICKET
    // Notes are drawn separately. With no city, guide or attachment source
    // there is no photo to decode or cache to observe.
    val pending = remember(s) { s.personalGalleryOnly() }
    val canLoad=!ticket && (s.photoUri!=null || s.sourceVisit!=null ||
        !pending && (!city.isNullOrBlank() || !s.city.isNullOrBlank()))
    val lookup=remember(s,city,canLoad){if(canLoad && !pending)s.lookupKey(city) else null}
    val revision=if (canLoad) s.galleryRevision(t, city, pending) else 0L
    val access=photoAccessEpoch(s.photoUri.takeIf{canLoad})
    // Switching the entity must also switch the remembered bitmap immediately.
    // A refresh of the same gallery can retain its cover until the next decode.
    var photo by remember(t.id,s.id,s.title,s.photoUri,s.sourceVisit,s.sourceType,s.type,s.latitude,s.longitude,
        s.datum,s.address,s.city,s.travelEvidence,city,lookup,ticket,pending,access){
        // Only reuse an in-memory, credited asset. Personal and online images
        // go through the current permission and cache checks on every bind.
        val bundled=if(!canLoad || s.photoUri!=null || pending)null else {
            s.landmark(city)?.source?.takeIf{it in credits}?.let{"asset://landmarks/$it.jpg"}
                ?: waySubject(s.title,city)?.let{"asset://ways/$it.jpg"}
                ?: s.handbookPhotos(city).firstOrNull()?.uri
        }
        mutableStateOf(bundled?.let{Album.peek("$it-false")?.asImageBitmap()})
    }
    val artwork=if(canLoad && !pending && s.attachments().isEmpty())preview ?: s.illustration(t,city) else null
    var loadedUri by remember(s.id,s.photoUri,s.title,s.latitude,s.longitude,access){mutableStateOf<String?>(null)}
    if(canLoad && access!=null) LaunchedEffect(s,t,city,revision,access) {
        val options=withContext(Dispatchers.IO) {
            val notes=s.attachments().toSet()
            s.loadGallery(context,t,city).filter { (it.specific || s.photoUri==it.uri) && it.uri !in notes }
        }
        var loaded:ImageBitmap?=null
        for(option in options) {
            loaded=Album.load(context,s.art(t),false,option.uri)?.asImageBitmap()
            if(loaded!=null){loadedUri=option.uri;break}
        }
        photo=loaded
    }
    val shape=RoundedCornerShape(radius.dp)
    Box(modifier.size(60.dp).shadow(4.dp,shape,ambientColor=Color.Black.copy(.32f),spotColor=Color.Black.copy(.16f))
        .background(paper,shape).padding(frame).clip(shape)
        .background(if(ticket && paper==Color.White) Color(0xffe8e1fd) else Tint),contentAlignment=Alignment.Center) {
        val pixel=photo
        if(pixel!=null){
            Image(pixel,s.title,Modifier.matchParentSize().testTag("station-image:" + s.id),
                contentScale=ContentScale.Crop,alignment=PhotoFraming.alignment(loadedUri))
            if(loadedUri?.isIllustration()==true)IllustrationMark()
        }else if(artwork!=null && (!artwork.uri.isIllustration() || androidx.compose.ui.platform.LocalDensity.current.fontScale<=1.15f))
            RealImage(artwork.uri,artwork.label,Modifier.matchParentSize().testTag("station-image:"+s.id))
        else Icon(model.icon(),s.title,Modifier.size(20.dp),if(ticket || model.face==StopFace.NOTE) coal else Sub)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun StopCard(
    s: ItemEntity, t: TripEntity, d: DayEntity, n: Int, active: Boolean,
    open: () -> Unit, time: () -> Unit, more: (() -> Unit)? = null,
    openPhotos: ((List<String>,Int) -> Unit)? = null, context: StopContext = StopContext(),
    returnedPhoto: String? = null, preview:Photo?=null,
) {
    TraceJourneyPass("card")
    val model = remember(s, n, d, t.defaultTimezoneId) {
        val city = s.city ?: d.primaryCity
        val fact = if (s.personalGalleryOnly() || s.editedSteps != null) null else {
            s.readingSource(city)?.dayHighlight(s.durationMinutes)
                ?: atlas.firstOrNull { it.city == city && it.name == s.title }?.why
        }
        s.stationView(n.takeIf { it > 0 }, fact, d, t.defaultTimezoneId)
    }
    val copy = remember(s, model, context) { s.stopCopy(model, context) }
    val click = Modifier.combinedClickable(
        onClickLabel = model.action, role = Role.Button, onClick = open,
        onLongClickLabel = more?.let { "更多操作" }, onLongClick = more,
    )
    val zone = remember(s, d, t.defaultTimezoneId) {
        s.clockZones(d, t.defaultTimezoneId)
            ?: (s.timezoneId ?: d.timezoneId)?.takeIf { model.start != null && it != t.defaultTimezoneId }
    }
    val photos = remember(s) { s.attachments() }
    val anchor = remember(s) { s.cloudAnchorNote() }
    val extra = remember(s, copy, model, anchor) {
        val gate = s.gate?.takeIf { model.face == StopFace.TICKET && it > 0 }?.let {
            val where = when (model.kind) {
                StopLayout.AIR -> "到机场"
                StopLayout.FERRY -> "到码头"
                else -> "进站"
            }
            "提前 $it 分钟$where"
        }
        listOfNotNull(gate, copy.accent, anchor).distinct()
    }
    Box(Modifier.fillMaxWidth().testTag("station:" + s.id)) {
        Box(Modifier.matchParentSize().clearAndSetSemantics { }.then(click))
        StationContents(s,t,d,model,photos,active,zone,click,time,openPhotos,returnedPhoto,extra,anchor,copy,preview)
    }
}

@Composable private fun StationContents(s:ItemEntity,t:TripEntity,d:DayEntity,model:StationView,
    photos:List<String>,active:Boolean,zone:String?,modifier:Modifier,time:()->Unit,openPhotos:((List<String>,Int)->Unit)?,
    returnedPhoto:String?,extra:List<String>,anchor:String?,copy:StopCopy,preview:Photo?) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top) {
        Box(modifier) { StationPhoto(s,t,s.city ?: d.primaryCity,model,preview=preview) }
        Space(6)
        Column(Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().then(if(model.face==StopFace.TICKET) Modifier else modifier).heightIn(min=48.dp).padding(start=8.dp,end=8.dp,top=1.dp,bottom=2.5.dp)){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(model.category,Modifier.weight(1f,fill=false),fontSize=12.sp,lineHeight=18.sp,color=model.tint(),
                        fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                    val state=model.status ?: if(active)"已调整" else null
                    if(state!=null)Text("  ·  $state",fontSize=11.sp,lineHeight=16.sp,color=Blue)
                }
                if(zone!=null)Text(zone,fontSize=12.sp,color=Sub,lineHeight=17.sp)
                if(model.face==StopFace.TICKET) {
                    Gap(2)
                    TicketLine(model.origin ?: s.title,model.start,modifier,time)
                    s.durationMinutes?.let {
                        val pending=s.travelWindow!=null && model.start==null
                        Text((if(pending)"参考 " else "")+shortMinutes(it.toLong()),Modifier.padding(vertical=3.dp),color=if(paper==Color.White)Color(0xff8795a1) else Sub,fontSize=12.sp,lineHeight=17.sp)
                    }
                    if(model.destination!=null || model.end!=null) {
                        if (s.durationMinutes == null) Gap(23)
                        TicketLine(model.destination.orEmpty(), model.end ?: "到达待核".takeIf {
                            s.arrivalTimezoneId != null
                        }, modifier, time, arrival = true)
                    }
                    Gap(3)
                } else {
                    Gap(3)
                    Text((model.number?.let { "$it." } ?: "")+s.title,
                        fontSize=16.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold,color=coal)
                }
            }
            val window=remember(s.travelWindow,s.type,s.subtype,s.fixedLevel,s.service,s.purchased,d.date){s.boardingLabel(d)}
            val clock=model.clock.takeUnless { model.face==StopFace.TICKET }
            extra.forEach { label ->
                Text(label,Modifier.fillMaxWidth().then(if(label==anchor) Modifier.testTag("station-anchor") else Modifier)
                    .padding(horizontal=8.dp,vertical=3.dp),color=Blue,fontSize=13.sp,lineHeight=18.sp)
            }
            val story = listOfNotNull(copy.path.takeIf { it.isNotEmpty() }?.joinToString(" → "), copy.body)
                .distinct().joinToString("\n").ifBlank { null }
            if(clock==null && window==null && story==null && photos.isEmpty()){
                Row(Modifier.widthIn(min=64.dp).clip(CircleShape).background(chalk).clickable(onClickLabel="编辑备注",onClick=time)
                    .padding(horizontal=8.dp,vertical=7.5.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("备注",fontSize=14.sp,lineHeight=17.sp,color=quiet)
                    Space(6);Icon(JourneyIcons.note,null,Modifier.size(14.dp),quiet)
                }
            }else{
                // The clock and pencil edit the note. The body opens the place.
                // Give them disjoint semantic bounds, including with a two-line note.
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(chalk)
                    .animateContentSize(tween(185))) {
                    val hasClock = clock != null || window != null
                    val edit = Modifier.clickable(onClickLabel = "修改时间和备注",
                        role = Role.Button, onClick = time)
                    Column(Modifier.fillMaxWidth()) {
                        if (hasClock) {
                            Column(Modifier.fillMaxWidth().then(edit)
                                .padding(start = 8.dp, top = 11.dp, end = 28.dp,
                                    bottom = if (story != null) 6.dp else 11.dp)) {
                                if (clock != null) Text(clock, fontSize = 14.sp,
                                    lineHeight = 18.sp, color = coal, fontWeight = FontWeight.Medium)
                                if (window != null) {
                                    if (clock != null) Gap(4)
                                    Text(window, fontSize = 13.sp, lineHeight = 18.sp,
                                        color = Blue, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        if (story != null) {
                            Box(Modifier.fillMaxWidth().padding(end = if (hasClock) 0.dp else 28.dp)
                                .then(modifier).padding(start = 8.dp, top = if (hasClock) 0.dp else 11.dp,
                                    end = if (hasClock) 28.dp else 0.dp, bottom = 11.dp)) {
                                FoldingText(story, s.id)
                            }
                        }
                    }
                    Icon(JourneyIcons.note, if (hasClock) null else "编辑备注",
                        Modifier.align(Alignment.TopEnd).then(if (hasClock) Modifier else edit)
                            .padding(start = 6.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)
                            .size(14.dp), quiet)
                }
            }
            if (photos.isNotEmpty()) {
                Gap(8)
                NotePictures(photos, openPhotos, time, returnedPhoto)
            }
        }
    }
}

/** Offset the two tap regions outwards 2 dp. This leaves both targets
 * 48 dp high while keeping the 44 dp timetable baseline interval. */
@Composable private fun TicketLine(
    place: String, clock: String?, open: Modifier, time: () -> Unit, arrival: Boolean = false,
) {
    val stack = LocalDensity.current.fontScale > 1.35f || journeyWidth() < 270.dp ||
        place.length > 10 || clock.orEmpty().length > 8
    val top = if (arrival) 11.5.dp else 15.5.dp
    val inset = if (stack) Modifier.heightIn(min = 48.dp).wrapContentHeight()
        else Modifier.heightIn(min = 48.dp).padding(top = top, bottom = 27.dp - top)
    val name: @Composable (Modifier) -> Unit = { area ->
        Text(place, area.then(open).then(inset), fontSize = 16.sp, lineHeight = 21.sp,
            color = coal, fontWeight = FontWeight.SemiBold)
    }
    val stamp: @Composable (Modifier) -> Unit = { area ->
        if (clock != null) Box(area.widthIn(min = 48.dp)
            .clickable(onClickLabel = "调整时间", role = Role.Button, onClick = time)
            .then(inset).padding(start = 4.dp), contentAlignment = Alignment.TopEnd) {
            Text(clock, if (stack) Modifier.fillMaxWidth() else Modifier, textAlign = TextAlign.End,
                fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                color = if (clock.any { it.isDigit() }) muted else quiet)
        }
    }
    if (stack) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            name(Modifier.fillMaxWidth())
            stamp(Modifier)
        }
    } else {
        Row(Modifier.fillMaxWidth().layout { measurable, constraints ->
            val row = measurable.measure(constraints)
            layout(row.width, (row.height - 27.dp.roundToPx()).coerceAtLeast(1)) {
                row.placeRelative(0, -top.roundToPx())
            }
        }, verticalAlignment = Alignment.Top) {
            name(Modifier.weight(1f))
            stamp(Modifier.widthIn(max = 106.dp))
        }
    }
}

@Composable private fun NotePictures(
    photos: List<String>, openPhotos: ((List<String>,Int) -> Unit)?, time: () -> Unit, focus: String?,
) {
    val context = LocalContext.current.applicationContext
    val frames by key(photos) {
        produceState<List<Photo>?>(null) {
            value = readablePhotos(context, photos.map { Photo(it, "") })
                .mapIndexed { n, frame -> frame.copy(label = "备注图 " + (n + 1)) }
        }
    }
    val valid = frames ?: return
    if (valid.isEmpty()) {
        TextButton(onClick = time) { Text("备注图暂不可用，重新选择", color = journeyBlue) }
    } else {
        GalleryRail(valid, focus = focus, compact = true) { selected ->
            openPhotos?.invoke(valid.map { it.uri }, valid.indexOf(selected)) ?: time()
        }
    }
}

@Composable private fun FoldingText(body:String,id:String) {
    val ink=if(paper==Color.White) Color.Black else Ink
    val suffixColor=muted
    val style=LocalTextStyle.current.copy(color=ink,fontSize=14.sp,lineHeight=17.sp,letterSpacing=0.sp,
        lineBreak=androidx.compose.ui.text.style.LineBreak.Simple)
    // Common single-phrase notes need no second text layout while scrolling.
    if (body.length <= 10 && !body.contains('\n')) {
        Text(body, style = style)
        return
    }
    var expanded by rememberSaveable(id,body){mutableStateOf(false)}
    val measurer = rememberTextMeasurer()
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
            Text(text, style = style, modifier = Modifier.fillMaxWidth().animateContentSize(tween(180)).semantics {
                customActions=listOf(CustomAccessibilityAction(suffix){expanded=!expanded;true})
            })
        }
    }
}
