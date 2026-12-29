package com.example.tripexecutor.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import java.time.*
import kotlinx.coroutines.*

@Composable internal fun GuideSubhead(title: String, extra: String? = null, separate: Boolean = true) {
    Gap(if (separate) 21 else 13)
    if (separate) {
        HorizontalDivider(color = hairline, thickness = .75.dp)
        Gap(17)
    }
    val large = LocalDensity.current.fontScale > 1.3f || journeyWidth() < 335.dp
    val heading = Modifier.fillMaxWidth().semantics { heading() }
    if (large && !extra.isNullOrBlank()) {
        Column(heading) {
            Text(title, color = coal, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 23.sp)
            Text(extra, color = journeyBlue, fontSize = 13.sp, lineHeight = 19.sp)
        }
    } else Row(heading, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = coal, fontWeight = FontWeight.Bold,
            fontSize = 18.sp, lineHeight = 26.sp)
        if (!extra.isNullOrBlank()) Text(extra, color = journeyBlue, fontSize = 13.sp, lineHeight = 19.sp)
    }
    Gap(8)
}

@Composable internal fun ArticleParagraph(body: String, key: String, lines: Int = 5, annotation:String?=null) {
    if (body.isBlank()) return
    var expanded by rememberSaveable(key, body) { mutableStateOf(false) }
    var clipped by remember(body) { mutableStateOf(false) }
    val secondary = muted
    val paragraph = remember(body,annotation,secondary) {
        buildAnnotatedString {
            append(body)
            if(annotation!=null) withStyle(SpanStyle(color=secondary,fontSize=11.sp)) { append("  "+annotation) }
        }
    }
    Text(paragraph, Modifier.fillMaxWidth(), color = if (paper == Color.White) Color(0xff333333) else Ink,
        fontSize = 14.sp, lineHeight = 22.sp, maxLines = if (expanded) Int.MAX_VALUE else lines,
        overflow = TextOverflow.Ellipsis, onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow })
    if (annotation!=null && clipped && !expanded) Caption(annotation)
    if (clipped || expanded) {
        TextButton(onClick = { expanded = !expanded },
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
            Text(if (expanded) "收起" else "展开全文", color = journeyBlue, fontSize = 14.sp)
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null,
                Modifier.size(17.dp), tint = journeyBlue)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun GuideLead(
    vm: MainViewModel, b: Book, s: ItemEntity, city: String?, lead: String?, showMap: () -> Unit,
) {
    val day = b.day(s.dayId)
    val model = remember(s, day, b.trip.defaultTimezoneId) {
        s.stationView(null, day = day, defaultZoneId = b.trip.defaultTimezoneId)
    }
    val zone = s.clockZones(day, b.trip.defaultTimezoneId)
        ?: (s.timezoneId ?: day?.timezoneId)?.takeUnless { it == b.trip.defaultTimezoneId }
    val ticket = model.face == StopFace.TICKET
    if (ticket) {
        val status = when {
            s.purchased == true -> "已购"
            s.startLocalTime == null -> "班次待核"
            s.fixedLevel == FixedLevel.HARD -> "时刻已锁定"
            else -> "计划班次"
        }
        val line = listOfNotNull(s.service ?: model.category, status).joinToString(" · ")
        Text(line, color = model.tint(), fontSize = 14.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
        val points = listOfNotNull(model.origin, model.destination).joinToString(" → ")
        if (points.isNotEmpty() && points != s.title)
            Text(points, color = coal, fontSize = 15.sp, lineHeight = 23.sp)
        Gap(5)
    }
    val time = model.clock
    val duration = s.durationMinutes?.takeIf { it > 0 && model.start != null && model.end != null }
        ?.let { shortMinutes(it.toLong()) }
    val location = city?.takeIf(String::isNotBlank) ?: s.address?.takeIf { it.isNotBlank() && it != s.title }
    val line = listOfNotNull(day?.tabName(), location, zone, model.status.takeUnless { ticket },
        if (s.isAiSuggestion()) "AI 建议" else null).distinct().joinToString(" · ")
    if(LocalSightDrawer.current && !ticket) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.clickable(role=Role.Button,onClickLabel="在地图查看此站",onClick=showMap)) {
                SightPill(listOfNotNull(city?.removeSuffix("市")?.takeIf{it.isNotBlank()},model.category)
                    .joinToString(" · "),true)
            }
            val schedule=listOfNotNull(day?.tabName(),time).joinToString("  ")
            if(schedule.isNotBlank())SightPill(schedule)
            if(duration!=null)SightPill(duration)
            if(model.status!=null)SightPill(model.status)
            if(s.isAiSuggestion() && lead.isNullOrBlank())SightPill("AI 建议")
        }
        val secondary=listOfNotNull(location?.takeIf{city.isNullOrBlank()},zone).joinToString(" · ")
        if(secondary.isNotBlank()){
            Gap(4)
            Text(secondary,Modifier.clickable(role=Role.Button,onClickLabel="在地图查看此站",onClick=showMap),
                color=muted,fontSize=12.sp,lineHeight=18.sp)
        }
    } else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (!ticket) {
            val tint = model.tint()
            Text(model.category, Modifier.background(tint.copy(alpha = .12f), RoundedCornerShape(6.dp))
                .padding(horizontal = 7.dp, vertical = 2.dp), fontSize = 12.sp, lineHeight = 17.sp,
                fontWeight = FontWeight.Medium, color = tint)
        }
        if (time != null) Text(time, Modifier.padding(vertical = 1.dp), style = numberStyle, color = coal,
            fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
        if (duration != null) Text(duration, Modifier.background(chalk, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 2.dp), color = Sub, fontSize = 12.sp, lineHeight = 17.sp)
        if (line.isNotBlank()) {
            val map = if (model.face == StopFace.NOTE) Modifier else Modifier.clickable(
                role = Role.Button, onClickLabel = "在地图查看此站", onClick = showMap)
            Row(map.padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                if (model.face != StopFace.NOTE) {
                    Icon(Icons.Outlined.Place, null, Modifier.size(14.dp), tint = Sub)
                    Space(2)
                }
                Text(line, color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }
    Gap(7)
    remember(s) { s.cloudAnchorNote() }?.let { note ->
        Text(note, Modifier.fillMaxWidth().testTag("guide-anchor").padding(bottom = 6.dp),
            fontSize = 14.sp, lineHeight = 21.sp, color = journeyBlue,
            fontWeight = FontWeight.Medium)
    }
    val booking = s.boardingLabel(day)
    val limit = when {
        booking != null -> booking
        ticket -> {
            val previous = b.departureFor(s)
            val evidence = b.currentApproach(previous,s)
            val timing = previous?.let { b.legTiming(it,s,evidence?.minutes) }
            val moving = timing?.latestStart?.takeUnless { timing.includesApproach }?.let { "最迟 $it 动身" }
            val action = when (model.kind) {
                StopLayout.AIR -> "到机场"
                StopLayout.FERRY -> "到码头"
                else -> "进站"
            }
            val advance = s.gate?.takeIf { it > 0 }?.let { "提前 $it 分钟" + action }
            listOfNotNull(moving, advance).joinToString(" · ").ifBlank { model.limit }
        }
        else -> model.limit ?: s.bookingNote?.takeIf { it.length <= 30 && !lead.orEmpty().contains(it) }
    }
    if (limit != null) {
        val risk = s.lastEntry?.let { t -> s.startLocalTime?.let { it >= t } } == true
        Text(limit, Modifier.fillMaxWidth().padding(bottom = 6.dp), fontSize = 14.sp, lineHeight = 21.sp,
            color = if (risk) C.error else journeyBlue, fontWeight = FontWeight.Medium)
        InlineEvidence(vm, b, s, limit)
    }
    if (!lead.isNullOrBlank()) {
        Gap(3)
        ArticleParagraph(lead, "lead-" + s.id, 3,
            annotation=if(LocalSightDrawer.current && !ticket && s.isAiSuggestion()) "AI 建议" else null)
    }
    val start = b.at(s)
    if (start != null && s.durationMinutes != null && s.status !in setOf(ItemStatus.SKIPPED, ItemStatus.COMPLETED)) {
        val now by produceState(vm.journeyClock.instant(), s.id) {
            while (true) {
                delay(30000)
                value = vm.journeyClock.instant()
            }
        }
        val left = Duration.between(now, start.plusMinutes(s.durationMinutes.toLong()).toInstant()).toMinutes()
        if (start.toInstant() <= now && left >= 0)
            Caption("距计划离开还有 $left 分钟", journeyBlue)
    }
}

@Composable internal fun GuidePhotoCaption(photos: List<Photo>) {
    // Keep labels attached to the exact image and in the viewer's sort order.
    if (photos.size !in 1..3 || photos.any { !it.uri.startsWith("asset://journey70/") }) return
    val names = photos.map { it.label.substringBefore(" · ©") }
    if (names.any { it.length !in 1..19 }) return
    Gap(6)
    Text(names.joinToString("    /    "), fontSize = 12.sp, lineHeight = 18.sp, color = muted)
}

@Composable internal fun GuideAside(why: String, id: String) {
    Gap(14)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.Visibility, null, Modifier.padding(top = 4.dp).size(18.dp), tint = journeyBlue)
        Space(9)
        Column(Modifier.weight(1f)) { ArticleParagraph(why, "why-$id", lines = 3) }
    }
}

