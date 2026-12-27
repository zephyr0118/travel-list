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
internal val coal @Composable get() = if(C.surface.luminance()>.5f) Color(0xff142431) else Ink
internal val chalk @Composable get() = if(C.surface.luminance()>.5f) Color(0xfff3f7fa) else Tint
internal val muted @Composable get() = if(C.surface.luminance()>.5f) Color(0xff546575) else Sub
internal val quiet @Composable get() = if(C.surface.luminance()>.5f) Color(0xff5b6a79) else Sub
internal val journeyBlue @Composable get() = if (paper == Color.White) Color(0xff006c97) else C.primary
internal val hairline @Composable get() = if (paper == Color.White) Color(0xffe2eaf0) else C.outlineVariant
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
        "景点","购物","市集" -> Color(0xff206d57)
        "住宿","入住","退房","寄存","取行李" -> Color(0xff28669a)
        "美食","小吃","用餐片区" -> Color(0xff925008)
        "活动","演出" -> Color(0xffa14169)
        else -> if(face==StopFace.TICKET) Color(0xff5d579a) else Color(0xff546575)
    }
}

private fun ItemEntity.fallbackIcon(model: StationView): ImageVector = when (pattern()) {
    StopPattern.GALLERY -> Icons.Outlined.Museum
    StopPattern.TRAIL -> Icons.Outlined.Hiking
    StopPattern.STROLL -> JourneyIcons.walk
    StopPattern.MARKET -> Icons.Outlined.Storefront
    StopPattern.CAMERA -> Icons.Outlined.PhotoCamera
    StopPattern.BITE -> Icons.Outlined.LocalCafe
    StopPattern.VISIT -> if (title.endsWith("公园") || subtype == "park") Icons.Outlined.Park else model.icon()
    else -> model.icon()
}

