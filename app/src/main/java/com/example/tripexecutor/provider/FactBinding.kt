package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.safeText
import java.net.URI
import java.time.LocalDate
import kotlinx.serialization.Serializable

/** Link indexes refer to a validated PublicFact.links list. Do not duplicate
 * URLs in the journal or interpret an arbitrary link from the model's prose.
 * A caption is the provider's public page title, never a guarantee of truth. */
@Serializable data class SourceCaption(
    val link:Int,val siteLabel:String,val pageTitle:String?=null,val clause:String
)

internal fun SourceCaption.valid(count:Int)=link in 1..count && siteLabel.length<=120 && safeText(siteLabel) &&
    (pageTitle==null || pageTitle.safePageTitle()==pageTitle) && clause.length<=240 && safeText(clause)

internal fun String.safePageTitle():String?{
    val cleaned=trim().replace(Regex("""\s+""")," ")
    return cleaned.takeIf{it.length in 2..240 && safeText(it) && it.none{c->c in "<>{}"} && "@@" !in it}
}

private enum class PageKind(val label:String) {
    PUBLIC("公共部门页面"),OPERATOR("运营方页面线索"),
    ACCOUNT("乘车或游览记录"),DIRECTORY("站点资料"),OTHER("参考页面")
}
private val outOfScopePage=Regex("""(?i)楼盘|售楼|二手房|租房|地产经纪|房产中介|住宅价格|新房房价|房价走势|房源出售|(?:/|^)(?:loupan|real[-_]?estate|property[-_]?listings|apartments-for-sale)(?:/|[-_.?]|$)""")
private val accommodationPage=Regex("""(?i)订房|订酒店|酒店预订|酒店点评|宾馆预订|房型预订|客房预订|(?:[./]|^)(?:hotels?|lodging|hotel[-_]review|vacation[-_]rental|reservation)(?:[./_?]|$)""")
private val servicePage=Regex("""(?i)班次|首末班|末班车|首班车|直通车|接驳|索道|缆车|景交|线路|调度|车票|发车|交通|乘车|专线|地铁|公交|客运|渡轮|轮渡|时刻表|(?<![a-z])(?:shuttle|buses?|rail|train|ferry|metro|route|timetable|schedule|departure|transfer)(?![a-z])""")
private val operatorPage=Regex("""(?i)运营公告|服务公告|官方(?:网站|平台|发布)|客运集团|公交集团|轨道交通集团|景区管理|景区官网|(?<![a-z])official (?:website|site|schedule|timetable)(?![a-z])""")
private val tripReport=Regex("""(?i)游记|实测|乘车记录|体验分享|游览记录|攻略分享|亲测|(?:/|^)(?:blog|forum|reviews|trip[-_]?report|travellogs|travels|trip[-_]?diary)(?:[./?]|$)""")
private val stationInformation=Regex("""(?i)车站介绍|车站信息|站点介绍|(?:^|/)(?:stations?|station-info)(?:[./?]|$)""")
private val publicOffice=Regex("""(?:^|\.)(?:gov(?:\.[a-z]{2})?|gouv\.fr|go\.jp|go\.kr|go\.th|gob\.[a-z]{2})$""")
private val timeClaim=Regex("""(?<!\d)(?:[01]?\d|2[0-3])[:：][0-5]\d|(?<!\d)(?:[01]?\d|2[0-3]|[〇零一二三四五六七八九十两]{1,3})(?:点|时(?!长|间|内))(?:半|[0-5]?\d分)?""")
private val contractTag=Regex("""^\s*[【\[]?(公告|运营公告|乘车记录|游览记录|待核|替代)[】\]]?\s*[|｜:：]\s*""")

/** Date-shaped text in a URL is a hint, not an asserted publication date.
 * Never infer service validity from a recent retrieval or a government host. */
