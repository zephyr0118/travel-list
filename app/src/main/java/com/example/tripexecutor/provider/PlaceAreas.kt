package com.example.tripexecutor.provider

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.hypot

/** AAPT may strip the gzip extension and package the uncompressed table.
 * The desktop verifier reads the original .gz, the APK can present either. */
internal fun Context.cityTable(name:String,files:Set<String> = assets.list("cities").orEmpty().toSet())=when {
    "$name.gz" in files -> GZIPInputStream(assets.open("cities/$name.gz")).bufferedReader(Charsets.UTF_8)
    name in files -> assets.open("cities/$name").bufferedReader(Charsets.UTF_8)
    else -> null
}

/** OSM administrative relation. The centre locates an offline map viewport,
 * never a venue. The source is an explicit centre node or the outline itself. */
internal data class PlaceArea(
    val id:String, val level:Int, val name:String, val city:String, val province:String,
    val center:GeoPoint, val south:Double, val west:Double, val north:Double, val east:Double,
    val centerSource:String=id
)

internal data class PlaceBounds(val south:Double,val west:Double,val north:Double,val east:Double) {
    fun distanceTo(p:GeoPoint):Double {
        val y=p.latitude.coerceIn(south,north)
        val x=p.longitude.coerceIn(west,east)
        // A conservative lower bound in the same metric used by GeoPoint.metres.
        return 111195*hypot(p.latitude-y,(p.longitude-x)*cos(Math.toRadians(p.latitude)))
    }
}

/** Negative evidence only. A broad published outline cannot prove that a
 * venue belongs to a county. A large gap is enough to exclude a contradictory
 * coordinate, even allowing for simplified geometry and changes of boundary. */
internal class CoordinateScreen private constructor(private val bounds:PlaceBounds, private val margin:Double) {
    fun contradicts(point:GeoPoint)=bounds.distanceTo(point)>margin

    companion object {
        fun from(region:PlaceArea):CoordinateScreen? {
            // Some partial PBF relations expose only an outlying parcel. A
            // guessed centre or a very large territory is not a useful veto.
            if (!region.centerSource.startsWith('n') || (region.centerSource.drop(1).toLongOrNull() ?: 0)<=0 ||
                region.south>=region.north || region.west>=region.east ||
                region.center.latitude !in region.south..region.north ||
                region.center.longitude !in region.west..region.east) return null
            val midLatitude=Math.toRadians((region.south+region.north)/2)
            val diagonal=111195*hypot(region.north-region.south,(region.east-region.west)*cos(midLatitude))
            if (diagonal !in 2_000.0..750_000.0) return null
            return CoordinateScreen(PlaceBounds(region.south,region.west,region.north,region.east),
                maxOf(30_000.0,diagonal/5))
        }
    }
}

/** A district without its parent is not necessarily unique, even when one
 * of the POI data sets contains just one of the districts. Use administrative
 * relations rather than whichever name happened to arrive last in an index. */
internal class AdministrativeNames(areas:List<PlaceArea>) {
    private val conflicts=mutableSetOf<String>()
    private val qualified=mutableMapOf<String,PlaceArea>()
    private val formal=areas.mapTo(hashSetOf()) { it.name.placeKey() }
    private val districts=areas.filter { it.level==6 }.associateBy { it.name.placeKey() }
    // Automatic public lookup keys strip 市. Restore that suffix only for a
    // unique county-level city, never for an ambiguous stem or an urban district.
    private val townStems=areas.groupBy { it.name.adminStem().placeKey() }.mapNotNull { (name,group) ->
        group.singleOrNull()?.takeIf { it.level==6 && it.name.endsWith("市") &&
            name !in formal }?.let { name to it }
    }.toMap()
    private val hierarchy=Regex("""[省市].+[市县区]$""")
    private val cityScreens:Map<String,CoordinateScreen>

