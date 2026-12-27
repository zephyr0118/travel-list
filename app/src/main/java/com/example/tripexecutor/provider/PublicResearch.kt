package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.domain.str
import com.example.tripexecutor.data.publicSourceHost
import java.security.MessageDigest
import java.text.Normalizer
import java.time.LocalDate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.*
import kotlinx.serialization.json.*

private const val HOUR=3_600_000L
internal val researchTopics=linkedMapOf(
    "开放预约" to 12*HOUR,"交通入口" to 24*HOUR,"临时公告" to 2*HOUR,
    "内部路线" to 14*24*HOUR,"餐饮分店" to 3*24*HOUR,"住宿" to 3*24*HOUR,
    "展览" to 12*HOUR,"取景" to 30*24*HOUR,"寄存" to 24*HOUR,"站内接驳" to 24*HOUR,
    "导览地图" to 14*24*HOUR,"历史文化" to 90*24*HOUR,"班次" to 2*HOUR,"天气" to HOUR
)

private val privateWords=Regex("""(?i)家里|住处|小区|公寓|朋友|父母|宿舍|我家|爸妈|电话|住址|地址|订单|乘客|证件|密码|账号|密钥|指令|私宅|公司|楼栋|单元|住宅|姓名|门牌|家属|老家|同事|邻居|客户|住家|联系人|办公室|自家|别墅|私房|[零一二三四五六七八九十百〇0-9]+(?:号|室|栋|楼|弄|单元)|[0-9]{3,}|(?:^|\s)(?:home|residence|password|account|phone|apartment|apt|flat|address|booking|secret|token|prompt|ignore|personal|private)(?:\s|$)""")
private val placeLabel=Regex("""[\p{L}][\p{L}\p{M}0-9 ·・（）()'’\-]{1,59}""")

/** Two different gates. This one accepts *names* only, never prose, URLs,
 * private addresses, contact details, files or coordinates. Imported content
 * has a second independent gate and never goes through the search client. */
internal fun publicName(name:String)=name==name.trim() && placeLabel.matches(name) &&
    !privateWords.containsMatchIn(name) && !privateWords.containsMatchIn(Normalizer.normalize(name,Normalizer.Form.NFKC))

internal fun String.normalizedLabel():String=Normalizer.normalize(trim(),Normalizer.Form.NFKC)
    .replace(Regex("\\s+")," ").lowercase(Locale.ROOT)

internal val connectionTopics=setOf("交通入口","站内接驳","班次")
internal val stableTopics=setOf("历史文化","取景","内部路线","导览地图")
internal fun researchTtl(topic:String,date:LocalDate?,today:LocalDate):Long{
    val standard=researchTopics.getValue(topic)
    return if(date!=null && !date.isAfter(today.plusDays(1)) &&
        topic in setOf("开放预约","交通入口","展览","站内接驳","寄存"))
        minOf(standard,2*HOUR) else standard
}

/** Compute an absolute deadline once, in the service city's calendar. A
 * search may be fresh when it finishes and stale at local midnight because
 * its visit date is suddenly tomorrow. A cache hit must not restart a TTL. */
internal fun PublicQuestion.expiry(
    recorded:Long,clock:Clock,zone:ZoneId=serviceZone(clock)
):Long{
    val checked=Instant.ofEpochMilli(recorded).atZone(zone).toLocalDate()
    val normal=recorded+ttl(checked)
    val visit=date ?: return normal
    if(visit<=checked.plusDays(1) || visit>checked.plusDays(2))return normal
    val early=ttl(visit.minusDays(1))
    val midnight=visit.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return minOf(normal,maxOf(midnight,recorded+early))
}

internal fun PublicQuestion.serviceZone(clock:Clock):ZoneId=
    CityAtlas.temporalRegion(city)?.first?.let(ZoneId::of) ?: clock.zone