private data class DateHint(val year:Int,val label:String)
private val calendarHint=Regex("""(?<!\d)((?:19|20)\d{2})[-年/.]?([01]\d)(?:[-月/.]?([0-3]\d))?(?!\d)""")
private val yearHint=Regex("""(?<!\d)((?:19|20)\d{2})\s*年""")
private fun pageDate(title:String,path:String):DateHint?{
    fun parse(text:String,origin:String):DateHint?{
        for(m in calendarHint.findAll(text)){
            val year=m.groupValues[1].toInt()
            val month=m.groupValues[2].toInt()
            val day=m.groupValues[3].toIntOrNull()
            val display=runCatching{
                if(day!=null)LocalDate.of(year,month,day).toString() else java.time.YearMonth.of(year,month).toString()
            }.getOrNull() ?: continue
            return DateHint(year,"$origin 日期线索 $display")
        }
        return null
    }
    return parse(title,"标题") ?: yearHint.find(title)?.groupValues?.get(1)?.let{
        DateHint(it.toInt(),"标题提到 ${it}年")
    } ?: parse(path,"网址")
}
private val dayStamp=Regex("""(?<!\d)((?:19|20)\d{2})[-年/.]([01]?\d)[-月/.]([0-3]?\d)日?(?!\d)""")
private val validity=Regex("""(?:执行|施行|适用|开行|运行|运营|班期|有效|服务期|生效|行驶|开通|发车|时刻表)""")
private val uncertainty=Regex("""待核|未核|未确认|未单列|未公布|未证实|不能套用|不能按|尚不明确|无明确|以当日|仅供参考|不确定|未查到|不可据此|疑似|不适用""")
private val betweenDates=Regex("""\s*(?:至|到|起至|[-~—–－～])\s*""")
private fun String.coversService(date:LocalDate):Boolean{
    if(!validity.containsMatchIn(this) || uncertainty.containsMatchIn(this))return false
    return coversCalendarDay(date)
}

/** A date in a title might just be its publication date. If it does not
 * match the visit, keep the link as a reference without inferring hours. */
internal fun String.conflictingClaimDate(visit:String?):Boolean{
    if(!dayStamp.containsMatchIn(this))return false
    val date=visit?.let{runCatching{LocalDate.parse(it)}.getOrNull()} ?: return true
    return !coversCalendarDay(date)
}

private fun String.coversCalendarDay(date:LocalDate):Boolean{
    val dates=dayStamp.findAll(this).mapNotNull{m->
        val fields=m.groupValues
        val day=runCatching{LocalDate.of(fields[1].toInt(),fields[2].toInt(),fields[3].toInt())}.getOrNull()
        day?.let{m.range to it}
    }.toList()
    if(dates.size==1)return dates.first().second==date
    return dates.zipWithNext().any{(a,b)->
        betweenDates.matches(substring(a.first.last+1,b.first.first)) && date>=a.second && date<=b.second
    }
}

private data class Page(val url:String,val title:String?,val kind:PageKind,val supportsTimetable:Boolean,val hint:DateHint?)
private fun Page.historic(date:LocalDate):Boolean=hint!=null && hint.year<date.year &&
    !title.orEmpty().coversService(date)


private fun PublicQuestion.identifyPage(url:String,title:String?):Page?{
    val host=citationHost(url) ?: return null
    val heading=title?.safePageTitle()
    val path=runCatching{URI(url).path}.getOrNull().orEmpty()
    val hint="$host$path "+heading.orEmpty()
    if(outOfScopePage.containsMatchIn(hint))return null
    if(topic in connectionTopics){
        if(accommodationPage.containsMatchIn(hint) && !servicePage.containsMatchIn(heading.orEmpty()))return null
    }
    val kind=when{
        tripReport.containsMatchIn(hint)->PageKind.ACCOUNT
        stationInformation.containsMatchIn(hint) && !servicePage.containsMatchIn(heading.orEmpty())->PageKind.DIRECTORY
        publicOffice.containsMatchIn(host)->PageKind.PUBLIC
        operatorPage.containsMatchIn(heading.orEmpty())->PageKind.OPERATOR
        else->PageKind.OTHER
    }
    // Being on an agency domain proves nothing about a particular departure.
    // For a directed leg require both endpoints in order, not the reverse
    // timetable. A station directory alone is not an operating notice.
    val anchor=heading?.normalizedLabel()?.replace(" ","").orEmpty()
    val stops=listOfNotNull(place,to).map{it.normalizedLabel().replace(" ","")}
    if(topic in connectionTopics && stationInformation.containsMatchIn(hint) && stops.none{it in anchor})return null
    val directed=stops.size==1 || anchor.indexOf(stops.first())<anchor.lastIndexOf(stops.last())
    val specific=kind in setOf(PageKind.PUBLIC,PageKind.OPERATOR) && directed && stops.all{it in anchor} &&
        servicePage.containsMatchIn(anchor)
    return Page(url,heading,kind,specific,pageDate(heading.orEmpty(),path))
}

