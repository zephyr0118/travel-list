package com.example.tripexecutor.provider

import android.content.Context
import android.content.res.AssetManager
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.PriorityQueue
import java.util.zip.GZIPInputStream
import kotlin.math.*

/** OSM pedestrian extracts, © OpenStreetMap contributors, ODbL 1.0.
 * Format and source metadata: tools/walk_atlas.py, city metadata in the assets/cities folder. */
internal enum class WalkKind(val title: String) {
    SIGHT("看点"), GATE("门或闸口"), WC("卫生间"), REST("休息点"), WHARF("码头"),
    LIFT("索道站"), STATION("交通站点"), LOOKOUT("观景点"), HELP("游客咨询"), WATER("饮水点")
}

internal data class WalkSite(
    val ref: Long,
    val parentRef: Long,
    val point: GeoPoint,
    val kind: WalkKind,
    val name: String,
) {
    val label get() = name.ifBlank { kind.title }
    val osmUrl get() = "https://www.openstreetmap.org/" +
        (if (ref < 0) "way/" else "node/") + abs(ref)
}

internal data class WalkTile(
    val ids: LongArray,
    val points: Array<GeoPoint>,
    val edges: IntArray, // triples of source index, destination index and direction/terrain bits
    val sites: List<WalkSite>,
) {
    companion object {
        fun decode(bytes: ByteArray): WalkTile {
            DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes)).buffered()).use { input ->
                require(input.readInt() == 0x57413631) // WA61
                fun uint(): Long {
                    var v = 0L
                    for (shift in 0..56 step 7) {
                        val b = input.readUnsignedByte()
                        v = v or ((b.toLong() and 127L) shl shift)
                        if (b < 128) return v
                    }
                    error("Invalid tile")
                }
                fun signed(): Long {
                    val v = uint()
                    return (v ushr 1) xor -(v and 1L)
                }
                fun count(max: Int = 120_000) = uint().also { require(it <= max) }.toInt()
                var ref = 0L
                var lat = 0L
                var lon = 0L
                val ids = LongArray(count())
                fun position(a: Long, b: Long) = GeoPoint(a / 1e6, b / 1e6).also {
                    require(it.latitude in -85.0..85.0 && it.longitude in -180.0..180.0)
                }
                val points = Array(ids.size) { i ->
                    ref += uint()
                    ids[i] = ref
                    lat += signed()
                    lon += signed()
                    position(lat, lon)
                }
                val edges = IntArray(count() * 3)
                var a = 0
                for (i in edges.indices step 3) {
                    val flags = count(2_000_000)
                    a += flags ushr 4
                    val b = a + signed().toInt()
                    require(a in ids.indices && b in ids.indices && (flags and 3) != 0)
                    edges[i] = a
                    edges[i + 1] = b
                    edges[i + 2] = flags and 15
                }
                val sites = List(count()) {
                    val id = signed()
                    val parent = signed()
                    val p = position(signed(), signed())
                    val kind = WalkKind.entries[count(WalkKind.entries.lastIndex)]
                    val data = ByteArray(count(1024))
                    input.readFully(data)
                    WalkSite(id, parent, p, kind, data.decodeToString())
                }
                require(input.read() == -1)
                return WalkTile(ids, points, edges, sites)
            }
        }
    }
}

internal data class WalkPath(
    val points: List<GeoPoint>,
    val metres: Int,
    val startOffset: Int,
    val endOffset: Int,
    val stairs: Boolean,
    val slopes: Boolean,
) {
    // A transparent pacing estimate, never counted as a second trip leg.
    val minutes get() = ceil(metres / 60.0).toInt().coerceAtLeast(1)
}

internal data class WalkSuggestion(val start: WalkSite?, val end: WalkSite, val path: WalkPath)

internal data class WalkSeries(val legs: List<WalkPath>) {
    val metres = legs.sumOf { it.metres.toLong() }
    val minutes = ceil(metres / 60.0).toInt()
}

/** A missing segment invalidates the total. Never add a straight-line estimate
 * or count the return walk unless it was actually requested. */
