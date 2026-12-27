package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText

/** This identity is an in-process association, never a public lookup. A
 * verified public image in a private import cannot populate a namesake or
 * send a private title to another service. The encrypted result is the sole
 * durable association. Only licensed image bytes use the public cache. */
internal fun stationAlbumKey(trip:String,title:String,kind:ItemType,town:String?,
                             latitude:Double?,longitude:Double?):String? {
    if(trip.isBlank() || trip=="preview" || title.isBlank() || !safeText(title) ||
        kind !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.FOOD,ItemType.HOTEL,ItemType.BUFFER) ||
        town.isNullOrBlank() || !safeText(town) || latitude==null || longitude==null ||
        latitude !in -85.0..85.0 || longitude !in -180.0..180.0 ||
        latitude==0.0 && longitude==0.0)return null
    val fields=listOf(trip,title.trim(),kind.name,town.trim().removeSuffix("市"),
        latitude.toBits().toString(),longitude.toBits().toString())
    return "station/"+fields.joinToString("\u0000").encodeToByteArray().fingerprint()
}

internal fun ItemEntity.stationAlbumKey(trip:TripEntity,hint:String?):String? {
    if(trip.id!=tripId || datum!="WGS84" || sourceType?.substringBefore("｜抵达") !in setOf("ALONG","导入｜ALONG") ||
        unconfirmedCloudPlace() || cloudApproximateAnchor())return null
    return stationAlbumKey(tripId,routeTitle(),type,city ?: hint,latitude,longitude)
}

/** A handle is issued for one accepted revision. Invalidation removes the
 * handle before any late disk reader is allowed to publish its result. */
internal class StationAlbum
internal class StationAlbums(private val invalidate:(Set<String>)->Unit){
    private val live=mutableMapOf<StationAlbum,MutableMap<String,List<OpenPhoto>>>()

    @Synchronized fun open()=StationAlbum().also{live[it]=mutableMapOf()}

    @Synchronized fun close(album:StationAlbum){
        val keys=live.remove(album)?.keys?.toSet().orEmpty()
        if(keys.isNotEmpty())invalidate(keys)
    }

    @Synchronized fun clear(){live.clear()}

    @Synchronized fun add(album:StationAlbum,key:String,photo:OpenPhoto,restored:Boolean){
        val entries=live[album] ?: return
        if(!key.startsWith("station/"))return
        val old=entries[key].orEmpty()
        val next=(old+photo).distinctPictures()
        if(!restored && next==old)return
        entries[key]=next
        invalidate(setOf(key))
    }

    @Synchronized fun at(key:String):List<OpenPhoto> = live.values.flatMap{it[key].orEmpty()}.distinctPictures()
}
