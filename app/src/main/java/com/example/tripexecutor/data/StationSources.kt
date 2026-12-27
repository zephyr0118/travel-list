package com.example.tripexecutor.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A citation stays attached to the adopted stop, even if the draft, cache or
 * conversation is deleted. Dates and lifetimes are never rebased on import.
 * A previous stop's identity is useful only for a direct walk. Its ID would
 * not survive a trip copy. Nothing here is a lookup key or a booking state.
 */
@Serializable
internal data class StationSources(
    val entries:List<TravelEvidence>,
    val previousName:String?=null,
    val previousCity:String?=null,
    val restored:Boolean=false,
    val edited:Boolean=false,
    val version:Int=1
) {
    fun stored():String=Json.encodeToString(this)

    companion object {
        fun decode(value:String):StationSources {
            // Keep a single Room row well inside Android's cursor window,
            // including when a backup supplies the JSON rather than the app.
            require(value.length<=MAX_BYTES && value.encodeToByteArray().size<=MAX_BYTES)
            val result=Json.decodeFromString<StationSources>(value)
            require(result.version==1 && result.entries.isNotEmpty() && result.entries.all{it.valid()})
            return result
        }

        // A single citation is at most a few KiB. This bound is on the
        // serialized item, never the number of topics, tools or searches.
        private const val MAX_BYTES=768*1024

        fun forStop(item:ParsedItem,source:String?,previous:ParsedItem?,city:String?):String? {
            val entries=item.evidence.filter{it.valid()}.distinct()
            if(entries.isEmpty())return null
            val linked=item.type!=ItemType.TRANSIT && item.type!=ItemType.TRANSPORT && entries.any{it.fromPlace!=null}
            val origin=previous?.takeIf{linked}
            val encoded=StationSources(entries,origin?.title?.trim(),origin?.let{it.city ?: city},
                restored=source!=ParserType.ALONG.name).stored()
            require(encoded.encodeToByteArray().size<=MAX_BYTES){"此站资料过大，请分开保存"}
            return encoded
        }
    }
}

internal fun ItemEntity.stationSources()=travelEvidence?.let{value->
    runCatching{StationSources.decode(value)}.getOrNull()
}

internal fun ItemEntity.importedSources():String?=travelEvidence?.let{value->
    StationSources.decode(value).copy(restored=true).stored()
}