private data class Clause(val start:Int,val end:Int,val words:String,val tag:String?)
private val sentenceBreak=Regex("""[。！？；!?;\n]+|\.(?=\s|$)""")
private val bibliographicLine=Regex("""(?i)^(?:资料)?(?:参考资料|资料来源|信息来源|参考链接|参考|来源|链接|出处|sources?|references?)\s*[:：。]*$""")
private val bracketNumbers=Regex("""〔\d+(?:、\d+)*〕|\[\d+(?:,\s*\d+)*]""")


/** Preserve UTF-16 offsets while removing literal citation tokens. Markers
 * after a sentence attach only to that sentence, never to a later answer. */
private fun String.clauses():List<Clause>{
    val plain=StringBuilder(this)
    for(re in listOf(markdownLink,inlineUrl,bracketNumbers))for(m in re.findAll(this)){
        for(i in m.range)plain[i]=' '
    }
    return buildList{
        var lower=0
        fun addThrough(end:Int){
            val raw=plain.substring(lower,end)
            val trimmed=raw.trim().trim('*','①','②','③','④','⑤','⑥','⑦','⑧','⑨','⑩')
            val text=cleanResearchText(trimmed)
            if(text.any{it.isLetterOrDigit()} && !bibliographicLine.matches(text)){
                val start=lower+raw.indexOfFirst{it.isLetterOrDigit()}.coerceAtLeast(0)
                val stop=lower+raw.indexOfLast{it.isLetterOrDigit()}+1
                val tag=contractTag.find(text)
                add(Clause(start,stop,tag?.let{text.removeRange(it.range)} ?: text,tag?.groupValues?.get(1)))
            }
            lower=end
        }
        for(m in sentenceBreak.findAll(plain))addThrough(m.range.last+1)
        addThrough(length)
    }
}