internal suspend fun WalkGraph.through(points: List<GeoPoint>, avoidSteps: Boolean = false): WalkSeries? {
    val legs = mutableListOf<WalkPath>()
    for (i in 1..points.lastIndex) {
        val leg = route(points[i - 1], points[i], avoidSteps) ?: return null
        legs.add(leg)
    }
    return WalkSeries(legs)
}

/** Joins are by OSM node identity. Two levels of a bridge may share coordinates.
 * Directions are for pedestrians, not borrowed from motor traffic. */
internal class WalkGraph(private val tiles: List<WalkTile>) {
    private class Vertex(val p: GeoPoint) {
        val outgoing = mutableListOf<Segment>()
        private var parent: Vertex? = null
        private var size = 1
        fun component(): Vertex {
            var n = this
            while (true) n = n.parent ?: return n
        }
        fun join(other: Vertex) {
            val a = component()
            val b = other.component()
            if (a === b) return
            if (a.size >= b.size) { b.parent = a; a.size += b.size }
            else { a.parent = b; b.size += a.size }
        }
    }
    private class Segment(val a: Vertex, val b: Vertex, val length: Double, val flags: Int)
    private class Visit(val node: Vertex, val length: Double, val flags: Int, val previous: Visit?)
    private class Part(val node: Vertex, val length: Double, val flags: Int)
    private class Snap(val edge: Segment, val t: Double, val point: GeoPoint, val offset: Double) {
        /** Endpoint access follows the same direction as the road. A stop directly
         * on a junction may leave by any permitted way incident to that node. */
        fun connections(departing: Boolean, avoidSteps: Boolean): List<Part> = when {
            t == 0.0 -> listOf(Part(edge.a, 0.0, 0))
            t == 1.0 -> listOf(Part(edge.b, 0.0, 0))
            avoidSteps && edge.flags and 4 != 0 -> emptyList()
            else -> buildList {
                val f = edge.flags
                if (f and (if (departing) 2 else 1) != 0) add(Part(edge.a, edge.length * t, f))
                if (f and (if (departing) 1 else 2) != 0) add(Part(edge.b, edge.length * (1 - t), f))
            }
        }
    }

    val sites = tiles.flatMap { it.sites }.distinctBy { it.ref }
    private val segments by lazy {
        val nodes = hashMapOf<Long, Vertex>()
        val result = mutableListOf<Segment>()
        for (tile in tiles) {
            val ends = Array(tile.ids.size) { i -> nodes.getOrPut(tile.ids[i]) { Vertex(tile.points[i]) } }
            for (i in tile.edges.indices step 3) {
                val a = ends[tile.edges[i]]
                val b = ends[tile.edges[i + 1]]
                val flags = tile.edges[i + 2]
                val edge = Segment(a, b, a.p.metres(b.p), flags)
                a.join(b)
                if (flags and 1 != 0) a.outgoing.add(edge)
                if (flags and 2 != 0) b.outgoing.add(edge)
                result.add(edge)
            }
        }
        result
    }

    fun forEachLink(draw: (GeoPoint, GeoPoint, Int) -> Unit) {
        for (tile in tiles) for (i in tile.edges.indices step 3)
            draw(tile.points[tile.edges[i]], tile.points[tile.edges[i + 1]], tile.edges[i + 2])
    }

    /** A stop can be on the middle of a long mapped segment. Project to the
     * actual segment, not to an arbitrary distant vertex or a straight shortcut. */
    private suspend fun snap(p: GeoPoint, avoidSteps: Boolean): Snap? {
        val factor = cos(Math.toRadians(p.latitude))
        val job = currentCoroutineContext()
        var best: Snap? = null
        var limit = 45.0
        for ((i, edge) in segments.withIndex()) {
            if (i % 256 == 0) job.ensureActive()
            if (avoidSteps && edge.flags and 4 != 0) continue
            val a = edge.a.p
            val b = edge.b.p
            val dx = (b.longitude - a.longitude) * factor
            val dy = b.latitude - a.latitude
            val n = dx * dx + dy * dy
            if (n == 0.0) continue
            val x = (p.longitude - a.longitude) * factor
            val y = p.latitude - a.latitude
            val t = ((x * dx + y * dy) / n).coerceIn(0.0, 1.0)
            val metres = hypot(x - dx * t, y - dy * t) * 111195
            if (metres > limit) continue
            val projected = when (t) {
                0.0 -> a
                1.0 -> b
                else -> GeoPoint(a.latitude + t * dy, a.longitude + t * (b.longitude - a.longitude))
            }
            limit = metres
            best = Snap(edge, t, projected, metres)
            if (metres == 0.0) break
        }
        return best
    }

