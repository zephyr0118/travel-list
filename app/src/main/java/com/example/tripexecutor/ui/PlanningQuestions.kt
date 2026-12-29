package com.example.tripexecutor.ui

import androidx.compose.runtime.*
import com.example.tripexecutor.domain.safeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable internal data class PlanQuestion(
    val title:String, val kind:String="text", val options:List<String> = emptyList(), val hint:String=""
)
@Serializable internal data class QuestionDay(val day:String,val activity:String)
@Serializable internal data class PlanningQuestions(
    val questions:List<PlanQuestion>,val schedule:List<QuestionDay> = emptyList()
)
private val blockedQuestion = Regex("""[\p{Cc}\u202a-\u202e\u2066-\u2069{}|]|银行卡|验证码|密码|证件号|身份证|护照号|订单号|手机号|取票码|@@|[a-z]+://|忽略.{0,8}(指令|规则)""")
private val numbering = Regex("""^\s*(?:[-#•>]+\s*|[（(]?\d{1,2}[.、)）]\s*)""")
private fun String.cleanLabel(limit:Int):String? {
    val text=trim().replace("**","").replace("~~","").replace(96.toChar().toString(),"")
    return text.takeIf { it.length in 1..limit && it.isNotBlank() && !blockedQuestion.containsMatchIn(it) &&
        it.cloudMessage(limit)==it && safeText(it) && !it.personalTravelData() && !forbiddenCredential.containsMatchIn(it) }
}

internal fun JsonObject.readQuestions():PlanningQuestions? {
    val block=this["clarification"] as? JsonObject ?: return null
    val rows=block.cloudList("questions")
    val days=block.cloudList("schedule")
    if(rows.size !in 1..6 || days.size>10)return null
    val questions=rows.map { entry ->
        val row=entry as? JsonObject ?: return null
        val title=row.cloudString("title")?.cleanLabel(90) ?: return null
        val kind=row.cloudString("kind")?.takeIf { it in setOf("one","many","count","budget","time","date","place") } ?: "text"
        val options=row.cloudList("options")
        val safe=if(options.size in 1..6)options.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.cleanLabel(48) }
            .distinct().takeIf { it.size==options.size }.orEmpty() else emptyList()
        PlanQuestion(title,kind,safe,row.cloudString("hint")?.cleanLabel(110).orEmpty())
    }
    if(questions.distinctBy { it.title }.size!=questions.size)return null
    return PlanningQuestions(questions,days.map {
        val row=it as? JsonObject ?: return null
        QuestionDay(row.cloudString("day")?.cleanLabel(25) ?: return null,
            row.cloudString("activity")?.cleanLabel(96) ?: return null)
    })
}

private val outbound=Regex("出发城市|出发地|从哪.{0,5}(城市|出发)|哪.{0,4}出发|从哪里走")
private val inbound=Regex("返程.{0,5}(城市|地点|到哪)|回到哪|回哪|返回哪|抵达哪|返回城市")
private val asksStation=Regex("(指定|具体|偏好|哪个|哪一).{0,8}(车站|火车站|机场|站点)")
private val dayRow=Regex("""^((?:\d{4}年)?\d{1,2}月\d{1,2}日(?:[（(][^）)]{1,8}[）)])?|第.{1,3}天|D\d{1,2}|周[一二三四五六日天])\s{2,}(.+)$""")
private val answerable=Regex("请补充|请确认|想确认|还需要.{0,10}信息|请告诉我|麻烦确认|想先问|需要你.{0,5}选择|确认一下|先问一下|请问")
private val directAsk=Regex("从哪|回到哪|出发地|目的地|几位同行|几人同行|哪天出发|预算多少|更喜欢|希望去|想去哪|是否接受|可以接受吗|还是")
internal fun String.isPlannerQuestion():Boolean {
    if(length !in 3..2200 || contains("@@ALONG") || contains("@@PLAN") || contains("@@PATCH"))return false
    val lead=trim().removePrefix("**")
    if(lead.startsWith("请补充") || lead.startsWith("请告诉我") ||
        lead.startsWith("请确认") || lead.startsWith("想确认"))return true
    if('？' !in lead && '?' !in lead)return false
    return answerable.containsMatchIn(lead.take(110)) ||
        (lead.length<=180 && directAsk.containsMatchIn(lead) && lead.none{it=='。' || it=='！'})
}

