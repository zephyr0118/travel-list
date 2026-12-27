package com.example.tripexecutor.provider

/** Photo-only amendments reviewed 2026-12-27 against the public source
 * records. The repository and navigation keep the original OSM feature.
 * Never infer a media subject from a POI label, district or city alone. */
private data class ReviewedMedia(
    val city:String,val names:Set<String>,val original:String,val current:String,val center:GeoPoint
)
private val reviewedMedia=mapOf(
    "w229531797" to ReviewedMedia("泉州",setOf("开元寺","大开元寺","泉州开元寺","泉州大开元寺"),
        "Q3517481","Q1721819",GeoPoint(24.917327,118.581074)),
    "n3884441391" to ReviewedMedia("北京",setOf("故宫博物院","故宫","北京故宫博物院","北京故宫"),
        "Q5146118","Q2047427",GeoPoint(39.917431,116.390782))
)
internal fun OpenEvidence.reviewedImageSubject(key:String):String?{
    val review=reviewedMedia[placeId] ?: return null
    if(entity!=review.original && entity!=review.current && entity!=placeId)return null
    if(role !in setOf(PlaceRole.SUBJECT,PlaceRole.AREA) || datum!="WGS84")return null
    if(key.substringBefore('|').removeSuffix("市")!=review.city || city.removeSuffix("市")!=review.city ||
        key.substringAfter('|') !in review.names || name !in review.names)return null
    if(GeoPoint(lat,lon).distanceTo(review.center) !in 0.0..35.0)return null
    return review.current
}

internal fun OpenEvidence.permitsImportedImage(key:String,imageSubject:String):Boolean{
    val expected=reviewedImageSubject(key) ?: entity
    return !expected.startsWith("Q") || imageSubject==expected
}
