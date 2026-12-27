package com.example.tripexecutor.provider

import android.content.Context
import android.content.res.AssetManager
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** A run ends at a blocked or missing node. Two runs of the same way may
 * therefore be completely disconnected, even if their names are identical. */
internal data class StreetNode(val id: Long, val point: GeoPoint)
internal data class StreetRun(val way: Long, val flags: Int, val nodes: List<StreetNode>)
internal data class StreetPage(val first: Long, val offset: Long, val size: Int)

/** Deduplicate geometry reads across the map, leg cards and navigation.
 * An empty list records a known, filtered-out way. An IO failure is not a
 * negative finding. Bounded by both table entries and point count. */
internal class StreetRunCache(private val maxNodes: Int = 16_384) {
    private val lock = Mutex()
    private val entries = LinkedHashMap<Long, List<StreetRun>>(64, .75f, true)
    private var nodes = 0

    suspend fun get(
        ids: Set<Long>, load: suspend (Set<Long>) -> List<StreetRun>,
    ): List<StreetRun> = lock.withLock {
        val missing = ids.filterTo(mutableSetOf()) { it !in entries }
        val fresh = if (missing.isEmpty()) emptyMap() else load(missing).groupBy { it.way }
        val result = mutableListOf<StreetRun>()
        for (way in ids.sorted()) {
            val rows = entries[way] ?: fresh[way].orEmpty().also { runs ->
                entries[way] = runs
                nodes += runs.sumOf { it.nodes.size }
            }
            result.addAll(rows)
        }
        val oldest = entries.values.iterator()
        while ((nodes > maxNodes || entries.size > 512) && oldest.hasNext()) {
            nodes -= oldest.next().sumOf { it.nodes.size }
            oldest.remove()
        }
        result
    }
}

/** Only numeric public OSM identifiers and geometry are cached. Name
 * comparisons are in-memory, local-only and do not retain the query. */
internal object StreetIndex {
    private const val FILE = "walk61/streets.bin"
    @Volatile private var names: StreetNames? = null
    private val namesLock = Mutex()
    private val geometry = StreetRunCache()

    suspend fun named(context: Context, title: String): Set<Long> = withContext(Dispatchers.IO) {
        try {
            val keys = names ?: namesLock.withLock {
                names ?: context.assets.open("walk61/streetkeys.bin").use {
                    StreetNames.read(it).also { table -> names = table }
                }
            }
            keys.find(title)
        } catch (_: IOException) {
            emptySet()
        } catch (_: IllegalArgumentException) {
            emptySet()
        }
    }

    /** A named street may also be classified as an attraction. Verify the
     * actual nearby public way before marking the label as area-only. */
    suspend fun resolve(
        context: Context, title: String, local: LocalResolution, city: String?, anchors: List<GeoPoint>,
        choiceId: String? = null, landmark: GeoPoint? = null, knownNames: Set<Long>? = null,
    ): StreetSelection? {
        val exact = knownNames ?: named(context, title)
        val refs = local.candidates.asSequence().filter { it.kind in streetKinds && it.id.startsWith("w") }
            .mapNotNull { it.id.drop(1).toLongOrNull() }.toSet() + exact
        if (refs.isEmpty()) return null
        return selectStreet(title, local, exact, load(context, refs), anchors, CityAtlas.center(city), choiceId, landmark)
    }

