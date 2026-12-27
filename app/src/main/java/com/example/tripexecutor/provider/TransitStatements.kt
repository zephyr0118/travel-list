package com.example.tripexecutor.provider

import com.example.tripexecutor.data.*

/** A broad attraction-to-attraction lookup can explicitly describe
 * boarding and alighting at differently named stops. An ordered statement
 * may be shown as a lead, never as a fare, measured duration, platform,
 * gate, operating window or a dated service. No fuzzy title matching. */
private val stationPunctuation=Regex("""[\s“”‘’「」『』"']""")
private val stationQualifier=Regex("""^(.+站)\((终点|现场确认|[^(),，]+方向)\)$""")
private val stripStatus=Regex("""^【[^】]{1,16}】""")
private val disputed=Regex("""备选|反向|回程另|往返|相反|往年|停运|撤销|停开|暂未|待核|未核|已取消|不要|并非|未开通|不再|误乘|勿乘|不可乘|乘错|曾经|此前|为例|原线路""")
private val lineCode=Regex("""(?<![a-z0-9])([a-z]?\d{1,4}(?:路|号线))""")
private val genericStops=setOf("火车","汽车","高铁","公交","地铁","总站","首末","始发","终点")
private fun String.boardingText()=normalizedLabel().replace(stationPunctuation,"")
private fun String.linesMentioned()=lineCode.findAll(this).map{it.groupValues[1]}.toSet()

private fun String.stationStem(bus:Boolean,fact:String):String?{
    var name=boardingText()
    val qualifier=stationQualifier.matchEntire(name)
    if(qualifier!=null){
        val claim=qualifier.groupValues[2]
        if(claim!="现场确认" && claim !in fact)return null
        name=qualifier.groupValues[1]
    }
    val stem=when{
        name.endsWith("公交站")->if(bus)name.dropLast(3) else return null
        name.endsWith("地铁站")->if(!bus)name.dropLast(3) else return null
        name.endsWith("站")->name.dropLast(1)
        else->return null
    }
    return stem.takeIf{it.length>=2 && it !in genericStops}
}

private fun ParsedItem.traces(body:String,expected:Set<String>):String?{
    if(disputed.containsMatchIn(body))return null
    val fact=body.boardingText().replace(stripStatus,"").trimEnd('。','.')
    if('。' in fact || ';' in fact || "换乘" in fact.replace("免换乘","").replace("无需换乘",""))return null
    val bus=subtype=="bus"
    val expectedLine=fact.linesMentioned().singleOrNull() ?: return null
    if(bus!=expectedLine.endsWith("路") || expected.isNotEmpty() && expectedLine !in expected)return null
    if(!bus && "地铁" !in fact && "轨道交通" !in fact)return null
    val from=boarding?.stationStem(bus,fact) ?: return null
    val to=dropoff?.stationStem(bus,fact) ?: return null
    if(from==to)return null
    val mode=if(bus)"公交" else "地铁"
    val stop="(?:(?:$mode|终点)?站|终点)?"
    val origin=Regex("""(?:^|[→:,]|入口[|]|从|到|在|于|到达|步行至)${Regex.escape(from)}$stop(?:乘(?:坐)?|上车)""")
        .findAll(fact).singleOrNull() ?: return null
    val destination=Regex("""(?:^|[→:,]|直达|终点|到达|至|到|或)${Regex.escape(to)}${stop}下车""")
        .findAll(fact).singleOrNull() ?: return null
    if(origin.range.last>=destination.range.first || fact.indexOf(expectedLine)>destination.range.first)return null
    return expectedLine
}

internal fun ParsedItem.stationReferences(
    town:String,followingTown:String?,date:String?,articles:List<CitedStatement>,now:Long
):List<TravelEvidence>{
    if(alternative || type !in setOf(ItemType.TRANSPORT,ItemType.TRANSIT) ||
        subtype !in setOf("bus","metro") || boarding==null || dropoff==null ||
        followingTown!=null && !sameTown(town,followingTown))return emptyList()
    val expected=(service.orEmpty()+" "+title).boardingText().linesMentioned()
    if(expected.size>1 || !service.isNullOrBlank() && expected.isEmpty())return emptyList()
    val found=articles.mapNotNull{article->
        val ref=article.source
        val proof=article.proof
        if(ref.to==null || ref.topic !in setOf("交通入口","站内接驳") ||
            !sameTown(town,ref.city) || !sameTown(town,ref.toCity ?: ref.city) || ref.date!=date ||
            proof.topic!=ref.topic || proof.applicableDate!=date || proof.fromPlace!=ref.place ||
            proof.toPlace!=ref.to || proof.checked!=ref.checked || !proof.currentFor(date,now))return@mapNotNull null
        val line=traces(proof.fact,expected) ?: return@mapNotNull null
        val basis=listOfNotNull("沿途站点参考",proof.basis).joinToString(" · ").take(160)
        val lead=proof.copy(tentative=true,basis=basis)
        Triple(ref.place,ref.to,line) to lead
    }
    // Independent sources for the same query and line are fine. Competing
    // routes or contexts must stay in the research notes for comparison.
    if(found.map{it.first}.distinct().size!=1)return emptyList()
    return found.map{it.second}.distinct()
}