    init {
        areas.groupBy { it.name.placeKey() }.filterValues { it.size>1 }.keys.forEach(conflicts::add)
        val children=areas.filter { it.level==6 && it.name!=it.city }.groupBy { it.city }
        cityScreens=areas.mapNotNull { region ->
            if (region.level !in 4..6 || region.name!=region.city) return@mapNotNull null
            val key=region.name.placeKey()
            if (key in conflicts) return@mapNotNull null
            val check=CoordinateScreen.from(region) ?: return@mapNotNull null
            if (children[region.name].orEmpty().any { check.contradicts(it.center) }) return@mapNotNull null
            key to check
        }.toMap()
        fun add(name:String,area:PlaceArea) {
            val key=name.placeKey()
            if (key in conflicts || key in formal) return
            val old=qualified.putIfAbsent(key,area)
            if (old!=null && old.id!=area.id) {
                conflicts.add(key)
                qualified.remove(key)
            }
        }
        for (area in areas) {
            if (area.level<5) continue
            val town=area.city.takeIf { it.isNotBlank() && it!=area.name }
            val province=area.province.takeIf { it.isNotBlank() && it!=town && it!=area.name }
            val children=if (area.name.endsWith("市")) setOf(area.name,area.name.adminStem()) else setOf(area.name)
            for (child in children) {
                if (town!=null) {
                    add(town+child,area)
                    add(town.adminStem()+child,area)
                    if (province!=null) add(province+town+child,area)
                }
                if (province!=null) add(province+child,area)
            }
        }
    }
    /** Use exact formal keys from the published block, not a name fragment.
     * A differently nested county (including prefectures with a second
     * parent) cannot be discarded on the larger city's outline alone. */
    fun screen(parent:String,district:String,requested:PlaceArea?):CoordinateScreen? {
        if (parent in conflicts) return null
        if (district!=parent) {
            val exact=scope(parent+district)
            if (district in formal && (exact==null || exact.name.placeKey()!=district ||
                    exact.city.placeKey()!=parent)) return null
            if (exact!=null && requested?.id==exact.id)
                CoordinateScreen.from(exact)?.let { return it }
        }
        return cityScreens[parent]
    }
    fun ambiguous(name:String):Boolean = name.placeKey() in conflicts
    fun district(name:String):PlaceArea? = scope(name)?.takeIf { it.level==6 } ?:
        districts[name.placeKey()]?.takeUnless { ambiguous(name) }
    fun proofDistrict(name:String):PlaceArea? =
        if (blocked(name)) null else district(name) ?: townStems[name.placeKey()]
    fun scope(name:String):PlaceArea? = if (name.length<4) null else qualified[name.placeKey()]

    /** A service day may be established by an exact, unique published
     * district without expanding it into a search of its parent city. */
    fun serviceArea(name:String):PlaceArea? {
        if (name.isEmpty() || blocked(name)) return null
        // Some official labels contain a second local script, spaces
        // or an administrative name in parentheses. Accept those only
        // verbatim, including the full label in a qualified spelling.
        scope(name)?.let { area ->
            if (name.all { it in '一'..'龥' || it=='·' }) return area
            if (name.endsWith(area.name) && name.removeSuffix(area.name) in
                setOf(area.city,area.city.adminStem(),area.province,area.province+area.city)) return area
        }
        return districts[name.placeKey()]?.takeIf {
            it.name==name || it.name.length==name.length && name.all { c -> c in '一'..'龥' }
        }
    }
    fun blocked(name:String):Boolean {
        if (name.length<2) return false
        val key=name.placeKey()
        if (key in conflicts) return true
        return key !in formal && key !in qualified && hierarchy.containsMatchIn(key)
    }
}

internal fun PlaceArea.lookupName()=if (level==6 && city.isNotBlank() && city!=name) city+name else name.adminStem()

/** Crosswalk from an OSM administrative relation and its own matching
 * centre node to one public authority ID. This supplements identity, never
 * coordinates. The district and locality already present on the candidate
 * must agree with the directly stated authority and the requested scope. */
