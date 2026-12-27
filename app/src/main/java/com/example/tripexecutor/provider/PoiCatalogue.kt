package com.example.tripexecutor.provider

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream

/** Positive evidence only. Missing cells, bounding boxes and disconnected
 * components never authorize a match. A proof is bound to both source IDs. */
internal class SiteInterior(
    val entity:String, private val west:Int, private val south:Int, private val east:Int, private val north:Int,
    private val bits:ByteArray
) {
    init {
        require(west>=-1_800_000_000 && west<east && east<=1_800_000_000)
        require(south>=-900_000_000 && south<north && north<=900_000_000)
        require(bits.size==SIZE*SIZE/8 && bits.any { it.toInt()!=0 })
    }

    fun contains(point:GeoPoint):Boolean {
        val x=(point.longitude*1e7-west)*SIZE/(east.toDouble()-west)
        val y=(point.latitude*1e7-south)*SIZE/(north.toDouble()-south)
        if (!(x>=0 && x<SIZE && y>=0 && y<SIZE)) return false
        val cell=y.toInt()*SIZE+x.toInt()
        return (bits[cell ushr 3].toInt() and (1 shl (cell and 7)))!=0
    }

    companion object {
        private const val SIZE=64
        fun read(input:DataInputStream):Map<String,SiteInterior> = buildMap {
            require(input.readInt()==0x4f533631 && input.readUnsignedShort()==SIZE)
            val count=input.readUnsignedShort()
            require(count<=4096)
            repeat(count) {
                val relation=input.readLong()
                val qid=input.readLong()
                require(relation>0 && qid>0)
                val proof=SiteInterior("Q"+qid,input.readInt(),input.readInt(),input.readInt(),input.readInt(),
                    ByteArray(SIZE*SIZE/8).also { input.readFully(it) })
                require(put("r"+relation,proof)==null)
            }
            require(input.read()==-1)
        }
    }
}

/** The older map layers intentionally omit many names (for instance old names,
 * galleries carried only on a relation, or a town crossing the edge of a map).
 * A lookup reads only the relevant blocks, once per visible city. */
internal object PoiCatalogue {
    private data class Chunk(val layer:String, val district:String, val parent:String,
        val offset:Long,val length:Int,val bounds:PlaceBounds?)
    private val metroEvidence=Regex("""(?i)\b(?:metro|subway)\s+station\b|\bstation\s*\((?:metro|subway)\)|站\s*[(（](?:地铁|地鐵|轨道交通|軌道交通)""")
    private val networkFeatures=setOf("taxi","bus_stop","bus_station","parking","gate")
    private val lock = Mutex()
    private val viewLock = Mutex()
    private val viewCache = LinkedHashMap<Chunk,List<Site>>(12,.75f,true)
    @Volatile private var spatial = emptyList<Chunk>()
    @Volatile private var withheldRail = emptySet<String>()
    @Volatile private var interiors = emptyMap<String,SiteInterior>()
    internal fun interior(site:Site)=interiors[site.id]?.takeIf { it.entity==site.entity }
    internal fun withheld(ref:String,kind:String)=ref in withheldRail && kind !in setOf("museum","attraction","ruins")
    @Volatile private var index = emptyMap<String, List<Chunk>>()
    private data class Directory(val rows:Map<String,List<Site>>, val incompatible:Map<String,Set<String>>)
    private val cache = LinkedHashMap<String, Directory>(8, .75f, true)
    // Major cities can evict a full index before both ends of an intercity
    // ticket are drawn. Retain only station names and their proven gates.
    private val ticketCache=LinkedHashMap<String,Map<String,List<Site>>>(12,.75f,true)
    private val campus = Regex("""^(.{2,}?)(?:[东西南北新老本主]馆|.{1,6}校区|文创街区.*)$""")

