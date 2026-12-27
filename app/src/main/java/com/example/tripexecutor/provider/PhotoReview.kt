package com.example.tripexecutor.provider

import android.content.Context
import java.io.IOException

/** The online caption may name the venue even if the photograph shows
 * something else. A review excludes one known original or thumbnail for
 * that subject only. Never use a filename, a city, or an uploader to reject
 * a whole collection. A replacement with new bytes needs new evidence. */
internal class PhotoReview private constructor(private val rejected:Map<String,Set<String>>) {
    fun excludes(entity:String,original:String,thumbnail:String=""):Boolean {
        for (key in listOfNotNull(original.takeIf { it.length==40 },thumbnail.takeIf { it.length==64 })) {
            val scope=rejected[key] ?: continue
            if ("*" in scope || entity in scope) return true
        }
        return false
    }

    companion object {
        private val feature=Regex("[Qwnr][1-9][0-9]*")
        private val media=Regex("M[1-9][0-9]*")
        private val original=Regex("[0-9a-f]{40}")
        private val thumb=Regex("[0-9a-f]{64}")
        internal fun parse(lines:Sequence<String>):PhotoReview {
            val entries=mutableMapOf<String,MutableSet<String>>()
            for (line in lines.drop(1)) {
                val row=line.split('\t')
                require(row.size==6 && row[1].matches(media) && row[2].matches(original) && row[3].matches(thumb))
                // A foreground portrait is unsuitable for any automatic
                // destination gallery, irrespective of the venue's identity.
                require(if (row[4]=="PORTRAIT") row[0]=="*" else row[0].matches(feature))
                for (i in 2..3) entries.getOrPut(row[i]) { mutableSetOf() }.add(row[0])
            }
            return PhotoReview(entries)
        }

        @Volatile private var policy:PhotoReview?=null
        @Volatile private var invalid=false
        fun load(ctx:Context):PhotoReview? {
            policy?.let { return it }
            if (invalid) return null
            return synchronized(this) {
                policy?.let { return@synchronized it }
                try {
                    ctx.assets.open("cities/photo61.tsv").bufferedReader().useLines { parse(it) }
                        .also { policy=it }
                } catch (_:IOException) {
                    invalid=true
                    null
                } catch (_:IllegalArgumentException) {
                    invalid=true
                    null
                }
            }
        }

        internal fun rejected(entity:String,sourceHash:String)=
            invalid || policy?.excludes(entity,sourceHash)==true
    }
}