private val departureFrequency=Regex("""(?:约?每(?:隔)?\s*|发车间隔(?:约|为)?\s*)?\d+(?:\s*[-~—–－～至]\s*\d+)?\s*分(?:钟)?(?:\s*(?:发|开)?一\s*(?:班|趟)|\s*/\s*(?:班|趟)|\s*(?:发车|一车|班距))|(?:约?每(?:隔)?|发车间隔(?:约|为)?)\s*\d+(?:\s*[-~—–－～至]\s*\d+)?\s*分钟""")
private val timetableWords=Regex("""首班|末班|时刻表|发班时间|发车时间|发车间隔|运营时段|末次乘|最后乘|最后登|末车|收班""")
private const val PERIOD_LABEL="""(?:非?繁忙(?:时段|時段|时间|時間)?|非?[早晚]?高峰(?:期|时段)?|平峰(?:期|时段)?|低峰(?:期|时段)?|深夜|夜间)"""
private val peakInterval=Regex("""($PERIOD_LABEL)[：: ]*(?:约|为)?\d+(?:\s*[-~—–－～至]\s*\d+)?\s*分(?:钟|鐘)?(?=[。，,、；;\s]|$)""")
private val periodMasks=Regex("""$PERIOD_LABEL(?:约)?间隔待核(?:[\s,，、]+$PERIOD_LABEL(?:约)?间隔待核)+""")
private val clockList=Regex("""(?:时刻待核|间隔待核)(?:[、，, /~—–－～至和或]*(?:时刻待核|间隔待核))+""")
private val genericTimetable=Regex("""时刻和班距待核|时刻待核|间隔待核|首班车?|末班车?|班次|发车时间|发班时间|发车|发班|运行|约|每|至|到|和|或|由|为|从|[、，,:：。；;. /~—–－～]""")
private const val checkTimetable="请在出发前向运营方确认当日发车时间和间隔。"
private fun String.hideTimetable():String{
    val frequency=departureFrequency.replace(this,"间隔待核").replace("约间隔待核","间隔待核")
    val intervals=peakInterval.replace(frequency){it.groupValues[1]+"间隔待核"}
    val masked=timeClaim.replace(periodMasks.replace(intervals,"各时段发车间隔待核"),"时刻待核")
    val compact=clockList.replace(masked){group->when{
        "间隔" !in group.value->"时刻待核"
        "时刻" !in group.value->"间隔待核"
        else->"时刻和班距待核"
    }}
    return if("待核" in compact && genericTimetable.replace(compact,"").isBlank())checkTimetable else compact
}
internal fun String.sanitizeLegacySchedule(topic:String):String {
    if(topic !in connectionTopics || !timeClaim.containsMatchIn(this) && !departureFrequency.containsMatchIn(this) &&
        !peakInterval.containsMatchIn(this))return this
    return "【旧版资料，未能逐条核对班次】"+hideTimetable()
}
private val markerGap=Regex("""[\p{P}\p{Z}\p{No}*\s]*""")

/** Turn one delimited response section into an evidence packet. Merely
 * having a URL anywhere in the response is insufficient, even for a single
 * question. Crossing a section boundary disqualifies an annotation. */