    fun index(ctx: Context) {
        PhotoReview.load(ctx)
        val assets = ctx.assets.list("cities").orEmpty().toSet()
        interiors=if ("ranges61.pack" in assets) try {
            ctx.assets.open("cities/ranges61.pack").use { src ->
                DataInputStream(GZIPInputStream(src)).use { SiteInterior.read(it) }
            }
        } catch (_:java.io.IOException) { emptyMap() }
        catch (_:IllegalArgumentException) { emptyMap() }
        else emptyMap()
        withheldRail=if ("rail61.tsv" in assets)
            ctx.assets.open("cities/rail61.tsv").bufferedReader().useLines { it.toHashSet() } else emptySet()
        val chunks = listOf("poi61","wiki61","geo61").filter { "$it.bin" in assets && "$it.tsv" in assets }.flatMap { layer ->
            ctx.assets.open("cities/$layer.tsv").bufferedReader().useLines { lines ->
                lines.map {
                    val f = it.split('\t')
                    val bounds=if (f.size<9) null else PlaceBounds(f[5].toDouble(),f[6].toDouble(),f[7].toDouble(),f[8].toDouble())
                    Chunk(layer,f[0].placeKey(),f[1].placeKey(),f[2].toLong(),f[3].toInt(),bounds)
                }.toList()
            }
        }
        val byName = chunks.flatMap { row -> setOf(row.district, row.parent).map { it to row } }
            .groupBy({ it.first }, { it.second }).mapNotNull { (key,rows) ->
                // Ambiguous bare county or district names are not cross-city indexes.
                val parents = rows.map { it.parent }.filter { it!=key }.distinct()
                val accepted = when {
                    PlaceAreas.ambiguous(key) -> emptyList()
                    parents.size<=1 -> rows
                    else -> rows.filter { it.parent==key }
                }
                if (accepted.isEmpty()) null else key to accepted
            }.toMap()
        // A provider may publish an unsuffixed prefecture (e.g. a name ending
        // in 州), while another gives its formal 市/县 name. Merge their chunks;
        // a small secondary index must never shadow the main city index.
        val combined = byName.toMutableMap()
        for ((stem,names) in byName.keys.groupBy { it.adminStem() }) {
            val formal = names.filter { it!=stem }
            val canonical = formal.singleOrNull() ?: formal.singleOrNull { it.endsWith("市") } ?: continue
            val rows = (byName[canonical].orEmpty()+byName[stem].orEmpty()).distinct()
            combined[stem] = rows
            combined[canonical] = rows
        }
        // Qualified district requests are never expanded back to the entire
        // parent. A bare district may also be absent from the legacy layer.
        for ((name,parts) in chunks.filter { it.parent!=it.district }.groupBy { it.parent+it.district }) {
            val area=PlaceAreas.scope(name) ?: continue
            if (area.level==6 && area.city.placeKey()==parts.first().parent &&
                area.name.placeKey()==parts.first().district) combined[name]=parts
        }
        spatial = chunks.filter { it.bounds!=null }
        index = combined
    }

    /** Build keys for retrieval only. Selection independently checks feature kind,
     * branch and exact name; a derived key is not evidence of identity. */
    internal fun add(rows: MutableMap<String, MutableList<Site>>, site: Site) {
        // These transport features may be selected as individual route ends.
        // They never replace a similarly named attraction in the POI search.
        if (site.kind in networkFeatures) return
        val labels = linkedSetOf<String>()
        if (site.parentName.isNotBlank()) {
            val root=site.parentName.placeKey()
            if (!root.usablePlace()) return
            val name=site.name.placeKey()
            for (key in setOf(root,root.basePlace(),if (name.startsWith(root)) name else root+name))
                if (key.usablePlace()) rows.getOrPut(key) { mutableListOf() }.add(site)
            return
        }
        for (raw in listOf(site.name) + site.aliases) {
            val name = raw.placeKey()
            if (!name.usablePlace()) continue
            labels.add(name)
            labels.add(name.basePlace())
            (raw.parentLabel() ?: name.parentLabel())?.let(labels::add)
            if (site.kind in stations && name.endsWith("站")) labels.add(name.dropLast(1))
            labels.addAll(name.indexForms(site.kind))
            if (site.kind == "quarter" && name.endsWith("社区")) labels.add(name.removeSuffix("社区"))
            if (site.kind in setOf("entrance", "exit", "ticket", "visitor")) name.accessSubject()?.let(labels::add)
            campus.matchEntire(name)?.let { labels.add(it.groupValues[1]) }
        }
        for (name in labels) if (name.usablePlace()) rows.getOrPut(name) { mutableListOf() }.add(site)
    }

    internal fun parse(line: String, district: String): Site {
        val f = line.split('\t')
        // An OSM building can carry exactly the same name as the attraction
        // served by its metro station. Resolve the type before any name score.
        val kind=if (f[4] in setOf("site","building","train_station") &&
            (metroEvidence.containsMatchIn(f[6]) || metroEvidence.containsMatchIn(f[7]))) "metro" else f[4]
        return Site(f[0], GeoPoint(f[1].toDouble(), f[2].toDouble()), f[3],
            if (kind in streetKinds) 2 else 1, kind, district, f[5], f[6],
            f[7].split('|').filter { it.isNotBlank() },f.getOrNull(8)?.split('|')?.filter(::realSceneFile).orEmpty(),
            f.getOrNull(9).orEmpty(),f.getOrNull(10).orEmpty())
    }

