package com.example.tripexecutor.ui

import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.provider.MapSearchSource
import com.example.tripexecutor.provider.PlaceResult
import kotlinx.serialization.json.*

private val privateLocation=Regex("""[\r\n<>=@%:/+;]|[0-9]{7,}|(?:路|街|道|弄|巷)\s*\d+号|住宅|小区|私人|住址|门牌|订单|我家|手机号|公寓楼|[0-9]室|联系方式""")
private val publicKinds=setOf("SIGHTSEEING","SHOPPING","FOOD","HOTEL","ACTIVITY","TRANSIT","TRANSPORT")
private val choiceId=Regex("""[a-zA-Z0-9_.:-]{1,128}""")

internal fun publicEditorInput(name:String,city:String):Boolean =
    name.trim().length in 2..76 && city.trim().length in 2..40 && listOf(name,city).all{
        safeText(it) && !privateLocation.containsMatchIn(it) && !it.personalTravelData() &&
            !forbiddenCredential.containsMatchIn(it)
    }

internal fun placeSearchRequest(name:String,city:String,kind:String):CloudRequest {
    require(publicEditorInput(name,city))
    val body=buildJsonObject{
        put("name",name.trim())
        put("city",city.trim())
        put("kind",kind.takeIf{it in publicKinds}.orEmpty())
    }
    return CloudRequest("POST","/places",body.toString().encodeToByteArray())
}

/** Each choice is independent. Neither order nor a single hit implies approval. */
internal fun JsonObject.editorChoices(city:String):List<PlaceResult> {
    val records=get("candidates") as? JsonArray ?: error("地点列表无效")
    val state=cloudString("status")
    require(state=="missing" && records.isEmpty() || state=="choices" && records.size in 1..6)
    return records.mapNotNull{entry->
        val row=entry as? JsonObject ?: return@mapNotNull null
        fun label(key:String,max:Int)=row.cloudString(key)?.takeIf{
            it.isNotBlank() && it.length<=max && it==it.cloudMessage(max) && safeText(it) &&
                it.none(Char::isISOControl) && "://" !in it && !it.personalTravelData() &&
                !forbiddenCredential.containsMatchIn(it)
        }
        val town=label("city",48)?.takeIf{it.sameReceiptArea(city)} ?: return@mapNotNull null
        val title=label("name",96) ?: return@mapNotNull null
        val id=row.cloudString("id")?.takeIf(choiceId::matches) ?: return@mapNotNull null
        val attribution=label("source",138) ?: return@mapNotNull null
        val geo=row.wgsPoint() ?: return@mapNotNull null
        val address=listOfNotNull(town,label("district",48)).distinct().joinToString(" · ")
        PlaceResult(id,title,address,geo,MapSearchSource.ALONG,attribution)
    }.distinctBy { it.id }
}