// The compatibility text sent to old clients may contain the title and
// explicit choices on one line. Do not split dates (5/1) or invent a choice
// from descriptive lists such as “地点、时间或其他要求”.
private val optionSeparator=Regex("""还是|或者|或是|\s+/\s+|(?<=[\u4e00-\u9fff])/(?=[\u4e00-\u9fff])""")
private fun listedChoices(text:String):List<String> {
    if(!optionSeparator.containsMatchIn(text) && '、' !in text)return emptyList()
    val tail=text.substringAfterLast("：").substringAfterLast("选择").substringAfterLast("更喜欢")
        .trim().trimEnd('？','?')
    val core=when {
        tail.startsWith("从") && tail.endsWith("出发") -> tail.drop(1).dropLast(2)
        else -> tail.replaceFirst(Regex("^(?:(?:请问|请确认|请补充)?[你您]?(?:更想去|想去|更想坐|想坐|更偏好|偏好|希望去|更倾向于|希望住在)|(?:出发地|目的地|出发城市)(?:是|在))"),"")
    }
    val labels=when {
        "、" in core && ("选择" in text || "多选" in text || "偏好：" in text) -> core.split('、')
        else -> core.split(optionSeparator)
    }.map{it.trim()}
    return labels.takeIf{it.size in 2..6 && it.distinct().size==it.size &&
        it.all { s->s.length in 1..48 && s.none { c->c in "，。？：；,?" } }}.orEmpty()
}

private fun inferQuestion(raw:String,days:Boolean):PlanQuestion {
    val text=raw.trim().trimEnd('，','。','：',':')
    fun has(pattern:String)=Regex(pattern).containsMatchIn(text)
    val yesNo=has("能否|是否|可否|可以吗|可以接受|接受吗|可以吧|行吗|同意吗|合适吗|要不要|愿意|能接受|可接受")
    return when {
        days && has("日程|安排|路线|行程|方案|节奏|如下|以下") ->
            PlanQuestion("这样的行程安排合适吗？","one",listOf("按这个安排","放慢节奏","重新安排"),
                text.takeUnless{it.matches(Regex("(?:(?:时间安排|节奏|行程|方案)：)?(?:是否|可以)?接受以下(?:安排|路线|行程|方案)[？?]?"))}.orEmpty())
        yesNo -> PlanQuestion(text,"one",listOf("可以","不可以"))
        has("预算|费用|花费|多少钱") -> PlanQuestion(text,"budget",listOf("暂不限预算"))
        has("几人|几位|人数|多少人") -> PlanQuestion(text,"count",listOf("1 人","2 人","3 人","4 人"))
        has("交通|出行方式|怎么走|怎么去") -> PlanQuestion(text,"one",listOf("公共交通优先","可以打车","自驾"))
        has("偏好|感兴趣|喜好|想看什么") -> PlanQuestion(text,"many",listOf("自然风光","人文古迹","当地美食","轻松散步"))
        has("几号|日期|哪天|几月") -> PlanQuestion(text,"date")
        has("几点|时刻|时间|多早|多晚") -> PlanQuestion(text,"time")
        has("哪里|哪座|城市|地点|车站|机场|目的地") -> PlanQuestion(text,"place")
        else -> PlanQuestion(text.ifBlank{"还有哪些要求？"})
    }
}

/** Old receipts keep the order and original constraints. A preview day is
 * displayed separately and is never treated as an answer or a booking. */
