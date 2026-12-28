package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.cloudBoardingPoint
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.StopFace
import com.example.tripexecutor.domain.face
import com.example.tripexecutor.domain.StopLayout
import com.example.tripexecutor.domain.layout
import com.example.tripexecutor.domain.needsPin
import com.example.tripexecutor.domain.sameBuildingAs
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapNotNull

internal data class LegEvidence(
    val mode: String,
    val distanceMeters: Int,
    val durationMinutes: Int,
    val isNetworkRoute: Boolean,
    val checkedAt: Long = 0L,
    val source: String = "",
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    val stairs: Boolean = false,
    val slopes: Boolean = false,
)

/** An intercity ticket may store its departure city in the shared city field.
 * These are only hints for loading a local index, never station coordinates.
 * Metro station names can contain distant city names (e.g. a named road). */
internal fun ItemEntity.ticketCity(name: String?, fallback: String?): String? {
    if (name.isNullOrBlank()) return null
    return when (layout()) {
        StopLayout.RAIL -> CityAtlas.stationCities(name).singleOrNull() ?: CityAtlas.city(city) ?: fallback
        StopLayout.METRO -> CityAtlas.city(city) ?: fallback ?: CityAtlas.city(name)
        else -> CityAtlas.city(name) ?: fallback
    }
}

/** The incoming road to a ticket is to the departure, never to its drop-off. */
internal fun ItemEntity.boardingPoint(hint: String?, loaded: List<CitySheet> = emptyList()): GeoPoint? {
    val name = boarding?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    cloudBoardingPoint()?.let { return GeoPoint(it.latitude, it.longitude) }
    val kind = layout()
    if (kind == StopLayout.RAIL || kind == StopLayout.METRO) {
        return CityAtlas.namedPassengerStation(city?.ifBlank { null } ?: hint, name, loaded, metro = kind == StopLayout.METRO)
            ?.point?.takeIf { it.canPlot() }
    }
    val city = CityAtlas.city(name) ?: hint
    return (CityAtlas.resolve(city, name, loaded)?.point
        ?: landmarks.singleOrNull { it.city == city && it.name == name }?.point
        ?: islandSite(city, name))?.takeIf { it.canPlot() }
}

