package com.example.tripexecutor.provider

import android.content.Context
import android.net.ConnectivityManager
import com.example.tripexecutor.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import java.net.URI
import java.time.LocalDate
import org.jsoup.Jsoup

@Serializable data class OpenEvidence(
    val entity:String,val lat:Double,val lon:Double,val checked:Long,
    val image:String?=null,val artist:String="",val license:String="",val terms:String="",val page:String="",val reference:String="",
    val source:String="",val name:String="",val area:String="",val role:PlaceRole=PlaceRole.SUBJECT,
    val placeId:String=entity,val version:Int=PLACE_VERSION,val datum:String="WGS84",
    val original:String="",val city:String="",val aliases:List<String> = emptyList(),val kind:String=""
)
@Serializable private data class PlaceCache(
    val diagnostics:PlaceDiagnostics,val evidence:OpenEvidence?=null,
    val media:List<OpenPhoto> = emptyList(),val target:Int=0,val consecutiveMisses:Int=0,
    val spellings:List<String> = emptyList()
)

data class ForecastResult(
    val text:String,val cached:Boolean,val recorded:Long=System.currentTimeMillis(),
    val date:LocalDate?=null,val city:String?=null,val rainProbability:Int?=null,
    val lowCelsius:Double?=null,val highCelsius:Double?=null,val zoneId:String?=null
)

@Serializable internal data class DailyForecast(val low:Double,val high:Double,val rain:Int,val zoneId:String) {
    fun valid(zone:String)=zone==zoneId && low.isFinite() && high.isFinite() && low<=high && rain in 0..100
    fun result(city:String,date:LocalDate,checked:Long,cached:Boolean):ForecastResult {
        val stamp=java.time.Instant.ofEpochMilli(checked).atZone(java.time.ZoneId.of(zoneId))
            .toLocalTime().withSecond(0).withNano(0)
        val text="$date · $city  $low–$high °C  降水概率最高 $rain% · 当地时间 $stamp（$zoneId）更新"
        return ForecastResult(text,cached,checked,date,city,rain,low,high,zoneId)
    }
}

internal fun freshForecast(now:Long,recorded:Long,refresh:Boolean):Boolean =
    !refresh && recorded>0 && recorded<=now && now-recorded in 0 until 3_600_000L

