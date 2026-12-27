package com.example.tripexecutor.provider

import android.content.Context
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream

/** A public administrative outline, independent from the public POI being
 * resolved. Only wholly enclosed cells can confirm a point's jurisdiction.
 * This type deliberately exposes neither a destination nor a centre point. */
internal class CountyProof(
    private val lookup:String, val area:PlaceArea, private val grid:SiteInterior
) {
    init { require(area.id==grid.entity && area.level==6) }

    fun contains(city:String,point:GeoPoint):Boolean =
        city==lookup && !PlaceAreas.blocked(city) && grid.contains(point)
}

/** Directory only, around 85 kB for the whole country. No global array of
 * district masks is created at launch. Fetch one small gzip member on demand. */
internal class CountyGrids private constructor(
    private val directory:ByteBuffer,private val offsets:IntArray
) {
    private fun search(id:Long):Int {
        var lo=0
        var hi=offsets.lastIndex-1
        while (lo<=hi) {
            val mid=(lo+hi) ushr 1
            val value=directory.getLong(mid*ROW)
            when {
                value<id -> lo=mid+1
                value>id -> hi=mid-1
                else -> return mid
            }
        }
        return -1
    }

    internal fun cell(id:String,open:()->DataInputStream):SiteInterior? {
        if (!id.startsWith('r')) return null
        val num=id.drop(1).toLongOrNull() ?: return null
        val n=search(num)
        if (n<0) return null
        val start=n*ROW
        val compressed=ByteArray(offsets[n+1]-offsets[n])
        open().use { input ->
            var remaining=offsets[n].toLong()
            while (remaining>0) {
                val skipped=input.skip(remaining)
                require(skipped>0)
                remaining-=skipped
            }
            input.readFully(compressed)
        }
        val mask=ByteArray(512)
        DataInputStream(GZIPInputStream(compressed.inputStream())).use { input ->
            input.readFully(mask)
            require(input.read()==-1)
        }
        return SiteInterior(id,directory.getInt(start+8),directory.getInt(start+12),
            directory.getInt(start+16),directory.getInt(start+20),mask)
    }

    companion object {
        private const val ROW=26
        private const val PATH="cities/county61.bin"
        private val recent=LinkedHashMap<String,SiteInterior>(16,0.75f,true)
        private var catalog:CountyGrids?=null
        private var unavailable=false

        internal fun read(input:DataInputStream):CountyGrids {
            require(input.readInt()==0x43543631 && input.readUnsignedShort()==64)
            val count=input.readUnsignedShort()
            require(count in 1..8192)
            val index=ByteBuffer.wrap(ByteArray(count*ROW).also { input.readFully(it) })
            val offsets=IntArray(count+1)
            offsets[0]=8+index.limit()
            var last=0L
            for (n in 0 until count) {
                val key=index.getLong(n*ROW)
                val size=index.getShort(n*ROW+24).toInt() and 0xffff
                require(key>last && size in 20..1024)
                offsets[n+1]=offsets[n]+size
                last=key
            }
            return CountyGrids(index,offsets)
        }

        /** Called on an IO dispatcher for a disputed map viewport or when a
         * local place is missing. A malformed member proves nothing. */
        fun proof(ctx:Context,city:String):CountyProof? {
            val area=PlaceAreas.proofDistrict(city) ?: return null
            return synchronized(recent) {
                if (unavailable) return@synchronized null
                try {
                    val directory=catalog ?: ctx.assets.open(PATH).use { stream ->
                        read(DataInputStream(stream)).also { catalog=it }
                    }
                    val mask=recent[area.id] ?: directory.cell(area.id) {
                        DataInputStream(ctx.assets.open(PATH))
                    }?.also {
                        recent[area.id]=it
                        if (recent.size>16) recent.remove(recent.keys.first())
                    } ?: return@synchronized null
                    CountyProof(city,area,mask)
                } catch (_:IOException) {
                    if (catalog==null) unavailable=true
                    null
                } catch (_:IllegalArgumentException) {
                    if (catalog==null) unavailable=true
                    null
                }
            }
        }
    }
}
