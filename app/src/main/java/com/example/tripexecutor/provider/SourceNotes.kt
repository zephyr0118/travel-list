package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.safeText
import java.security.MessageDigest
import java.time.LocalDate

internal data class ResearchNote(val content:String,val links:List<String>)
private val numberMark=Regex("""〔\d+(?:、\d+)*〕""")
internal fun ResearchNote.modelContent():String=numberMark.replace(content,"")

/** A literal middle dot can belong to a venue name or a branch label.
 * Parse the topic next to its actual applicability field on the right. */
private val serviceDay=Regex("""(?:常规情况|\d{4}-\d{2}-\d{2})""")
internal fun String.researchHeader():List<String>{
    val parts=substringBefore('\n').split(" · ")
    val split=parts.indices.lastOrNull{it>0 && parts[it] in researchTopics &&
        parts.getOrNull(it+1)?.matches(serviceDay)==true} ?: return parts
    return if(split==1)parts else listOf(parts.take(split).joinToString(" · "))+parts.drop(split)
}

internal fun ResearchNote.fingerprint():String {
    val key=content+"\n"+links.joinToString("\n")
    return MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).take(16)
        .joinToString(""){"%02x".format(it)}
}

/** Keep historical citations visible for the owner. Reusing them as planning
 * inputs is a separate decision based on the original retrieval time, not
 * process restart, user opening time or date of a later cache hit. */
internal fun Exchange.usableResearch(now:Long=System.currentTimeMillis(),today:LocalDate=LocalDate.now(),
                                     guideOnly:Boolean=false):List<ResearchNote>{
    if(research.isBlank())return emptyList()
    val prior=task?.observedFacts.orEmpty()
    val keys=mutableSetOf<String>()
    return research.researchNotes().asReversed().filter{note->
        // An uncited in-memory weather reading or schedule calculation needs
        // a new local check. Their own caches are independently time-limited.
        if(note.links.isEmpty())return@filter false
        val header=note.content.researchHeader()
        val topic=header.getOrNull(1) ?: return@filter false
        if(topic !in researchTopics)return@filter false
        val subject=header.take(3).joinToString(" · ")
        if(!keys.add(subject))return@filter false
        // A legacy citation without an original retrieval time stays
        // readable. It cannot establish currency, even for stable topics.
        val id=note.fingerprint()
        val stamp=prior[id] ?: return@filter guideOnly &&
            topic in stableTopics && header.getOrNull(2)=="常规情况"
        val date=header.getOrNull(2)?.takeUnless{it=="常规情况"}?.let{
            runCatching{LocalDate.parse(it)}.getOrNull() ?: return@filter false
        }
        val expiry=task?.observedExpiry?.get(id)
        stamp>0 && now>=stamp && if(expiry==null)now-stamp<researchTtl(topic,date,today)
            else now<expiry && now-stamp<researchTopics.getValue(topic)
    }.asReversed().map{note->
        val id=note.fingerprint()
        if(guideOnly && id !in prior)
            note.copy(content=note.content.replaceFirst("\n","\n旧版静态导览参考，时效未核，不据此确认开放与通行。"))
        else if(task?.sourceDetails?.containsKey(id)==true)note
        else {
            val header=note.content.substringBefore('\n')
            val topic=header.researchHeader().getOrNull(1).orEmpty()
            val raw=note.content.substringAfter('\n',"")
            val checked=raw.sanitizeLegacySchedule(topic)
            if(checked==raw)note else note.copy(content=header+"\n"+checked)
        }
    }
}

internal fun PublicQuestion.withoutRepeatedSubject(digest:String):String{
    val split=digest.indexOfFirst{it=='：' || it==':'}
    if(split<2 || split==digest.lastIndex)return digest
    fun compact(value:String)=value.filterNot{it.isWhitespace()}.replace("→","至")
    val name=compact(digest.take(split))
    val labels=listOf(subject,listOfNotNull(place,to).joinToString("至"))
    return if(labels.any{compact(it)==name})digest.substring(split+1).trimStart() else digest
}

/** A public lookup stores one or more plain text lines followed by the
 * corresponding HTTPS citations. Never turn a URL in free prose into an
 * action. An unsupported legacy reference cannot become a new launch target. */