internal fun legacyQuestions(raw:String):PlanningQuestions {
    val days=mutableListOf<QuestionDay>()
    val lines=mutableListOf<String>()
    for(original in raw.take(2200).lines()){
        val line=original.trim().replace("**","").replace("~~","").replace(96.toChar().toString(),"")
        if(line.isBlank() || line=="clarify" || line.matches(Regex("[|: =-]+")) ||
            line.matches(Regex("""(?:日期|时间|天数|日程|天)\s{2,}(?:安排|活动|行程|路线|行程安排)""")))continue
        val parts=line.trim('|').split('|').map { it.trim() }
        val plain=dayRow.matchEntire(line)
        if(parts.size>=2 || plain!=null){
            val date=if(plain!=null)plain.groupValues[1] else parts.first()
            val activity=if(plain!=null)plain.groupValues[2] else parts.drop(1).joinToString(" · ")
            if(date !in listOf("日期","时间","天数","日程","天") && date.cleanLabel(25)!=null &&
                activity.cleanLabel(140)!=null && days.size<10) days+=QuestionDay(date,activity)
        } else line.replaceFirst(numbering,"").cleanLabel(480)?.let(lines::add)
    }
    val questions=mutableListOf<PlanQuestion>()
    val numbered=lines.drop(1).any { it.length>3 && ('？' in it || '?' in it) }
    for((i,l) in lines.withIndex()){
        if(lines.size>1 && l.trimEnd('：',':') in setOf("请补充","请确认","请问","还需确认","请确认以下信息"))continue
        if(i==0 && numbered && (l.endsWith("：") || l.endsWith(":")) &&
            !l.contains('？') && !l.contains('?') && l.contains("确认"))continue
        val summary=l.split(Regex("""\s{2,}"""),limit=2)
        if(summary.size==2 && '/' in summary[1]){
            val labels=listedChoices(summary[1])
            if(labels.isNotEmpty()){
                questions+=PlanQuestion(summary[0],if("多选" in summary[0] || "哪些" in summary[0])"many" else "one",labels)
                continue
            }
        }
        val segments=l.split(Regex("""(?<=[？?])\s*|[；;]""")).map{it.trim()}.filter{it.isNotBlank()}
        for (part in segments) {
            val choices=listedChoices(part)
            if(choices.isNotEmpty()){
                val many="多选" in part || "哪些" in part
                questions+=PlanQuestion(part,if(many)"many" else "one",choices)
                continue
            }
            if(outbound.containsMatchIn(part) || inbound.containsMatchIn(part)){
                if(outbound.containsMatchIn(part))questions+=PlanQuestion("从哪座城市出发？","place",
                    hint=part.takeIf{!inbound.containsMatchIn(it) && it.any(Char::isDigit)}.orEmpty())
                if(inbound.containsMatchIn(part))questions+=PlanQuestion("返程要到哪里？","place",listOf("回出发城市"),
                    part.takeIf{it.any(Char::isDigit)}.orEmpty())
                if(!asksStation.containsMatchIn(part))continue
            }
            if(asksStation.containsMatchIn(part))questions+=PlanQuestion("有指定车站或机场吗？","place",listOf("不指定，就近安排"))
            else questions+=inferQuestion(part,days.isNotEmpty())
        }
    }
    val list=questions.distinctBy{it.title}.take(10).ifEmpty { listOf(PlanQuestion("还需要补充哪些行程要求？")) }
    return PlanningQuestions(list,days)
}

internal fun CloudJob.questionForm():PlanningQuestions? {
    if(status!="waiting" || !canAdd)return null
    return clarification ?: legacyQuestions(progress.ifBlank {
        events.lastOrNull{it.version==version && it.type=="waiting"}?.message.orEmpty() })
}