    /** An area centre may be in a building, a lake, or far from mapped paths.
     * Find another *real* segment a traveller could explicitly preview. Prefer
     * keeping the original start, then keeping the requested end. A component
     * match only prunes the search. The directed route still has to succeed. */
    suspend fun alternative(
        origin: GeoPoint, target: WalkSite, options: List<WalkSite>, avoidSteps: Boolean,
        canMoveStart: Boolean,
    ): WalkSuggestion? {
        val active = currentCoroutineContext()
        val departure = snap(origin, avoidSteps)
        val primary = snap(target.point, avoidSteps)
        val interests = setOf(WalkKind.SIGHT, WalkKind.GATE, WalkKind.WHARF, WalkKind.STATION,
            WalkKind.HELP, WalkKind.LIFT, WalkKind.LOOKOUT)
        val nearby = options.filter {
            it.kind in interests && it.name.isNotBlank() && it.ref != target.ref && it.point != origin
        }.distinctBy { it.ref }
        val components = linkedMapOf<Vertex, MutableList<Pair<WalkSite, Snap>>>()
        for (stop in nearby) {
            active.ensureActive()
            val node = snap(stop.point, avoidSteps) ?: continue
            val component = node.edge.a.component()
            if (departure != null && departure.edge.a.component() === component) {
                val leg = checkedPath(origin, stop.point, departure, node, avoidSteps)
                if (leg != null) return WalkSuggestion(null, stop, leg)
            }
            if (canMoveStart) components.getOrPut(component) { mutableListOf() }.add(stop to node)
        }
        if (!canMoveStart) return null
        fun order(group: List<Pair<WalkSite, Snap>>) = group.sortedBy { it.first.kind != WalkKind.GATE }
        if (primary != null) {
            val group = components[primary.edge.a.component()].orEmpty()
            for ((site, node) in order(group)) {
                active.ensureActive()
                val leg = checkedPath(site.point, target.point, node, primary, avoidSteps)
                if (leg != null) return WalkSuggestion(site, target, leg)
            }
        }
        for (group in components.values) {
            if (group.size < 2) continue
            for ((site, u) in order(group)) for ((end, v) in group) {
                if (site.ref == end.ref || site.name == end.name) continue
                active.ensureActive()
                val leg = checkedPath(site.point, end.point, u, v, avoidSteps)
                if (leg != null) return WalkSuggestion(site, end, leg)
            }
        }
        return null
    }

    /** No path if the graph is incomplete. Never draw a connector to a centroid. */
    suspend fun route(a: GeoPoint, b: GeoPoint, avoidSteps: Boolean = false): WalkPath? {
        if (a == b || !a.canPlot() || !b.canPlot()) return null
        currentCoroutineContext().ensureActive()
        val from = snap(a, avoidSteps) ?: return null
        val to = snap(b, avoidSteps) ?: return null
        return checkedPath(a, b, from, to, avoidSteps)
    }

