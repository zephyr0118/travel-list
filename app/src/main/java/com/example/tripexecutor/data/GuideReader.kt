package com.example.tripexecutor.data

import com.example.tripexecutor.domain.clockStart
import com.example.tripexecutor.domain.legMinutes
import com.example.tripexecutor.domain.forDate
import com.example.tripexecutor.domain.uncertainAcross
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.security.MessageDigest
import java.time.*
import java.time.temporal.ChronoUnit
import java.util.Base64

@Serializable data class Beat(val id:String,val time:String,val action:String,val origin:String="原攻略")
@Serializable data class Visit(
 val id:Int,val day:Int,val seq:Int,val group:Int,val start:String,val end:String,val minutes:Int,
 val time:String,val title:String,val type:String,val dest:String,val img:String,
 val intro:String,val detail:String,val fallback:String,val paragraphs:List<String>,val note:String,
 val forward:String,val steps:List<Beat>,val location:String,val duration:String
)
@Serializable data class FieldGuide(
 val title:String,val hash:String,val dates:List<String>,val blocks:List<String>,val night:List<String>,
 val headers:List<List<String>>,val groups:List<List<List<String>>>,val rail:List<List<String>>,
 val tips:List<String>,val hot:List<String>,val refs:List<List<String>>,val maps:List<List<String>>,
 val assets:Map<String,String>,val zone:String="Asia/Shanghai"
)
data class GuideDraft(val guide:FieldGuide,val visits:List<Visit>,val pictures:Map<String,ByteArray>,val days:List<LocalDate?>,val plain:Boolean=false)
fun ByteArray.fingerprint():String {
    val digest=MessageDigest.getInstance("SHA-256").digest(this)
    val hex="0123456789abcdef"
    return buildString(digest.size*2) {
        for(byte in digest) {
            val n=byte.toInt() and 255
            append(hex[n ushr 4])
            append(hex[n and 15])
        }
    }
}
// Cache immutable decoded fields by the actual payload, never by the trip or stop id.
// Weak keys let an old revision leave memory when Room and the visible book release it.
private class FieldCache<T:Any>(private val decode:(String)->T) {
    private val values=java.util.WeakHashMap<String,T>()
    @Synchronized fun read(raw:String):T? {
        values[raw]?.let{return it}
        return runCatching{decode(raw)}.getOrNull()?.also{values[raw]=it}
    }
}
private val visits=FieldCache{Json.decodeFromString<Visit>(it)}
private val guides=FieldCache{Json.decodeFromString<FieldGuide>(it)}
fun ItemEntity.visit()=sourceVisit?.let(visits::read)
fun TripEntity.guide()=guideInfo?.let(guides::read)
fun ItemEntity.beats(v:Visit?=visit())=editedSteps?.let{runCatching{Json.decodeFromString<List<Beat>>(it)}.getOrNull()} ?: v?.steps.orEmpty()
internal data class LocalFinish(val dayOffset:Long,val label:String)
fun ItemEntity.finishLabel(day:DayEntity?=null,defaultZoneId:String?=null,arrivalZoneId:String?=arrivalTimezoneId):String? =
    localFinish(day,defaultZoneId,arrivalZoneId)?.label
internal fun ItemEntity.localFinish(day:DayEntity?,defaultZoneId:String?,arrivalZoneId:String?=arrivalTimezoneId):LocalFinish? {
 val start=clockStart(day,defaultZoneId) ?: return null
 val m=durationMinutes?.toLong() ?: start.legMinutes(endLocalTime,timezoneId ?: day?.timezoneId ?: defaultZoneId,arrivalZoneId) ?: return null
 if(m<0)return null
 val arrival=arrivalZoneId?.let{target->
     val to=runCatching{ZoneId.of(target)}.getOrNull() ?: return null
     val from=timezoneId ?: day?.timezoneId ?: defaultZoneId ?: return null
     if(day?.date==null && ZoneId.of(from).uncertainAcross(to))return null
     to.forDate(day?.date?.let(LocalDate::parse))
 } ?: start.zone
 val finish=start.plusMinutes(m).withZoneSameInstant(arrival)
 val shift=(dateShift ?: 0).toLong()+ChronoUnit.DAYS.between(start.toLocalDate(),finish.toLocalDate())
 val suffix=if(arrival.rules.getValidOffsets(finish.toLocalDateTime()).size==1)"" else "（UTC"+finish.offset.id.replace("Z","+00:00")+"）"
 return LocalFinish(shift,relativeDay(shift)+finish.toLocalTime().toString()+suffix)
}
private fun relativeDay(shift:Long):String=when(shift){
 0L->""
 -1L->"前一日 "
 1L->"次日 "
 else->if(shift<0)"${-shift}天前 " else "${shift}天后 "
}
fun ItemEntity.dayLabel()=relativeDay(dateShift?.toLong() ?: 0)
private fun Element.plain()=wholeText().trim()
private fun JsonElement.stringValue()=jsonPrimitive.content.also{require(it.length<=12000)}
private fun JsonElement.strings()=jsonArray.map{it.stringValue()}
private fun JsonElement.matrix()=jsonArray.map{it.strings()}