internal fun String.researchNotes():List<ResearchNote>{
    val entries=mutableListOf<ResearchNote>()
    val lines=mutableListOf<String>()
    val refs=linkedSetOf<String>()
    fun flush(){
        if(lines.isNotEmpty() || refs.isNotEmpty())entries.add(ResearchNote(lines.joinToString("\n"),refs.toList()))
        lines.clear()
        refs.clear()
    }
    for(raw in lineSequence()){
        val line=raw.trim()
        if(line.isEmpty())continue
        if(line.startsWith("https://")){
            if(citationHost(line)!=null)refs.add(line)
            continue
        }
        val header=line.researchHeader()
        if(refs.isNotEmpty() || header.getOrNull(1) in researchTopics &&
            header.getOrNull(2)?.matches(serviceDay)==true)flush()
        val content=line.replace("getOpenFacts","看点").replace("resolvePoi","地点")
            .replace("checkSchedule","日程").replace("getForecast","天气").replace("findLicensedPhotos","图片")
            .replace(Regex("""^\[R[0-9]+]\s*"""),"")
        if(content.isNotBlank() && safeText(content))lines.add(content)
    }
    flush()
    return entries
}

/** Never cut a cited block, since a trailing condition can reverse it. The
 * highest-ranked fact is included in full even if it exceeds the soft budget.
 * Skip later long blocks without starving shorter facts with a different use. */
internal fun Sequence<String>.completeExcerpts(budget:Int,separator:String):String{
    val kept=linkedSetOf<String>()
    var remaining=budget
    for(content in this){
        if(content.isBlank() || content in kept)continue
        val weight=content.length+if(kept.isEmpty())0 else separator.length
        if(kept.isNotEmpty() && weight>remaining)continue
        kept.add(content)
        remaining-=weight
        if(remaining<=0)break
    }
    return kept.joinToString(separator)
}

/** Bind detail to the same entity and applicable date, not just any line
 * containing a shorter museum or restaurant name. The source block contains
 * the digest as well as the subject, so station suggestions get real details. */
internal fun List<ResearchNote>.forVisit(g:Gap,date:String?):String {
    if(isEmpty())return ""
    val city=g.city?.trim()?.takeIf{it.isNotBlank()}
    val title=g.item.title.trim()
    if(title.isBlank() || !safeText(title))return ""
    val labels=linkedSetOf(title)
    // Free-form aliases on a proposal cannot vouch for a different branch.
    // Only the same reciprocal, locally verified name used by lookup may
    // rejoin a citation to its destination.
    if(city!=null && publicName(city) && publicName(title) && CityAtlas.indexed.value){
        val q=PublicQuestion(title,city,"内部路线",null)
        val known=runCatching{q.byKnownAliases{town,label->CityAtlas.match(town,label)}}.getOrNull()
        known?.place?.let(labels::add)
    }
    val towns=listOfNotNull(city,city?.removeSuffix("市")?.takeIf{it.length>=2}).distinct()
    val names=buildSet{
        for(label in labels){
            if(city==null || towns.any{label.startsWith(it,ignoreCase=true)})add(label.normalizedLabel())
            for(town in towns){
                add("$town $label".normalizedLabel())
                if(town.last().code>=0x3000)add("$town$label".normalizedLabel())
            }
        }
    }
    data class Excerpt(val lane:Int,val exactDate:Boolean,val detail:String)
    val facts=mutableListOf<Excerpt>()
    for(note in this){
        if(note.links.isEmpty())continue
        val header=note.content.researchHeader()
        if(header.first().normalizedLabel() !in names)continue
        val topic=header.getOrNull(1)
        if(topic in researchTopics) {
            val whenChecked=header.getOrNull(2)
            if(whenChecked!=null && whenChecked!="常规情况" && whenChecked!=date)continue
        }
        val rank=when(topic){
            "临时公告"->0
            "开放预约"->1
            "内部路线","导览地图"->2
            "展览","取景","历史文化"->3
            "交通入口","站内接驳"->4
            else->5
        }
        val detail=note.modelContent().substringAfter('\n',note.content.substringAfter(" · ",""))
        if(detail.isNotBlank() && safeText(detail))facts.add(Excerpt(rank,date!=null && header.getOrNull(2)==date,detail))
    }
    // A long admission notice must not consume the only route or exhibit
    // description. Keep one whole block for each distinct purpose, prefer
    // the applicable day, then spend the remaining space on other material.
    val sorted=facts.sortedWith(compareBy<Excerpt>{it.lane}.thenByDescending{it.exactDate})
    val selected=sorted.filter{it.lane<=3}.distinctBy{it.lane}.mapTo(linkedSetOf()){it.detail}
    if(selected.isEmpty())return sorted.asSequence().map{it.detail}.completeExcerpts(620,"。")
    val first=selected.joinToString("。")
    return (sequenceOf(first)+sorted.asSequence().map{it.detail}.filterNot{it in selected}).completeExcerpts(620,"。")
}