internal fun forecastRows(raw:JsonObject,zone:String):Map<LocalDate,DailyForecast> {
    val units=raw["daily_units"] as? JsonObject
    if ("daily_units" in raw && units==null) return emptyMap()
    fun unit(field:String)=(units?.get(field) as? JsonPrimitive)?.contentOrNull
    if (units!=null && (unit("temperature_2m_min")!="°C" || unit("temperature_2m_max")!="°C" ||
        unit("precipitation_probability_max")!="%")) return emptyMap()
    val day=raw["daily"] as? JsonObject ?: return emptyMap()
    val dates=day["time"] as? JsonArray ?: return emptyMap()
    fun number(key:String,i:Int):Double? =
        ((day[key] as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
    val result=linkedMapOf<LocalDate,DailyForecast>()
    for ((i,entry) in dates.withIndex()) {
        val value=(entry as? JsonPrimitive)?.contentOrNull ?: continue
        val date=runCatching { LocalDate.parse(value) }.getOrNull() ?: continue
        val low=number("temperature_2m_min",i) ?: continue
        val high=number("temperature_2m_max",i) ?: continue
        val rain=number("precipitation_probability_max",i) ?: continue
        if (low>high || rain !in 0.0..100.0) continue
        result[date]=DailyForecast(low,high,kotlin.math.round(rain).toInt(),zone)
    }
    return result
}
private val privatePlaces = Regex("""附近|居住|宾馆|酒店|餐厅|民宿|学校|工作室|亲戚|车站$|小吃|单位|医院|住户|亲属|号码|寄存|表哥|表姐|姨妈|奶奶|爷爷|外婆|外公|男友|女友|亲友|同学|配送|包裹|家门口|小区|公寓|住址|我家|家里|父母|号楼|栋|门牌""")
internal fun isPublicPlace(city:String,name:String):Boolean =
    city.length in 2..60 && !PlaceAreas.blocked(city) && publicName(city) && publicName(name) &&
        name.placeKey().usablePlace() && name.placeKey()!=city.placeKey() &&
        !privatePlaces.containsMatchIn(name.placeKey()) && !privatePlaces.containsMatchIn(city.placeKey())

/** Only an eligible public title and city leave the client; no address, notes,
 * alias hints, private coordinates, imported content, tickets or identifiers. */
fun ItemEntity.lookupKey(hint:String?):String? {
    val town=(city?.ifBlank{null} ?: hint)?.trim()?.removeSuffix("市") ?: return null
    val source=sourceType?.substringBefore("｜")?.trim()
    // A personal display label is not a search term or a different place.
    val subject=routeTitle().trim()
    if (type!=ItemType.SIGHTSEEING || !sourceVisit.isNullOrBlank() || source in setOf("手动落点","HTML","导入","LOCAL") ||
        (source.isNullOrBlank() && !sourceText.isNullOrBlank()) ||
        (datum!=null && datum!="WGS84") || !isPublicPlace(town,subject)) return null
    return town+"|"+subject
}
private fun String.validLookup() = count { it=='|' }==1 &&
    isPublicPlace(substringBefore('|'),substringAfter('|'))

// A metro door cannot become a train arrival after the traveller edits a
// ticket's mode. Keep the existing key for visits and non-ticket choices.
internal fun ItemEntity.choiceKey(hint:String?):String {
    val kind=passengerMode()?.let { type.name+"/"+it.name } ?: type.name
    return listOf(tripId,id,(city?.ifBlank{null} ?: hint.orEmpty()).removeSuffix("市").placeKey(),
        routeTitle().placeKey(),dropoff?.placeKey().orEmpty(),kind).joinToString("\u001f").encodeToByteArray().fingerprint()
}

fun ItemEntity.placeOptions(ctx:Context,hint:String?):List<PlaceOption> {
    if (latitude!=null || longitude!=null || sourceType?.substringBefore("｜")?.trim()=="手动落点") return emptyList()
    val town=city?.ifBlank{null} ?: hint
    val match=CityAtlas.ticketMatch(this,town) ?: CityAtlas.match(town,dropoff ?: title,type=type,aliases=localAliases())
    val online=PublicData.diagnostics(ctx,lookupKey(town))
    val chosen=PublicData.choice(ctx,this,hint)
    val options=buildList {
        chosen?.let(::add)
        if (match.chosen==null) addAll(match.candidates.map { it.option(match.scores[it.id] ?: 0) })
        if (match.chosen==null && online?.location !in setOf(PlaceIssue.READY,PlaceIssue.REGION))
            addAll(online?.candidates.orEmpty())
        addAll(match.accessOptions(dropoff ?: title))
    }
    return options.distinctBy { it.id }.filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
}

/** A cheap, read-only view for map and detail panels. The lack of media or
 * internet permission never converts an existing point into a missing place. */
private fun LocalResolution.gateStatus():PlaceIssue? {
    val entries=entrances.count { it.kind in setOf("entrance","subway_entrance") }
    val exits=entrances.count { it.kind=="exit" }
    return when {
        entries==0 && exits>0 -> PlaceIssue.EXIT_ONLY
        entries==0 -> null
        entries+exits==1 -> PlaceIssue.ENTRY_AVAILABLE
        else -> PlaceIssue.MULTIPLE_ENTRIES
    }
}

/** A geographic classification only follows the point it was verified
 * against. A user-selected entrance has its own ID and always takes priority. */
internal fun PlaceDiagnostics?.areaFor(current:String?):Boolean =
    this!=null && location==PlaceIssue.REGION && (current==null || current.isNotBlank() && current==placeId)

fun ItemEntity.placeDiagnostics(ctx:Context,hint:String?):PlaceDiagnostics {
    val town=city?.ifBlank { null } ?: hint
    val key=lookupKey(town)
    val online=PublicData.diagnostics(ctx,key)
    val chosen=PublicData.choice(ctx,this,town)
    val manual=latitude!=null || longitude!=null || sourceType?.substringBefore("｜")?.trim()=="手动落点"
    val ticket=if (manual) null else CityAtlas.ticketMatch(this,town)
    val match=if (manual) LocalResolution(null,emptyList(),PlaceIssue.PRIVATE)
        else ticket ?: CityAtlas.match(town,dropoff ?: title,type=type,aliases=localAliases())
    val pin=if (ticket==null) worldPoint(town) else null
    val bundled=landmark(town)?.source?.let { credits[it] }
    val region=chosen?.role in setOf(PlaceRole.STREET,PlaceRole.AREA,PlaceRole.PEAK)
    val resolved=when {
        chosen!=null -> if (region) PlaceIssue.REGION else PlaceIssue.READY
        unconfirmedCloudPlace() -> PlaceIssue.MULTIPLE
        pin!=null -> if (cloudAreaMarker() || !manual && landmark(town)?.let { online.areaFor(it.source) }==true)
            PlaceIssue.REGION else PlaceIssue.READY
        manual -> PlaceIssue.PRIVATE
        match.chosen!=null -> if (online.areaFor(match.chosen.id)) PlaceIssue.REGION else match.issue
        online!=null -> online.location
        town.isNullOrBlank() -> PlaceIssue.NO_CITY
        !title.placeKey().usablePlace() -> PlaceIssue.INVALID
        key==null && type==ItemType.SIGHTSEEING -> PlaceIssue.PRIVATE
        else -> match.issue
    }
    val entry=when {
        chosen?.role in setOf(PlaceRole.ENTRANCE,PlaceRole.EXIT) -> PlaceIssue.READY
        manual -> PlaceIssue.NOT_CHECKED
        chosen!=null -> PlaceIssue.SUBJECT_ONLY
        match.chosen?.kind in setOf("entrance","subway_entrance","exit") -> PlaceIssue.READY
        match.gateStatus()!=null -> match.gateStatus()!!
        pin!=null -> PlaceIssue.SUBJECT_ONLY
        online!=null -> online.entrance
        resolved in setOf(PlaceIssue.READY,PlaceIssue.REGION) -> PlaceIssue.SUBJECT_ONLY
        else -> PlaceIssue.NOT_CHECKED
    }
    val files=PublicData.media(ctx,key)
    val cover=if (manual || type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) ||
        town==null || !isPublicPlace(town,title.trim())) null else match.publicCover()
    val count=files.visibleImages(bundled?.source,cover)
    val media=when {
        count>0 && online?.media?.retryableMedia()==true -> online.media
        count>0 -> PlaceIssue.READY
        key==null && type!=ItemType.SIGHTSEEING -> PlaceIssue.NOT_CHECKED
        town.isNullOrBlank() -> PlaceIssue.NO_CITY
        key==null -> if (resolved==PlaceIssue.INVALID) PlaceIssue.INVALID else PlaceIssue.PRIVATE
        !ctx.publicInfoEnabled() -> PlaceIssue.DISABLED
        else -> online?.media ?: PlaceIssue.NOT_CHECKED
    }
    val choices=if (manual) emptyList() else placeOptions(ctx,town)
    return (online ?: PlaceDiagnostics()).copy(location=resolved,entrance=entry,media=media,
        pictures=count,candidates=choices,placeId=chosen?.id ?: ticket?.chosen?.id ?:
            landmark(town)?.source ?: match.chosen?.id ?: online?.placeId.orEmpty())
}

internal fun ItemEntity.confirmedPoint(ctx:Context,hint:String?,sheets:List<CitySheet> = emptyList()):GeoPoint? {
    if (latitude!=null || longitude!=null) return worldPoint(hint)
    PublicData.choice(ctx,this,hint)?.point?.let{return it}
    if(unconfirmedCloudPlace())return null
    return CityAtlas.point(this,hint,sheets) ?:
        PublicData.cached(ctx,lookupKey(hint))?.let { GeoPoint(it.lat,it.lon) }
}

private fun OpenEvidence.withCover(photo:OpenPhoto?)=copy(image=photo?.image,artist=photo?.artist.orEmpty(),
    license=photo?.license.orEmpty(),terms=photo?.terms.orEmpty(),page=photo?.page.orEmpty())

/** Share only public gazetteer spellings which independently select this
 * exact site and role without a private hint or the itinerary's neighbours.
 * No city-wide fallback, brand, ticket, door or unbound encyclopedia alias. */
internal fun OpenEvidence.publicSpellings(
    requested:String,local:LocalResolution,resolve:(String)->LocalResolution
):Set<String> {
    val site=local.chosen ?: return emptySet()
    fun matches(other:Site?):Boolean = other!=null && other.id==placeId && other.kind==kind &&
        other.name==name && other.area==area && other.name.roleFor(kind)==role &&
        other.point.latitude==lat && other.point.longitude==lon &&
        (other.entity.isEmpty() && entity==placeId || other.entity==entity)
    if (!matches(site) || kind in stations || kind in vendors || kind in streetKinds ||
        local.issue !in setOf(PlaceIssue.READY,PlaceIssue.REGION) ||
        role !in setOf(PlaceRole.SUBJECT,PlaceRole.BRANCH,PlaceRole.AREA,PlaceRole.PEAK) ||
        !name.sameBranch(requested) || !isPublicPlace(city,requested)) return emptySet()
    val labels=listOf(name)+site.aliases+name.placeKey().indexForms(kind)
    return labels.distinctBy { it.placeKey() }.filterTo(linkedSetOf()) { label ->
        label.placeKey()!=requested.placeKey() && isPublicPlace(city,label) &&
            name.sameBranch(label) && requested.sameBranch(label) && resolve(label).let {
                it.issue==local.issue && matches(it.chosen)
            }
    }
}

internal fun OpenEvidence.sameSite(other:OpenEvidence?):Boolean = other!=null && version==other.version &&
    city.placeKey()==other.city.placeKey() && placeId==other.placeId && entity==other.entity &&
    name==other.name && area==other.area && kind==other.kind && role==other.role &&
    datum==other.datum && lat==other.lat && lon==other.lon

/** A higher-resolution gallery request may run after the place search
 * service has gone offline. A fallback OSM ID must not erase an already
 * verified Wikidata association. Refuse any new evidence of a different
 * place, branch or position. Keeping it never renews a verification date. */
internal fun OpenEvidence.retainOnSourceFailure(
    town:String,title:String,known:GeoPoint?,match:SubjectMatch,local:LocalResolution,failure:PlaceIssue?
):Boolean {
    if (failure !in setOf(PlaceIssue.OFFLINE,PlaceIssue.TIMEOUT,PlaceIssue.LIMITED,
            PlaceIssue.SEARCH_BUSY,PlaceIssue.UNAVAILABLE) || match.conflicts ||
        match.rejected>local.rejected || version!=PLACE_VERSION || datum!="WGS84" ||
        city!=town || original!=title || lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
        known!=null && known.metres(GeoPoint(lat,lon))>25.0) return false
    val next=match.selected
    if (next==null) return match.location in setOf(PlaceIssue.NONE,PlaceIssue.NO_INDEX,PlaceIssue.NOT_CHECKED) &&
        local.candidates.isEmpty() && match.candidates.isEmpty()
    return match.location in setOf(PlaceIssue.READY,PlaceIssue.REGION) &&
        entity.matches(Regex("Q[1-9][0-9]{0,11}")) && next.entity.isEmpty() &&
        next.id==placeId && match.gallery?.entity==placeId && next.role==role && next.kind==kind &&
        next.name==name && next.area==area && next.lat==lat && next.lon==lon
}

internal fun lookupRetry(
    media:PlaceIssue, location:PlaceIssue, now:Long, pauseUntil:Long
):Long {
    val soft=setOf(PlaceIssue.OFFLINE,PlaceIssue.UNAVAILABLE,PlaceIssue.TIMEOUT,PlaceIssue.DOWNLOAD,
        PlaceIssue.DECODE,PlaceIssue.STORAGE,PlaceIssue.DISABLED)
    return when {
        media==PlaceIssue.READY -> now+30*DAY_MS
        pauseUntil>now -> pauseUntil
        location in soft || media in soft -> now+90_000L
        media in setOf(PlaceIssue.LIMITED,PlaceIssue.SEARCH_BUSY) || location in setOf(PlaceIssue.LIMITED,PlaceIssue.SEARCH_BUSY) -> now+120_000L
        media==PlaceIssue.METERED -> now+180_000L
        location==PlaceIssue.NONE -> now+DAY_MS
        else -> now+3*DAY_MS
    }
}

internal fun PlaceIssue.retryableMedia()=when (this) {
    PlaceIssue.OFFLINE,PlaceIssue.TIMEOUT,PlaceIssue.LIMITED,PlaceIssue.SEARCH_BUSY,
    PlaceIssue.UNAVAILABLE,PlaceIssue.DOWNLOAD,PlaceIssue.METERED -> true
    else -> false
}

/** A new verified photo earns an earlier follow-up. A missing license, a
 * namesake or an unreadable image does not improve through blind repetition.
 * Stops with no further progress leave the automatic queue for a day. */
internal fun mediaRetryTime(
    key:String,media:PlaceIssue,location:PlaceIssue,now:Long,sourceFloor:Long,misses:Int
):Long {
    val requested=lookupRetry(media,location,now,sourceFloor)
    if (!media.retryableMedia()) return requested
    val first=if (media==PlaceIssue.METERED) 30*60_000L else 90_000L
    val backoff=(first shl (2*(misses-1).coerceIn(0,6))).coerceAtMost(DAY_MS)
    val floor=maxOf(requested,now+backoff)
    // Stagger a whole trip resuming after the same service outage.
    val spread=key.hashCode().mod(30_000).toLong()
    return floor+minOf(spread,Long.MAX_VALUE-floor)
}

private fun PlaceDiagnostics.eligibleRetry(wanted:Int)=wanted>pictures && media.retryableMedia() &&
    checked>0 && retryAt>checked && retryAt-checked<DAY_MS &&
    location !in setOf(PlaceIssue.BRANCHES,PlaceIssue.MULTIPLE,PlaceIssue.CONFLICT,
        PlaceIssue.INVALID,PlaceIssue.PRIVATE,PlaceIssue.OTHER_CITY)

internal fun PlaceDiagnostics.automaticRetry(now:Long,wanted:Int):Long? =
    retryAt.takeIf { eligibleRetry(wanted) && it>now && now>=checked }

internal fun PlaceDiagnostics.mediaRetryDue(now:Long,wanted:Int):Boolean =
    eligibleRetry(wanted) && now>=retryAt

/** Only live subscribers own a flow. A bounded history lets a disposed row
 * resume at its last revision. An evicted key refreshes once on resubscribe. */
internal class PlaceRevisions(private val capacity:Int=512) {
    private class Watch(val value:MutableStateFlow<Long>,var subscribers:Int=0)
    private val active=mutableMapOf<String?,Watch>()
    private val recent=LinkedHashMap<String?,Long>()
    private var sequence=0L
    private var floor=0L
    private fun remember(key:String?,version:Long) {
        recent.remove(key)
        recent[key]=version
        if (recent.size>capacity) {
            val first=recent.entries.iterator().next()
            floor=maxOf(floor,first.value)
            recent.remove(first.key)
        }
    }

    @Synchronized fun changed(key:String?) {
        val version=++sequence
        val watch=active[key]
        if (watch==null) remember(key,version) else watch.value.value=version
    }
    @Synchronized fun clear() {
        val version=++sequence
        recent.clear()
        floor=version
        active.values.toList().forEach { it.value.value=version }
    }
    @Synchronized fun version(key:String?):Long=active[key]?.value?.value ?: recent[key] ?: floor

    @Synchronized fun version(privateKey:String,shared:String?):Long =
        if (shared==null) version(privateKey) else maxOf(version(privateKey),version(shared))

    fun revisions(privateKey:String,shared:String?):Flow<Long> =
        if (shared==null) revisions(privateKey)
        else combine(revisions(privateKey),revisions(shared)) { a,b -> maxOf(a,b) }.distinctUntilChanged()

    fun revisions(key:String?):Flow<Long> = flow {
        val watch=synchronized(this@PlaceRevisions) {
            active.getOrPut(key) { Watch(MutableStateFlow(recent.remove(key) ?: floor)) }.also { it.subscribers++ }
        }
        try { emitAll(watch.value) } finally {
            synchronized(this@PlaceRevisions) {
                if (--watch.subscribers==0) {
                    active.remove(key)
                    remember(key,watch.value.value)
                }
            }
        }
    }
}

object PublicData {
    private val entities=Array(64){Mutex()}
    private val weather=Array(16){Mutex()}
    val revision=MutableStateFlow(0)
    private val specific=PlaceRevisions()
    private val albums=StationAlbums{keys->
        keys.forEach(specific::changed)
        revision.update{it+1}
    }
    internal fun openStationAlbum()=albums.open()
    internal fun closeStationAlbum(album:StationAlbum)=albums.close(album)
    internal suspend fun acceptStationImage(ctx:Context,album:StationAlbum,key:String,photo:OpenPhoto,
                                            generation:Long,restored:Boolean){
        publicWrites.save(generation){
            if(!photo.legacy && photo.cropAllowed && photo.redistribution && photo.artist.isNotBlank() &&
                photo.license.isNotBlank() && photo.available(ctx,true))albums.add(album,key,photo,restored)
        }
    }
    fun stationChanges(s:ItemEntity,t:TripEntity,cityHint:String?):Flow<Long>{
        val key=s.lookupKey(cityHint)
        val local=s.stationAlbumKey(t,cityHint) ?: return if(key==null)kotlinx.coroutines.flow.emptyFlow() else revisionFor(key)
        return specific.revisions(local,key?.let(::storageKey))
    }
    internal fun locationMedia(ctx:Context,key:String)=albums.at(key).filter{it.available(ctx)}
    fun stationMedia(ctx:Context,s:ItemEntity,t:TripEntity,cityHint:String?):List<OpenPhoto>{
        if(s.tripId!=t.id || s.unconfirmedCloudPlace() || s.cloudApproximateAnchor())return emptyList()
        val common=media(ctx,s.lookupKey(cityHint))
        val key=s.stationAlbumKey(t,cityHint) ?: return common
        return (albums.at(key).filter{it.available(ctx)}+common).distinctPictures()
    }
    private val geography=PlaceRevisions(2048)
    private val locationTick=MutableStateFlow(0L)
    val choiceRevisionTick:StateFlow<Long> get()=locationTick
    private fun privateLocation(ctx:Context,item:ItemEntity,city:String?)=
        ctx.packageName+"/private/"+item.choiceKey(city)
    private fun sharedLocation(ctx:Context,storage:String)=ctx.packageName+"/public/"+storage
    fun choiceRevisionFor(ctx:Context,item:ItemEntity,city:String?):Flow<Long> = geography.revisions(
        privateLocation(ctx,item,city),item.lookupKey(city)?.let { sharedLocation(ctx,storageKey(it)) })
    fun choiceRevision(ctx:Context,item:ItemEntity,city:String?):Long = geography.version(
        privateLocation(ctx,item,city),item.lookupKey(city)?.let { sharedLocation(ctx,storageKey(it)) })
    /** Derive a long itinerary's keys once on a worker thread. The resulting
     * reader retains no Android context or mutable item references. */
    internal fun choiceRevisionReader(ctx:Context,item:ItemEntity,city:String?):()->Long {
        val own=privateLocation(ctx,item,city)
        val shared=item.lookupKey(city)?.let { sharedLocation(ctx,storageKey(it)) }
        return { geography.version(own,shared) }
    }
    fun sourceHealth(ctx:Context):List<PublicSourceHealth> = PublicSources.health(ctx)
    fun revisionFor(key:String?):Flow<Long> = specific.revisions(key?.let(::storageKey))
    private fun changed(key:String?) {
        specific.changed(key?.let(::storageKey))
        revision.update { it+1 }
    }
    fun nextMediaAttempt(ctx:Context,key:String?,wanted:Int=3):Long? {
        if (key==null || wanted<=0 || !ctx.publicInfoEnabled()) return null
        val record=read(ctx,key) ?: return null
        if (record.target<=0) return null
        return record.diagnostics.automaticRetry(System.currentTimeMillis(),wanted)
    }
    internal fun mediaRetryDue(ctx:Context,key:String?,wanted:Int):Boolean {
        if (key==null || wanted<=0 || !ctx.publicInfoEnabled()) return false
        val record=read(ctx,key) ?: return false
        return record.target>0 && record.diagnostics.mediaRetryDue(System.currentTimeMillis(),wanted)
    }
    /** A changed photo review can remove a formerly complete entry. This is
     * distinct from an expiring transport failure and never overrides a
     * source cooldown. Used by the explicit review audit in the debug suite. */
    internal fun reviewGap(ctx:Context,key:String?,wanted:Int):Int {
        if (key==null || wanted<=0 || !ctx.publicInfoEnabled()) return 0
        val record=read(ctx,key) ?: return 0
        val state=record.diagnostics
        if (record.target<=0 || state.media!=PlaceIssue.READY ||
            state.location !in setOf(PlaceIssue.READY,PlaceIssue.REGION)) return 0
        val rules=PhotoReview.load(ctx) ?: return 0
        val remaining=record.media.filterNot { rules.excludes(it.entity,it.sourceHash,it.image) }.distinctPictures()
        return if (remaining.size<wanted) record.media.size-remaining.size else 0
    }
    private val serializer=Json { ignoreUnknownKeys=true }
    private fun disk(ctx:Context)=ctx.getSharedPreferences("open_evidence04",0)
    private fun records(ctx:Context)=ctx.getSharedPreferences("open_evidence61",0)
    private fun choices(ctx:Context)=ctx.getSharedPreferences("private_place_choices61",0)
    private fun storageKey(key:String) = PLACE_VERSION.toString()+"|"+key.substringBefore('|').placeKey()+"|"+key.substringAfter('|').placeKey()
    private fun read(ctx:Context,key:String):PlaceCache?=binding(ctx,key)?.second
    // Store the gallery once. The owner must explicitly list a spelling.
    // Replacing the owner invalidates stale pointers without scanning the store.
    private fun binding(ctx:Context,key:String):Pair<String,PlaceCache>? {
        val store=records(ctx)
        val storage=storageKey(key)
        val direct=store.getString(storage,null)
        val owner=if (direct!=null) storage else store.getString("@"+storage,null) ?: return null
        val raw=direct ?: store.getString(owner,null) ?: return null
        val row=runCatching{serializer.decodeFromString<PlaceCache>(raw)}.getOrNull()
            ?.takeIf { it.diagnostics.version==PLACE_VERSION } ?: return null
        val prior=row.evidence
        val title=key.substringAfter('|')
        if (owner!=storage && (storage !in row.spellings || prior==null ||
            prior.city.placeKey()!=key.substringBefore('|').placeKey() ||
            !prior.name.sameBranch(title))) return null
        return owner to if (prior!=null && prior.original!=title) row.copy(evidence=prior.copy(original=title)) else row
    }

    /** Retain older files on disk; reuse only those with unambiguous identity
     * and matching author, link and license. Superseded matches are not pins. */
    private fun legacy(ctx:Context,key:String):OpenPhoto? {
        if (records(ctx).getBoolean("legacyDisabled",false)) return null
        val row=disk(ctx).getString(key,null)?.let { runCatching { serializer.decodeFromString<OpenEvidence>(it) }.getOrNull() } ?: return null
        val hash=row.image ?: return null
        val file=commonsFile(row.page) ?: return null
        if (!realSceneFile(file) || key.substringAfter('|').placeKey() !in file.placeKey()) return null
        val terms=usage(mapOf("Artist" to row.artist,"LicenseShortName" to row.license,"LicenseUrl" to row.terms)) ?: return null
        return OpenPhoto(hash,row.entity,file,row.page,terms.by,terms.label,terms.terms,0,0,row.checked,
            cropAllowed=true,redistribution=true,legacy=true,proof="历史文件名与地点一致").takeIf { it.available(ctx) }
    }
    private fun externalMedia(ctx:Context)=ctx.getSharedPreferences("public_media70",0)
    private fun importedMedia(ctx:Context,key:String)=importedAt(ctx,storageKey(key))
    private fun importedAt(ctx:Context,storage:String):List<OpenPhoto> {
        val raw=externalMedia(ctx).getString(storage.encodeToByteArray().fingerprint(),null) ?: return emptyList()
        return runCatching{serializer.decodeFromString<List<OpenPhoto>>(raw)}.getOrDefault(emptyList())
    }
    /** Resolve the same set of verified storage keys for both cache reads
     * and invalidation. A new direct match takes precedence over any alias. */
    private fun mediaKeys(ctx:Context,key:String,bound:Pair<String,PlaceCache>?):Set<String>{
        val sources=linkedSetOf(storageKey(key))
        if(bound==null || bound.second.evidence==null)return sources
        sources.add(bound.first)
        for(alias in bound.second.spellings){
            if(alias !in sources && binding(ctx,alias.substringAfter('|'))?.first==bound.first)
                sources.add(alias)
        }
        return sources
    }
    internal suspend fun acceptPublicImage(ctx:Context,key:String,photo:OpenPhoto,generation:Long,
                                          fileRestored:Boolean=false){
        if(!key.validLookup())return
        publicWrites.save(generation){
            if(!ctx.publicInfoEnabled() || !photo.available(ctx,true))return@save
            val old=importedMedia(ctx,key).filter{it.available(ctx)}
            if(old.any{it.samePicture(photo)}){
                // PhotoCache.accept writes the restored bytes before this
                // transaction. Metadata is still present, but a visible
                // station may already have rendered the missing-file state.
                if(!fileRestored)return@save
            }else{
                val next=(old+photo).distinctPictures().take(16)
                val id=storageKey(key).encodeToByteArray().fingerprint()
                check(externalMedia(ctx).edit().putString(id,serializer.encodeToString(next)).commit())
            }
            mediaKeys(ctx,key,binding(ctx,key)).forEach(specific::changed)
            revision.update{it+1}
        }
    }
    fun media(ctx:Context,key:String?):List<OpenPhoto> {
        if (key==null) return emptyList()
        val bound=binding(ctx,key)
        val record=bound?.second
        val id=record?.evidence?.reviewedImageSubject(key)
        val old=(record?.media ?: listOfNotNull(legacy(ctx,key))).filter{id==null || it.entity==id}
        val imported=mediaKeys(ctx,key,bound).flatMap{importedAt(ctx,it)}.filter{entry->
            record?.evidence?.permitsImportedImage(key,entry.entity)!=false
        }
        return (old+imported).filter { it.available(ctx) }.distinctPictures()
    }
    fun cached(ctx:Context,key:String?):OpenEvidence? {
        if (key==null) return null
        val record=read(ctx,key) ?: return null
        return record.evidence?.withCover(media(ctx,key).firstOrNull())
    }
    fun diagnostics(ctx:Context,key:String?):PlaceDiagnostics? {
        if (key==null) return null
        val record=read(ctx,key) ?: return null
        val count=media(ctx,key).size
        return record.diagnostics.let {
            if (count==it.pictures) it else it.copy(pictures=count,retryAt=0,
                media=if (count==0) PlaceIssue.NO_IMAGE else it.media)
        }
    }
    fun status(ctx:Context,key:String?)=diagnostics(ctx,key)?.summary()

    fun choice(ctx:Context,s:ItemEntity,hint:String?):PlaceOption? {
        if (s.latitude!=null || s.longitude!=null) return null
        val raw=choices(ctx).getString(s.choiceKey(hint),null) ?: return null
        return runCatching { serializer.decodeFromString<PlaceOption>(raw) }.getOrNull()
            ?.takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
    }

    /** Only an actual displayed candidate can become a private per-stop decision. */
    fun choose(ctx:Context,s:ItemEntity,hint:String?,option:PlaceOption?):Boolean {
        val key=s.choiceKey(hint)
        val before=choice(ctx,s,hint)
        val pref=choices(ctx).edit()
        if (option==null) pref.remove(key)
        else {
            if (option !in s.placeOptions(ctx,hint)) return false
            pref.putString(key,serializer.encodeToString(option))
        }
        pref.apply()
        if (before==option) return true
        geography.changed(privateLocation(ctx,s,hint))
        locationTick.update { it+1 }
        changed(s.lookupKey(hint))
        return true
    }
    internal fun mediaClearedAt(ctx:Context)=records(ctx).getLong("@clearedAt70",0L)
    suspend fun clearMedia(ctx:Context):Long=withContext(Dispatchers.IO) {
        val total=publicWrites.clear {
            albums.clear()
            check(externalMedia(ctx).edit().clear().commit())
            val removed=PhotoCache.clear(ctx)
            PublicSources.trim(ctx,0)
            val store=records(ctx)
            val editor=store.edit().putBoolean("legacyDisabled",true)
                .putLong("@clearedAt70",System.currentTimeMillis())
            for ((key,value) in store.all) {
                if (value !is String || key.startsWith("@")) continue
                val row=runCatching{serializer.decodeFromString<PlaceCache>(value)}.getOrNull() ?: continue
                val empty=row.copy(media=emptyList(),target=0,consecutiveMisses=0,evidence=row.evidence?.withCover(null),
                    diagnostics=row.diagnostics.copy(media=PlaceIssue.NOT_CHECKED,pictures=0,retryAt=0))
                editor.putString(key,serializer.encodeToString(empty))
            }
            if (!editor.commit()) throw SourceFailure(PlaceIssue.STORAGE)
            removed
        }
        specific.clear()
        revision.update { it+1 }
        total
    }

    /** wanted=0 performs a location-only lookup. A planner must not wait for
     * a gallery that's already enriching a verified location in the background. */
    suspend fun find(ctx:Context,key:String,known:GeoPoint?=null,wanted:Int=1):Unit=withContext(Dispatchers.IO) {
        if (!key.validLookup() || !ctx.publicInfoEnabled()) return@withContext
        val target=wanted.coerceAtLeast(0)
        if (target==0 && cached(ctx,key)!=null) return@withContext
        val storage=storageKey(key)
        val generation=publicWrites.generation()
        try {
            entities[storage.hashCode().mod(entities.size)].withLock {
                publicWrites.check(generation)
                findLocked(ctx,key,known,target,storage,generation)
            }
        } catch (_:ClearedPublicCache) {
            currentCoroutineContext().ensureActive()
        }
    }
    private suspend fun findLocked(ctx:Context,key:String,known:GeoPoint?,target:Int,storage:String,generation:Long) {
        currentCoroutineContext().ensureActive()
        val now=System.currentTimeMillis()
        val binding=binding(ctx,key)
        val old=binding?.second
        val previous=old?.media?.filter { it.available(ctx,verify=true) }?.distinctPictures()
            ?: listOfNotNull(legacy(ctx,key))
        if (old!=null && now in old.diagnostics.checked until old.diagnostics.retryAt &&
            (previous.size>=target || old.target>=target && previous.size==old.diagnostics.pictures)) return
        val city=key.substringBefore('|')
        val name=key.substringAfter('|')
        CityAtlas.index(ctx)
        if (PlaceAreas.blocked(city)) return
        Districts.load(ctx,city)
        val local=CityAtlas.match(city,name,type=ItemType.SIGHTSEEING)
        val landmark=landmarks.singleOrNull { it.city==city && it.name==name.removeSuffix("本馆") }
        val county=if (known==null && landmark==null && local.chosen==null && local.candidates.isEmpty())
            CountyGrids.proof(ctx,city) else null
        val source=PlaceSources(county,{ it.sameStreet(ctx) }) { url -> PublicSources.json(ctx,url,generation) }
        val match=if (local.issue in setOf(PlaceIssue.BRANCHES,PlaceIssue.CONFLICT) ||
            target==0 && (local.chosen!=null || landmark!=null))
            chooseSubject(city,name,CityAtlas.center(city),known,local,landmark,emptyList())
            else source.locate(city,name,CityAtlas.center(city),known,local,landmark)
        val selected=match.selected
        val retained=old?.evidence?.takeIf { prior ->
            (selected==null || previous.any { it.entity==prior.entity }) &&
                prior.retainOnSourceFailure(city,name,known,match,local,source.primaryFailure)
        }
        val subject=if (retained!=null) null else match.gallery
        val entity=subject?.entity ?: selected?.entity?.ifBlank { null } ?: selected?.id
        val place=retained ?: if (selected!=null && entity!=null) OpenEvidence(entity,selected.lat,selected.lon,now,
            reference=selected.reference,source=selected.source,name=selected.name,area=selected.area,role=selected.role,
            placeId=selected.id,original=name,city=city,kind=selected.kind,aliases=subject?.labels.orEmpty().filter { it!=name })
            else null
        val reviewed=place?.reviewedImageSubject(key)
        val matches=previous.filter { it.entity==(reviewed ?: place?.entity) }
        val photos=(if (subject==null || target==0 || reviewed!=null && reviewed!=subject.entity) matches
            else source.recheck(subject,matches,now)).toMutableList()
        val metered=runCatching {
            val service=ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
            val bandwidth=service.getNetworkCapabilities(service.activeNetwork)?.linkDownstreamBandwidthKbps ?: 0
            bandwidth in 1..768 || service.isActiveNetworkMetered &&
                service.restrictBackgroundStatus==ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(false)
        val goal=if (metered) minOf(1,target) else target
        val ready=place!=null || known!=null
        val issue=when {
            retained!=null && old?.diagnostics.areaFor(retained.placeId) -> PlaceIssue.REGION
            match.location in setOf(PlaceIssue.READY,PlaceIssue.REGION) -> match.location
            ready -> PlaceIssue.READY
            match.location==PlaceIssue.NONE && source.primaryFailure!=null -> source.primaryFailure!!
            else -> match.location
        }
        val entrance=when {
            selected?.role in setOf(PlaceRole.ENTRANCE,PlaceRole.EXIT) -> PlaceIssue.READY
            local.gateStatus()!=null -> local.gateStatus()!!
            ready -> PlaceIssue.SUBJECT_ONLY
            else -> PlaceIssue.NOT_CHECKED
        }
        val owner=if (place?.sameSite(old?.evidence)==true && !match.conflicts)
            binding?.first ?: storage else storage
        val spellings=if (match.conflicts || place==null || retained!=null) emptySet()
            else place.publicSpellings(name,local) { CityAtlas.match(city,it,type=ItemType.SIGHTSEEING) }
                .mapTo(linkedSetOf()) { storageKey(city+"|"+it) }
        val verified=(spellings+storage+if (retained!=null) old?.spellings.orEmpty() else emptyList()).minus(owner)
        val moved=old?.evidence.let { previousPoint ->
            previousPoint?.placeId!=place?.placeId || previousPoint?.lat!=place?.lat ||
                previousPoint?.lon!=place?.lon || previousPoint?.role!=place?.role ||
                previousPoint?.datum!=place?.datum || previousPoint?.kind!=place?.kind ||
                (old?.diagnostics?.location==PlaceIssue.REGION)!=(issue==PlaceIssue.REGION)
        }
        var announced=false
        suspend fun publish(media:PlaceIssue,complete:Boolean) {
            currentCoroutineContext().ensureActive()
            if (!ctx.publicInfoEnabled()) return
            val stamp=System.currentTimeMillis()
            val misses=when {
                !complete -> old?.consecutiveMisses ?: 0
                !media.retryableMedia() || photos.size>previous.size -> 0
                else -> ((old?.consecutiveMisses ?: 0)+1).coerceIn(1,10)
            }
            val retry=when {
                !complete -> 0
                photos.any { it.needsReview(stamp) } -> lookupRetry(PlaceIssue.UNAVAILABLE,issue,stamp,source.retryAt)
                else -> mediaRetryTime(storage,media,issue,stamp,source.retryAt,misses)
            }
            val diagnostics=PlaceDiagnostics(issue,entrance,media,match.candidates,stamp,retry,photos.size,
                match.rejected+source.rejected,source.considered,place?.placeId.orEmpty())
            val record=PlaceCache(diagnostics,place?.withCover(photos.firstOrNull()),photos.toList(),
                if (complete) target else 0,misses,verified.toList())
            val encoded=serializer.encodeToString(record)
            publicWrites.save(generation) {
                if (!ctx.publicInfoEnabled()) return@save
                val store=records(ctx)
                val edit=store.edit().putString(owner,encoded).remove("@"+owner)
                for (alias in verified) {
                    // Never replace a separately verified direct record or a
                    // different existing owner with a speculative alias.
                    if (store.getString(alias,null)!=null) continue
                    val bound=store.getString("@"+alias,null)
                    if (bound==null || bound==owner) edit.putString("@"+alias,owner)
                }
                if (!edit.commit()) throw SourceFailure(PlaceIssue.STORAGE)
                val labels=verified+owner+old?.spellings.orEmpty()
                if (!announced) {
                    val previousAliases=old?.spellings.orEmpty().toSet()
                    var changedPosition=false
                    for (label in labels) {
                        if (moved || (label in previousAliases)!=(label in verified)) {
                            geography.changed(sharedLocation(ctx,label))
                            changedPosition=true
                        }
                    }
                    if (changedPosition) locationTick.update { it+1 }
                    announced=true
                }
                for (label in labels) specific.changed(label)
                revision.update { it+1 }
            }
        }
        if (place!=null && target>0) publish(PlaceIssue.NOT_CHECKED,false)
        if (subject!=null && (reviewed==null || reviewed==subject.entity) && photos.size<goal) {
            val bundled=landmark?.source?.let { credits[it]?.source }?.let(::commonsFile)
            val offline=local.publicCover()?.takeIf { it.appliesTo(selected,subject) }
            val existing=(photos.map { it.file }+listOfNotNull(bundled,offline?.title)).toSet()
            source.photos(subject,existing,goal,{photos.size}) { claim,vote ->
                // A renamed file can still be the bundled picture. Check its
                // original fingerprint and Commons ID before any download.
                if (offline?.samePicture(claim)==true) return@photos
                val added=try { PhotoCache.add(ctx,claim,subject.entity,vote,photos,generation,offline) }
                catch (e:CancellationException) { throw e }
                catch (e:Exception) { source.failed(e); null }
                if (added!=null) {
                    photos.add(added)
                    // Prefer a stronger exterior view over a generic object
                    // found early in the search, keeping close ties stable.
                    photos.sortByDescending { it.displayScore / 4 }
                    publish(PlaceIssue.READY,false)
                }
            }
        }
        val final=when {
            target==0 && photos.isEmpty() -> PlaceIssue.NOT_CHECKED
            photos.size>=target -> PlaceIssue.READY
            metered && photos.isNotEmpty() -> PlaceIssue.METERED
            match.conflicts -> PlaceIssue.CONFLICT
            subject==null && match.location in setOf(PlaceIssue.MULTIPLE,PlaceIssue.BRANCHES,PlaceIssue.CONFLICT) -> match.location
            source.primaryFailure!=null -> source.primaryFailure!!
            photos.isNotEmpty() -> PlaceIssue.READY
            source.largestIssue!=null -> source.largestIssue!!
            subject==null && !ready -> PlaceIssue.NOT_CHECKED
            else -> PlaceIssue.NO_IMAGE
        }
        publish(final,true)
    }
    private suspend fun fetch(url:String,mime:String,max:Int=1_500_000)=PublicSources.bytes(url,mime,max)
    suspend fun forecast(ctx:Context,city:String,date:LocalDate,refresh:Boolean=false):String? =
        forecastEvidence(ctx,city,date,refresh)?.text

    /** One Open-Meteo response covers the entire week, so different days of
     * the same trip share one city request. Never queue this behind a gallery. */
    suspend fun forecastEvidence(ctx:Context,city:String,date:LocalDate,refresh:Boolean=false):ForecastResult? =
        withContext(Dispatchers.IO) {
            if (!ctx.publicInfoEnabled()) return@withContext null
            CityAtlas.index(ctx)
            val town=CityAtlas.localName(city) ?: return@withContext null
            val p=CityAtlas.center(town) ?: return@withContext null
            val zone=CityAtlas.forecastZone(town)?.let(java.time.ZoneId::of) ?: return@withContext null
            val today=LocalDate.now(zone)
            if (date<today || date>today.plusDays(6)) return@withContext null
            val key="weather61:$town:$date"
            weather[town.hashCode().mod(weather.size)].withLock {
                if (!ctx.publicInfoEnabled()) return@withLock null
                val now=System.currentTimeMillis()
                val pref=disk(ctx)
                val recorded=pref.getLong("time:$key",0)
                if (freshForecast(now,recorded,refresh)) {
                    pref.getString(key,null)?.let { raw ->
                        runCatching { serializer.decodeFromString<DailyForecast>(raw) }.getOrNull()
                            ?.takeIf { it.valid(zone.id) }?.let { return@withLock it.result(town,date,recorded,true) }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!ctx.publicInfoEnabled()) return@withLock null
                val url="https://api.open-meteo.com/v1/forecast?latitude=${p.latitude}&longitude=${p.longitude}"+
                    "&daily=temperature_2m_min,temperature_2m_max,precipitation_probability_max&timezone="+
                    java.net.URLEncoder.encode(zone.id,"UTF-8")
                val data=PublicSources.bytes(url,"application/json",1_500_000,ctx)
                val json=Json.parseToJsonElement(data.decodeToString()) as? JsonObject ?: return@withLock null
                val days=forecastRows(json,zone.id).filterKeys { it>=today && it<=today.plusDays(6) }
                currentCoroutineContext().ensureActive()
                if (!ctx.publicInfoEnabled()) return@withLock null
                val edit=pref.edit()
                val checked=System.currentTimeMillis()
                for ((day,value) in days) {
                    edit.putLong("time:weather61:$town:$day",checked)
                        .putString("weather61:$town:$day",serializer.encodeToString(value))
                }
                edit.apply()
                days[date]?.result(town,date,checked,false)
            }
        }

    suspend fun article(link:String)=withContext(Dispatchers.IO){
        val uri=URI(link)
        require(uri.scheme=="https" && uri.host in setOf("www.szmuseum.com","www.nanhaimuseum.org","zh.wikivoyage.org") &&
            uri.userInfo==null && uri.port==-1 && uri.query==null && uri.fragment==null && uri.normalize()==uri &&
            uri.path.startsWith(if(uri.host=="zh.wikivoyage.org")"/wiki/" else if(uri.host=="www.szmuseum.com")"/News/" else "/n1/"))
        val html=fetch(link,"text/html",700000)
        val doc=Jsoup.parse(html.decodeToString())
        doc.select("script,style,form,nav,header,footer,iframe,noscript").remove()
        doc.select("p,article li,main li").map{it.text()}.distinct().filter{it.length in 9..500 && com.example.tripexecutor.domain.safeText(it)}.joinToString("\n").take(6500)
    }
}

internal fun Context.publicInfoEnabled():Boolean=getSharedPreferences("layers04",0).let{
    it.getBoolean("research",it.getBoolean("online",false))
}