internal fun Answer.boundSection(q:PublicQuestion,begin:Int,end:Int,now:Long,checked:LocalDate):PublicFact?{
    val fragment=value.substring(begin,end)
    val words=fragment.clauses()
    if(words.isEmpty())return null
    val eligible=sources.filter{citationHost(it)!=null}.toSet()
    val byClause=words.associateWith{linkedSetOf<Page>()}
    val selected=linkedMapOf<String,Page>()
    val ambiguous=mutableSetOf<String>()
    val markers=citations.filter{it.url in eligible && it.start>=begin && it.start<it.end && it.end<=end}
        .map{it.copy(start=it.start-begin,end=it.end-begin)}
    val markdown=markdownLink.findAll(fragment).map{it.range}.toList()
    val exact=inlineUrl.findAll(fragment).filter{m->
        m.value in eligible && m.value !in invalidOffsets && citations.none{it.url==m.value}}
        .map{m->
            val range=markdown.firstOrNull{m.range.first in it && m.range.last in it} ?: m.range
            CitationRange(m.value,range.first,range.last+1)
        }.toList()
    for(mark in (markers+exact).sortedBy{it.start}){
        val page=q.identifyPage(mark.url,mark.title) ?: continue
        val annotated=fragment.substring(mark.start,mark.end)
        val literals=inlineUrl.findAll(annotated).map{it.value}.toList()
        if(literals.isNotEmpty() && (literals.size!=1 || literals.first()!=mark.url))continue
        val target=words.filter{it.start<mark.end && it.end>mark.start}
        val attached=if(target.isNotEmpty())target else{
            val previous=words.lastOrNull{it.end<=mark.start} ?: continue
            val gap=bracketNumbers.replace(cleanResearchText(fragment.substring(previous.end,mark.start)),"")
            if(!markerGap.matches(gap))continue
            listOf(previous)
        }
        selected[mark.url]=page
        if(attached.size!=1)ambiguous.add(mark.url)
        for(clause in attached)byClause.getValue(clause).add(page)
    }
    if(selected.isEmpty())return null
    val links=selected.keys.toList()
    val raw=PublicFact.verified(Answer(fragment,meter,sources=links),now,checked) ?: return null
    val captions=mutableListOf<SourceCaption>()
    // Repeated masked departures often encode only one useful fact:
    // the service has no verified timetable. Retain every original link
    // and caption, without making a paragraph of identical placeholders.
    val report=linkedMapOf<String,MutableSet<Int>>()
    for((clause,pages) in byClause){
        val proof=pages.sortedBy{links.indexOf(it.url)}
        val scheduled=q.topic in connectionTopics && (
            timeClaim.containsMatchIn(clause.words) || departureFrequency.containsMatchIn(clause.words) ||
            timetableWords.containsMatchIn(clause.words) || peakInterval.containsMatchIn(clause.words))
        val whenNeeded=q.date ?: checked
        val record=clause.tag=="乘车记录" || clause.tag=="游览记录" ||
            proof.isNotEmpty() && proof.all{it.kind==PageKind.ACCOUNT}
        val distant=proof.isNotEmpty() && proof.all{it.historic(whenNeeded)}
        val ambiguousOnly=proof.isNotEmpty() && proof.all{it.url in ambiguous}
        val qualified=proof.any{page->
            page.supportsTimetable && page.url !in ambiguous && !page.historic(whenNeeded) &&
                (page.title.orEmpty().coversService(whenNeeded) || clause.words.coversService(whenNeeded) ||
                    q.date==null && page.hint?.year==checked.year)
        }
        val tentative=clause.tag=="待核" || uncertainty.containsMatchIn(clause.words) ||
            record || proof.isEmpty() || !qualified
        val label=when{
            scheduled && distant->"往年资料，班次待核"
            distant && q.topic !in stableTopics->"往年资料，仍需核对"
            scheduled && record->"个人记录，班次待核"
            clause.tag=="替代" && scheduled && tentative->"备选，班次待核"
            clause.tag=="替代"->"备选"
            clause.tag=="待核" || proof.isEmpty()->"待核"
            ambiguousOnly->"跨句引用，逐项待核"
            record->"个人记录"
            scheduled && tentative->"班次待核"
            scheduled && q.date==null->"常规时刻，出行日另核"
            proof.any{it.kind==PageKind.PUBLIC}->"部门资料"
            proof.any{it.kind==PageKind.OPERATOR}->"运营资料线索"
            else->""
        }
        val body=if(scheduled && tentative)clause.words.hideTimetable() else clause.words
        val display=if(body==checkTimetable && label=="待核")"班次待核" else label
        val line=if(display.isBlank())body else "【$display】$body"
        val ids=proof.map{links.indexOf(it.url)+1}.distinct()
        report.getOrPut(line){linkedSetOf()}.addAll(ids)
        for(page in proof){
            val index=links.indexOf(page.url)+1
            val summary=when{
                page.url in ambiguous->"跨句引用，未证实单项"
                page.historic(whenNeeded) && q.topic !in stableTopics->page.kind.label+"，往年资料"
                scheduled && tentative->page.kind.label+"，时刻待核"
                else->page.kind.label
            }
            val note=listOfNotNull(summary,page.hint?.label).joinToString(" · ")
            val support=if(scheduled && tentative && page.url !in ambiguous)
                "仅供核查原出处，不能据此乘车。"+clause.words else body
            val excerpt=if(support.length<=220)support else "本句较长，请展开对应段落阅读完整的适用条件"
            captions.add(SourceCaption(index,note,page.title,excerpt))
        }
    }
    val digest=report.keys.joinToString(" ")
    val detail=report.entries.joinToString("\n"){(line,ids)->
        if(ids.isEmpty())line else line+ids.sorted().joinToString("、","〔","〕")
    }
    if(digest.length>3500 || detail.length>3600 || !safeText(detail))return null
    return raw.copy(digest=digest,captioned=detail,refNotes=captions.distinctBy{it.link})
}
