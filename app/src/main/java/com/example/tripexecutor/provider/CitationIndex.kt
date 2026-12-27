package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*
import java.time.LocalDate
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.Serializable

/** A named, approved public lookup. No prompt, address, user coordinates,
 * personal identifier, private attachment or URL is copied into this key. */
@Serializable data class CitationSubject(
    val city:String,val place:String,val topic:String,val checked:String,
    val date:String?=null,val to:String?=null,val toCity:String?=null
)

internal fun PublicQuestion.citationSubject(checked:String):CitationSubject?=
    city?.let{CitationSubject(it,place,topic,checked,date?.toString(),to,toCity)}

private fun CitationSubject.questionOrNull()=runCatching{
    PublicQuestion(place,city,topic,date?.let(LocalDate::parse),to,toCity)
}.getOrNull()

/** A visible research note does not grant permission to attach a source.
 * The successful tool receipt must belong to that exact lookup, date, city
 * and ordered pair. Never derive a subject or a timestamp from prose. */
internal fun CitationSubject.matchesReceipt(artifact:String?,recorded:Long?,expiry:Long?):Boolean{
    val question=questionOrNull() ?: return false
    if(artifact!=question.cacheKey || recorded==null || expiry==null || recorded<=0 ||
        expiry<=recorded || expiry-recorded>researchTopics.getValue(topic))return false
    val read=Instant.ofEpochMilli(recorded)
    val first=read.atOffset(ZoneOffset.ofHours(-12)).toLocalDate()
    val last=read.atOffset(ZoneOffset.ofHours(14)).toLocalDate()
    return runCatching{LocalDate.parse(checked) in first..last}.getOrDefault(false)
}

internal data class CitedStatement(val source:CitationSubject,val proof:TravelEvidence)
private val diningClaim=Regex("""^(?:【[^】]{1,28}】)?\s*([^｜|]{2,60})\s*[｜|]\s*(地址|开放|入口|预约|票价|最后入场|闭馆|菜品)\s*[｜|：:]""")

/** A station or neighbourhood lookup can return several individual
 * restaurants. Accept only a separately cited, explicitly named line.
 * Never attach the whole area's findings to every venue in that area. */
private fun CitationSubject.serviceTarget(assertion:String):CitationSubject{
    if(topic!="餐饮分店" || to!=null)return this
    val label=diningClaim.find(assertion)?.groupValues?.getOrNull(1)?.trim() ?: return this
    if(!publicName(label) || !label.placeKey().usablePlace())return this
    return copy(place=label)
}
private val supportedLine=Regex("""^(.+)〔([0-9]+(?:、[0-9]+)*)〕$""")
private val caveat=Regex("""未核|待核|未证实|待查|暂无|未披露|另核|未确认|已过期|停运|停开|暂停|另行|临时|未单列|未查到|不能确认|有待|过往|旧版|不确定|不详|尚未|假设|可能|以前|往年|原定|试行""")
private val noAction=Regex("""(?:已[为帮]?你|预订成功|已下单|已付款|已买票|已出票|已购票|已预约成功|发送验证码|填写密码|下载附件)""")

/** Recreate references from the persisted source block. Only locally
 * generated numbered references on one statement count. A link to an old
 * timetable is retained for review, never used for an automated cutoff. */