internal class AdministrativeAuthorities(
    private val names:AdministrativeNames, areas:List<PlaceArea>, rows:Sequence<String>
) {
    private val byId:Map<String,PlaceArea>
    private val districts=areas.filter { it.level==6 }.groupBy { it.name }
    private val towns=areas.filter { it.level in 4..5 && it.name==it.city }
        .groupBy { it.name.adminStem().placeKey() }

    init {
        val mapped=mutableMapOf<String,PlaceArea>()
        val seen=mutableSetOf<String>()
        val refs=areas.associateBy { it.id }
        val external=Regex("Q[1-9][0-9]*")
        val node=Regex("n[1-9][0-9]*")
        for (line in rows) {
            val f=line.split('	')
            require(f.size==3 && f[1].matches(node) && f[2].matches(external))
            val region=requireNotNull(refs[f[0]])
            require(region.centerSource==f[1] &&
                (region.level==6 || region.level in 4..5 && region.name==region.city))
            require(seen.add(f[0]) && seen.add(f[1]) && mapped.put(f[2],region)==null)
        }
        byId=mapped
    }

    fun agrees(requested:String,site:Site,parent:String):Boolean {
        val authority=byId[parent] ?: return false
        if (requested.isBlank() || names.blocked(requested) || site.area.isBlank()) return false
        val district=districts[site.area]?.singleOrNull {
            it.city==authority.city && it.province==authority.province
        } ?: return false
        if (authority.level==6 && authority.id!=district.id) return false
        val requestedDistrict=names.proofDistrict(requested)
        if (requestedDistrict!=null) {
            // A prefecture cannot establish that a namesake belongs to a
            // particular county just because the county is in that city.
            if (authority.level!=6 || requestedDistrict.id!=district.id) return false
        } else {
            val town=names.scope(requested) ?:
                towns[requested.adminStem().placeKey()]?.singleOrNull()?.takeIf {
                    requested.placeKey() in setOf(it.name.placeKey(),it.name.removeSuffix("市").placeKey())
                } ?: return false
            if (town.level !in 4..5 || town.name!=district.city || town.province!=district.province ||
                authority.level<6 && authority.id!=town.id) return false
        }
        fun inside(region:PlaceArea)=region.south<region.north && region.west<region.east &&
            site.point.latitude in region.south..region.north && site.point.longitude in region.west..region.east
        return inside(authority) && inside(district)
    }
}

private fun LocalResolution.streetSegments():Set<Long>? {
    val area=chosen ?: return null
    if (issue!=PlaceIssue.REGION || area.kind !in streetKinds || area.area.isBlank() ||
        candidates.size<2 || candidates.none { it.id==area.id }) return null
    return candidates.mapTo(mutableSetOf<Long>()) {
        if (it.kind !in streetKinds || it.name!=area.name || it.area!=area.area ||
            it.entity.isNotEmpty() || !it.id.startsWith('w')) return null
        it.id.drop(1).toLongOrNull()?.takeIf { id -> id>0 } ?: return null
    }.takeIf { it.size==candidates.size }
}

/** A matching road name in the same district does not prove continuity.
 * Require a single uninterrupted run per way, joined by exact OSM node IDs. */
internal fun LocalResolution.sameStreet(runs:List<StreetRun>):Boolean {
    val ways=streetSegments() ?: return false
    if (runs.size!=ways.size || runs.mapTo(hashSetOf()) { it.way }!=ways ||
        runs.any { it.nodes.size<2 || it.nodes.any { node -> node.id<=0 } }) return false
    val roots=MutableList(runs.size) { it }
    fun root(value:Int):Int {
        var id=value
        while (id!=roots[id]) {
            roots[id]=roots[roots[id]]
            id=roots[id]
        }
        return id
    }
    val seen=hashMapOf<Long,Int>()
    runs.forEachIndexed { index,run ->
        for (node in run.nodes) {
            val other=seen.putIfAbsent(node.id,index) ?: continue
            roots[root(index)]=root(other)
        }
    }
    return roots.indices.all { root(it)==root(0) }
}

internal suspend fun LocalResolution.sameStreet(ctx:Context):Boolean {
    val ids=streetSegments() ?: return false
    return sameStreet(StreetIndex.load(ctx,ids))
}

/** A clipped administrative relation can expose only an outlying parcel.
 * Repair the map viewport, never the underlying record or a route endpoint.
 * Require a unique named gazetteer reference and one proven interior cell
 * belonging to a district of that very city and province. */
