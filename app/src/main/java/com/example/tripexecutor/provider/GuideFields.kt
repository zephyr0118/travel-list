package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.safeText
import kotlinx.serialization.json.*

/** Optional, piggybacked on an already-needed guide. No new lookup,
 * verification round or retry. Only whole locally bound clauses are ever
 * copied, never text, prices, hours or a URL supplied by this response. */
internal const val GUIDE_FIELDS="""若本站有 〔资料n〕，可在 visits 同级加 "fields":[[站序号,资料序号,"预约或开放或票价或入口"]]，最后一项只填一个分类名。只给单一含义明确、适用于本站的整句分类，不抄原文，不截掉限制。无合适内容省略。"""

private val sourcePrefix=Regex("""^【[^】]{1,28}】""")
private val alreadyStructured=Regex("""^(?:地址|开放|预约|入口|票价|闭馆|最后入场|安检余量|步行耗时)\s*[｜|：:]""")
private enum class GuideField(val label:String,val context:Regex) {
    BOOKING("预约",Regex("预约|预订|订票|购票|实名|选时段|放票|取号|预约码|線上預約|預訂")),
    HOURS("开放",Regex("营业|开放|开馆|闭馆|休馆|开门|闭园|休息日|開放|開館|休館|營業")),
    PRICE("票价",Regex("票价|门票|免票|免費|免费|收费|票價|門票|\\d\\s*(?:元|港币|日圆|日元|欧元|英镑)|[¥€£]")),
    ENTRANCE("入口",Regex("入口|进门|入园|进馆|入馆|检票口|售票口|大门|[东西南北正]门|入園|入館|大門"))
}
private fun ParsedItem.has(field:GuideField)=when(field){
    GuideField.BOOKING->bookingNote!=null
    GuideField.HOURS->openingHoursRaw!=null
    GuideField.PRICE->priceNote!=null
    GuideField.ENTRANCE->entranceNote!=null
}
private fun ParsedItem.add(field:GuideField,display:String)=when(field){
    GuideField.BOOKING->copy(bookingNote=display)
    GuideField.HOURS->copy(openingHoursRaw=display)
    GuideField.PRICE->copy(priceNote=display)
    GuideField.ENTRANCE->copy(entranceNote=display)
}

private fun TravelEvidence.advisory():String?{
    if(fromPlace!=null || topic !in setOf("开放预约","临时公告","展览","交通入口"))return null
    val body=sourcePrefix.replaceFirst(fact,"").trim()
    if(!safeText(body) || body.length !in 4..320 || alreadyStructured.containsMatchIn(body) ||
        fact.conflictingClaimDate(applicableDate) || pageTitle.orEmpty().conflictingClaimDate(applicableDate))return null
    return if(tentative)"待核 · $body" else body
}

internal class GuideFields(private val index:EvidenceIndex){
    private data class Option(val statement:TravelEvidence,val allowed:Set<GuideField>,val date:String?)
    private val candidates=mutableMapOf<Pair<Int,Int>,Option>()
    fun rules(base:String)=if(candidates.isEmpty())base else base+"\n"+GUIDE_FIELDS

    /** Mark only text that was already going into this exact request. */
    fun mark(slot:Int,gap:Gap,date:String?,facts:String):String{
        if(facts.isBlank() || "〔资料" in facts)return facts
        var label=0
        var result=facts
        for(proof in index.guideFacts(gap.item,gap.city,date).distinctBy{it.fact}){
            val display=proof.advisory() ?: continue
            if(proof.fact !in result)continue
            val fields=GuideField.entries.filter{!gap.item.has(it) && it.context.containsMatchIn(display)}.toSet()
            if(fields.isEmpty())continue
            label++
            candidates[slot to label]=Option(proof,fields,date)
            result=result.replaceFirst(proof.fact,"〔资料$label〕"+proof.fact)
        }
        return result
    }

    /** Discard ambiguous labels. A malformed optional classification does
     * not invalidate the independently verified time steps. */
    fun apply(raw:String,rows:ParsedDay):ParsedDay{
        if(candidates.isEmpty())return rows
        val selections=runCatching{
            Json.parseToJsonElement(raw.trim().removePrefix("```json").removeSuffix("```").trim())
                .jsonObject["fields"] as? JsonArray
        }.getOrNull() ?: return rows
        val verified=selections.mapNotNull{node->
            val r=node as? JsonArray ?: return@mapNotNull null
            if(r.size!=3)return@mapNotNull null
            val slot=(r[0] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val id=(r[1] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val label=(r[2] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val ref=candidates[slot to id] ?: return@mapNotNull null
            val field=ref.allowed.singleOrNull{it.label==label} ?: return@mapNotNull null
            val item=rows.items.getOrNull(slot-1) ?: return@mapNotNull null
            if(item.guidance.isEmpty() || ref.statement !in index.guideFacts(item,item.city ?: rows.city,ref.date))
                return@mapNotNull null
            Triple(slot,field,ref.statement)
        }.distinct().groupBy{it.first to it.second}
        return rows.copy(items=rows.items.mapIndexed{i,s->
            var item=s
            for(field in GuideField.entries){
                if(item.has(field))continue
                val value=verified[i+1 to field]?.singleOrNull()?.third?.advisory() ?: continue
                item=item.add(field,value)
            }
            item
        })
    }
}

/** Preserve the original three-way merge. A new advisory must correspond
 * exactly to a retained clause, and cannot overwrite a user-supplied value. */
internal fun ParsedItem.isGuideOf(original:ParsedItem):Boolean{
    val projection=copy(guidance=original.guidance,priceNote=original.priceNote,
        bookingNote=original.bookingNote,openingHoursRaw=original.openingHoursRaw,entranceNote=original.entranceNote)
    if(projection!=original)return false
    val allowed by lazy{original.evidence.mapNotNull{it.advisory()}.toSet()}
    fun permitted(old:String?,fresh:String?)=old==fresh || old==null && fresh!=null && fresh in allowed
    return permitted(original.priceNote,priceNote) && permitted(original.openingHoursRaw,openingHoursRaw) &&
        permitted(original.entranceNote,entranceNote) && permitted(original.bookingNote,bookingNote)
}