@Composable internal fun StationPhoto(s:ItemEntity,t:TripEntity,city:String?,model:StationView,
    modifier:Modifier=Modifier,radius:Int=16,frame:Dp=2.dp) {
    val context=LocalContext.current.applicationContext
    val ticket=model.face==StopFace.TICKET
    // Notes are drawn separately. With no city, guide or attachment source
    // there is no photo to decode or cache to observe.
    val pending = remember(s) { s.personalGalleryOnly() }
    val canLoad=!ticket && (s.photoUri!=null || s.sourceVisit!=null ||
        !pending && (!city.isNullOrBlank() || !s.city.isNullOrBlank()))
    val lookup=remember(s,city,canLoad){if(canLoad && !pending)s.lookupKey(city) else null}
    val revision=if (canLoad) s.galleryRevision(t, city, pending) else 0L
    // Switching the entity must also switch the remembered bitmap immediately.
    // A refresh of the same gallery can retain its cover until the next decode.
    var photo by remember(t.id,s.id,s.title,s.photoUri,s.sourceVisit,s.sourceType,s.type,s.latitude,s.longitude,
        s.datum,s.address,s.city,s.travelEvidence,city,lookup,ticket,pending){
        // Only reuse an in-memory, credited asset. Personal and online images
        // go through the current permission and cache checks on every bind.
        val bundled=if(!canLoad || s.photoUri!=null || pending)null else {
            s.landmark(city)?.source?.takeIf{it in credits}?.let{"asset://landmarks/$it.jpg"}
                ?: waySubject(s.title,city)?.let{"asset://ways/$it.jpg"}
                ?: s.handbookPhotos(city).firstOrNull()?.uri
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
    Box(modifier.size(60.dp)
        .background(paper,shape).padding(frame).clip(shape)
        .background(if(ticket && paper==Color.White) Color(0xffe8e1fd) else chalk),contentAlignment=Alignment.Center) {
        photo?.let { Image(it,s.title,Modifier.matchParentSize().testTag("station-image:" + s.id),
            contentScale = ContentScale.Crop) }
            ?: Icon(remember(s, model.kind) { s.fallbackIcon(model) },s.title,Modifier.size(23.dp),model.tint())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun StopCard(
    s: ItemEntity, t: TripEntity, d: DayEntity, n: Int, active: Boolean,
    open: () -> Unit, time: () -> Unit, more: (() -> Unit)? = null,
    openPhotos: ((List<String>,Int) -> Unit)? = null, context: StopContext = StopContext(),
    returnedPhoto: String? = null,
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
    val state = model.status ?: if (active) "已调整" else null
    val photos = remember(s) { s.attachments() }
    Box(Modifier.fillMaxWidth().testTag("station:" + s.id)) {
        // Keep the unoccupied area tappable without merging the nested time,
        // inline text and individual photo actions into a single target.
        Box(Modifier.matchParentSize().clearAndSetSemantics { }.then(click))
        Column(Modifier.fillMaxWidth()) {
            when (copy.pattern) {
                StopPattern.TICKET -> TicketStop(s, d, model, copy, zone, state, click, time)
                StopPattern.LOCAL_RIDE, StopPattern.PAUSE, StopPattern.BAG,
                StopPattern.BITE, StopPattern.RETURN -> LightStop(s, model, copy, zone, state, click, time)
                else -> PlaceStop(s, d, t, model, copy, zone, state, click, time)
            }
            if (photos.isNotEmpty()) {
                Gap(8)
                val indent = if (photos.size <= 2 && copy.pattern != StopPattern.CAMERA) 74.dp else 0.dp
                Box(Modifier.fillMaxWidth().padding(start = indent)) { NotePictures(photos, openPhotos, time, returnedPhoto) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun StopLabel(
    model: StationView, label: String, state: String?, zone: String?, modifier: Modifier = Modifier,
) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = model.tint(), fontSize = 12.sp, lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold)
        if (state != null) {
            Text(state, fontSize = 12.sp, lineHeight = 17.sp, color = journeyBlue,
                fontWeight = FontWeight.Medium)
        }
    }
    if (zone != null) Text(zone, fontSize = 12.sp, lineHeight = 18.sp, color = muted)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun StopClock(
    model: StationView, duration: Int?, time: () -> Unit, secondary: String? = null,
) {
    val length = duration?.takeIf { it > 0 && model.start != null && model.end != null }
        ?.let { shortMinutes(it.toLong()) }
    FlowRow(Modifier.fillMaxWidth().clickable(role = Role.Button,
        onClickLabel = "修改时间和备注", onClick = time).heightIn(min = 48.dp).padding(vertical = 3.dp),
        verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val clock = model.clock ?: "设定时间"
        Text(clock, fontWeight = FontWeight.Medium, fontSize = if (model.clock != null) 15.sp else 13.sp,
            lineHeight = 20.sp, color = if (model.clock != null) coal else journeyBlue,
            style = numberStyle, modifier = Modifier.alignByBaseline())
        val side = secondary ?: length
        if (side != null) Text(side, color = muted, fontSize = 12.sp, lineHeight = 17.sp,
            modifier = Modifier.alignByBaseline())
    }
}

@Composable private fun StopStory(s: ItemEntity, copy: StopCopy, modifier: Modifier) {
    remember(s) { s.cloudAnchorNote() }?.let { note ->
        Text(note, Modifier.fillMaxWidth().then(modifier)
            .testTag("station-anchor").padding(bottom = 4.dp),
            fontSize = 13.sp, lineHeight = 20.sp, color = journeyBlue)
    }
    if (copy.path.isNotEmpty()) {
        val route = copy.path
        val visible = if (route.size <= 3) route else listOf(route.first(), "等 " + route.size + " 处", route.last())
        val main = coal
        val dot = journeyBlue
        val breaks = LocalDensity.current.fontScale > 1.4f && visible.joinToString("  ›  ").length > 13
        Text(buildAnnotatedString {
            visible.forEachIndexed { index, part ->
                if (index > 0) withStyle(SpanStyle(color = dot)) {
                    append(if (breaks) "\n›  " else "  ›  ")
                }
                withStyle(SpanStyle(color = main, fontWeight = FontWeight.Medium)) { append(part) }
            }
        }, Modifier.fillMaxWidth().then(modifier).padding(bottom = 5.dp),
            fontSize = 14.sp, lineHeight = 21.sp)
    }
    if (copy.accent != null) {
        Text(copy.accent, Modifier.fillMaxWidth().then(modifier).padding(bottom = 3.dp),
            fontSize = 14.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium,
            color = if (copy.pattern in setOf(StopPattern.TABLE, StopPattern.BITE)) coal else journeyBlue)
    }
    copy.body?.let { body ->
        // The full-card target already opens this stop. A second click
        // target on a one-line note can extend over the time and station
        // immediately above it. Only the inline expand link needs a target.
        FoldingText(body, s.id)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun PlaceStop(
    s: ItemEntity, d: DayEntity, t: TripEntity, model: StationView, copy: StopCopy,
    zone: String?, state: String?, modifier: Modifier, time: () -> Unit,
) {
    val camera = copy.pattern == StopPattern.CAMERA &&
        (s.photoUri != null || s.sourceVisit != null || s.landmark(s.city ?: d.primaryCity)?.source != null)
    val quickDuration = s.durationMinutes?.takeIf { copy.pattern == StopPattern.GALLERY && it in 1..55 }
    val shortVisit = quickDuration != null
    val inset = if (camera) 104.dp else 74.dp
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(modifier) {
            when {
                copy.pattern == StopPattern.NOTE -> NoteMark(model)
                camera -> StationPhoto(s, t, s.city ?: d.primaryCity, model,
                    Modifier.size(92.dp, 108.dp), radius = 15, frame = 0.dp)
                else -> StationPhoto(s, t, s.city ?: d.primaryCity, model)
            }
        }
        Spacer(Modifier.width(if (camera) 12.dp else 14.dp))
        Column(Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().then(modifier).heightIn(min = 48.dp)) {
                StopLabel(model, copy.label, state, zone)
                Gap(2)
                Text(copy.heading, fontSize = 18.sp, lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold, color = coal)
            }
            if (model.clock != null) {
                if (quickDuration != null) {
                    FlowRow(Modifier.fillMaxWidth().clickable(role = Role.Button,
                        onClickLabel = "修改时间和备注", onClick = time).heightIn(min = 48.dp),
                        verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(shortMinutes(quickDuration.toLong()), color = journeyBlue, fontSize = 16.sp,
                            lineHeight = 22.sp, fontWeight = FontWeight.Bold, style = numberStyle)
                        if (model.start != null) {
                            Text(model.clock, color = muted, fontSize = 14.sp, lineHeight = 21.sp, style = numberStyle)
                        }
                    }
                } else StopClock(model, s.durationMinutes, time)
            }
        }
    }
    val line = when {
        copy.path.isNotEmpty() || shortVisit || camera -> 0.dp
        copy.pattern == StopPattern.TRAIL || copy.pattern == StopPattern.STROLL ||
            copy.pattern == StopPattern.MARKET || copy.pattern == StopPattern.CAMERA -> 0.dp
        LocalDensity.current.fontScale > 1.4f -> 0.dp
        else -> inset
    }
    Column(Modifier.fillMaxWidth().padding(start = line, bottom = 2.dp)) {
        if ((line == 0.dp || model.clock == null && copy.pattern == StopPattern.NOTE) &&
            (copy.body != null || copy.accent != null || copy.path.isNotEmpty())) Gap(5)
        StopStory(s, copy, modifier)
    }
}

@Composable private fun NoteMark(model: StationView) {
    Box(Modifier.size(60.dp).padding(2.dp).background(chalk, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center) {
        Icon(JourneyIcons.note, model.title, Modifier.size(22.dp), tint = muted)
    }
}

@Composable private fun LightStop(
    s: ItemEntity, model: StationView, copy: StopCopy, zone: String?, state: String?,
    modifier: Modifier, time: () -> Unit,
) {
    val pause = copy.pattern == StopPattern.PAUSE
    val ride = copy.pattern == StopPattern.LOCAL_RIDE
    val duration = s.durationMinutes?.takeIf { it > 0 }?.let { shortMinutes(it.toLong()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(60.dp, 48.dp).then(modifier), contentAlignment = Alignment.Center) {
            val glyph = when {
                pause -> Icons.Outlined.HourglassEmpty
                copy.pattern == StopPattern.BITE -> Icons.Outlined.LocalCafe
                s.subtype == "taxi" -> JourneyIcons.taxi
                else -> model.icon()
            }
            Icon(glyph, copy.label, Modifier.size(21.dp), tint = model.tint())
        }
        Space(14)
        Column(Modifier.weight(1f)) {
            Column(Modifier.fillMaxWidth().then(modifier).heightIn(min = 48.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(copy.heading, Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                        color = if (pause) muted else coal, fontSize = 16.sp, lineHeight = 22.sp)
                    if (duration != null && (pause || ride)) {
                        Space(6)
                        Text(duration, color = journeyBlue, fontSize = 14.sp, lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold)
                    }
                }
                val sub = listOfNotNull(
                    copy.label.takeUnless { it in s.title || pause },
                    state, zone, s.service?.takeIf { it != copy.label && it !in s.title }
                ).joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, color = muted, fontSize = 12.sp, lineHeight = 18.sp)
                if (ride && model.origin != null && model.destination != null &&
                    (model.origin !in s.title || model.destination !in s.title)) {
                    Text(model.origin + "  →  " + model.destination, color = coal,
                        fontSize = 14.sp, lineHeight = 21.sp)
                }
            }
            if (model.start != null || duration != null && !pause && !ride)
                StopClock(model, if (pause || ride) null else s.durationMinutes, time)
            StopStory(s, copy, modifier)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun TicketStop(
    s: ItemEntity, d: DayEntity, model: StationView, copy: StopCopy, zone: String?,
    state: String?, modifier: Modifier, time: () -> Unit,
) {
    val window = remember(s, d) { s.boardingLabel(d) }
    val service = model.category
    val duration = s.durationMinutes?.takeIf { it > 0 }?.let {
        (if (model.start == null) "参考 " else "") + shortMinutes(it.toLong())
    }
    val width = journeyWidth()
    val scale = LocalDensity.current.fontScale
    // Keep both endpoints in the same layout. A long terminal name needs
    // the entire line, especially when the arrival includes a day or offset.
    val fullLine = scale >= 1.5f || (model.origin ?: s.title).length > 8 ||
        model.destination.orEmpty().length > 8 ||
        model.start.orEmpty().length > 8 || model.end.orEmpty().length > 8
    val stacked = fullLine || scale > 1.22f || width < 335.dp
    val status = when {
        s.status != ItemStatus.PLANNED || s.purchased == true -> state
        window != null -> null
        s.purchased == false -> "未购票"
        s.fixedLevel == FixedLevel.HARD -> "时刻已锁定"
        else -> "计划班次"
    }
    val gate = s.gate?.takeIf { it > 0 }?.let {
        val action = when (model.kind) {
            StopLayout.AIR -> "到机场"
            StopLayout.FERRY -> "到码头"
            else -> "进站"
        }
        "提前 $it 分钟" + action
    }
    val compactGate = gate != null && !stacked && service.length < 9 && model.start != null
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(chalk)
        .padding(start = 15.dp, end = 15.dp, top = 9.dp, bottom = 12.dp)) {
        FlowRow(Modifier.fillMaxWidth().then(modifier).heightIn(min = 34.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
            val heading = if (compactGate && status != null) "$service · $status" else service
            Row(if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Icon(model.icon(), null, Modifier.size(18.dp), tint = model.tint())
                Space(8)
                Text(heading, Modifier.weight(1f), color = coal, fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp, lineHeight = 20.sp)
            }
            if (compactGate) Text(gate.orEmpty(), color = journeyBlue, fontSize = 12.sp, lineHeight = 18.sp)
            else if (status != null) Text(status, color = model.tint(), fontSize = 12.sp, lineHeight = 18.sp)
        }
        if (zone != null) Text(zone, color = muted, fontSize = 12.sp, lineHeight = 18.sp)
        if (stacked || model.start == null) {
            TicketEndpoint(model.origin ?: s.title, model.start, modifier, time, true, fullLine = fullLine)
            if (duration != null) Text(duration, color = muted, fontSize = 12.sp, lineHeight = 18.sp)
            if (model.destination != null || model.end != null)
                TicketEndpoint(model.destination.orEmpty(), model.end, modifier, time, true, end = true, fullLine = fullLine)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { TicketEndpoint(model.origin ?: s.title, model.start, modifier, time, false) }
                Column(Modifier.padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    duration?.let { Text(it, color = muted, fontSize = 12.sp, lineHeight = 17.sp) }
                    Icon(Icons.Outlined.TrendingFlat, null, Modifier.size(28.dp), tint = muted)
                }
                Box(Modifier.weight(1f)) {
                    TicketEndpoint(model.destination.orEmpty(), model.end, modifier, time, false, end = true)
                }
            }
        }
        if (window != null) Text(window, Modifier.fillMaxWidth().then(modifier), color = journeyBlue,
            fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 20.sp)
        if (gate != null && model.start != null && !compactGate) {
            Text(gate, Modifier.fillMaxWidth().then(modifier).padding(top = 5.dp),
                fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = journeyBlue)
        }
        StopStory(s, copy, modifier)
    }
}

@Composable private fun TicketEndpoint(
    name: String, clock: String?, modifier: Modifier, time: () -> Unit, stacked: Boolean, end: Boolean = false,
    fullLine: Boolean = false,
) {
    val clockLabel: @Composable () -> Unit = {
        if (clock != null) Box(Modifier.clickable(onClickLabel = "调整时间", role = Role.Button, onClick = time)
            .heightIn(min = 48.dp).widthIn(min = 48.dp),
            contentAlignment = if (end) Alignment.CenterEnd else Alignment.CenterStart) {
            Text(clock, Modifier.fillMaxWidth(), color = coal,
                textAlign = if (stacked || end) TextAlign.End else TextAlign.Start,
                fontSize = if (clock.length > 5) 18.sp else 23.sp, lineHeight = 30.sp,
                fontWeight = FontWeight.Bold, style = numberStyle)
        }
    }
    val station: @Composable (Modifier) -> Unit = { size ->
        // Use the full endpoint column. A short station name still needs
        // a distinct target below the editable time, including at 2× text.
        if (name.isNotBlank()) Box(size.then(modifier).heightIn(min = 48.dp).padding(vertical = 4.dp),
            contentAlignment = if (end && !stacked) Alignment.CenterEnd else Alignment.CenterStart) {
            Text(name, Modifier.fillMaxWidth(), textAlign = if (end && !stacked) TextAlign.End else TextAlign.Start,
                fontWeight = FontWeight.SemiBold, color = coal, fontSize = 16.sp, lineHeight = 22.sp)
        }
    }
    if (fullLine) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (end) "到达" else "出发", color = muted, fontSize = 12.sp, lineHeight = 18.sp)
            if (clock != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { clockLabel() }
            else if (end) Text("时间待核", color = muted, fontSize = 13.sp, lineHeight = 22.sp)
        }
        station(Modifier.fillMaxWidth())
    } else if (stacked) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            station(Modifier.weight(1f))
            if (clock != null) Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { clockLabel() }
        }
    } else {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
            clockLabel()
            if (clock == null && end) Text("到达待核", color = muted, fontSize = 13.sp, lineHeight = 22.sp)
            station(Modifier.fillMaxWidth())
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
    val ink=if(paper==Color.White) Color(0xff394d5d) else Ink
    val suffixColor=journeyBlue
    val style=LocalTextStyle.current.copy(color=ink,fontSize=14.sp,lineHeight=21.sp,letterSpacing=0.sp,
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
