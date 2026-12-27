package com.example.tripexecutor.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import java.lang.ref.WeakReference
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlin.math.*

private val regional=java.util.concurrent.ConcurrentHashMap<String,List<android.graphics.Path>>()
private fun province(ctx:android.content.Context,file:String):List<android.graphics.Path>{
    regional[file]?.let{return it}
    val paths=List(3){android.graphics.Path()}
    java.io.DataInputStream(ctx.assets.open(file).buffered()).use{source->
        while(true){
            val type=source.read()
            if(type<0)break
            val line=paths[type]
            repeat(source.readInt()){i->
                val x=(source.readFloat()-.805f)*100000f
                val y=(source.readFloat()-.445f)*100000f
                if(i==0)line.moveTo(x,y) else line.lineTo(x,y)
            }
        }
    }
    regional[file]=paths
    return paths
}
private inline fun ItemEntity.cityForMap(resolve: (String?) -> String?): String? {
    if (type == ItemType.TRANSIT || type == ItemType.TRANSPORT || "→" in title) {
        ticketCity(dropoff ?: title.substringAfterLast("→").trim(), null)?.let { return it }
    }
    return resolve(city) ?: resolve(dropoff ?: address) ?: resolve(title.substringAfterLast("→").trim())
}

internal fun ItemEntity.mapCity(): String? = cityForMap(CityAtlas::city)

/** A long import can contain hundreds of city-less titles. The seed scan
 * and the per-row scan must agree and should not run the same city search
 * twice. The temporary table, including misses, never outlives this pass. */
internal fun mapHints(book: Book, items: List<ItemEntity>, dayId: String?): List<String?> {
    val found = HashMap<String, String?>()
    fun city(text: String?): String? {
        if (text.isNullOrBlank()) return null
        if (text in found) return found[text]
        return CityAtlas.city(text).also { found[text] = it }
    }
    val seed = city(book.day(items.firstOrNull()?.dayId ?: dayId)?.primaryCity)
        ?: city(book.trip.cities) ?: city(book.trip.name)
        ?: items.firstNotNullOfOrNull { city(it.title) }
    return items.map { it.cityForMap(::city) ?: city(book.day(it.dayId)?.primaryCity) ?: seed } + seed
}

private fun ItemEntity.initialMapPoint(hint: String?): GeoPoint? =
    if (!needsPin() || needsRoadHint(hint)) null else worldPoint(hint)?.takeIf { it.canPlot() }

internal fun boundNotePins(items: List<ItemEntity>, measured: Map<String, CloudApproach>): Map<Int, GeoPoint> {
    if (measured.isEmpty()) return emptyMap()
    val pins = mutableMapOf<Int, GeoPoint>()
    for (i in 1 until items.size) {
        val leg = measured[items[i].id] ?: continue
        if (leg.proof == null || !leg.matchesPair(items[i-1], items[i])) continue
        if (items[i-1].face() == StopFace.NOTE) pins[i-1] = leg.prior.point
        if (items[i].face() == StopFace.NOTE) pins[i] = leg.next.point
    }
    return pins
}

private data class Stops(
    val locations: List<GeoPoint?>,
    val departures: List<GeoPoint?>,
    val complete: Boolean = false,
    val areas: Set<Int> = emptySet(),
)

/** The drawer swaps composition keys on entry and back. Reuse the current
 * day's resolved stops only while the exact list, cities and data version
 * survive. Never save an itinerary, coordinates, or bitmaps in a Bundle. */
private class WorldMemory : ViewModel() {
    val maps = MapBackdropStore()
    var mapTap: StationTap? = null
    private var rows = WeakReference<List<ItemEntity>>(null)
    private var towns = emptyList<String?>()
    private var departures = emptyList<String?>()
    private var version = -1L
    private var resolved: Stops? = null

    fun get(items: List<ItemEntity>, cities: List<String?>, from: List<String?>, revision: Long): Stops? =
        if (version == revision && items === rows.get() && towns == cities && departures == from) resolved else null

    fun put(items: List<ItemEntity>, cities: List<String?>, from: List<String?>, revision: Long, value: Stops) {
        rows = WeakReference(items)
        towns = cities
        departures = from
        version = revision
        resolved = value
    }
}

/** Inferred street markers depend on independent stops of their day and
 * city. A corrected gate can change those neighbours, not another day. */
internal fun changedMapRows(
    items: List<ItemEntity>, cities: List<String?>, before: LongArray?, after: LongArray,
): Set<Int>? {
    if (before == null || before.size != items.size || after.size != items.size || cities.size < items.size) return null
    val changed = items.indices.filterTo(mutableSetOf()) { before[it] != after[it] }
    if (changed.isEmpty()) return emptySet()
    val groups = changed.mapNotNull { i -> items[i].dayId?.let { it to cities[i] } }.toSet()
    return items.indices.filterTo(changed) { i ->
        items[i].dayId?.let { (it to cities[i]) in groups } == true
    }
}