internal fun areaViews(
    areas:List<PlaceArea>,lookup:(String)->Pair<String,GeoPoint>?,
    inside:(PlaceArea,GeoPoint)->Boolean
):List<PlaceArea> {
    val cities=areas.filter { it.level==5 && it.city==it.name && it.name.endsWith("市") }
        .groupBy { it.name.placeKey() }
    val children=areas.filter { it.level==6 && it.centerSource.startsWith('n') }.groupBy { it.city }
    return areas.map { area ->
        if (area.level!=5 || area.centerSource!=area.id ||
            cities[area.name.placeKey()]?.singleOrNull()!=area) return@map area
        val districts=children[area.name].orEmpty().filter { it.province==area.province }
        if (districts.size<2 || area.south>area.north || area.west>area.east) return@map area
        val bounds=PlaceBounds(area.south,area.west,area.north,area.east)
        if (districts.any { bounds.distanceTo(it.center)<10_000 }) return@map area
        val (ref,point)=lookup(area.name.removeSuffix("市").placeKey()) ?: return@map area
        if (!ref.startsWith('g') || (ref.drop(1).toLongOrNull() ?: 0)<=0 ||
            point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) return@map area
        districts.singleOrNull {
            point.latitude in it.south..it.north && point.longitude in it.west..it.east && inside(it,point)
        } ?: return@map area
        area.copy(center=point,centerSource=ref)
    }
}

internal object PlaceAreas {
    @Volatile private var regions=emptyList<PlaceArea>()
    @Volatile private var views=emptyList<PlaceArea>()
    @Volatile private var centers=emptyMap<String,GeoPoint>()
    @Volatile private var names=AdministrativeNames(emptyList())
    @Volatile private var authorities:AdministrativeAuthorities?=null

    internal fun parse(line:String):PlaceArea {
        val f=line.split('\t')
        return PlaceArea(f[0],f[1].toInt(),f[2],f[3],f[4],GeoPoint(f[5].toDouble(),f[6].toDouble()),
            f[7].toDouble(),f[8].toDouble(),f[9].toDouble(),f[10].toDouble(),f[11])
    }

    internal fun index(ctx:Context) {
        val result=ctx.cityTable("areas61")?.useLines { lines ->
            lines.filter { it.isNotBlank() }.map(::parse).toList()
        } ?: return
        // An ambiguous short name must never pick an arbitrary namesake.
        centers=result.flatMap { area ->
            val name=area.name.placeKey()
            setOf(name,name.adminStem()).map { it to area }
        }.groupBy({it.first},{it.second}).mapNotNull { (name,values) ->
            val single=values.singleOrNull() ?: values.singleOrNull { it.name.endsWith("市") }
            single?.let { name to it.center }
        }.toMap()
        val labels=AdministrativeNames(result)
        authorities=try {
            ctx.cityTable("authority61.tsv")?.useLines { AdministrativeAuthorities(labels,result,it) }
        } catch (_:java.io.IOException) { null }
          catch (_:IllegalArgumentException) { null }
        names=labels
        regions=result
        views=result
    }

    internal fun indexViews(ctx:Context,lookup:(String)->Pair<String,GeoPoint>?) {
        views=areaViews(regions,lookup) { district,point ->
            val key=district.lookupName()
            val proof=CountyGrids.proof(ctx,key)
            proof?.area?.id==district.id && proof.contains(key,point)
        }
    }

    fun forMap():List<PlaceArea> = views
    fun all():List<PlaceArea> = regions
    internal fun agrees(requested:String,site:Site,parent:String)=authorities?.agrees(requested,site,parent)==true
    internal fun screen(parent:String,district:String,requested:PlaceArea?)=names.screen(parent,district,requested)
    internal fun ambiguous(name:String)=names.ambiguous(name)
    internal fun district(name:String)=names.district(name)
    internal fun proofDistrict(name:String)=names.proofDistrict(name)
    internal fun blocked(name:String)=regions.isNotEmpty() && names.blocked(name)
    internal fun scope(name:String)=names.scope(name)
    internal fun serviceArea(name:String)=names.serviceArea(name)
    internal fun center(name:String?):GeoPoint? = name?.let { scope(it)?.center ?: centers[it] ?: centers[it.placeKey()] }

    /** Anonymous, local-only query. No coordinates or user data leave this device. */
    suspend fun nearby(ctx:Context,center:GeoPoint,radiusMetres:Double,limit:Int=100,kinds:Set<String> = emptySet()):List<Site> =
        withContext(Dispatchers.IO) {
            if (!radiusMetres.isFinite() || radiusMetres<0 || limit<1 ||
                center.latitude !in -90.0..90.0 || center.longitude !in -180.0..180.0) return@withContext emptyList()
            CityAtlas.index(ctx)
            PoiCatalogue.nearby(ctx,center,radiusMetres,limit,kinds)
        }
}