    suspend fun load(context: Context, refs: Set<Long>): List<StreetRun> = withContext(Dispatchers.IO) {
        if (refs.isEmpty()) return@withContext emptyList()
        try {
            geometry.get(refs) { absent ->
                context.assets.open(FILE, AssetManager.ACCESS_RANDOM).use { read(it, absent) }
            }
        } catch (_: IOException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    suspend fun read(input: InputStream, refs: Set<Long>): List<StreetRun> {
        val stream = DataInputStream(input)
        require(stream.readInt() == 0x53493631) // SI61
        val count = stream.readInt()
        require(count in 1..100_000)
        val firstOffset = 8L + 16L * count
        var end = firstOffset
        var previous = 0L
        val pages = List(count) {
            val page = StreetPage(stream.readLong(), stream.readInt().toLong(), stream.readInt())
            require(page.first > previous && page.offset == end && page.size in 1..2_000_000)
            previous = page.first
            end += page.size
            page
        }
        val wanted = refs.map { id ->
            val index = pages.binarySearchBy(id) { it.first }
            if (index < 0) -index - 2 else index
        }.filter { it >= 0 }.toSortedSet()
        var position = firstOffset
        val result = mutableListOf<StreetRun>()
        for (index in wanted) {
            currentCoroutineContext().ensureActive()
            val page = pages[index]
            while (position < page.offset) {
                val n = stream.skip(page.offset - position)
                if (n <= 0) throw EOFException("Truncated street index")
                position += n
            }
            val bytes = ByteArray(page.size)
            stream.readFully(bytes)
            position += page.size
            decode(bytes, page.first, pages.getOrNull(index + 1)?.first ?: Long.MAX_VALUE, refs, result)
        }
        return result
    }

    private fun decode(
        bytes: ByteArray, first: Long, end: Long, refs: Set<Long>, rows: MutableList<StreetRun>,
    ) {
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes)).buffered()).use { input ->
            require(input.readInt() == 0x53573631) // SW61
            fun uint(): Long {
                var n = 0L
                for (shift in 0..56 step 7) {
                    val b = input.readUnsignedByte()
                    n = n or ((b.toLong() and 127) shl shift)
                    if (b < 128) return n
                }
                throw IOException("Invalid street number")
            }
            fun signed(): Long {
                val n = uint()
                return (n ushr 1) xor -(n and 1L)
            }
            var way = 0L
            val count = uint().also { require(it in 1L..160L) }.toInt()
            repeat(count) { i ->
                val next = way + uint()
                require(next > way && next < end && (i > 0 || next == first))
                way = next
                val code = uint()
                val flags = (code and 15L).toInt()
                val parts = code ushr 4
                require(flags and 3 != 0 && parts in 1L..20_000L)
                val keep = way in refs
                repeat(parts.toInt()) {
                    val n = uint().also { require(it in 2L..100_000L) }.toInt()
                    val points = if (keep) ArrayList<StreetNode>(n) else null
                    var ref = 0L
                    var lat = 0L
                    var lon = 0L
                    repeat(n) {
                        ref += signed()
                        lat += signed()
                        lon += signed()
                        require(ref > 0 && lat in -85_000_000L..85_000_000L && lon in -180_000_000L..180_000_000L)
                        points?.add(StreetNode(ref, GeoPoint(lat / 1e6, lon / 1e6)))
                    }
                    if (points != null) rows.add(StreetRun(way, flags, points))
                }
            }
            require(input.read() == -1)
        }
    }
}


/** The national OSM POI classification can call a named pedestrian street an
 * attraction, a quarter, or a road. Exact-name matches only retrieve way IDs.
 * A geographic check against the resolved area or nearby stops is still required. */
internal class StreetNames private constructor(private val table: ByteArray) {
    fun find(title: String): Set<Long> {
        if (title.length !in 2..110) return emptySet()
        val name = Normalizer.normalize(title.trim(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256").digest(name.encodeToByteArray())
        fun compare(index: Int): Int {
            for (i in 0 until 12) {
                val delta = (table[16 * index + i].toInt() and 255) - (digest[i].toInt() and 255)
                if (delta != 0) return delta
            }
            return 0
        }
        var low = 0
        val count = table.size / 16
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (compare(mid) < 0) low = mid + 1 else high = mid
        }
        return buildSet {
            while (low < count && compare(low) == 0) {
                var way = 0L
                for (i in 12..15) way = (way shl 8) or (table[16 * low + i].toLong() and 255L)
                add(way)
                low++
            }
        }
    }

    companion object {
        fun read(stream: InputStream): StreetNames {
            val input = DataInputStream(stream)
            require(input.readInt() == 0x534b3631) // SK61
            val count = input.readInt()
            require(count in 1..500_000)
            val data = ByteArray(count * 16)
            input.readFully(data)
            require(input.read() == -1)
            return StreetNames(data)
        }
    }
}