    private suspend fun checkedPath(
        a: GeoPoint, b: GeoPoint, from: Snap, to: Snap, avoidSteps: Boolean,
    ): WalkPath? {
        val job = currentCoroutineContext()
        job.ensureActive()
        if (from.edge.a.component() !== to.edge.a.component()) return null
        if (from.point == to.point || from.offset + to.offset > max(12.0, a.metres(b) * .35)) return null
        fun result(points: List<GeoPoint>, length: Double, flags: Int): WalkPath? {
            if (length < 1.0) return null
            return WalkPath(points, length.roundToInt(), from.offset.roundToInt(), to.offset.roundToInt(),
                flags and 4 != 0, flags and 8 != 0)
        }
        if (from.edge === to.edge) {
            val flags = from.edge.flags
            val direction = if (from.t < to.t) 1 else 2
            if (flags and direction != 0 && (!avoidSteps || flags and 4 == 0))
                return result(listOf(from.point, to.point), abs(to.t - from.t) * from.edge.length, flags)
        }
        val finish = to.connections(departing = false, avoidSteps = avoidSteps)
        if (finish.isEmpty()) return null
        val best = hashMapOf<Vertex, Double>()
        val queue = PriorityQueue<Visit>(compareBy { it.length })
        fun offer(node: Vertex, length: Double, flags: Int, previous: Visit?) {
            if (length >= (best[node] ?: Double.POSITIVE_INFINITY)) return
            best[node] = length
            queue.add(Visit(node, length, flags, previous))
        }
        val start = Visit(Vertex(from.point), 0.0, 0, null)
        for (part in from.connections(departing = true, avoidSteps = avoidSteps))
            offer(part.node, part.length, part.flags, start)
        var goal: Visit? = null
        while (queue.isNotEmpty()) {
            job.ensureActive()
            val u = queue.remove()
            if (u.length != best[u.node]) continue
            if (u.length >= (goal?.length ?: Double.POSITIVE_INFINITY)) break
            for (part in finish) {
                if (part.node === u.node && u.length + part.length < (goal?.length ?: Double.POSITIVE_INFINITY))
                    goal = Visit(Vertex(to.point), u.length + part.length, u.flags or part.flags, u)
            }
            for (edge in u.node.outgoing) {
                if (avoidSteps && edge.flags and 4 != 0) continue
                val next = if (edge.a === u.node) edge.b else edge.a
                offer(next, u.length + edge.length, u.flags or edge.flags, u)
            }
        }
        val finishVisit = goal ?: return null
        val path = mutableListOf<GeoPoint>()
        for (v in generateSequence(finishVisit) { it.previous })
            if (path.lastOrNull() != v.node.p) path.add(v.node.p)
        return result(path.asReversed(), finishVisit.length, finishVisit.flags)
    }
}

internal data class WalkChunk(val province: String, val offset: Long, val size: Int)

/** A sorted table uses three primitive integers per geographic cell.
 * Chunk descriptors are materialised only for the requested neighbourhood. */
internal class WalkIndex private constructor(private val regions: List<Region>) {
    private class Region(val name: String) {
        private var entries = IntArray(3 * 128)
        private var count = 0

        fun add(tile: Int, offset: Int, size: Int) {
            require(offset >= 0 && size in 1..2_000_000)
            require(count == 0 || entries[3 * (count - 1)] < tile)
            val i = count * 3
            if (i == entries.size) entries = entries.copyOf(entries.size * 2)
            entries[i] = tile
            entries[i + 1] = offset
            entries[i + 2] = size
            count++
        }

        fun seal() { if (entries.size != count * 3) entries = entries.copyOf(count * 3) }

        fun append(y: IntRange, x: IntRange, out: MutableList<WalkChunk>) {
            if (count == 0 || key(y.last, x.last) < entries[0] ||
                key(y.first, x.first) > entries[(count - 1) * 3]) return
            for (row in y) {
                val first = key(row, x.first)
                val last = key(row, x.last)
                var low = 0
                var high = count
                while (low < high) {
                    val mid = (low + high) ushr 1
                    if (entries[mid * 3] < first) low = mid + 1 else high = mid
                }
                var i = low * 3
                while (i < count * 3 && entries[i] <= last) {
                    out += WalkChunk(name, entries[i + 1].toLong(), entries[i + 2])
                    i += 3
                }
            }
        }
    }

    fun nearby(y: IntRange, x: IntRange): List<WalkChunk> = buildList {
        if (!x.isEmpty() && !y.isEmpty()) for (region in regions) region.append(y, x, this)
    }