private suspend fun mapStops(
    ctx: Context, items: List<ItemEntity>, hints: List<String?>, fromCities: List<String?>,
    previous: Stops?, affected: Set<Int>?, partial: suspend (Stops) -> Unit,
): Stops = withContext(Dispatchers.Default) {
    val prior = previous?.takeIf { it.complete && affected != null }
    val indices = if (prior == null || affected == null) items.indices.toList() else affected.sorted()
    val arrivals = prior?.locations?.toMutableList() ?: items.mapIndexed { i, item ->
        item.initialMapPoint(hints[i])
    }.toMutableList()
    val departures = prior?.departures?.toMutableList() ?: MutableList<GeoPoint?>(items.size) { null }
    val areas = prior?.areas?.toMutableSet() ?: mutableSetOf()
    if (prior != null) for (i in indices) areas.remove(i)
    val arrivalRows = indices.filter { items[it].needsPin() }.groupBy { hints[it] }
    val departureRows = indices.filter { items[it].boarding != null }.groupBy { fromCities[it] }
    val cities = (arrivalRows.keys + departureRows.keys).toList()
    // Keep at most one city sheet per pass. A large trip should not pin every
    // destination's raster and street index in memory at once.
    for ((index, city) in cities.withIndex()) {
        ensureActive()
        val rows = arrivalRows[city].orEmpty()
        // Check the ticket's explicit city before considering a cross-city
        // railway namesake. Load its POI index only, without pinning a second
        // city's full road geometry in this pass.
        val otherCities = (rows + departureRows[city].orEmpty()).asSequence().map { items[it] }
            .filter { it.type == ItemType.TRANSIT || it.type == ItemType.TRANSPORT }
            .mapNotNull { CityAtlas.city(it.city) }.filter { it != city }.distinct()
        for (other in otherCities) {
            try { Districts.load(ctx,other) } catch (_: java.io.IOException) { /* keep the remaining cities */ }
        }
        val sheets = loadForRoute(ctx, listOf(city))
        for (i in rows) {
            val item = items[i]
            arrivals[i] = item.confirmedPoint(ctx, city, sheets)?.takeIf { it.canPlot() }
            if (arrivals[i] != null && item.isAreaMarker(ctx, city, sheets)) areas.add(i)
        }
        if (city != null) {
            // Use independently resolved anchors only. Do not let one inferred
            // location cascade through the rest of the day.
            val neighbours = mutableMapOf<Int, MutableList<GeoPoint>>()
            for (order in listOf(rows, rows.asReversed())) {
                val latest = mutableMapOf<String, GeoPoint>()
                for (i in order) {
                    val day = items[i].dayId ?: continue
                    val anchor = arrivals[i]
                    if (anchor != null && i !in areas) latest[day] = anchor
                    else latest[day]?.let { neighbours.getOrPut(i) { mutableListOf() }.add(it) }
                }
            }
            for (i in rows) {
                val item = items[i]
                if (arrivals[i] != null || item.latitude != null || item.longitude != null || item.unconfirmedCloudPlace() ||
                    item.type !in setOf(ItemType.SIGHTSEEING, ItemType.ACTIVITY)) continue
                val anchors = neighbours[i].orEmpty()
                val match = CityAtlas.match(city, item.dropoff ?: item.title, sheets, anchors = anchors,
                    type = item.type, aliases = item.localAliases())
                val place = match.chosen
                val parts = sheets.firstOrNull()?.names?.get(item.title.removePrefix(city))
                arrivals[i] = (place ?: parts?.let { streetRepresentative(it, anchors) })?.point?.takeIf { it.canPlot() }
                if (arrivals[i] == null && anchors.isNotEmpty()) {
                    val name = (item.dropoff ?: item.title).cleanPlace()
                    val area = StreetIndex.resolve(ctx, name, match, city, anchors)
                    val line = area?.runs?.maxByOrNull { it.nodes.size }?.nodes
                    if (!line.isNullOrEmpty()) arrivals[i] = line[line.size / 2].point
                }
                if (arrivals[i] != null && (place == null || place.kind in streetKinds || match.issue == PlaceIssue.REGION))
                    areas.add(i)
            }
        }
        for (i in departureRows[city].orEmpty()) departures[i] = items[i].boardingPoint(city, sheets)
        if (index < cities.lastIndex) {
            // These lists continue to change while later cities load. Publish
            // immutable snapshots, never references to the working arrays.
            partial(Stops(arrivals.toList(), departures.toList(), areas = areas.toSet()))
        }
    }
    Stops(arrivals, departures, complete = true, areas = areas)
}

