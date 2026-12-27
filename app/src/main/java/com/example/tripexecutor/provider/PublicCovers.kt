package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType

/** Original Commons thumbnails with per-file credits in covers61/CREDITS.tsv.
 * These files contain no user attachments. They never create a map location. */
data class PublicCover(
    val entity:String,val path:String,val title:String,val author:String,val license:String,
    val terms:String,val source:String,val bytes:Int,val sha256:String,val year:Int?,val city:String,
    val originalSha1:String,val sourceId:String
)

private data class CoverIndex(val records:Map<String,PublicCover>,val cities:Set<String>)
@Volatile private var covers:CoverIndex?=null
internal val publicCovers:Map<String,PublicCover> get()=covers?.records.orEmpty()
private val coverCities:Set<String> get()=covers?.cities.orEmpty()

/** Read the same signed asset that supplies the visible photo credit.
 * Publish the immutable index once. No source URL is fetched here. */
@Synchronized internal fun loadPublicCovers(ctx:Context) {
    if(covers!=null)return
    // Bad or unavailable image credits disable these covers. Keep the
    // separate gazetteer and users' saved positions available regardless.
    covers=try { readCoverIndex(ctx) } catch(_:java.io.IOException) {
        CoverIndex(emptyMap(),emptySet())
    } catch(_:IllegalArgumentException) {
        CoverIndex(emptyMap(),emptySet())
    }
}

private fun readCoverIndex(ctx:Context):CoverIndex {
    val records=linkedMapOf<String,PublicCover>()
    val qid=Regex("""Q[1-9]\d*""")
    val identifier=Regex("""[nwrQ][1-9]\d*""")
    val terms=Regex("""CC (BY(?:-SA)?) (2\.0|2\.5|3\.0|4\.0)""")
    ctx.assets.open("covers61/CREDITS.tsv").bufferedReader().useLines { rows->
        rows.drop(1).filter{it.isNotEmpty()}.forEach{row->
            val r=row.split('\t')
            require(r.size==19 && identifier.matches(r[1]) && (qid.matches(r[0]) || r[0]==r[1]))
            val license=requireNotNull(terms.matchEntire(r[4])).groupValues
            require(r[5]=="https://creativecommons.org/licenses/${license[1].lowercase()}/${license[2]}/")
            require(r[6].startsWith("https://commons.wikimedia.org/wiki/File:") && r[3].isNotBlank())
            require(r[1] !in records)
            records[r[1]]=PublicCover(r[0],"covers61/${r[0]}.jpg",r[2],r[3],r[4],r[5],r[6],
                r[11].toInt(),r[10],r[14].ifEmpty{null}?.toInt(),r[17],r[8],r[7])
        }
    }
    return CoverIndex(records,records.values.mapTo(hashSetOf()){it.city.removeSuffix("市").placeKey()})
}

private fun coverTown(raw:String?):String? {
    if (raw.isNullOrBlank()) return null
    val town=CityAtlas.localName(raw) ?: return null
    if (town.removeSuffix("市").placeKey() in coverCities) return town
    val scope=PlaceAreas.scope(raw) ?: PlaceAreas.serviceArea(raw.trim()) ?: return null
    return town.takeIf { scope.city.removeSuffix("市").placeKey() in coverCities ||
        scope.name.removeSuffix("市").placeKey() in coverCities }
}

/** Read only the local administrative/POI blocks needed for this catalogue.
 * No city drawing, map routes or external requests are started here. */
suspend fun ensureCoverReady(ctx:Context,town:String?):Boolean {
    if (town.isNullOrBlank()) return false
    if(covers==null)kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){loadPublicCovers(ctx)}
    if (!CityAtlas.indexed.value) {
        val simple=town.trim().removeSuffix("市")
        if (simple.all { it in '一'..'龥' } && simple.length<=4 &&
            simple.placeKey() !in coverCities && !simple.endsWith("县") &&
            !simple.endsWith("区") && !simple.endsWith("旗") && !town.trim().endsWith("市")) return false
        CityAtlas.index(ctx)
    }
    val key=coverTown(town) ?: return false
    if (PoiCatalogue.names(key)==null) Districts.load(ctx,key)
    return PoiCatalogue.names(key)!=null
}

internal fun LocalResolution.publicCover():PublicCover? = creditedPicture(publicCovers)

/**
 * A city sheet and the offline directory can represent one monument with
 * different IDs. Reuse an image for the directory entry only when it names
 * the same entity AND explicitly links that reviewed file. The photo must
 * never be a reason to infer identity, lower the matching bar or move a pin.
 */
internal fun LocalResolution.creditedPicture(records:Map<String,PublicCover>):PublicCover? {
    val site=chosen ?: return null
    val subject=verifiedCoverId() ?: return null
    records[site.id]?.let { return it.takeIf { photo->photo.entity==subject } }
    if(!subject.startsWith("Q") || site.id!=subject || site.entity!=subject ||
        site.files.isEmpty() || site.parentId.isNotBlank() || alternative!=null) return null
    return records.values.singleOrNull{it.entity==subject}?.takeIf { it.title in site.files }
}

fun ItemEntity.publicCover(city:String?=null):PublicCover? {
    if (type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY) || latitude!=null || longitude!=null ||
        sourceType?.substringBefore("｜")?.trim()=="手动落点" || !CityAtlas.indexed.value) return null
    val town=coverTown(this.city?.ifBlank { null } ?: city) ?: return null
    if (!isPublicPlace(town,title.trim())) return null
    return CityAtlas.match(town,title,type=type).publicCover()
}
