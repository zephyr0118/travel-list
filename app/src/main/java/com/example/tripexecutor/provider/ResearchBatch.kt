package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.Book
import java.time.LocalDate

// A weekday pattern and a season are constraints, not a calendar date.
// In particular "普通周末" gives no authority to choose the next holiday.
// Do not turn distances, trip lengths, prices or years into month/day pairs.
private val dated=Regex("""(?<![\d.])(?:20\d{2}[-/.])?(?:0?[1-9]|1[0-2])[-/.](?:0?[1-9]|[12]\d|3[01])(?![\d.]|\s*(?:天|日游|晚|元|公里|千米|米|小时|分|岁|人|km|h))|[一二三四五六七八九十正腊零〇两\d]+月[一二三四五六七八九十初廿零〇两\d]+|(?:本|下|这)(?:个)?(?:星期|周|礼拜)|[今明后昨]天|[今明后][早晚晨日]|春节|劳动节|五一(?:节|假|出|去|想|期间|长|游|[，。 ]|$)|国庆|中秋|端午|清明|元旦|此刻""")
internal fun String.hasTravelDates()=dated.containsMatchIn(this)
internal fun Exchange.hasDates(book:Book?)=task?.dated==true || question.hasTravelDates() || book?.trip?.startDate!=null ||
    book?.days?.any{it.date!=null}==true || plan?.startDate!=null

/** Topic and date are normalized before grouping *and* lookup. Research for
 * an undated holiday must not silently become a query for tomorrow's tickets. */
internal fun PublicQuestion.forTravel(dates:Boolean):PublicQuestion {
    fun normalize(town:String?):String?{
        if(town==null)return null
        val base=town.adminStem()
        // A city and a county can have the same stem. Removing 县 can
        // silently transplant a station, hotel or weather result.
        return if(base.length>=2 && CityAtlas.center(base)!=null &&
            town=="${base}市")base else town
    }
    val from=normalize(city)
    val destination=normalize(toCity)?.takeUnless{it==from}
    val effective=date?.takeIf{dates && topic !in stableTopics}
    return if(effective==date && from==city && destination==toCity)this
        else copy(date=effective,city=from,toCity=destination)
}

// A parent feature in an external gazetteer may include all its branches in
// the same alias set. Never discard qualifiers when building a fact key.
private val separateFacility=Regex("""(?i)(?:別館|別棟|别馆|本館|分館|新館|号館|号棟|東館|西館|南館|北館|[東西南北正]口|支店|本店|出入口|ターミナル|(?:^|[\s()\-/])(?:annex|branch|terminal|campus|entrance|exit|wing|hall|gate|office|annexe|aile|entrée|sortie|sede|sucursal|eingang|filiale|standort)(?:[\s()\-/]|$))""")

// Some broad gazetteer entries label an access road as an attraction or a
// bridge and list its destination as an alias. A road is not the served
// terminal. Keep its exact name unless we can establish more than an alias.
private val roadLabel=Regex("""(?i)(?:公路|连接线|連接線|高速|道路|匝道|引道|便道|車道|车道|路|街道|大街|步行街|街区|街區|辅道|輔道|高架|隧道|天桥|天橋|橋面|桥面|(?:^|[\s-])(?:road|rd\.?|street|st\.?|highway|expressway|motorway|bypass|ramp|chaussee|chaussée|avenue|boulevard|straße))$""")
internal fun Site.distinctRoadAlias(label:String):Boolean =
    name.normalizedLabel()!=label.normalizedLabel() && (kind in streetKinds ||
        roadLabel.containsMatchIn(name.normalizedLabel()) || roadLabel.containsMatchIn(label.normalizedLabel()))

/** Unify a public display label and its explicit alias only if the local
 * map independently resolves both spellings to the same feature. A station
 * entrance, a branch, a vendor and a named street keep their exact labels. */