internal fun CitationSubject.claims(
    note:ResearchNote,captions:List<SourceCaption>,expiry:Long,now:Long
):List<CitedStatement>{
    if(now>=expiry || captions.isEmpty() || note.links.isEmpty())return emptyList()
    val q=questionOrNull() ?: return emptyList()
    if(!note.content.startsWith(q.query+" · "+checked+" 检索摘要"))return emptyList()
    val byNumber=captions.filter{it.valid(note.links.size)}.associateBy{it.link}
    return buildList{
        for(line in note.content.lineSequence().drop(1)){
            val mark=supportedLine.matchEntire(line.trim()) ?: continue
            val assertion=mark.groupValues[1].trim()
            if(noAction.containsMatchIn(assertion))continue
            val target=serviceTarget(assertion)
            for(no in mark.groupValues[2].split('、')){
                val id=no.toIntOrNull() ?: continue
                val caption=byNumber[id] ?: continue
                val basis=caption.siteLabel
                if("跨句引用" in basis)continue
                // A self-described official website is a lead. Its title
                // alone cannot certify a booking cutoff or street address.
                val heading=caption.pageTitle.orEmpty()
                val named=(heading+" "+assertion).placeKey()
                val formal=basis.startsWith("公共部门页面") && target.place.placeKey() in named &&
                    (to==null || to.placeKey() in named)
                val caution=!formal || heading.conflictingClaimDate(date) || assertion.conflictingClaimDate(date) ||
                    caveat.containsMatchIn(assertion) || caveat.containsMatchIn(basis) ||
                    assertion.startsWith("【个人记录") || assertion.startsWith("【备选")
                val evidence=TravelEvidence(topic,assertion,note.links[id-1],checked,date,
                    caption.pageTitle,basis,caution,expiry,if(to!=null)place else null,to)
                if(evidence.currentFor(date,now))add(CitedStatement(target,evidence))
            }
        }
    }
}

internal class EvidenceIndex(turn:Exchange,private val clock:Clock=Clock.systemUTC()){
    private val observed=linkedMapOf<CitationSubject,List<CitedStatement>>()
    private val permitted=turn.category=="对话" && !turn.protectedResearchInput() && turn.task?.tripId==null
    var revision:Int=0
        private set
    init{
        val task=turn.task
        if(permitted && task!=null && task.sourceSubjects.isNotEmpty()){
            val now=clock.millis()
            for(note in turn.usableResearch(now,LocalDate.now(clock))){
                val id=note.fingerprint()
                val subject=task.sourceSubjects[id] ?: continue
                val expiry=task.observedExpiry[id] ?: continue
                if(!subject.matchesReceipt(task.sourceReceipts[id],task.observedFacts[id],expiry))continue
                observed[subject]=subject.claims(note,task.sourceDetails[id].orEmpty(),expiry,now)
            }
        }
    }
    fun accept(observation:Observation){
        if(!permitted || !observation.useful || observation.stage!=PlanningStage.SEARCH)return
        val subject=observation.subject ?: return
        val expiry=observation.expiresAt ?: return
        if(!subject.matchesReceipt(observation.artifact,observation.factTime,expiry) ||
            requireNotNull(observation.factTime)>clock.millis())return
        val note=observation.block?.researchNotes()?.singleOrNull()?.takeIf{it.links==observation.links} ?: return
        val fresh=subject.claims(note,observation.refNotes,expiry,clock.millis())
        if(observed[subject]==fresh)return
        // A later lookup supersedes a previous statement about this exact
        // public subject, route, topic and date, even if the answer was unclear.
        observed.keys.removeAll{it.copy(checked=subject.checked)==subject}
        observed[subject]=fresh
        revision++
    }
    fun enrich(plan:StructuredItinerary,task:PlanningTask?):StructuredItinerary{
        if(!permitted || task?.hasImages==true)return plan
        val now=clock.millis()
        val active=observed.values.flatten().filter{now<(it.proof.expiresAt ?: 0L)}
        if(active.isEmpty())return plan
        return plan.withCitedDetails(active,task,now)
    }

    /** The guide may classify a sentence we have already shown it. Check
     * the receipt independently of any text held in an adopted/shared row. */
    fun guideFacts(item:ParsedItem,city:String?,date:String?):List<TravelEvidence>{
        if(!permitted || city==null || item.evidence.isEmpty())return emptyList()
        val now=clock.millis()
        return observed.values.asSequence().flatten().filter{row->
            val q=row.source
            q.to==null && q.date==date && sameTown(q.city,city) && q.place.placeKey()==item.title.placeKey() &&
                row.proof in item.evidence && row.proof.currentFor(date,now)
        }.map{it.proof}.distinct().toList()
    }
}