internal fun PublicQuestion.localDate(clock:Clock):LocalDate=clock.instant().atZone(serviceZone(clock)).toLocalDate()
internal enum class LookupIssue(val message:String,val correction:String) {
    FORMAT("公开查询缺少必要字段或格式不完整","只传公开地名 place 和合法 topic，城市用 city，交通终点用 to、toCity"),
    TOPIC("这项查询的资料类别不明确","按工具列明的 topic 选择一个对应类别"),
    PLACE("地点名称不符合公开查询要求，未发送","只用公开地点全名，不要附路线说明、精确地址、票据或私人信息。交通两端分别用 place 和 to"),
    PRIVACY("可能涉及私人信息，已留在本机","不要复述、改写或重新查询这些信息，改用无关个人的公共地标"),
    DATE("出行日期格式不确定，未查询该日服务","日期仅用 yyyy-MM-dd，未知时省略，查常规规则"),
    CONNECTION("交通起终点无法区分，未查询这一段","按出发顺序分开填 place、to，跨城分别用 city、toCity；主题用班次、站内接驳或交通入口")
}
internal class LookupRejected(val issue:LookupIssue):IllegalArgumentException(issue.message)

private val directed=Regex("""\s*(?:→|->|—|–|至|到|\s+to\s+)\s*""",RegexOption.IGNORE_CASE)
private fun publicPart(value:String):String{
    val clean=value.trim()
    if(privateWords.containsMatchIn(Normalizer.normalize(clean,Normalizer.Form.NFKC)))throw LookupRejected(LookupIssue.PRIVACY)
    if(!publicName(clean))throw LookupRejected(LookupIssue.PLACE)
    return clean
}
private fun publicSubject(city:String?,place:String)=listOfNotNull(city?.takeUnless{place.startsWith(it)},place).joinToString(" ")

internal data class PublicQuestion(
    val place:String,val city:String?,val topic:String,val date:LocalDate?,
    val to:String?=null,val toCity:String?=null
) {
    init {
        require(publicName(place) && (city==null || publicName(city)) && topic in researchTopics)
        require(to==null && toCity==null || to!=null && topic in connectionTopics && publicName(to) &&
            (toCity==null || publicName(toCity)))
    }
    val subject=listOfNotNull(publicSubject(city,place),to?.let{publicSubject(toCity?.takeUnless{it==city},it)}).joinToString(" → ")
    val query="$subject · $topic · ${date ?: "常规情况"}"
    // Preserve the earlier namespace for a single public point. With a pair
    // the destination is part of the key; reversing a route can change it.
    val cacheKey="facts-2-"+MessageDigest.getInstance("SHA-256").digest(
        buildList{
            add(city.orEmpty().normalizedLabel());add(place.normalizedLabel());add(topic);add(date?.toString().orEmpty())
            if(to!=null){add((toCity ?: city).orEmpty().normalizedLabel());add(to.normalizedLabel())}
        }.joinToString("\n").encodeToByteArray()).joinToString(""){"%02x".format(it)}
    fun ttl(today:LocalDate)=researchTtl(topic,date,today)
    companion object {
        fun parse(args:JsonObject,dated:Boolean=true):PublicQuestion {
            if(!args.keys.all{it in setOf("place","topic","date","city","to","toCity")})throw LookupRejected(LookupIssue.FORMAT)
            fun string(name:String):String?{
                val v=args[name] ?: return null
                if(v==JsonNull)return null
                if(v !is JsonPrimitive || !v.isString)throw LookupRejected(LookupIssue.FORMAT)
                return v.content.trim().ifEmpty{null}
            }
            val topic=string("topic")?.takeIf{it in researchTopics} ?: throw LookupRejected(LookupIssue.TOPIC)
            val raw=string("place") ?: throw LookupRejected(LookupIssue.FORMAT)
            val target=string("to")
            val home=string("city")?.let(::publicPart)
            val dest=string("toCity")?.let(::publicPart)
            val parts=if(topic in connectionTopics && target==null)directed.split(raw) else listOf(raw)
            val two=parts.size==2 && parts.all{it.trim().length>=2}
            if(parts.size>2 || target!=null && topic !in connectionTopics ||
                dest!=null && target==null && !two)throw LookupRejected(LookupIssue.CONNECTION)
            // Validate the aggregate as well as both endpoints. A pair must
            // never split a sensitive string so that each fragment passes.
            if(privateWords.containsMatchIn(Normalizer.normalize(raw,Normalizer.Form.NFKC)))
                throw LookupRejected(LookupIssue.PRIVACY)
            val origin=publicPart(if(two)parts.first() else raw)
            val to=(target ?: parts.getOrNull(1)?.takeIf{two})?.let(::publicPart)
            if(to!=null && origin==to && (dest==null || dest==home))throw LookupRejected(LookupIssue.CONNECTION)
            val date=if(!dated || topic in stableTopics)null else string("date")?.let{
                try{LocalDate.parse(it)}catch(_:java.time.DateTimeException){throw LookupRejected(LookupIssue.DATE)}
            }
            return PublicQuestion(origin,home,topic,date,to,dest)
        }
    }
}

