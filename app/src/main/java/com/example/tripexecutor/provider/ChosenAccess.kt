package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** A per-leg preference, not a replacement for a stop's identity or a receipt.
 * Only digests are retained. On every read the selected public POI must still
 * be offered by this installation's offline catalogue at the same position. */
internal object ChosenAccess {
    private val revision = MutableStateFlow(0L)
    val changes: StateFlow<Long> get() = revision
    private fun preferences(ctx:Context) = ctx.getSharedPreferences("leg_access_v1",Context.MODE_PRIVATE)

    internal fun key(from:ItemEntity,to:ItemEntity,leaving:Boolean,origin:GeoPoint,other:GeoPoint?,
                     city:String?):String? {
        if (from.tripId.isBlank() || from.tripId != to.tripId || from.id == to.id || from.dayId.isNullOrBlank() ||
            from.dayId != to.dayId || from.tripId == "preview" || other==null ||
            !origin.canPlot() || !other.canPlot() ||
            origin.latitude==0.0 && origin.longitude==0.0 ||
            other.latitude==0.0 && other.longitude==0.0) return null
        fun ItemEntity.identity() = listOf(tripId,dayId,id,type.name,routeTitle(),this.city,address,
            boarding,dropoff,datum,latitude,longitude).joinToString("") { v ->
                v?.toString()?.let { it.length.toString()+"/"+it } ?: "-/"
            }
        return listOf(from.identity(),to.identity(),leaving,origin.latitude.toBits(),origin.longitude.toBits(),
            other.latitude.toBits(),other.longitude.toBits(),city).joinToString("\u0000").encodeToByteArray().fingerprint()
    }
    internal fun signature(access:RoadAccess) = listOf(access.ref,access.kind,access.name,
        access.point.latitude.toBits(),access.point.longitude.toBits()).joinToString("\u0000")
        .encodeToByteArray().fingerprint()

    fun stored(ctx:Context,key:String) = preferences(ctx).getString(key,null)
    fun save(ctx:Context,key:String,access:RoadAccess?) {
        val value = access?.let(::signature)
        if (stored(ctx,key)==value) return
        preferences(ctx).edit().putString(key,value).apply()
        revision.update { it+1 }
    }
}

private val restrictedGate = Regex("员工|职工|专用|内部|施工|关闭|封闭|禁止|货运|消防|应急|贵宾|非开放|未开放|不开放|团队|团体|步行门点|private|staff|emergency",RegexOption.IGNORE_CASE)
private val primaryGate = Regex("主入口|正门|正門|主大门|主门|main (gate|entrance)",RegexOption.IGNORE_CASE)
private val accessKindsForRouting = setOf("gate","entrance","exit","visitor")
private val ingressOnly = Regex("""入口|进站口|\b(entrance|entry)\b""",RegexOption.IGNORE_CASE)
private val egressOnly = Regex("""出口|出站口|\bexit\b""",RegexOption.IGNORE_CASE)

/** A nearby stop, a similar name or the closest pin alone never establishes
 * an entrance. A saved gate label can narrow verified relationships only. */
internal fun recommendedAccess(candidates:List<RoadAccess>,leaving:Boolean,other:GeoPoint?,
                               subject:String,named:String?=null):RoadAccess? {
    val possible=candidates.filter { a ->
        if (!a.linked || a.kind !in accessKindsForRouting || a.ref.isBlank() ||
            a.name.isBlank() || restrictedGate.containsMatchIn(a.name.placeKey()) || !a.point.canPlot() ||
            a.point.latitude==0.0 && a.point.longitude==0.0 ||
            other!=null && a.point.distanceTo(other)<4) return@filter false
        val direction=a.name.replace("出入口","").replace("进出口","")
        if (leaving) !ingressOnly.containsMatchIn(direction)
        else a.kind!="exit" && !egressOnly.containsMatchIn(direction)
    }
    if (!named.isNullOrBlank()) {
        val explicit=named.placeKey()
        return possible.singleOrNull { access ->
            val name=access.name.placeKey()
            name==explicit || subject.placeKey()+name==explicit || subject.placeKey()+explicit==name
        }?.copy(automatic=true)
    }
    return possible.minWithOrNull(compareBy<RoadAccess> {
        when {
            leaving && it.kind=="exit" -> 0
            primaryGate.containsMatchIn(it.name) -> 1
            it.kind=="visitor" -> 3
            else -> 2
        }
    }.thenBy { other?.distanceTo(it.point) ?: it.distanceMetres.toDouble() }
        .thenBy { it.ref })?.copy(automatic=true)
}

internal suspend fun chosenAccess(
    context:Context,from:ItemEntity,to:ItemEntity,leaving:Boolean,origin:GeoPoint,
    other:GeoPoint?,city:String?,sheets:List<CitySheet>,auto:Boolean,
):RoadAccess? = withContext(Dispatchers.Default) {
    if(!origin.canPlot() || origin.latitude==0.0 && origin.longitude==0.0)return@withContext null
    val row=if(leaving)from else to
    val saved=ChosenAccess.key(from,to,leaving,origin,other,city)?.let { ChosenAccess.stored(context,it) }
    if(saved==null && (!auto || row.datum=="示意" || row.cloudApproximateAnchor() ||
            row.unconfirmedCloudPlace() || row.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY)))
        return@withContext null
    val title=(if(leaving)row.dropoff else row.boarding) ?: row.routeTitle()
    try {
        // Saved WGS84 rows may have skipped city raster loading entirely.
        Districts.load(context,city)
        if(saved!=null){
            val town=CityAtlas.city(city)
            val local=if(town!=null && town in CityAtlas.options && sheets.none { it.center==CityAtlas.center(town) })
                listOf(CityAtlas.load(context,town)) else sheets
            publicAccessPoints(context,origin,leaving,local,city,title)
                .firstOrNull { ChosenAccess.signature(it)==saved }
        }else{
            val match=CityAtlas.match(city,title,sheets,type=row.type,aliases=row.localAliases())
            val owner=match.chosen ?: return@withContext null
            if(match.issue !in setOf(PlaceIssue.READY,PlaceIssue.REGION))return@withContext null
            val doors=accessPoints(origin,leaving,match.entrances.asSequence(),owner)
            val notes=row.visitNotes()
            recommendedAccess(doors,leaving,other,owner.name,if(leaving)notes?.leave else notes?.enter)
        }
    }catch(e:CancellationException){throw e}
    catch(_:Exception){null}
}