/** Preserve a supplied order without inferring distances, gates or times. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun GuideTrail(s: ItemEntity, stops: List<String>) {
    val title = when (s.pattern()) {
        StopPattern.TABLE, StopPattern.MARKET, StopPattern.BITE -> "沿路尝尝"
        StopPattern.GALLERY -> "参观顺序"
        StopPattern.CAMERA -> "取景顺序"
        else -> "步行顺序"
    }
    GuideSubhead(title, if (s.isAiSuggestion()) "AI 建议" else "行程记录")
    FlowRow(Modifier.fillMaxWidth().testTag("guide-trail"), verticalArrangement = Arrangement.spacedBy(9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        stops.forEachIndexed { i, label ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.background(chalk, CircleShape).padding(horizontal = 7.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center) {
                    Text((i + 1).toString(), color = journeyBlue, fontSize = 13.sp, lineHeight = 18.sp, style = numberStyle)
                }
                Space(5)
                Text(label, color = coal, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 23.sp)
            }
        }
    }
    Gap(10)
}

@Composable private fun GuideArrival(
    vm: MainViewModel, b: Book, s: ItemEntity, gate: String?, address: String?, named: String?, showMap: () -> Unit,
) {
    if (gate == null && address == null && named == null) return
    val action = if (named != null) "按门名在地图中搜索" else "在地图核对地点与入口"
    Row(Modifier.fillMaxWidth().testTag("guide-entrance").clickable(role = Role.Button, onClickLabel = action) {
        if (named == null) showMap() else {
            // A search by gate name must never inherit the place's centroid.
            vm.navigate(s.copy(title = named, address = named, latitude = null, longitude = null,
                datum = "示意", boarding = null, dropoff = null), true)
        }
    }.heightIn(min = 52.dp).padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Place, null, Modifier.size(20.dp), tint = journeyBlue)
        Space(10)
        Column(Modifier.weight(1f)) {
            if (gate != null) Text(gate, color = coal, fontSize = 15.sp, lineHeight = 24.sp)
            if (address != null && address != gate) Text(address, color = Ink, fontSize = 14.sp, lineHeight = 22.sp)
            if (named != null) {
                Text(named.removePrefix("北京"), color = coal, fontSize = 15.sp, lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold)
                Text("按门名在地图中搜索", color = muted, fontSize = 13.sp, lineHeight = 20.sp)
            }
        }
        Space(9)
        Icon(Icons.Outlined.Map, null, Modifier.size(20.dp), tint = journeyBlue)
    }
    InlineEvidence(vm, b, s, gate ?: address.orEmpty())
}

@Composable private fun InlineEvidence(vm: MainViewModel, b: Book, s: ItemEntity, copy: String) {
    if (s.travelEvidence == null || copy.isBlank()) return
    val sources = remember(s.travelEvidence) { s.stationSources() } ?: return
    // Only show a publisher beside the exact fact it supports. A shared
    // topic alone is not enough evidence for e.g. an entrance or a price.
    val entry = sources.entries.firstOrNull { it.fact.trim() == copy.trim() } ?: return
    val host = publicSourceHost(entry.url) ?: return
    val reason = remember(b, s, entry) {
        EvidenceReview(b, s, sources, vm.journeyClock.instant().toEpochMilli()).reason(entry)
    }
    Text(listOfNotNull(host, reason?.label ?: entry.checked).joinToString(" · "),
        Modifier.clickable(role = Role.Button, onClickLabel = "核对这条资料的原文") {
            vm.context.openSource(entry.url)
        }.heightIn(min = 44.dp).padding(vertical = 12.dp), color = journeyBlue, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable internal fun GuideReminders(
    vm: MainViewModel, b: Book, s: ItemEntity, guide: VisitSource?, showMap: () -> Unit,
) {
    val entry = guide?.entryReference()
    val window = guide?.bookingWindow(s, b.day(s.dayId))
    val gate = remember(s) {
        val note = s.entranceNote?.trim()
        val anchor = s.cloudAnchorNote()
        (if (anchor != null) note?.removePrefix(anchor)?.trimStart('。', ' ') else note)
            ?.takeIf(String::isNotBlank)
    }
    val address = s.address?.takeIf { it.isNotBlank() && it != s.title }
    val named = if (address == null && gate == null) guide?.entranceByName() else null
    val arrival = (gate != null || address != null || named != null) && s.face() != StopFace.NOTE
    val facts = remember(s) {
        listOfNotNull(
            s.bookingNote?.takeUnless { it.length <= 30 && s.lastEntry == null && s.closingTime == null &&
                s.gate == null && s.face() != StopFace.TICKET }?.let { "预约" to it },
            s.openingHoursRaw?.let { "开放" to it },
            s.priceNote?.let { "费用" to it },
            s.nights?.takeIf { it > 0 && s.type == ItemType.HOTEL }?.let { "住宿" to "计划入住 $it 晚" },
            s.departureTask()?.let { "离开前" to it.time + "  " + it.action }
        ).filter { it.second.isNotBlank() }.distinctBy { it.second }
    }
    val showSources = remember(s.travelEvidence) {
        s.travelEvidence != null && s.stationSources()?.entries?.isEmpty() != true
    }
    if (s.type == ItemType.FOOD) MealWindow(vm, b, s)
    if (facts.isEmpty() && entry == null && window == null && !showSources && !arrival) return
    val framed=LocalSightDrawer.current && (facts.isNotEmpty() || entry!=null || window!=null || arrival)
    val information:@Composable ()->Unit = {
    if (facts.isNotEmpty() || entry != null || window != null || arrival) {
        val heading = when {
            s.type == ItemType.FOOD -> "到店前"
            s.type == ItemType.HOTEL -> "入住与离开"
            arrival && facts.isEmpty() && entry == null && window == null -> "怎么到这里"
            else -> "出发前留意"
        }
        if(framed){ SightHeading("实用信息"); Gap(8) }else GuideSubhead(heading)
    }
    if (arrival) GuideArrival(vm, b, s, gate, address, named, showMap)
    facts.forEach { (name, body) ->
        val icon = when (name) {
            "预约" -> Icons.Outlined.ConfirmationNumber
            "开放" -> Icons.Outlined.Schedule
            "费用" -> Icons.Outlined.AccountBalanceWallet
            "住宿" -> Icons.Outlined.Bed
            else -> Icons.Outlined.DirectionsWalk
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.Top) {
            Icon(icon, null, Modifier.padding(top = 3.dp).size(20.dp), tint = muted)
            Space(10)
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 13.sp, lineHeight = 20.sp, color = muted)
                Text(body, color = coal, fontSize = 15.sp, lineHeight = 24.sp,
                    fontWeight = if (name == "费用" || name == "开放") FontWeight.SemiBold else FontWeight.Normal)
                InlineEvidence(vm, b, s, body)
            }
        }
    }
    if (window != null) BookingDetails(vm, window, s)
    if (entry != null) {
        if (facts.isNotEmpty()) Gap(12)
        ArticleParagraph(entry.summary, "hours-" + s.id)
        Caption(entry.checked)
        val arrival = s.startLocalTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        if (arrival != null && arrival >= LocalTime.parse(entry.last))
            Caption("计划到达已到或晚于常规截止时间，请核对预约", C.error)
        TextButton(onClick = { vm.context.openSource(entry.url) },
            contentPadding = PaddingValues(0.dp)) {
            Text("查看官网须知", color = journeyBlue)
            Space(5)
            Icon(Icons.Outlined.OpenInNew, null, Modifier.size(15.dp), tint = journeyBlue)
        }
    } else if (facts.isNotEmpty() && !showSources) {
        Gap(8)
        Caption("按行程记录整理，出行前再看当日公告")
    }
    }
    if(framed) {
        Gap(19)
        SightGroup { information() }
    }else information()
    if (showSources) SourceSheet(b, s, vm.journeyClock.instant().toEpochMilli())
}

@Composable internal fun PlaceEvidence(vm:MainViewModel,b:Book,s:ItemEntity,city:String?,key:String?,
    checking:Boolean,photos:Int,revision:Long,refresh:()->Unit) {
    val ctx=vm.context
    val indexed by CityAtlas.indexed.collectAsState()
    val locationTick by PublicData.choiceRevisionTick.collectAsState()
    var expanded by rememberSaveable(s.id){mutableStateOf(false)}
    var recheck by remember(s,city){mutableIntStateOf(0)}
    var notice by remember(s,city){mutableStateOf<String?>(null)}
    var readFailed by remember(s,city){mutableStateOf(false)}
    val facts=key(s,city,recheck){
        produceState<PlaceDiagnostics?>(null,s,revision,city,indexed,locationTick,expanded) {
            try{
                value=withContext(Dispatchers.Default){
                    // A city drawing and its POIs are paged out independently.
                    // Resolve current choices locally, including after a stale tap.
                    if(expanded && s.latitude==null && s.longitude==null)loadForRoute(ctx,listOf(city))
                    s.placeDiagnostics(ctx,city)
                }
                readFailed=false
            }catch(e:CancellationException){throw e}
            catch(_:Exception){value=null;readFailed=true}
        }.value
    }
    val saved=remember(s,revision,city,locationTick,recheck){PublicData.choice(ctx,s,city)}
    val enabled=ctx.publicInfoEnabled()
    val options=facts?.candidates.orEmpty()
    val action=rememberCoroutineScope()
    var saving by remember(s,city){mutableStateOf(false)}
    fun select(option:PlaceOption?) {
        if(saving)return
        saving=true
        action.launch {
            try{
                val ok=withContext(Dispatchers.IO){PublicData.choose(ctx,s,city,option)}
                if(!ok){
                    notice="地点资料已变化，请重新选择"
                    recheck++
                }else{
                    notice=null
                    vm.report(if(option==null)"已恢复自动匹配" else "已选用此地点，原行程内容保留")
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                notice="暂时无法保存选择，已保留原行程。"
                recheck++
            }finally{saving=false}
        }
    }
    val caption=when {
        saved!=null -> "手动选择 · "+saved.name
        checking -> "正在核对公开资料"
        readFailed -> "暂时无法读取本机资料"
        options.size>1 -> "有 ${options.size} 个候选地点"
        facts!=null -> facts.summary()
        options.size==1 -> options.first().name+" · "+options.first().source
        else -> "正在读取本地信息"
    }
    val compare=options.size>1
    Row(Modifier.fillMaxWidth().testTag("guide-evidence").clickable(role = Role.Button) { expanded = !expanded }
        .heightIn(min = 55.dp).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val title = when {
                expanded -> "收起地点资料"
                compare -> "比较位置与前后站"
                s.unconfirmedCloudPlace() -> "核对同名地点"
                photos > 0 -> "位置与图片来源"
                else -> "核对位置"
            }
            Text(title, color = if (compare) journeyBlue else muted, fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp, lineHeight = 21.sp)
            Text(caption, fontSize = 12.sp, lineHeight = 18.sp, color = muted)
        }
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(19.dp), tint = muted)
    }
    if(!expanded)return
    // The diagnostics above already cover the collapsed row. Resolving
    // source URLs may inspect the media directory and validate aliases.
    val evidence = key(key) {
        produceState<OpenEvidence?>(null, key, revision) {
            value = withContext(Dispatchers.IO) { PublicData.cached(ctx, key) }
        }.value
    }
    val distances=key(b,s,options,locationTick,indexed){
        produceState<Map<String,ConnectionHint>>(emptyMap()){
            if(compare && indexed)value=try{
                b.choiceConnections(ctx,s,options)
            } catch(cancel:CancellationException){throw cancel}
              catch(_:Exception){emptyMap()}
        }.value
    }
    if(enabled)PublicSourceStatus(placesOnly=true)
    notice?.let{
        Text(it,Modifier.semantics{liveRegion=LiveRegionMode.Polite}.padding(vertical=5.dp),
            fontSize=14.sp,lineHeight=21.sp,color=C.error)
    }
    if(readFailed)Action("重新读取本机资料"){readFailed=false;recheck++}
    fun campus(name:String)="校区" in name || "校區" in name
    if(facts!=null) {
        val location=if(facts.location==PlaceIssue.BRANCHES && options.isNotEmpty() && options.all{campus(it.name)})
            "请确认校区" else facts.location.label
        val checked=facts.checked.takeIf{it>0}?.let{Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()}
        Caption(listOfNotNull(location,facts.entrance.label.takeUnless { facts.entrance==PlaceIssue.NOT_CHECKED },
            checked?.let{"核对于 $it"}).distinct().joinToString(" · "))
        if(facts.media!=PlaceIssue.NOT_CHECKED)Caption("实景图 · "+facts.media.label)
    }
    if(photos>0)Caption("图集共 $photos 张，点开照片底部可看署名及许可")
    if(distances.isNotEmpty()){
        Gap(8)
        Caption("仅在本机比较相邻站。步行距离按离线路网计算，直线距离只作方位参考。")
    }
    options.forEach{opt->
        val chosen=opt.id==saved?.id
        val role=when(opt.role){
            PlaceRole.ENTRANCE->"入口"
            PlaceRole.EXIT->"出口"
            PlaceRole.VISITOR->"游客中心"
            PlaceRole.AREA->"片区"
            PlaceRole.TICKET->"售票"
            PlaceRole.BRANCH->when{
                campus(opt.name)->"校区"
                "分馆" in opt.name || "分館" in opt.name->"分馆"
                else->"分店"
            }
            PlaceRole.PEAK->"山顶"
            PlaceRole.STATION->"站点"
            PlaceRole.STREET->"街道"
            else->"地点中心"
        }
        HorizontalDivider(color = hairline, thickness = .75.dp)
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)){
            Text(opt.name,fontWeight=FontWeight.Medium,fontSize=15.sp,color=coal)
            Caption(listOf(opt.area,role,opt.source).filter{it.isNotBlank()}.joinToString(" · "))
            distances[opt.id]?.let { hint->
                Gap(6)
                Caption(hint.label(),Blue)
                hint.caution()?.let { Caption(it) }
            }
            Caption("%.5f, %.5f".format(java.util.Locale.ROOT,opt.lat,opt.lon))
            Strip{
                if(opt.reference.startsWith("https://"))Action("查看来源"){ctx.openSource(opt.reference)}
                if(!chosen)Action("选用该位置",enabled=!saving){select(opt)} else Caption("当前选用",Blue)
            }
        }
    }
    if(saved!=null)Action("恢复自动匹配",enabled=!saving){select(null)}
    if(evidence!=null) {
        val url=evidence.reference.ifBlank{"https://www.wikidata.org/wiki/"+evidence.entity}
        Action("地点原始资料",Icons.Outlined.OpenInNew){ctx.openSource(url)}
    }
    Strip{
        if(key!=null && enabled)Action("重新核对",Icons.Outlined.Refresh,enabled=!checking){refresh()}
        Action("修正地址",Icons.Outlined.EditLocation){vm.edit("stop",s.id)}
    }
}