@Composable private fun MapControls(
    nearby: Boolean, toggleNearby: () -> Unit, home: () -> Unit, full: () -> Unit,
    detail: Boolean, atFull: Boolean, compactSwitch: Boolean,
) {
    val dark = C.surface.luminance() < .45f
    val ink = if (dark) Color.White else Color.Black
    val fill = if (dark) C.surface else Color.White
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        if (detail) Spacer(Modifier.weight(1f))
        else Row(Modifier.height(48.dp).clip(CircleShape)
            .clickable(onClickLabel = "显示周边地点", role = Role.Switch, onClick = toggleNearby)
            .semantics {
                toggleableState = androidx.compose.ui.state.ToggleableState(nearby)
                if (compactSwitch) contentDescription = "周边"
            }
            .padding(8.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(fill)
            .height(32.dp).padding(start = 10.dp, end = 7.5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(22.dp, 16.dp).background(if (nearby) Color(0xff33c2ff) else Color(0xffe5e5e5),
                CircleShape).padding(1.dp), contentAlignment = if (nearby) Alignment.CenterEnd else Alignment.CenterStart) {
                Box(Modifier.size(12.dp).shadow(.6.dp, CircleShape).background(Color.White, CircleShape))
            }
            if (!compactSwitch) Text("周边", color = if (dark) ink else Color(0xff666666), fontSize = 12.sp,
                lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        // Keep the 64 × 32 dp control aligned 20 dp from the edge. Each
        // half gets a separate 48 dp click target with no shared hit area.
        Box(Modifier.size(96.dp, 48.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(64.dp, 32.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(fill)
                .drawBehind { drawLine(if (dark) Color(0xff555555) else Color(0xffdddddd),
                    Offset(size.width / 2, size.height * .35f), Offset(size.width / 2, size.height * .65f), .7.dp.toPx()) })
            Row {
                Box(Modifier.size(48.dp).clip(CircleShape)
                    .clickable(onClickLabel = "回中", role = Role.Button, onClick = home),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.MyLocation, "回中", Modifier.offset(x = 8.dp).size(19.dp), ink)
                }
                Box(Modifier.size(48.dp).clip(CircleShape)
                    .clickable(onClickLabel = "全图", role = Role.Button, onClick = full),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.CropFree, "全图", Modifier.offset(x = (-8).dp).size(19.dp),
                        if (atFull) ink.copy(.23f) else ink)
                }
            }
        }
    }
}

@Composable
fun World(vm: MainViewModel, b: Book, list: List<ItemEntity>, height: Int, scope: String = "map",
    showLayers: Boolean = false, onLayersClosed: () -> Unit = {}, drawerSettled: Boolean = true,
    layoutHeight: Float? = null, select: (ItemEntity) -> Unit) {
    val memory = viewModel<WorldMemory> { WorldMemory() }
    val indexed by CityAtlas.indexed.collectAsState()
    val hints = remember(list, b.days, b.trip, vm.dayId, indexed) {
        mapHints(b, list, vm.dayId)
    }
    val fromCities = remember(list, hints, indexed) {
        list.mapIndexed { i, item ->
            val prev = (i - 1).takeIf { it >= 0 && list[it].dayId == item.dayId }
            if (item.boarding == null) null
            else item.ticketCity(item.boarding, prev?.let { hints[it] } ?: hints[i])
        }
    }
    val keys = remember(hints, fromCities, indexed) {
        (hints + fromCities).filterNotNull().distinct().filter { it in CityAtlas.options }
    }
    val pref = remember { vm.context.getSharedPreferences("layers04", 0) }
    var allow by remember { mutableStateOf(pref.getBoolean("tiles", pref.getBoolean("online", false))) }
    var research by remember { mutableStateOf(vm.context.publicInfoEnabled()) }
    var routeConsent by remember { mutableStateOf(vm.context.autoRoutesEnabled()) }
    DisposableEffect(pref) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            research = vm.context.publicInfoEnabled()
            routeConsent = vm.context.autoRoutesEnabled()
            allow = pref.getBoolean("tiles", pref.getBoolean("online", false))
        }
        pref.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pref.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val currentVersion by PublicData.choiceRevisionTick.collectAsState()
    val resolved by key(list, hints, fromCities) {
        val initial = remember {
            memory.get(list, hints, fromCities, currentVersion) ?: Stops(list.mapIndexed { i, item ->
                item.initialMapPoint(hints[i])
            }, List(list.size) { null })
        }
        produceState(initial, indexed) {
            // One scalar notification, not hundreds of live collectors on
            // a long trip. Images and unrelated place updates do no atlas IO.
            val readers = withContext(Dispatchers.Default) {
                list.mapIndexed { i, item -> PublicData.choiceRevisionReader(vm.context, item, hints[i]) }
            }
            var versions: LongArray? = null
            PublicData.choiceRevisionTick.collect { revision ->
                val next = withContext(Dispatchers.Default) {
                    LongArray(readers.size) { i -> readers[i]() }
                }
                val prior = value.takeIf { it.complete }
                val affected = changedMapRows(list, hints, versions, next)
                val cached = memory.get(list, hints, fromCities, revision)
                value = when {
                    cached != null -> cached
                    prior != null && affected?.isEmpty() == true -> prior
                    else -> mapStops(vm.context, list, hints, fromCities, prior, affected) { progress ->
                        withContext(Dispatchers.Main.immediate) {
                            if (!value.complete) value = progress
                        }
                    }
                }
                if (indexed && cached == null) memory.put(list, hints, fromCities, revision, value)
                versions = if (PublicData.choiceRevisionTick.value == revision) next else null
            }
        }
    }
    val measured by remember(vm,list,b) {
        derivedStateOf { list.zipWithNext().mapNotNull{(a,stop)->vm.cloud.resources.measured(a,stop,b)?.let{stop.id to it}}.toMap() }
    }
    // A note or buffer can be a verified station on an imported route.
    // Expose these pins only for the exact matched pair. Do not send them
    // through generic place research or route an unrelated neighbour.
    val notePins = remember(list, measured) { boundNotePins(list, measured) }
    val lookup = remember(resolved, notePins) {
        if (notePins.isEmpty()) resolved else resolved.copy(
            locations = resolved.locations.mapIndexed { i, pin -> pin ?: notePins[i] })
    }
    val stops = remember(lookup) { lookup.locations.map { it?.project() } }
    val boarding = remember(lookup) { lookup.departures.map { it?.project() } }
    val all = remember(stops, boarding) { (stops + boarding).filterNotNull() }
    val wanted = remember(list, notePins) { list.indices.filter { list[it].needsPin() || it in notePins } }
    val missing = remember(wanted, stops) { wanted.filter { stops[it] == null } }
    val providerOnly = remember(missing,list) { missing.filterTo(mutableSetOf()) { list[it].amapOnly() } }
    val focus = vm.focus
    LaunchedEffect(b.trip.id, list, research, hints, focus, lookup.complete) {
        // Only Studio enqueues authorised draft media. A paused preview reads
        // what is already available and cannot restart background research.
        if (research && lookup.complete && b.trip.id != "preview") {
            val work = withContext(Dispatchers.Default) {
                wanted.sortedBy { if (list[it].id == focus) -1 else it }.mapNotNull { i ->
                    val item = list[i]
                    if (!item.needsPin()) return@mapNotNull null
                    val name = item.automaticMapLookup(hints[i]) ?: return@mapNotNull null
                    name to lookup.locations[i]
                }.distinctBy { it.first }
            }
            vm.researchQueue(work)
        }
    }
    val lines = remember(list, lookup, measured) {
        itineraryLines(list, lookup.locations, lookup.departures, lookup.areas + notePins.keys, measured)
    }
    val routeFrame = key(b.trip.id, scope, routeConsent, research) {
        rememberMapRoads(vm, lines, lookup.complete, overview = scope == "all")
    }
    val roads = routeFrame.geometry
    val oldRegions by produceState<List<RegionExtent>>(emptyList(), vm.context) {
        value = withContext(Dispatchers.IO) {
            val assets = vm.context.assets
            try {
                val metadata = assets.open("national61/source.json").bufferedReader().use { it.readText() }
                RegionExtent.read(metadata, assets.list("").orEmpty().toSet())
            } catch (_: java.io.IOException) { emptyList() }
            catch (_: IllegalArgumentException) { emptyList() }
        }
    }
    val cityCenters = remember(indexed) {
        CityAtlas.options.mapNotNull { name -> CityAtlas.center(name)?.let { name to it.project() } }
    }
    val contextCities = remember(indexed, hints, fromCities) {
        (hints.dropLast(1) + fromCities).filterNotNull().distinct().mapNotNull { CityAtlas.center(it)?.project() }.distinct()
    }
    val center = contextCities.firstOrNull() ?: CityAtlas.center(hints.lastOrNull())?.project()
    val canAdd = b.trip.id != "preview" && b.days.isNotEmpty() && list.all { it.tripId == b.trip.id }
    var pick by remember(b.trip.id, scope, canAdd) { mutableStateOf<MapXY?>(null) }
    var choose by remember(b.trip.id, scope) { mutableStateOf(false) }
    var insert by remember(b.trip.id, scope, canAdd) { mutableStateOf(false) }
    val detail = scope.startsWith("poi/")
    val overview = scope == "all"
    val embedded = scope == "map" || scope.startsWith("draft") || scope.startsWith("dense")
    val daily = !embedded && !detail && !overview
    val active = if (overview || scope.startsWith("draft")) -1 else list.indexOfFirst { it.id == focus }
    val notice = remember(missing,providerOnly,active,boarding) {
        mapNotice(missing,providerOnly,active,boarding.getOrNull(active) != null)
    }
    var explainCrs by remember(scope,focus,list) { mutableStateOf(false) }
    // A list or editor selection never creates a map camera handover.
    val inbound = remember(b.trip.id, scope) {
        memory.mapTap?.takeIf { it.connects(b.trip.id, scope, focus) }
    }
    var following by remember(inbound) { mutableStateOf(inbound != null) }
    var departureId by remember(b.trip.id, scope) { mutableStateOf(inbound?.takeIf { it.departure }?.item) }
    val departure = departureId != null && departureId == focus && boarding.getOrNull(active) != null
    val selected = if (departure) boarding.getOrNull(active) else stops.getOrNull(active) ?: boarding.getOrNull(active)
    // A list selection frames this attraction. The rest of a multi-city
    // day must not set its scale or choose a fallback layer in another city.
    // A direct pin tap and a panned camera retain their own viewport below.
    val detailPoint = selected.takeIf { detail }
    val bounds = remember(all, contextCities, lookup.complete, detailPoint) {
        if (detailPoint != null) listOf(detailPoint) else mapBounds(all, contextCities, lookup.complete)
    }
    val anchorPoint = remember(bounds,center) { contextAnchor(bounds,center) }
    val lacksLocalStreets = if (anchorPoint == null) false else key(anchorPoint) {
        // Use the actual area index. An overseas city centre must not be
        // mistaken for a street or a confirmed itinerary point.
        val known = if (detailPoint == null) hints.lastOrNull() else hints.getOrNull(active)
        val outside by produceState(known != null && !CityAtlas.chinaTime(known)) {
            value = !hasRegionalTile(vm.context.assets, anchorPoint)
        }
        outside
    }
    val ordinals = remember(list) { list.stationNumbers() }
    val dayPins = remember(list, stops, boarding, ordinals, lookup.areas) {
        stationPins(list, stops, boarding, ordinals, lookup.areas)
    }
    val hiddenNames = remember(dayPins) { dayPins.map { it.name }.toSet() }
    val dayIndex = remember(b.days) { b.days.associate { it.id to it.dayIndex } }
    var ask by remember { mutableStateOf(false) }
    // A previous detail may have been freely panned. A new list selection
    // starts with its own station, while the day retains its manual camera.
    var pan by if (detail) remember(scope) { mutableStateOf(false) }
        else rememberSaveable(scope) { mutableStateOf(false) }
    var x by rememberSaveable(scope) { mutableDoubleStateOf(.5) }
    var y by rememberSaveable(scope) { mutableDoubleStateOf(.5) }
    var level by rememberSaveable(scope) { mutableFloatStateOf(14f) }
    var nearby by rememberSaveable(scope) { mutableStateOf(false) }
    var gazetteerView by rememberSaveable(scope) { mutableStateOf(false) }
    var group by remember(scope, list) { mutableStateOf(emptyList<StationPin>()) }
    var groupView by remember(scope) { mutableStateOf<MapViewport?>(null) }
    var lastTarget by remember(scope) { mutableStateOf(focus to departure) }
    var midpoint by remember { mutableStateOf<MapXY?>(null) }
    var animation by remember { mutableStateOf<Job?>(null) }
    val animator = rememberCoroutineScope()
    var nearbySelection by remember { mutableStateOf<NearbyPlace?>(null) }
    fun openStation(pin: StationPin, source: MapViewport?) {
        if (source != null && daily && pin.item.dayId == scope) {
            memory.mapTap = StationTap(b.trip.id, scope, pin.item.id, pin.point, pin.departure, source)
        } else if (source != null && detail) {
            // A departure and its arrival share one ticket id. Keep the
            // actual tapped end, even when the other one is in another city.
            animation?.cancel()
            following = false
            x = source.camera.x
            y = source.camera.y
            level = source.camera.zoom
            pan = true
            departureId = pin.item.id.takeIf { pin.departure }
        }
        select(pin.item)
    }
    val sheets = remember(keys, lookup) { keys.mapNotNull(CityAtlas::sheet) }
    val dark = C.surface.luminance() < .45f
    var streetReady by remember(allow,dark) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(if (dark) Color(0xff1b2937) else Color(0xfff6f6f6))) {
        val density = LocalDensity.current.density
        val width = maxWidth.value
        val fullHeight = maxHeight.value
        val visible = if (embedded) fullHeight else min(fullHeight, height.toFloat())
        val screen = (layoutHeight ?: (LocalWindowInfo.current.containerSize.height / density)).coerceAtLeast(fullHeight)
        if (!detail && !overview && !embedded && visible < 145f && lookup.complete && all.isNotEmpty()) {
            LaunchedEffect(width, screen, density, all, hiddenNames, dark, sheets) {
                // Skip transient lists while a scroll changes the active day.
                delay(220)
                val preview = detailPreview(all, width, screen) ?: return@LaunchedEffect
                val city = if (preview.camera.zoom < 11.7f) null else sheets.firstOrNull {
                    val (u, v) = it.center.project()
                    abs(worldDelta(u - preview.camera.x)) + preview.width / (2 * preview.scale) < .19 / 360 &&
                        abs(v - preview.camera.y) + preview.height / (2 * preview.scale) < .16 / 360
                }
                val style = if (preview.camera.zoom < 6.6f) MapStyle(null,density,dark,0,0,preview=true,physical=true)
                    else MapStyle(city?.center, density, dark, all.hashCode(), hiddenNames.hashCode(), preview = true)
                if (!memory.maps.containsPreview(style, preview)) {
                    val result = withContext(mapRasterDispatcher) {
                        if (style.physical) prepareEarthPreview(vm.context, preview, style)
                        else if (city != null) prepareCityPreview(preview, city, style, all, hiddenNames)
                        else prepareRegionPreview(vm.context, preview, style, all, hiddenNames)
                    }
                    result?.let { memory.maps.put(it) }
                }
            }
        }
        val overlap = max(0f, fullHeight - visible)
        val fontScale = LocalDensity.current.fontScale
        val header = with(LocalDensity.current) {
            WindowInsets.statusBars.getTop(this).toDp().value.coerceAtLeast(40f)
        } + if (screen < 510f) 42f else 64f
        val projection = if (daily) remember(width, screen, fontScale, header, bounds, center, all) {
            dayProjection(bounds, center, all, width, screen, fontScale, header)
        } else null
        val compact = projection != null && !pan && visible <= header + .5f
        val window = if (projection != null) {
            val middle = projection.middle
            val target = if (compact) projection.compactAnchor else max(middle, visible)
            val anchor = remember(screen, width, middle) { Animatable(target) }
            // A stationary finger or a dropped frame can leave the drawer
            // at an intermediate height longer than the animation delay.
            // Only the actual resting edge may move the geographic centre.
            LaunchedEffect(anchor, target.takeIf { drawerSettled }) {
                if (drawerSettled && abs(anchor.value - target) > .1f) {
                    delay(105)
                    anchor.animateTo(target, tween(245, easing = LinearEasing))
                }
            }
            dayViewport(fullHeight, middle, anchor.value, fontScale)
        } else itineraryViewport(width, fullHeight, visible, screen, detail, embedded, fontScale)
        val (top, bottom, fitHeight) = window
        val fitLimit = when {
            detail && selected == null -> 13.5f
            detail && !departure && active in lookup.areas -> 14.25f
            else -> 15f
        }
        val normalFit = projection?.at(window) ?: remember(bounds, center, width, fitHeight, top, bottom, overview, fitLimit) {
            fitCamera(bounds, center, width.toDouble(), fitHeight, top, bottom,
                maxZoom = fitLimit,
                fraction = if (overview) .69 else .58)
        }
        // The double-tap detector stays alive while the drawer moves. Read
        // its current offset instead of centring in the first, collapsed frame.
        val verticalOffset by rememberUpdatedState(bottom - top)
        fun centered(p: MapXY, zoom: Float) = MapCamera(p.first,
            (p.second + verticalOffset / (2 * mapScale(zoom))).coerceIn(0.0, 1.0), zoom)
        val contextLevel = contextZoom(width, fitHeight - top - bottom)
        var wider by remember(scope, anchorPoint, normalFit.zoom, width, dark) { mutableStateOf<Float?>(null) }
        val geographic = anchorPoint?.let { point ->
            if (lacksLocalStreets) centered(point, contextLevel)
            else wider?.let { centered(point, it) }
        }
        val street = if (detail && selected != null) centered(selected, normalFit.zoom) else normalFit
        val fit = layerCameras(normalFit,geographic,null,allow,streetReady).display
        val initial = if (detail && selected != null) centered(selected, fit.zoom) else fit
        val link = inbound?.takeIf {
            following && it.item == focus && it.point == selected && abs(it.view.width - width) < 1
        }
        val windowCentre = (fullHeight + top - bottom) / 2
        val targetY = if (detail) windowCentre else daySelectionY(windowCentre, screen, fontScale)
        val entry = remember(link) { link?.sweep(fullHeight,targetY) }
        val directed = if (link != null) {
            val progress = remember(link) { Animatable(0f) }
            LaunchedEffect(progress) {
                pan = false
                progress.animateTo(1f, tween(MAP_TAP_MILLIS, easing = LinearEasing))
            }
            link.camera(fullHeight, targetY, progress.value)
        } else if (pan) MapCamera(x, y, level) else null
        val layers = layerCameras(street,geographic,directed,allow,streetReady)
        val camera = layers.display
        val view = MapViewport(camera, width, fullHeight, visible)
        val sweep = entry?.takeIf { drawerSettled && it.encloses(view) }
        val current by rememberUpdatedState(view)
        val visibleCenter = view.at(width / 2, windowCentre.toFloat())
        SideEffect {
            midpoint = visibleCenter
            if (detail) {
                memory.mapTap = if (inbound != null && selected != null && focus != null)
                    StationTap(b.trip.id, inbound.day, focus, selected, departure, view, returning = true)
                else null
            } else if (memory.mapTap?.returning == true) memory.mapTap = null
        }
        fun position(p: MapCamera) {
            following = false
            x = p.x; y = p.y; level = p.zoom; pan = true
        }
        fun fly(p: MapCamera, reset: Boolean = false) {
            animation?.cancel()
            val original = current.camera
            animation = animator.launch {
                Animatable(0f).animateTo(1f, tween(MAP_TAP_MILLIS)) {
                    position(MapCamera((original.x + worldDelta(p.x - original.x) * value).mod(1.0),
                        original.y + (p.y - original.y) * value, original.zoom + (p.zoom - original.zoom) * value))
                }
                if (reset) {
                    gazetteerView = false
                    pan = false
                }
            }
        }
        LaunchedEffect(selected, active, scope, departure) {
            val target = focus to departure
            if (selected != null && lastTarget != target) {
                lastTarget = target
                if (pan && (detail || view.x(selected) !in 20f..width - 20 || view.y(selected) !in 44f..visible - 38)) {
                    fly(centered(selected, level))
                }
            }
        }
        val mapZoom = camera.zoom
        val pixelScale = view.scale * density
        val w = width * density
        val h = fullHeight * density
        if (choose) MapAreaPicker(indexed, { choose = false }) { area ->
            choose = false
            gazetteerView = area.gazetteer
            val place = area.point.project()
            if ((!allow || !streetReady) && area.id.startsWith("world/")) animator.launch {
                fly(centered(place, if (hasRegionalTile(vm.context.assets, place)) area.zoom else contextLevel))
            } else fly(centered(place, area.zoom))
        }
        if (mapZoom < 10f) EarthLayer(view, density, dark, memory.maps, sweep)
        // Detailed local sheets have finer paths in the city core. Use the
        // nationwide tiles outside them and for intercity trips, including pans
        // to cities that are not among this itinerary's destinations.
        val local = if (mapZoom < 11.7f) null else cityCenters.mapNotNull { (name, point) ->
            val dx = abs(worldDelta(point.first - camera.x))
            val dy = abs(point.second - camera.y)
            if (dx + width / (2 * view.scale) > .19 / 360 ||
                dy + fullHeight / (2 * view.scale) > .16 / 360) null else name to hypot(dx, dy)
        }.minByOrNull { it.second }?.first
        val detailed = local?.let { city ->
            val sheet by key(city) {
                produceState(CityAtlas.sheet(city), city) {
                    if (value == null) value = loadForRoute(vm.context, listOf(city)).firstOrNull()
                }
            }
            sheet
        }
        val stage = if (detailed == null) regionalStage(view, dark, all, hiddenNames, memory.maps, sweep) else null
        val regionalShown = stage == RegionalStage.DRAWN
        val waitingForMap = stage == RegionalStage.LOADING && mapZoom >= 10f &&
            !(layers.aligned && streetReady) && directed == null
        if (stage == RegionalStage.EMPTY && local == null && anchorPoint != null && !lacksLocalStreets &&
            directed == null && drawerSettled && lookup.complete && !(layers.aligned && streetReady) &&
            visible >= (if (embedded) 95f else 145f) && mapZoom >= 10f) {
            LaunchedEffect(camera) { wider = widerMapLevel(mapZoom, contextLevel) }
        }
        if (!regionalShown && mapZoom >= 4.5f && mapZoom < 11.5f) {
            for (region in oldRegions.filter { it.visible(view) }) key(region.file) {
                val file = region.file
                val paths by produceState(regional[file], file) {
                    if (value == null) value = withContext(Dispatchers.IO) {
                        try { province(vm.context, file) } catch (_: java.io.IOException) { null }
                    }
                }
                paths?.let { ProvinceLayer(it, w, h, density, camera.x, camera.y, pixelScale) }
            }
        }
        val localShown = detailed?.let {
            cityLayer(it, w, h, density, camera.x, camera.y, pixelScale, all, hiddenNames,
                memory.maps, visible * density, sweep)
        } == true
        val compactPoint = projection?.compactPoint?.takeIf { compact && pick == null && directed == null }
        if (!regionalShown && !localShown)
            RegionLabels(view, hints, dark, all, header.takeIf { compactPoint != null })
        layers.request?.let { requested ->
            key(dark) {
                StreetLayer(mapPoint(requested.x,requested.y),requested.zoom,dark,layers.aligned) {
                    streetReady = it
                }
            }
        }
        Box(Modifier.fillMaxSize().pointerInput(b.trip.id, scope, canAdd, pick != null, density) {
            detectTapGestures(onLongPress = {
                if (canAdd && current.visible > 145) pick = current.at(it.x / density, it.y / density)
            }, onDoubleTap = { loc ->
                val v = current
                val p = v.at(loc.x / density, loc.y / density)
                fly(centered(p, min(MAX_MAP_ZOOM, v.camera.zoom + 1.5f)))
            }, onTap = { if (pick != null) pick = current.at(it.x / density, it.y / density) })
        }.pointerInput(b.trip.id, scope, canAdd, pick != null, density) {
            detectTransformGestures { anchor, delta, f, _ ->
                animation?.cancel()
                val v = current
                val cam = if (pan) MapCamera(x, y, level) else v.camera
                val marker = pick
                if (marker != null && f == 1f) {
                    pick = (marker.first + delta.x / density / cam.scale()).mod(1.0) to
                        (marker.second + delta.y / density / cam.scale()).coerceIn(0.0, 1.0)
                } else position(cam.move(delta.x / density.toDouble(), delta.y / density.toDouble(),
                    anchor.x / density.toDouble() - v.width / 2,
                    anchor.y / density.toDouble() - v.height / 2, f))
            }
        }) {
            if (nearby && !detail && pick == null) Neighbourhood(vm.context, view, visibleCenter, sheets, stops, dark) { nearbySelection = it }
            MapRoutes(view, lines, roads, dayIndex, overview, stops, boarding, list)
            if (compactPoint != null) {
                dayPins.firstOrNull { it.point == compactPoint }?.let {
                    CompactStation(view, it, dayIndex[it.item.dayId] ?: 1, dark, header)
                }
            } else if (pick == null && visible > if (embedded || detail) 95f else 117f) {
                if (overview) OverviewPins(view, list, b.days, stops, lines, routeFrame.evidence, lookup.areas, boarding, select)
                else DayPins(view, dayPins, dayIndex, list.getOrNull(active)?.id, dark, departure) { selectedGroup, expand ->
                    when {
                        selectedGroup.size == 1 -> openStation(selectedGroup.first(), current)
                        expand -> {
                            val targets = selectedGroup.map { it.point }
                            val target = fitCamera(targets, center, width.toDouble(), fullHeight.toDouble(),
                                top, bottom, maxZoom = MAX_MAP_ZOOM, fraction = .42)
                            fly(target)
                        }
                        else -> {
                            groupView = current
                            group = selectedGroup
                        }
                    }
                }
            }
        }
        val controls = visible > 145f && width > 202f
        pick?.let { point ->
            val pos = view.projected(point)
            Icon(Icons.Rounded.Place, "落点", Modifier.offset((pos.x - 20).dp, (pos.y - 39).dp)
                .size(40.dp), Color(0xffd93953))
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = (overlap + 15).dp)
                .background(C.surface, CircleShape)) {
                Action("取消") { pick = null }
                Action("插入行程", filled = true) { insert = true }
            }
        }
        val baseCredit = if (layers.aligned && streetReady) "OpenFreeMap · © OpenMapTiles · © OpenStreetMap"
            else "© OpenStreetMap"
        val attribution = if (mapZoom < 10f || gazetteerView) "$baseCredit · © GeoNames" else baseCredit
        val firstExpiry = remember(lines) { lines.mapNotNull { it.receipt?.proof?.validUntil }.minOrNull() }
        val staleRoutes = firstExpiry?.let { rememberReceiptExpired(it) } == true
        val lineKey = remember(lines, roads, staleRoutes) {
            when {
                lines.isEmpty() -> ""
                roads.isEmpty() -> "虚线站序"
                lines.any { it.road !in roads } -> "实线路网 · 虚线站序"
                lines.any { it.receipt?.proof?.partial==true } -> "部分路段无轨迹"
                else -> "路网"
            } + if (staleRoutes) " · 含已过期路线" else ""
        }
        if (!controls && visible >= 55f || pick != null) {
            val legend = when {
                waitingForMap && embedded -> "正在绘制地图"
                lineKey.isNotEmpty() -> lineKey
                !lookup.complete && missing.isNotEmpty() -> locationProgress(wanted.size, wanted.size - missing.size)
                all.isEmpty() && wanted.isNotEmpty() -> notice?.message.orEmpty()
                else -> ""
            }
            Text(if (legend.isBlank()) attribution else "$legend · $attribution",
                Modifier.align(Alignment.BottomCenter).padding(bottom = (overlap + 1).dp)
                    .background(C.surface.copy(.60f), RoundedCornerShape(3.dp))
                    .clickable(onClickLabel = "地图署名与图层") { ask = true },
                color = Sub, fontSize = 8.sp, lineHeight = 10.sp, maxLines = 2)
        }
        if (controls && pick == null) {
            val contextView = camera == geographic && directed == null
            val offerStreet = !waitingForMap && !allow && !regionalShown && !localShown && lookup.complete &&
                (mapZoom >= 10.4f || contextView)
            val restoreArea = lookup.complete && needsAreaOverview(view, all, pan,
                regionalShown || localShown || layers.aligned && streetReady, oldRegions)
            val needArea = all.isEmpty() && lookup.complete && center == null && !pan
            if (needArea) {
                Box(Modifier.align(Alignment.Center).padding(bottom = overlap.dp).background(C.surface, Curve)) {
                    Action("选择地图区域", Icons.Rounded.Public) { choose = true }
                }
            }
            val count = when {
                waitingForMap && embedded -> "正在绘制地图"
                !lookup.complete && wanted.isNotEmpty() && missing.isNotEmpty() ->
                    locationProgress(wanted.size, wanted.size - missing.size)
                contextView && wanted.isEmpty() -> if (allow) "城市范围 · 离线概览" else "城市范围"
                lookup.areas.isNotEmpty() && wanted.size - missing.size == lookup.areas.size ->
                    "${lookup.areas.size} 个片区"
                lookup.areas.isNotEmpty() -> "${wanted.size - missing.size - lookup.areas.size}站 · ${lookup.areas.size}片区"
                // AMap-only positions are valid for provider navigation but
                // cannot appear on this map. Keep the total visible even
                // when there are also unresolved or unsupported coordinates.
                providerOnly.isNotEmpty() -> "图上 ${wanted.size - missing.size}/${wanted.size} 站 · 高德 ${providerOnly.size}站"
                wanted.isNotEmpty() && missing.isNotEmpty() -> "${wanted.size - missing.size}/${wanted.size} 站"
                else -> ""
            }
            val caption = listOf(count, lineKey).filter { it.isNotBlank() }.joinToString(" · ")
            MapFooter(width, detail, attribution, caption, { ask = true },
                Modifier.align(Alignment.BottomCenter).padding(bottom = overlap.dp), extras = {
                    if (!needArea && (offerStreet || restoreArea)) {
                        // Avoid covering a known pin when there is no bundled street data.
                        var settled by remember(camera) { mutableStateOf(false) }
                        if (!contextView) LaunchedEffect(camera) { delay(850); settled = true }
                        val chip = if (offerStreet && restoreArea) Modifier.widthIn(max = (width / 2 - 24).dp) else Modifier
                        if (settled && restoreArea) Text("缩小看区域", Modifier.align(Alignment.BottomStart)
                            .padding(start = 20.dp).then(chip)
                            .clip(CircleShape).background(C.surface.copy(.92f)).clickable {
                                fly(centered(visibleCenter, contextLevel))
                            }.padding(horizontal = 9.dp, vertical = 5.dp), color = Sub, fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (offerStreet && (settled || contextView)) Text("查看在线街道", Modifier.align(Alignment.BottomEnd)
                            .padding(end = 20.dp).then(chip)
                            .clip(CircleShape).background(C.surface.copy(.92f)).clickable { ask = true }
                            .padding(horizontal = 9.dp, vertical = 5.dp), color = Sub, fontSize = 11.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }, notice = {
                    if (lookup.complete && notice != null && (active in missing || !detail) && width > 208f) {
                        val (first,message) = notice
                        Text(message, color = if (dark) Color.White else Color(0xff545a62),
                            modifier = Modifier.padding(bottom = 2.dp)
                                .clip(CircleShape).background(C.surface.copy(.88f))
                                .clickable(onClickLabel = list[first].title + " · " + message) {
                                    if (detail && first in providerOnly) explainCrs = true else select(list[first])
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp), fontSize = 11.sp, lineHeight = 13.sp, maxLines = 1)
                    }
                }) { compactSwitch ->
                MapControls(nearby, {
                    nearby = !nearby
                    if (nearby && mapZoom < 13f) {
                        val target = if (pan) visibleCenter else selected ?: stops.filterNotNull().minByOrNull {
                            hypot(view.x(it) - width / 2, view.y(it) - visible / 2)
                        } ?: center ?: visibleCenter
                        fly(centered(target, 14.5f))
                    }
                }, {
                    val target = selected ?: if (pan) center else null
                    if (target == null) fly(initial, true) else fly(centered(target, camera.zoom))
                }, { fly(fit, !detail) }, detail, !detail && !pan && link == null, compactSwitch)
            }
        }
    }
    if (explainCrs) TravelChoice(onDismissRequest = { explainCrs = false },
        title = { Head("已保存高德坐标") },
        text = { Caption("此站使用 GCJ-02 坐标，行程地图使用 WGS84。为避免偏移，地图未标出此站。若已安装高德地图，可以在地点详情中选择它导航。") },
        confirmButton = { Action("知道了") { explainCrs = false } })
    nearbySelection?.let { place ->
        TravelChoice(onDismissRequest = { nearbySelection = null }, title = { Head(place.name) },
            text = { Caption(place.note) }, confirmButton = {
                Action("回到地图") { nearbySelection = null }
            }, dismissButton = {
                if (canAdd) Action("选为落点") { pick = place.point.project(); nearbySelection = null }
            })
    }
    if(insert && pick!=null) {
        val geo=mapPoint(pick!!.first,pick!!.second)
        var d by remember{mutableStateOf(b.day(vm.dayId) ?: b.days.first())}
        var before by remember(d){mutableStateOf<ItemEntity?>(null)}
        var title by remember{mutableStateOf("")}
        val placement = remember(b, d.id, before?.id) {
            try { Result.success(b.mapInsertion(d.id, before?.id)) }
            catch (e: IllegalArgumentException) { Result.failure(e) }
        }
        val nearby by produceState<List<Pair<Site, Double>>>(emptyList(), geo, sheets) {
            value = withContext(Dispatchers.Default) {
                val local = PlaceAreas.nearby(vm.context, geo, 450.0, 24)
                (local + sheets.flatMap { it.labels }).map { it to it.point.metres(geo) }
                    .filter { it.second < 450 }.sortedBy { it.second }.distinctBy { it.first.name }.take(3)
            }
        }
        TravelChoice(onDismissRequest={insert=false},title={Column {
            Head("把落点加入行程")
            placement.exceptionOrNull()?.message?.let { Caption(it, C.error) }
        }},text={Column{
            Caption("拖动地图上的红针可纠偏。附近地点仅供参考。")
            Field(title,"地点名称"){title=it}
            nearby.forEach{(site,m)->Menu(site.name,"约 ${m.roundToInt()} 米"){title=site.name}}
            Strip{b.days.forEach{day->DayTab("D${day.dayIndex}",day==d){d=day}}}
            Menu(if(before==null)"✓  放在最后" else "放在最后"){before=null}
            b.on(d.id).forEach{next->Menu((if(next==before)"✓  " else "")+"在「${next.title}」之前"){before=next}}
        }},confirmButton={Action("预览",filled=true,enabled=placement.isSuccess){
            val chosen = placement.getOrNull() ?: return@Action
            vm.change(b, chosen.ops(title, geo), true)
            insert=false;pick=null
        }},dismissButton={Action("继续纠偏"){insert=false}})
    }
    if(group.isNotEmpty())TravelChoice(onDismissRequest={group=emptyList()},title={Head("选择地点")},text={Column(Modifier){
        group.forEach { pin ->
            val stop = list.firstOrNull { it.id == pin.item.id } ?: return@forEach
            val day = b.day(stop.dayId)
            val ordinal = pin.number?.toString() ?: if (pin.departure) "出发" else stop.stationView(null).category
            val detail = listOfNotNull(day?.let { "D${it.dayIndex}" }, stop.startLocalTime,
                if (pin.departure) stop.boarding else stop.mapCity()).joinToString("  ·  ")
            Menu("$ordinal  " + if (pin.departure) pin.name else stop.title, detail) { openStation(pin, groupView); group = emptyList() }
        }
    }},confirmButton={Action("返回"){group=emptyList()}})
    if (ask || showLayers){
        fun closeLayers(){ask=false;onLayersClosed()}
        fun source(url: String) {
            runCatching { vm.context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { vm.report("无法打开地图来源") }
        }
        var tiles by remember{mutableStateOf(allow)}
        var sites by remember{mutableStateOf(research)}
        var routes by remember { mutableStateOf(vm.context.autoRoutesEnabled()) }
        TravelChoice(onDismissRequest={closeLayers()},title={Head("地图与资料")},text={Column(Modifier){
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("在线街道",16)};TravelSwitch(tiles,{tiles=it},"在线街道")
            }
            Caption("向 OpenFreeMap 请求地图样式、字形和当前视窗中的瓦片。服务方可以据此推知显示区域。")
            Gap()
            Row(verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f)){Head("公开旅行资料",16)};TravelSwitch(sites,{sites=it},"公开旅行资料")
            }
            Caption("向维基百科、维基数据与共享资源查询公开景点名称和城市。Open-Meteo 接收城市中心坐标。关闭后保留已下载内容。")
            Gap()
            Row(verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Head("自动查公开景点间的路网",16) }
                TravelSwitch(routes,{routes=it},"自动查公开景点间的路网")
            }
            Caption("查看行程时，以及允许查询公开旅行资料的 AI 规划中，向 routing.openstreetmap.de 发送相邻公共景点的坐标和方式。服务器会留存请求日志。手动落点、自选入口、私人地址和导入记录不自动发送。")
            Gap()
            Action("选择地图区域",Icons.Rounded.Public){closeLayers();choose=true}
            Caption("© OpenStreetMap contributors · OpenMapTiles · OpenFreeMap · GeoNames CC BY 4.0 · Natural Earth")
            Caption("离线底图使用简化的道路与地物，部分地区资料较少。本机路线来自 OSRM 或离线步道，不含实时封路信息。")
            val providers=remember(lines){lines.mapNotNull{it.receipt?.line?.source}.distinct()}
            if(providers.isNotEmpty()){
                Gap(8)
                Head("行程路线",16)
                Caption("交通资料来自"+providers.joinToString("、")+"。点两站间的交通信息可核对起终点、出入口和换乘。")
                Caption("实线只画有轨迹的路段，虚线表示行程顺序。上车与下车位置分别标示，集合点以实际出入口为准。")
                val expiry=remember(lines){lines.mapNotNull{it.receipt?.proof?.validUntil}.minOrNull()}
                if(expiry!=null && rememberReceiptExpired(expiry))Caption("部分路线已过期，请在出发前重新核对。",journeyBlue)
            }
            Action("报告地图错误"){source("https://www.openstreetmap.org/fixthemap")}
            if(canAdd && height > 145) Action("地图选点",Icons.Rounded.AddLocationAlt){closeLayers();pick=midpoint ?: center}
            else if (canAdd) Caption("向下拉开地图后可长按选点。")
            Action("地图署名与许可"){source("https://www.openstreetmap.org/copyright")}
            Strip {
                Action("OpenFreeMap") { source("https://openfreemap.org/") }
                Action("© OpenMapTiles") { source("https://openmaptiles.org/") }
                Action("OSRM") { source("https://routing.openstreetmap.de/about.html") }
                Action("GeoNames") { source("https://www.geonames.org/") }
                Action("Natural Earth") { source("https://www.naturalearthdata.com/") }
            }
        }},confirmButton={Action("保存",filled=true){
            pref.edit { putBoolean("tiles",tiles).putBoolean("research",sites).putBoolean("routes61",routes) }
            allow=tiles;research=sites;if(!sites)vm.researchQueue(emptyList());closeLayers()
        }},dismissButton={Action("取消"){closeLayers()}})
    }
}