    private fun key(city: String?): String? = city?.let { if (index.containsKey(it)) it else it.placeKey() }
    fun has(city: String?) = index.containsKey(key(city))
    fun names(city: String?) = synchronized(cache) { cache[key(city)]?.rows }
    fun rejectedIds(city:String,title:String):Set<String> {
        val rejected=synchronized(cache) { cache[key(city)]?.incompatible } ?: return emptySet()
        if (rejected.isEmpty()) return emptySet()
        return title.subjectKeys(city).flatMapTo(hashSetOf()) { rejected[it].orEmpty() }
    }
    fun ticketNames(city:String?)=synchronized(cache) { ticketCache[key(city)] }
    private fun terminals(rows:Map<String,List<Site>>):Map<String,List<Site>> {
        val ids=rows.values.asSequence().flatten().filter { it.kind in stations }.map { it.id }.toHashSet()
        if (ids.isEmpty()) return emptyMap()
        val result=mutableMapOf<String,List<Site>>()
        for ((name,places) in rows) {
            val stops=places.filter { it.id in ids || it.parentId in ids }
            if (stops.isNotEmpty()) result[name]=stops
        }
        return result
    }
    suspend fun load(ctx: Context, city: String?) {
        if (city == null) return
        val key = key(city) ?: return
        val chunks = index[key] ?: return
        if (names(city) != null) return
        lock.withLock {
            if (names(city) != null) return@withLock
            val rows = mutableMapOf<String, MutableList<Site>>()
            val incompatible=mutableMapOf<String,MutableSet<String>>()
            val district=PlaceAreas.proofDistrict(key)
            read(ctx,chunks) { block,sites ->
                val screen=if (block.layer=="wiki61")
                    PlaceAreas.screen(block.parent,block.district,district) else null
                for (site in sites) {
                    if (screen!=null && screen.contradicts(site.point)) {
                        // Keep only enough to reject the same contradictory
                        // source on a later lookup. Never index its coordinate,
                        // aliases, category or files as a usable local place.
                        for (label in listOf(site.name)+site.aliases)
                            incompatible.getOrPut(label.placeKey()) { linkedSetOf() }.add(site.id)
                    } else add(rows,site)
                }
            }
            val stops=terminals(rows)
            synchronized(cache) {
                if (stops.isNotEmpty()) {
                    ticketCache[key]=stops
                    while (ticketCache.size>32 || ticketCache.size>1 && ticketCache.values.sumOf { it.size }>32_000)
                        ticketCache.remove(ticketCache.keys.first())
                }
                cache[key] = Directory(rows,incompatible)
                while (cache.size > 8 || (cache.size > 1 && cache.values.sumOf { it.rows.size } > 42000))
                    cache.remove(cache.keys.first())
            }
        }
    }

    private suspend fun read(ctx:Context,chunks:List<Chunk>,accept:(Chunk,List<Site>)->Unit) {
        for ((layer,blocks) in chunks.groupBy { it.layer }) DataInputStream(ctx.assets.open("cities/$layer.bin")).use { input ->
            var offset=0L
            val coroutine=currentCoroutineContext()
            for (block in blocks.sortedBy { it.offset }) {
                coroutine.ensureActive()
                while (block.offset>offset) {
                    val n=input.skip(block.offset-offset)
                    check(n>0)
                    offset+=n
                }
                check(offset==block.offset)
                val bytes=ByteArray(block.length)
                input.readFully(bytes)
                offset+=block.length
                val sites=GZIPInputStream(bytes.inputStream()).bufferedReader().useLines { lines ->
                    lines.mapIndexed { i,line ->
                        if (i%256==0) coroutine.ensureActive()
                        parse(line,block.district)
                    }.toList()
                }
                accept(block,sites)
            }
        }
    }

    private data class Around(val site:Site,val gap:Double)
    private val rank=compareBy<Around> { it.gap }.thenBy { it.site.id }

    /** Use exact per-block extents for the first pass. Keep this tiny raw cache
     * separate from the city's name index, so panning never evicts a trip's POIs. */
    internal suspend fun nearby(ctx:Context,center:GeoPoint,radius:Double,limit:Int,kinds:Set<String>):List<Site> = viewLock.withLock {
        val coroutine=currentCoroutineContext()
        val results=PriorityQueue(rank.reversed())
        val missing=mutableListOf<Chunk>()
        fun offer(sites:List<Site>) {
            for (site in sites) {
                if (kinds.isNotEmpty() && site.kind !in kinds) continue
                val gap=center.metres(site.point)
                if (gap>radius) continue
                val item=Around(site,gap)
                if (results.size>=limit) {
                    if (rank.compare(item,results.peek())>=0) continue
                    results.remove()
                }
                results.add(item)
            }
        }
        for (block in spatial) {
            coroutine.ensureActive()
            if ((block.bounds?.distanceTo(center) ?: Double.MAX_VALUE)>radius) continue
            val sites=viewCache[block]
            if (sites==null) missing.add(block) else offer(sites)
        }
        read(ctx,missing) { block,sites ->
            if (sites.size<=12_000) {
                viewCache[block]=sites
                while (viewCache.size>12 || viewCache.values.sumOf { it.size }>12_000)
                    viewCache.remove(viewCache.keys.first())
            }
            offer(sites)
        }
        results.sortedWith(rank).map { it.site }
    }
}