object GuideReader {
 const val MAX=12*1024*1024
 private val dataPattern=Regex("""\bconst\s*\[\s*days\s*,\s*names\s*,\s*rail\s*,\s*tips\s*,\s*maps\s*,\s*hot\s*,\s*refs\s*,\s*pics\s*,\s*txt\s*,\s*parts\s*,\s*dates\s*,\s*night\s*]\s*=\s*""")
 private val span=Regex("""(\d{1,2}):(\d{2})\s*[–—-]\s*(?:次日\s*)?(\d{1,2}):(\d{2})""")
 private fun value(script:String,start:Int):JsonArray {
  require(script.getOrNull(start)=='[')
  var quoted=false;var depth=0;var escaped=false
  for(i in start until script.length){
   val c=script[i]
   if(escaped){escaped=false;continue}
   if(quoted && c=='\\'){escaped=true;continue}
   if(c=='"')quoted=!quoted
   if(!quoted)when(c){
    '[','{'->{depth++;require(depth<=24)}
    ']', '}'->if(--depth==0){
     require(script.substring(i+1).trimStart().firstOrNull() in listOf(null,';','c','f','l','v','w','d','i','$','a','/'))
     return Json.parseToJsonElement(script.substring(start,i+1)).jsonArray.also{require(it.size==12)}
    }
   }
  }
  error("静态行程数据不完整")
 }
 private fun picture(v:String):ByteArray{
  val prefix=v.substringBefore(',')
  require(prefix.lowercase() in setOf("data:image/webp;base64","data:image/jpeg;base64","data:image/png;base64"))
  return Base64.getDecoder().decode(v.substringAfter(',')).also{require(it.size in 24..5*1024*1024)}
 }
 fun read(bytes:ByteArray):GuideDraft {
  require(bytes.size in 16..MAX){"文件为空或超过 12 MB"}
  val text=bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF")
  require('<' in text && '\u0000' !in text && text.count{it=='<'}<=65000){"请选择 UTF-8 HTML 攻略"}
  val doc=Jsoup.parse(text)
  require(doc.getAllElements().size<32000)
  val hash=bytes.fingerprint()
  val title=doc.title().split('·').filterNot{Regex("""(?i)^V\d+""").containsMatchIn(it.trim())}.joinToString(" · "){it.trim()}.trim().take(96).ifEmpty{"导入的旅行"}
  val data=doc.select("script:not([src])").mapNotNull{e->val s=e.data();dataPattern.find(s)?.let{value(s,it.range.last+1)}}
  if(data.isEmpty()){
   require(doc.select("article[id^=a-] .beat").isEmpty()){"缺少可核对的行程数组"}
   return basic(doc,title,hash)
  }
  val a=data.single()
  val dates=a[10].strings();val blocks=a[1].strings();val groups=a[9].jsonArray.map{it.matrix()}
  val nights=a[11].strings();val hot=a[5].strings();val maps=a[4].matrix();val rail=a[2].matrix()
  val heads=a[0].jsonArray.map{it.jsonArray[0].strings()}
  require(groups.sumOf{it.size}<=720 && dates.size in 1..180 && listOf(heads,groups,blocks,nights).all{it.size==dates.size})
  val refs=a[6].jsonArray.flatMap{el->val pair=el.jsonArray;pair[1].matrix().map{row->require(row.size==2);listOf(pair[0].stringValue())+row}}
  require(rail.all{it.size==6 && (it[5].toDoubleOrNull() ?: -1.0) in 0.0..1000000.0 && it[5].matches(Regex("[0-9]{1,7}([.][0-9]{1,2})?"))} && heads.all{it.size>=3} && maps.all{it.size>=2})
  val pic=a[7].jsonObject
  require(pic.size<=150 && pic.keys.all{it.matches(Regex("[a-zA-Z0-9_-]{1,60}"))})
  val pictures=pic.mapValues{picture(it.value.jsonPrimitive.content)}
  val guide=FieldGuide(title,hash,dates,blocks,nights,heads,groups,rail,a[3].strings(),hot,refs,maps,pictures.mapValues{it.value.fingerprint()})
  val year=Regex("""\b(20\d\d)\b""").find(title)?.value?.toInt() ?: error("缺少年份，不能推断实际出发日")
  val calendar=mutableListOf<LocalDate>()
  dates.forEach{label->
   val (m,d)=Regex("""(\d{1,2})月(\d{1,2})日""").find(label)?.destructured ?: error("缺少游览日期")
   val date=LocalDate.of(calendar.lastOrNull()?.year ?: year,m.toInt(),d.toInt())
   calendar+=if(calendar.isNotEmpty() && date<calendar.last())date.plusYears(1) else date
  }
  val articles=doc.select("article[id^=a-]")
  val byId=articles.associateBy{it.id()}
  require(byId.size==articles.size && articles.size in 1..720){"章节编号重复或缺失"}
  val visits=mutableListOf<Visit>()
  a[0].jsonArray.forEachIndexed{day,section->
   val entries=section.jsonArray[1].jsonArray
   val parts=groups[day];require(parts.first()[0]=="0" && parts.all{it.size==3 && it[0].toInt() in entries.indices && it[1].toInt() in maps.indices} && parts.zipWithNext().all{it.first[0].toInt()<it.second[0].toInt()})
   entries.forEachIndexed{j,event->
    val i=visits.size;val e=event.strings();require(e.size==8 && e[1].isNotBlank() && e[4] in pictures){"第 ${i+1} 段内容或图片缺失"}
    if(e[3].startsWith("@"))require(e[3].drop(1).toInt() in hot.indices)
    val art=byId["a-$i"] ?: error("缺少第 ${i+1} 段正文")
    fun get(css:String)=art.selectFirst(css)?.plain() ?: error("第 ${i+1} 段缺少 $css")
    val heading=art.selectFirst("h3")!!.ownText().trim()
    require(heading==e[1] && art.attr("data-id")==i.toString()){"第 ${i+1} 段与目录不一致"}
    val displayed=get("time")
    val clock=span.matchEntire(e[0]) ?: error("第 ${i+1} 段时段无法识别")
    require(span.find(displayed)?.groupValues?.drop(1)==clock.groupValues.drop(1))
    val base=calendar[day]
    val date=Regex("""^(\d{1,2})/(\d{1,2})\s""").find(displayed)?.let{
     val m=it.groupValues[1].toInt();val d=it.groupValues[2].toInt()
     (-1..1).mapNotNull{delta->runCatching{LocalDate.of(base.year+delta,m,d)}.getOrNull()}.minBy{ kotlin.math.abs(it.toEpochDay()-base.toEpochDay()) }
    } ?: base
    require(kotlin.math.abs(ChronoUnit.DAYS.between(date,base))<=2)
    val (h1,m1,h2,m2)=clock.destructured
    val start=date.atTime(h1.toInt(),m1.toInt())
    var end=date.atTime(h2.toInt(),m2.toInt())
    if(end<start || "次日" in displayed)end=end.plusDays(1)
    val length=Duration.between(start,end).toMinutes().toInt();require(length in 1..1440)
    val beats=art.select(".beat > div").mapIndexed{n,row->
     Beat("$i.$n",row.selectFirst("b")!!.plain(),row.selectFirst("span")!!.plain())
    }
    require(beats.size in 1..100 && beats.all{it.action.isNotBlank() && it.time.isNotBlank()})
    val g=parts.indexOfLast{it[0].toInt()<=j}
    visits+=Visit(i,day,j+1,g,start.toString(),end.toString(),length,displayed,e[1],e[2],e[3],e[4],e[5],e[6],e[7],art.select("p").map{it.plain()},get(".note"),get(".forward"),beats,get(".loc"),get(".duration"))
   }
  }
  require(articles.size==visits.size)
  rail.forEach{r->require(visits.count{it.type.substringBefore(" ").trim()==r[2] && it.title==r[1] && it.time.endsWith(r[3])}==1){"车次与日期区间不一致，请核对"}}
  return GuideDraft(guide,visits,pictures,calendar)
 }
 private fun basic(doc:Element,title:String,sha:String):GuideDraft{
  doc.select("script,style,iframe,object,svg,form,template").remove()
  val pictures=linkedMapOf<String,ByteArray>()
  val visits=doc.select("h1,h2,h3,p,li").mapNotNull{node->
   val t=node.ownText().trim().ifEmpty{node.text().trim()}
   if(t.isBlank() || t.length>2000 || !com.example.tripexecutor.domain.safeText(t))return@mapNotNull null
   val c=span.find(t);val prefix=c?.value ?: Regex("""\b\d\d:\d\d\b""").find(t)?.value.orEmpty()
   val label=t.replaceFirst(prefix,"").trim().take(92)
   if(label.isBlank())return@mapNotNull null
   val start=prefix.take(5).takeIf{it.isNotEmpty()}?.let{runCatching{LocalTime.parse(it)}.getOrNull()}
   val end=c?.let{runCatching{LocalTime.parse(it.value.takeLast(5))}.getOrNull()}
   val img=node.selectFirst("img[src^=data:image/]") ?: node.nextElementSibling()?.takeIf{it.tagName()=="img" && it.attr("src").startsWith("data:image/")}
   val key=if(img==null)"" else "pic${pictures.size}".also{pictures[it]=picture(img.attr("src"))}
   Visit(0,0,1,0,start?.toString().orEmpty(),end?.toString().orEmpty(),if(start!=null && end!=null)Duration.between(start,end).toMinutes().toInt().mod(1440) else 0,prefix,label,"资料","",key,t,"","",listOf(t),"","",emptyList(),"","")
  }.mapIndexed{i,s->s.copy(id=i,seq=i+1)}
  require(visits.size in 1..300){"没有可读的静态正文，请粘贴文本或补图"}
  return GuideDraft(FieldGuide(title,sha,listOf("待安排"),listOf(""),emptyList(),listOf(listOf(title,"","")),listOf(listOf(listOf("0","0","原文"))),emptyList(),emptyList(),emptyList(),emptyList(),emptyList(),pictures.mapValues{it.value.fingerprint()}),visits,pictures,listOf(null),true)
 }
}