internal fun PublicQuestion.byKnownAliases(
    resolve:(String,String)->LocalResolution
):PublicQuestion{
    fun label(town:String?,raw:String):String{
        if(town==null)return raw
        val found=resolve(town,raw)
        val match=found.chosen ?: return raw
        if(match.name==raw || found.issue !in setOf(PlaceIssue.READY,PlaceIssue.REGION) ||
            match.parentId.isNotBlank() || match.parentName.isNotBlank() || !publicName(match.name))return raw
        if(match.distinctRoadAlias(raw) || !raw.sameBranch(match.name) || separateFacility.containsMatchIn(raw.normalizedLabel()) ||
            separateFacility.containsMatchIn(match.name.normalizedLabel()))return raw
        val role=match.name.roleFor(match.kind)
        if(role !in setOf(PlaceRole.SUBJECT,PlaceRole.AREA,PlaceRole.STATION) ||
            raw.roleFor(match.kind)!=role)return raw
        val short=raw.cleanPlace().placeKey()
        val alias=match.aliases.any{it.placeKey()==short}
        val sameName=short in match.name.subjectKeys(town)
        if(!alias && !sameName)return raw
        val confirmed=resolve(town,match.name)
        val other=confirmed.chosen ?: return raw
        if(confirmed.issue !in setOf(PlaceIssue.READY,PlaceIssue.REGION) ||
            other.id!=match.id || other.kind!=match.kind)return raw
        // OSM station names can omit the suffix. Keep the suffix in a
        // transit question to disambiguate it from a city or district.
        if(role==PlaceRole.STATION && raw.endsWith("站") && !match.name.endsWith("站"))return raw
        return match.name
    }
    val a=label(city,place)
    val b=to?.let{label(toCity ?: city,it)}
    if(a==place && b==to || a==b && (toCity==null || city==toCity))return this
    return copy(place=a,to=b)
}

/** Cities explicitly connected by a public transfer in the same task can
 * share a lookup envelope. This is not proof of transport availability and
 * never changes an individual city, topic, direction or cache identity. */
internal data class ResearchPair(val a:String,val b:String){
    fun connects(x:String,y:String)=x==a && y==b || x==b && y==a
}
internal fun PublicQuestion.cityPair():ResearchPair?{
    val end=to ?: return null
    val first=CityAtlas.city(city ?: place) ?: city?.removeSuffix("市") ?: return null
    val last=CityAtlas.city(toCity ?: end) ?: toCity?.removeSuffix("市") ?: return null
    if(first==last)return null
    return ResearchPair(first,last)
}

private fun PublicQuestion.relatedTo(other:PublicQuestion,pairs:Set<ResearchPair>):Boolean{
    // A static viewpoint or indoor map shares the query envelope with
    // dated questions in the same city, never their date or cache key.
    val staticHere=date==null && topic in stableTopics
    val staticThere=other.date==null && other.topic in stableTopics
    if(date!=other.date && !staticHere && !staticThere)return false
    val a=CityAtlas.city(city ?: place) ?: city?.removeSuffix("市")
    val b=CityAtlas.city(other.city ?: other.place) ?: other.city?.removeSuffix("市")
    if(a!=null && a==b)return true
    if(date!=other.date)return false
    if(a!=null && b!=null && place==other.place)return false
    if(to==other.place || other.to==place || to!=null && to==other.to)return true
    // With no city anchor the co-requested questions still share a date
    // and one travel request. Each has a distinct, verifiable section ID.
    if(a==null || b==null)return true
    if(pairs.any{it.connects(a,b)})return true
    val p=CityAtlas.center(a)
    val q=CityAtlas.center(b)
    if(p!=null && q!=null && p.metres(q)<=85_000)return true
    val overlap=listOfNotNull(a,place).any{it.length>=2 && it in other.place} ||
        listOfNotNull(b,other.place).any{it.length>=2 && it in place}
    return overlap
}

/** Group co-requested questions only. Do not invent a city-wide prescan.
 * Require direct relatedness so a chain of short legs cannot merge two
 * distant cities. The expert can still request parallel independent groups. */
internal fun Collection<PublicQuestion>.researchGroups(pairs:Set<ResearchPair> = emptySet()):List<List<PublicQuestion>>{
    val groups=mutableListOf<MutableList<PublicQuestion>>()
    for(q in distinctBy{it.cacheKey}){
        val group=groups.firstOrNull{g->g.all{it.relatedTo(q,pairs)}}
        if(group!=null)group.add(q) else groups.add(mutableListOf(q))
    }
    return groups
}