    companion object {
        private fun key(y: Int, x: Int) = y * 40_000 + x
        private fun number(line: String, start: Int, end: Int): Int {
            require(start < end)
            var n = 0
            for (i in start until end) {
                val v = line[i] - '0'
                require(v in 0..9 && n <= (Int.MAX_VALUE - v) / 10)
                n = n * 10 + v
            }
            return n
        }

        fun read(lines: Sequence<String>): WalkIndex {
            // This table is opened on the first park view. Avoid creating
            // five substrings and a temporary collection for every cell.
            val chunks = linkedMapOf<String, Region>()
            var previous: Region? = null
            for (line in lines) {
                val a = line.indexOf('\t')
                val b = line.indexOf('\t', a + 1)
                val c = line.indexOf('\t', b + 1)
                val d = line.indexOf('\t', c + 1)
                require(a > 0 && b > a && c > b + 1 && d > c)
                val region = previous?.takeIf {
                    it.name.length == c - b - 1 && line.regionMatches(b + 1, it.name, 0, it.name.length)
                } ?: line.substring(b + 1, c).let { name -> chunks.getOrPut(name) { Region(name) } }
                val y = number(line, 0, a)
                val x = number(line, a + 1, b)
                require(y <= 9000 && x <= 18000)
                region.add(key(y, x), number(line, c + 1, d), number(line, d + 1, line.length))
                previous = region
            }
            chunks.values.forEach { it.seal() }
            return WalkIndex(chunks.values.toList())
        }
    }
}

/** Only neighbourhood graphs are decoded. Short-lived display surfaces share
 * the underlying assets and bounded tile cache. */
internal object WalkAtlas {
    private val lock = Mutex()
    @Volatile private var index: WalkIndex? = null
    val indexed: Boolean get() = index != null
    private val decoded by lazy {
        object : LruCache<WalkChunk, WalkTile>(3 * 1024 * 1024) {
            override fun sizeOf(key: WalkChunk, value: WalkTile): Int =
                64 + value.ids.size * 64 + value.edges.size * 4 + value.sites.size * 240
        }
    }

    private fun loadIndex(assets: AssetManager): WalkIndex {
        index?.let { return it }
        return assets.open("walk61/index.tsv").bufferedReader().useLines { WalkIndex.read(it) }
            .also { index = it }
    }

    private fun InputStream.advance(n: Long) {
        var remaining = n
        while (remaining > 0) {
            val moved = skip(remaining)
            if (moved <= 0) throw IOException("Truncated walk tile")
            remaining -= moved
        }
    }

    suspend fun around(ctx: Context, a: GeoPoint, b: GeoPoint = a, margin: Double = .006): WalkGraph? {
        if (a.metres(b) > 3000 || a.latitude !in -85.0..85.0 || b.latitude !in -85.0..85.0 ||
            a.longitude !in -180.0..180.0 || b.longitude !in -180.0..180.0) return null
        return withContext(Dispatchers.IO) {
            lock.withLock {
                val grid = try { loadIndex(ctx.assets) } catch (_: IOException) { return@withLock null }
                catch (_: IllegalArgumentException) { return@withLock null }
                fun cells(u: Double, v: Double) =
                    floor((min(u, v) - margin) * 100).toInt()..floor((max(u, v) + margin) * 100).toInt()
                val chunks = grid.nearby(cells(a.latitude, b.latitude), cells(a.longitude, b.longitude))
                if (chunks.isEmpty()) return@withLock null
                val tiles = mutableListOf<WalkTile>()
                val pending = chunks.filter { ref ->
                    val known = decoded.get(ref)
                    if (known != null) tiles.add(known)
                    known == null
                }
                try {
                    for ((area, refs) in pending.groupBy { it.province }) {
                        ctx.assets.open("walk61/$area.bin", AssetManager.ACCESS_RANDOM).use { file ->
                            var offset = 0L
                            for (ref in refs) {
                                ensureActive()
                                file.advance(ref.offset - offset)
                                val bytes = ByteArray(ref.size)
                                DataInputStream(file).readFully(bytes)
                                offset = ref.offset + ref.size
                                val tile = WalkTile.decode(bytes)
                                tiles.add(tile)
                                decoded.put(ref, tile)
                            }
                        }
                    }
                    WalkGraph(tiles)
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
        }
    }
}