internal suspend fun loadForRoute(context: Context, cities: List<String?>): List<CitySheet> =
    withContext(Dispatchers.IO) {
        cities.filterNotNull().mapNotNull { CityAtlas.city(it) }.distinct().mapNotNull { city ->
            try {
                // A city raster can outlive its independent POI and street
                // name indexes. load refreshes those before returning a cached
                // raster. A sheet-only hit would silently lose some OSM ways.
                if (city in CityAtlas.options) CityAtlas.load(context, city)
                else {
                    Districts.load(context, city)
                    null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }

/** Saved WGS pins already have all their provenance on the row. Do not
 * block the details sheet behind an unrelated city raster or street index.
 * Ticket departures still require the boarding city, not the arrival pin. */
internal suspend fun legSheets(
    context:Context,from:ItemEntity,to:ItemEntity,start:String?,end:String?,ticketCity:String?,
):List<CitySheet>{
    val needStart=from.latitude==null && from.longitude==null
    val needEnd=if(to.boarding!=null)to.cloudBoardingPoint()==null
        else to.latitude==null && to.longitude==null
    if(!needStart && !needEnd)return emptyList()
    return loadForRoute(context,listOf(start.takeIf{needStart},end.takeIf{needEnd},
        if(needEnd)to.ticketCity(to.boarding,ticketCity) else null))
}

internal data class LegRevision(val start: Long, val end: Long)

/** Select the same cities as the actual endpoint lookup. Other stops and
 * media updates cannot invalidate these coordinates or cancel an open route. */
@Composable
internal fun rememberLegRevision(
    from: ItemEntity, to: ItemEntity, cityFrom: String?, cityTo: String?,
): LegRevision {
    val context = LocalContext.current.applicationContext
    val indexed by CityAtlas.indexed.collectAsState()
    return key(context, from, to, cityFrom, cityTo, indexed) {
        val start = remember { from.mapCity() ?: cityFrom }
        val end = remember { to.mapCity() ?: cityTo }
        val current = remember {
            LegRevision(PublicData.choiceRevision(context, from, start), PublicData.choiceRevision(context, to, end))
        }
        val changes = remember {
            combine(PublicData.choiceRevisionFor(context, from, start),
                PublicData.choiceRevisionFor(context, to, end)) { a, b -> LegRevision(a, b) }
        }
        changes.collectAsState(initial = current).value
    }
}

private fun RouteResult.summaryFor(road: RoadKey) = LegEvidence(road.mode, distanceMeters, durationMinutes,
    true, checkedAt, source, startOffset, endOffset, stairs, slopes)

/** Holding an evidence summary for a visible row costs no geometry. Eviction
 * from the shared point cache is not a revocation of the measured road. A
 * changed endpoint, mode or visit disposes this subscription and its value. */
internal fun Flow<Map<RoadKey, RouteResult>>.legSummaries(road: RoadKey): Flow<LegEvidence> =
    mapNotNull { routes -> routes[road]?.summaryFor(road) }.distinctUntilChanged()

private const val ROAD_DAY = 86_400_000L
internal fun String.isRemoteRoad() = this == "OSRM" || this == "云端 OSM"
private fun LegEvidence.available(now: Long) = isNetworkRoute &&
    (!source.isRemoteRoad() || now - checkedAt in 0L until ROAD_DAY)

internal data class RoadSnapshot(
    val geometry: Map<RoadKey, RouteResult>,
    val evidence: Map<RoadKey, LegEvidence>,
    val expiresAt: Long?,
)

/** Keep the small measurements for this itinerary even when the geometry of
 * an earlier day drops out of the shared point cache. Only available geometry
 * may draw a solid route. Switching gates, direction or mode changes the key. */
internal fun roadSnapshot(
    required: Set<RoadKey>, published: Map<RoadKey, RouteResult>,
    retained: Map<RoadKey, LegEvidence>, now: Long,
): RoadSnapshot {
    val geometry = LinkedHashMap<RoadKey, RouteResult>()
    val evidence = LinkedHashMap<RoadKey, LegEvidence>()
    var earliest: Long? = null
    for (road in required) {
        val result = published[road]
        val summary = result?.summaryFor(road) ?: retained[road] ?: continue
        if (!summary.available(now) || summary.mode != road.mode) continue
        if (result != null) geometry[road] = result
        evidence[road] = summary
        if (summary.source.isRemoteRoad()) earliest = minOf(earliest ?: Long.MAX_VALUE, summary.checkedAt + ROAD_DAY)
    }
    return RoadSnapshot(geometry, evidence, earliest)
}

@Composable
internal fun rememberMapRoads(
    vm: MainViewModel, lines: List<MapLine>, complete: Boolean, overview: Boolean,
): RoadSnapshot {
    val required = remember(lines) { lines.mapNotNullTo(linkedSetOf()) { it.road } }
    val all = vm.openAtlas.roads.collectAsState()
    val published by remember(required, all) {
        derivedStateOf(structuralEqualityPolicy()) {
            val routes = all.value
            required.mapNotNull { key -> routes[key]?.let { key to it } }.toMap()
        }
    }
    val measured = remember { mutableStateMapOf<RoadKey, LegEvidence>() }
    val retained = measured.toMap()
    var expiryCheck by remember { mutableLongStateOf(0L) }
    val frame = remember(required, published, retained, expiryCheck) {
        roadSnapshot(required, published, retained, System.currentTimeMillis())
    }
    LaunchedEffect(frame.expiresAt) {
        val expiry = frame.expiresAt ?: return@LaunchedEffect
        delay((expiry - System.currentTimeMillis()).coerceAtLeast(1L))
        expiryCheck++
    }
    if (overview) {
        // A manually requested route can arrive after the cache-only pass.
        LaunchedEffect(required, frame.evidence) {
            val now = System.currentTimeMillis()
            measured.filterNot { it.key in required && it.value.available(now) }.keys.forEach { measured.remove(it) }
            for ((key, value) in frame.evidence) if (measured[key] != value) measured[key] = value
        }
    }
    val examined = remember { mutableSetOf<RoadKey>() }
    LaunchedEffect(required, complete) {
        if (complete) {
            examined.retainAll(required)
            for (road in required) {
                ensureActive()
                if (road.receipt!=null || road in examined) continue
                // This pass cannot open a connection. Reading the result here
                // also covers publications skipped by a conflated StateFlow.
                val result = vm.openAtlas.suggest(road, publicPair = false, allowRemote = false)
                if (overview && result != null) measured[road] = result.summaryFor(road)
                examined.add(road)
            }
        }
    }
    return remember(frame,lines){
        val entries=lines.mapNotNull{it.receipt}
        if(entries.isEmpty())frame else RoadSnapshot(
            frame.geometry+entries.filter{it.line.points.size>=2}.associate{it.key to it.line},
            frame.evidence+entries.associate{it.key to it.evidence()},frame.expiresAt)
    }
}

private data class LegQuery(val road: RoadKey, val origin: String?, val destination: String?)

/** Resolve only public, associated access points or the traveller's saved
 * selection. This function does no network work. A region itself is never a
 * road endpoint. A ticket uses the arrival station and the next boarding pin. */
internal data class AccessRoad(val key:RoadKey,val start:RoadAccess?,val end:RoadAccess?) {
    val via get()=listOfNotNull(start?.let{"从"+it.name+"出发"},end?.let{"到"+it.name}).joinToString("，")
}

internal suspend fun accessRoad(
    ctx:Context,from:ItemEntity,to:ItemEntity,cityA:String?,cityB:String?,ticketCity:String?,
    sheets:List<CitySheet>,auto:Boolean=true
):AccessRoad? {
    val a=from.confirmedPoint(ctx,cityA,sheets) ?: return null
    val b=(if(to.boarding!=null)to.boardingPoint(ticketCity,sheets) else to.confirmedPoint(ctx,cityB,sheets))
        ?: return null
    val areaA=from.isAreaMarker(ctx,cityA,sheets)
    val areaB=to.boarding==null && to.isAreaMarker(ctx,cityB,sheets)
    // An explicit entrance also overrides a precise POI for this pair only.
    // Only area markers may acquire an automatic entrance.
    val start=chosenAccess(ctx,from,to,true,a,b,cityA,sheets,auto && areaA)
    val end=chosenAccess(ctx,from,to,false,b,a,cityB,sheets,auto && areaB)
    if ((areaA && start==null) || (areaB && end==null)) return null
    val road=roadKey(from,to,start?.point ?: a,end?.point ?: b) ?: return null
    return AccessRoad(road,start,end)
}

/** A per-trip selection may be a perfectly valid public gate, but the
 * traveller chose it privately. It can still use local evidence and the
 * explicit route dialog. Reject stale keys even if a choice was undone. */
internal fun ItemEntity.canShareRoadPoint(context: Context, hint: String?, version: Long): Boolean =
    eligibleForAutomaticRouting(hint) && PublicData.choice(context, this, hint) == null &&
        PublicData.choiceRevision(context, this, hint) == version

/** For this narrow case confirmedPoint can only have matched a city
 * embedded in the title, or a private choice retained from an earlier
 * index. Addresses can resolve a legacy point, so never shortcut them. */
internal fun ItemEntity.needsRoadHint(hint: String?): Boolean =
    hint.isNullOrBlank() && city.isNullOrBlank() && latitude == null && longitude == null &&
        boarding == null && dropoff == null && address == null && '→' !in title &&
        type != ItemType.TRANSIT && type != ItemType.TRANSPORT

internal fun ItemEntity.namesRoadCity(): Boolean {
    if (mapCity() != null) return true
    val cleaned = title.cleanPlace()
    return cleaned != title.trim() && CityAtlas.city(cleaned) != null
}

@Composable
private fun hasRoadHint(context: Context, item: ItemEntity, hint: String?, indexed: Boolean): Boolean {
    val found by key(context, item, hint, indexed) {
        produceState(false) {
            // Neither loading preferences nor deriving geography keys should
            // block a frame while scrolling over a long unlocated import.
            withContext(Dispatchers.Default) {
                if (item.namesRoadCity()) value = true
                else PublicData.choiceRevisionFor(context, item, hint).collect {
                    value = PublicData.choice(context, item, hint) != null
                }
            }
        }
    }
    return found
}

@Composable
internal fun rememberLeg(
    vm: MainViewModel,
    from: ItemEntity,
    to: ItemEntity,
    cityFrom: String?,
    cityTo: String?,
    book: Book? = null,
): LegEvidence? {
    if(from.sameBuildingAs(to))return null
    rememberMeasured(vm,from,to,book)?.let{return it.evidence()}
    if (from.tripId != to.tripId || from.dayId == null || from.dayId != to.dayId || from.id == to.id ||
        !from.needsPin() || !to.needsPin() || to.arrivalRoad() == null) return null
    val ctx = vm.context.applicationContext
    val indexed by CityAtlas.indexed.collectAsState()
    if (from.needsRoadHint(cityFrom) && !hasRoadHint(ctx, from, cityFrom, indexed)) return null
    if (to.needsRoadHint(cityTo) && !hasRoadHint(ctx, to, cityTo, indexed)) return null
    val rev = rememberLegRevision(from, to, cityFrom, cityTo)
    val accessVersion by ChosenAccess.changes.collectAsState()

    // New city aliases can change the resolved endpoints even if no
    // per-place revision changed. Dispose the earlier query immediately.
    val query by key(from, to, cityFrom, cityTo, rev, indexed,accessVersion) {
        produceState<LegQuery?>(null) {
            value = withContext(Dispatchers.Default) {
                val cityA = from.mapCity() ?: cityFrom
                val cityB = to.mapCity() ?: cityTo
                val sheets = legSheets(ctx,from,to,cityA,cityB,cityTo)
                val resolved=accessRoad(ctx,from,to,cityA,cityB,cityTo,sheets) ?: return@withContext null
                LegQuery(resolved.key, cityA, cityB)
            }
        }
    }
    val current = query ?: return null
    val road = current.road
    // Composition, scrolling and re-opening are always read-only. Network
    // work belongs to the planning operation or an explicit gap request.
    LaunchedEffect(road) {
        vm.openAtlas.suggest(road, publicPair = false, allowRemote = false)
    }
    // Manual requests, the AI and the map all publish into the same exact
    // endpoint/profile key. Unrelated route updates do not invalidate this row.
    val route by key(road) {
        remember { vm.openAtlas.roads.legSummaries(road) }.collectAsState(initial = null)
    }
    val result = route ?: return null
    if (!result.source.isRemoteRoad()) return result
    val live by key(road, result.checkedAt) {
        produceState(result.available(System.currentTimeMillis())) {
            if (value) {
                delay((result.checkedAt + ROAD_DAY - System.currentTimeMillis()).coerceAtLeast(1L))
                value = false
            }
        }
    }
    return result.takeIf { live }
}

/** A cloud itinerary may use a note, buffer or free period for a real
 * arrival station. Expose only the precisely bound connection. Ordinary
 * notes still have no route controls or automatic lookup. */
@Composable internal fun hasLegEntry(vm:MainViewModel,book:Book,from:ItemEntity,to:ItemEntity):Boolean {
    if(from.face()!=StopFace.NOTE && to.face()!=StopFace.NOTE || from.sameBuildingAs(to))return true
    if(to.travelEvidence?.contains("\"incomingReceipt\"")!=true)return false
    return remember(vm,book,from,to){derivedStateOf{vm.cloud.resources.segment(book,from,to)!=null}}.value
}

@Composable internal fun rememberReceiptMode(vm:MainViewModel,book:Book,from:ItemEntity,to:ItemEntity):String? {
    if(to.arrival().isNotBlank() || to.travelEvidence?.contains("\"incomingReceipt\"")!=true)return null
    return remember(vm,book,from,to){derivedStateOf{vm.cloud.resources.segment(book,from,to)?.view?.link?.mode}}.value
}

@Composable
internal fun rememberMeasured(vm:MainViewModel,from:ItemEntity,to:ItemEntity,book:Book?=null):CloudApproach? {
    if(to.travelEvidence?.contains("\"incomingReceipt\"")!=true)return null
    return remember(vm,from,to,book){derivedStateOf{vm.cloud.resources.measured(from,to,book)}}.value
}