internal fun List<PublicQuestion>.researchPrompt():String=buildString{
    if(this@researchPrompt.all{it.date==null})appendLine("无出行日期。查常规规则，不假设某一天，不查实时余票。")
    if(this@researchPrompt.any{it.topic=="餐饮分店"})
        appendLine("餐饮问具体店只查该分店。问片区或站点时按所在街区和营业时段找互补的早餐、正餐或小吃候选。每句以具体店名（分店）｜开头，接地址｜、开放｜或菜品简述，分别附对应来源。")
    if(this@researchPrompt.any{it.to!=null})
        appendLine("两站间按可走的全程查，辨清同名异站、运营方、上下车点和换乘路径。跨境含查验流程。低频或停运风险优先查不同通道、其换乘与末段。若有同行票制限制一并标明，不拆查沿途道路。")
    if(this@researchPrompt.any{it.topic=="开放预约"})
        appendLine("涉及开放预约，区分每周例休、临时调整、不同人群购票与免票是否仍需实名预约。分别对应到馆区或入口。")
    if(this@researchPrompt.any{it.topic=="内部路线" || it.topic=="导览地图"})
        appendLine("按现场导览核实可串联的内部节点、方向和出口。单向通行或依赖索道、接驳时，给出停用时可通行的返程节点及限制。")
    this@researchPrompt.forEachIndexed{i,q->
        if(this@researchPrompt.size>1)append("[Q${i+1}] ")
        append(q.subject);append(" · ");append(q.topic)
        q.date?.let{append(" · ");append(it)}
        if(q.date==null && this@researchPrompt.any{it.date!=null})append(" · 常规资料，不套用邻题日期")
        appendLine()
    }
}.trim()

private val marker=Regex("""(?im)(?:^[\t #>*•\-]*|(?=[\[【]Q))(?:\[|【)?Q([1-9]\d*)(?:\]|】|[.:：、])[\t *:：\-]*""")
internal val inlineUrl=Regex("""https?://[^\s)）\]】>]+""")
internal val markdownLink=Regex("""\[([^\]\n]{0,160})]\(https?://[^\s)]*\)""")
internal fun cleanResearchText(raw:String):String {
    return inlineUrl.replace(markdownLink.replace(raw,""),"")
        .replace(Regex("""(?m)^\s*#+\s*"""),"")
        .replace("**","").replace("__","")
        .replace(Regex("""(?m)^\s*[-•]\s+"""),"")
        .replace(Regex("""(?:\(\s*\)|\[\s*])"""),"")
        .replace(Regex("""\s+""")," ").trim()
}

/** Bind even a single question to annotated claims. A response-wide source
 * pool is never a substitute for a citation on the applicable statement. */
internal fun Answer.boundFacts(
    questions:List<PublicQuestion>,now:Long=System.currentTimeMillis(),today:LocalDate=LocalDate.now(),
    clock:java.time.Clock?=null
):Map<String,PublicFact>{
    fun checked(q:PublicQuestion)=if(clock==null)today else q.localDate(clock)
    if(questions.isEmpty())return emptyMap()
    val headers=marker.findAll(value).toList()
    if(questions.size==1 && headers.isEmpty()){
        val first=questions.single()
        val fact=boundSection(first,0,value.length,now,checked(first)) ?: return emptyMap()
        return mapOf(first.cacheKey to fact)
    }
    val ids=headers.map{it.groupValues[1].toIntOrNull()}
    if(questions.size==1 && ids!=listOf(1))return emptyMap()
    val bound=mutableMapOf<String,PublicFact>()
    for((n,header) in headers.withIndex()){
        val ordinal=ids[n] ?: continue
        if(ordinal !in 1..questions.size || ids.count{it==ordinal}!=1)continue
        val start=header.range.last+1
        val end=headers.getOrNull(n+1)?.range?.first ?: value.length
        if(start>=end)continue
        val q=questions[ordinal-1]
        bound[q.cacheKey]=boundSection(q,start,end,now,checked(q)) ?: continue
    }
    return bound
}