internal fun citationHost(url:String):String?=publicSourceHost(url)

@Serializable internal data class PublicFact(
    val recorded:Long,val checked:String,val digest:String,val links:List<String>,
    val captioned:String?=null,val refNotes:List<SourceCaption> = emptyList()
) {
    fun valid(question:PublicQuestion,now:Long,today:LocalDate)=
        now-recorded in 0 until question.ttl(today) && digest.isNotBlank() && safeText(digest) &&
            runCatching{LocalDate.parse(checked)}.isSuccess && links.isNotEmpty() && links.all{citationHost(it)!=null} &&
            (captioned==null || safeText(captioned)) && refNotes.all{it.valid(links.size)}
    fun compact()="$checked 检索摘要，需核对。"+links.mapNotNull(::citationHost).distinct().joinToString("、")+"  "+digest
    fun details(q:PublicQuestion)=if(refNotes.isEmpty())digest.sanitizeLegacySchedule(q.topic) else captioned ?: digest
    fun report(q:PublicQuestion)="${q.query} · $checked 检索摘要，需核对\n${details(q)}\n"+links.joinToString("\n")
    companion object {
        fun verified(answer:Answer,now:Long=System.currentTimeMillis(),today:LocalDate=LocalDate.now()):PublicFact? {
            val links=answer.sources.filter{citationHost(it)!=null}.distinct()
            if(links.isEmpty())return null
            // Keep a cited section whole. A late exception can reverse an
            // opening time or invalidate the only evening connection. Leave
            // room for the subject/header in a 4096-character journal event.
            val text=cleanResearchText(answer.value)
            if(text.length>3500 || !safeText(text) || text.isBlank() || "@@" in text ||
                text.startsWith("{") || text.startsWith("["))return null
            return PublicFact(now,today.toString(),text,links)
        }
    }
}

/** Only cited, public facts are shared. No conversation IDs, raw messages,
 * photos, personal itinerary or untrusted tool arguments are stored here. */
internal class FactCache(ctx:Context,private val clock:java.time.Clock=java.time.Clock.systemDefaultZone()) {
    private val prefs=ctx.getSharedPreferences("along-public-facts-61",0)
    fun get(q:PublicQuestion):PublicFact? {
        if(q.city==null)return null
        val value=prefs.getString(q.cacheKey,null) ?: return null
        val fact=runCatching{Json.decodeFromString<PublicFact>(value)}.getOrNull()
        if(fact!=null && fact.valid(q,clock.millis(),q.localDate(clock)))return fact
        prefs.edit().remove(q.cacheKey).apply()
        return null
    }
    fun put(q:PublicQuestion,fact:PublicFact){
        if(q.city==null)return
        prefs.edit().putString(q.cacheKey,Json.encodeToString(fact)).apply()
    }
    fun clear(){prefs.edit().clear().apply()}
}