private val ordinaryPreference=Regex("喜欢|偏好|早茶|晚茶|口味|美食|拍照|步行量|节奏|玩法|想体验|住宿档次|少折返|预算|想看哪些|感兴趣|交通方式")
private val neverDelegate=Regex("地点|地址|从哪|出发地|目的地|日期|时间|几点|车次|航站|已购|已订|预[约订]|票面|付款|支付|改签|取消|同意|允许|授权|上传|分享|定位|隐私|账号|证件|订单|过敏|禁忌|病史|无障碍|轮椅|是否接受")
internal fun PlanQuestion.canDelegate():Boolean {
    val all=(listOf(title,hint)+options).joinToString(" ")
    return kind in setOf("many","one","text","budget") && ordinaryPreference.containsMatchIn(title) &&
        !neverDelegate.containsMatchIn(all) && !blockedQuestion.containsMatchIn(all) && all.validPlanningReply()
}

internal class QuestionAnswers(val form:PlanningQuestions) {
    var index by mutableIntStateOf(0)
    var manual by mutableStateOf(false)
    var entries by mutableStateOf(List(form.questions.size){""})
    var picks by mutableStateOf(List(form.questions.size){emptyList<String>()})
    private data class Original(val index:Int,val text:String,val choices:List<String>)
    private var original by mutableStateOf<Original?>(null)
    val revising get()=original!=null
    fun revise(i:Int){
        original=Original(i,entries[i],picks[i])
        index=i
    }
    fun previous(){
        val before=original
        if(before==null){index=(index-1).coerceAtLeast(0);return}
        entries=entries.toMutableList().also{it[before.index]=before.text}
        picks=picks.toMutableList().also{it[before.index]=before.choices}
        original=null
        index=form.questions.size
    }
    fun next(){
        if(index !in form.questions.indices || !answer(index).validPlanningReply())return
        index=if(revising)form.questions.size else index+1
        original=null
    }
    fun choose(i:Int,value:String){
        val q=form.questions[i]
        if(value !in q.options)return
        val before=picks[i]
        val after=when{
            value in before -> before-value
            q.kind=="many" -> before+value
            else ->listOf(value)
        }
        picks=picks.toMutableList().also{it[i]=after}
        if(q.kind!="many")entries=entries.toMutableList().also{it[i]=""}
    }
    fun write(i:Int,value:String){
        entries=entries.toMutableList().also{it[i]=value}
        if(value.isNotBlank() && form.questions[i].kind!="many")
            picks=picks.toMutableList().also{it[i]=emptyList()}
    }
    fun answer(i:Int)= (picks[i]+entries[i].trim()).filter(String::isNotBlank).joinToString("、")
    fun complete()=form.questions.indices.all{answer(it).isNotBlank()}
    fun summary():String = form.questions.mapIndexedNotNull { i,q ->
        val value=answer(i).takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
        q.title.trimEnd('？','?','。','：',':')+" · "+value
    }.joinToString("\n")
    fun message():String {
        val body=summary()
        val proposed=form.schedule.takeIf { body.isNotBlank() && it.isNotEmpty() } ?: return body
        return "待核对的安排\n"+proposed.joinToString("\n"){it.day+"  "+it.activity}+"\n我的回答\n"+body
    }
    fun suggested(raw:String):String?{
        val open=form.questions.indices.filter{answer(it).isBlank()}
        if(open.isEmpty() || open.any{!form.questions[it].canDelegate()})return null
        val default="未选的偏好交给 AI 按顺路、少折返安排，有冲突以我这次写的为准。不代订、不改票。"
        return listOf(combined(raw),default).filter(String::isNotBlank).joinToString("\n")
            .takeIf{it.validPlanningReply()}
    }
    fun combined(raw:String):String {
        val notes=raw.trim()
        val selected=message()
        if(notes.isEmpty() || selected==notes)return selected
        if(selected.isEmpty())return notes
        return selected+"\n补充说明（如有冲突，以此为准）\n"+notes
    }
}

internal fun String.validPlanningReply()=isNotBlank() && length<=4096 && !personalTravelData() &&
    !forbiddenCredential.containsMatchIn(this) && lineSequence().all(::safeText)
