package com.example.tripexecutor.provider

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.floor

/** Independently encoded regional cartography, © OpenStreetMap contributors.
 * This is intentionally a different format from the routable pedestrian graph.
 * The simplified coordinates here are never used for timing or navigation. */
internal data class RegionChunk(val key: Int, val offset: Long, val size: Int) {
    val detailed get() = key >= REGION_DETAIL
    val stride get() = if (detailed) 4 else 1
    val west get() = key % REGION_STRIDE / stride.toDouble()
    val south get() = (key % REGION_DETAIL / REGION_STRIDE) / stride.toDouble()
}

private const val REGION_STRIDE = 4096
private const val REGION_DETAIL = 1 shl 24

internal class RegionTable private constructor(private val entries: IntArray) {
    val count get() = entries.size / 3

    private fun seek(key: Int): Int {
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            if (entries[mid * 3] < key) low = mid + 1 else high = mid
        }
        return low * 3
    }

    /** Bounds may extend over 180 degrees. Do not iterate every world tile. */
    fun chunks(west: Double, south: Double, east: Double, north: Double, detail: Boolean): List<RegionChunk> {
        if (south > north || north < 0 || south > 90 || east < west || east - west > 360) return emptyList()
        val result = mutableListOf<RegionChunk>()
        fun add(level: Int, left: Double, right: Double) {
            if (right < 0 || left > 180) return
            val stride = if (level != 0) 4 else 1
            val x0 = floor(left.coerceAtLeast(0.0) * stride).toInt()
            val x1 = floor(right.coerceAtMost(180.0) * stride).toInt()
            val y0 = floor(south.coerceAtLeast(0.0) * stride).toInt()
            val y1 = floor(north.coerceAtMost(90.0) * stride).toInt()
            for (y in y0..y1) {
                val first = level + y * REGION_STRIDE
                var i = seek(first + x0)
                while (i < entries.size && entries[i] <= first + x1) {
                    result.add(RegionChunk(entries[i], entries[i + 1].toLong(), entries[i + 2]))
                    i += 3
                }
            }
        }
        fun layer(z: Int) {
            add(z, west, east)
            if (west < -180) add(z, west + 360, east + 360)
            if (east > 180) add(z, west - 360, east - 360)
        }
        layer(if (detail) REGION_DETAIL else 0)
        return result.sortedBy { it.offset }
    }

    companion object {
        fun read(input: InputStream): RegionTable {
            DataInputStream(input.buffered()).use { stream ->
                require(stream.readInt() == 0x52493631) // RI61
                val count = stream.readInt()
                require(count in 1..250_000)
                val entries = IntArray(count * 3)
                var previous = -1
                for (i in entries.indices step 3) {
                    val key = stream.readInt()
                    val offset = stream.readInt()
                    val length = stream.readInt()
                    require(key > previous && offset >= 0 && length in 1..8_000_000)
                    previous = key
                    entries[i] = key
                    entries[i + 1] = offset
                    entries[i + 2] = length
                }
                require(stream.read() == -1)
                return RegionTable(entries)
            }
        }
    }
}

internal enum class RegionFeature {
    MOTORWAY, TRUNK, PRIMARY, SECONDARY, TERTIARY, LOCAL,
    METRO, RAIL, RIVER, COAST, WATER, PARK
}

internal interface RegionVisitor {
    fun grid(n: Int)
    fun vertex(kind: RegionFeature, x: Int, y: Int, first: Boolean)
    fun label(priority: Int, x: Int, y: Int, text: String)
}

internal fun decodeRegionalTile(bytes: ByteArray, visitor: RegionVisitor) {
    DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes)).buffered()).use { input ->
        require(input.readInt() == 0x52413631) // RA61
        fun uint(): Int {
            var n = 0
            for (shift in 0..21 step 7) {
                val v = input.readUnsignedByte()
                n = n or ((v and 127) shl shift)
                if (v < 128) return n
            }
            throw IOException("Corrupt regional tile")
        }
        fun delta(): Int {
            val n = uint()
            return (n ushr 1) xor -(n and 1)
        }
        val quant = uint()
        require(quant in 1..65535)
        visitor.grid(quant)
        var x = 0
        var y = 0
        for (kind in RegionFeature.entries) {
            val paths = uint()
            require(paths < 500_000)
            repeat(paths) {
                val count = uint()
                require(count in 2..1_000_000)
                repeat(count) { i ->
                    x += delta()
                    y += delta()
                    require(x in 0..quant && y in 0..quant)
                    visitor.vertex(kind, x, y, i == 0)
                }
            }
        }
        val words = uint()
        require(words < 50_000)
        repeat(words) {
            val priority = input.readUnsignedByte()
            val u = uint()
            val v = uint()
            val length = uint()
            require(priority in 0..9 && u in 0..quant && v in 0..quant && length in 1..512)
            val name = ByteArray(length)
            input.readFully(name)
            visitor.label(priority, u, v, name.decodeToString())
        }
        require(input.read() == -1)
    }
}
