package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.str
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import java.net.*
import javax.net.ssl.HttpsURLConnection
import org.jsoup.Jsoup
import java.time.LocalDate

@Serializable data class OpenEvidence(
    val entity:String,val lat:Double,val lon:Double,val checked:Long,
    val image:String?=null,val artist:String="",val license:String="",val terms:String="",val page:String="",val reference:String=""
)
private fun String.encoded()=URLEncoder.encode(this,"UTF-8")
private fun JsonObject.rows(key:String)=get(key)?.jsonArray.orEmpty()
private fun JsonObject.claim(field:String)=rows(field).mapNotNull{row->
    val snak=row.jsonObject["mainsnak"]?.jsonObject
    if(row.jsonObject.str("rank")=="deprecated")null else snak?.get("datavalue")?.jsonObject?.get("value")
}.distinct().singleOrNull()

/** Only explicit public place names are eligible. Private locations, imports, orders
 * and user pins never participate in automatic network searches. */
fun ItemEntity.lookupKey(hint:String?):String? {
    val town=(city?.ifBlank{null} ?: hint)?.removeSuffix("市") ?: return null
    if(type!=ItemType.SIGHTSEEING || sourceType=="手动落点" || (datum!=null && datum!="WGS84") ||
        !town.matches(Regex("[一-龥]{2,8}")) || !title.matches(Regex("[一-龥（）]{2,22}")))return null
    if(Regex("附近|家里|住处|小区|宾馆|酒店|餐厅|民宿|公寓|住宅|公司|学校|朋友|父母|私宅|自家|宿舍|工作室|家属|住址|住宅|办公室|小区|亲戚|车站$|小吃|老家|我家|爸妈|单位|医院").containsMatchIn(title))return null
    if(title in setOf("老街","书屋","公园","古城","博物馆","图书馆","美术馆"))return null
    if(!publicName(title) || !publicName(town) || Regex("路[一二三四五六七八九十]+号|宿舍|家属|办公室|门牌|邻居|同事|客户").containsMatchIn(title))return null
    return "$town|${title.trim()}"
}

internal fun commonsThumbnail(url:String):Boolean=runCatching {
    val uri=URI(url)
    uri.scheme=="https" && uri.host in setOf("upload.wikimedia.org","thumb.wikimedia.org") &&
        uri.userInfo==null && uri.port==-1 && uri.fragment==null && uri.normalize()==uri &&
        uri.path.startsWith("/wikipedia/commons/") && !uri.path.contains("/../")
}.getOrDefault(false)

internal fun ItemEntity.confirmedPoint(ctx:Context,hint:String?,sheets:List<CitySheet> = emptyList()):GeoPoint? =
    CityAtlas.point(this,hint,sheets) ?: if(latitude==null && longitude==null)
        PublicData.cached(ctx,lookupKey(hint))?.let{GeoPoint(it.lat,it.lon)} else null

internal fun plausibleSite(city:String,name:String,center:GeoPoint?,known:GeoPoint?,p:GeoPoint,description:String):Boolean{
    val qualified=city in description && (name in description || city in name || name.removePrefix(city) in description)
    if(known!=null){
        val m=known.metres(p)
        return m<=650 || m<=3500 && qualified && Regex("山|景区|古城|公园|湖|岛").containsMatchIn(name)
    }
    val m=center?.metres(p) ?: return qualified
    return m<=22000 || m<=150000 && qualified
}

object PublicData {
    private val requests=java.util.concurrent.ConcurrentHashMap<String,Mutex>()
    private val entities=Array(64){Mutex()}
    private val blocked=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val previous=java.util.concurrent.ConcurrentHashMap<String,Long>()
    val revision=MutableStateFlow(0)
    private fun disk(ctx:Context)=ctx.getSharedPreferences("open_evidence04",0)
    fun cached(ctx:Context,key:String?)=key?.let{disk(ctx).getString(it,null)}?.let{runCatching{Json.decodeFromString<OpenEvidence>(it)}.getOrNull()}
    fun status(ctx:Context,key:String?)=key?.let{disk(ctx).getString("lookup:$it",null)}
    private suspend fun fetch(url:String,mime:String,max:Int=1_500_000):ByteArray {
        val uri=URI(url)
        require(uri.scheme=="https" && uri.userInfo==null && uri.port==-1 && uri.host in setOf(
            "www.wikidata.org","zh.wikipedia.org","commons.wikimedia.org","upload.wikimedia.org","thumb.wikimedia.org","api.open-meteo.com","www.szmuseum.com","www.nanhaimuseum.org","zh.wikivoyage.org"))
        if((blocked[uri.host] ?: 0)>=System.currentTimeMillis())throw java.io.IOException("source paused")
        requests.getOrPut(uri.host){Mutex()}.withLock {
            delay(((previous[uri.host] ?: 0)+1100-android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
            currentCoroutineContext().ensureActive()
            if((blocked[uri.host] ?: 0)>=System.currentTimeMillis())throw java.io.IOException("source paused")
            previous[uri.host]=android.os.SystemClock.elapsedRealtime()
        }
        val c=uri.toURL().openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects=false
            c.connectTimeout=6500;c.readTimeout=11000
            c.setRequestProperty("User-Agent","AlongAndroid/6.0 (com.example.tripexecutor; personal itinerary)")
            val code=c.responseCode
            if(code==429 || code==403 || code==401 || code>=500){
                val seconds=c.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(60,86400) ?:
                    if(code>=500)120L else 3600L
                blocked[uri.host]=System.currentTimeMillis()+seconds*1000
            }
            if(code!=200)throw java.io.IOException("HTTP $code")
            if(!c.contentType.orEmpty().startsWith(mime,true))throw java.io.IOException("MIME")
            val out=java.io.ByteArrayOutputStream()
            c.inputStream.use{input->
                val buffer=ByteArray(16384)
                while(true){
                    currentCoroutineContext().ensureActive()
                    val n=input.read(buffer)
                    if(n<0)break
                    require(out.size()+n<=max)
                    out.write(buffer,0,n)
                }
            }
            return out.toByteArray()
        }finally{c.disconnect()}
    }
    private suspend fun json(url:String)=Json.parseToJsonElement(fetch(url,"application/json").decodeToString()).jsonObject
    // Only match specific article titles or a redirect from the exact name.
    private suspend fun articlePoint(city:String,name:String,center:GeoPoint?,known:GeoPoint?,now:Long):Pair<OpenEvidence,String?>?{
        val titles=listOf(name,"$name ($city)","$name (${city}市)",city+name).distinct().joinToString("|")
        val query=json("https://zh.wikipedia.org/w/api.php?action=query&format=json&redirects=1&converttitles=1&prop=coordinates%7Cpageprops%7Cpageimages&piprop=name&pilicense=free&colimit=8&pilimit=8&titles="+titles.encoded())
            .getValue("query").jsonObject
        val rows=query.getValue("pages").jsonObject.values.mapNotNull{entry->
            val page=entry.jsonObject
            val id=page["pageprops"]?.jsonObject?.str("wikibase_item")?.takeIf{it.matches(Regex("Q[0-9]+"))} ?: return@mapNotNull null
            if(page["pageprops"]?.jsonObject?.containsKey("disambiguation")==true)return@mapNotNull null
            val xy=page.rows("coordinates").singleOrNull()?.jsonObject ?: return@mapNotNull null
            val p=GeoPoint(xy.getValue("lat").jsonPrimitive.double,xy.getValue("lon").jsonPrimitive.double)
            if(!plausibleSite(city,name,center,known,p,page.str("title").orEmpty()))return@mapNotNull null
            val article=page.getValue("pageid").jsonPrimitive.long
            OpenEvidence(id,p.latitude,p.longitude,now,reference="https://zh.wikipedia.org/?curid=$article") to page.str("pageimage")
        }.distinctBy{it.first.entity}
        return rows.singleOrNull()
    }
    suspend fun find(ctx:Context,key:String,known:GeoPoint?=null)=withContext(Dispatchers.IO){
        entities[key.hashCode().mod(entities.size)].withLock {
            val now=System.currentTimeMillis()
            val pref=disk(ctx)
            val old=cached(ctx,key)
            if(old?.image!=null && now-old.checked<30L*86400000 && ctx.guideAsset(old.image).isFile)return@withLock
            if(now-pref.getLong("try:$key",0) in 0 until 90000L)return@withLock
            val (city,name)=key.split('|')
            val center=CityAtlas.center(city)
            if(center==null && known==null)return@withLock
            var phase="未找到唯一匹配的公开地点"
            var completed=true
            // Write cooldown only after a completed lookup. Cancellation must be immediately retryable.
            try {
            fun publish(row:OpenEvidence){
                phase=if(row.image==null)"已定位，暂缺许可明确的实景图" else "实景图已缓存"
                // Persist the licence and the pointer together before the UI advertises an offline image.
                if(!pref.edit().putString(key,Json.encodeToString(row)).commit())
                    throw java.io.IOException("evidence write")
                revision.value++
            }
            suspend fun photo(row:OpenEvidence,file:String):OpenEvidence?{
                phase="候选图片未通过内容或授权检查"
                return try{licensed(ctx,row,file)}catch(e:CancellationException){throw e}
                catch(_:java.io.IOException){phase="图片来源暂不可用";null}
                catch(_:Exception){null}
            }
            val pageMatch=try{articlePoint(city,name,center,known,now)}catch(e:CancellationException){throw e}catch(_:Exception){null}
            if(pageMatch!=null && old?.image==null)publish(pageMatch.first)
            if(pageMatch!=null && pageMatch.second!=null){
                val result=photo(pageMatch.first,pageMatch.second!!)
                if(result!=null){publish(result);return@withLock}
            }
            val base="https://www.wikidata.org/w/api.php?format=json&action="
            val aliases=setOf(name,name.removePrefix(city),city+name).filter{it.length>=2}
            suspend fun ids(q:String)=json(base+"wbsearchentities&language=zh&limit=8&search="+q.encoded()).rows("search")
                .map{it.jsonObject}.filter{r->r["match"]?.jsonObject?.str("text") in aliases || r.str("label") in aliases}
                .mapNotNull{it.str("id")?.takeIf{v->v.matches(Regex("Q[0-9]+"))}}.distinct()
            val matches=ids(name).ifEmpty{if(name.startsWith(city) && name.removePrefix(city).length>=2)ids(name.removePrefix(city)) else emptyList()}
            if(matches.isEmpty())return@withLock
            val claims=json(base+"wbgetentities&languages=zh&props=claims%7Clabels%7Cdescriptions&ids="+matches.joinToString("%7C")).getValue("entities").jsonObject
            val (id,p,fields)=matches.mapNotNull{id->
                val fields=claims[id]?.jsonObject?.get("claims")?.jsonObject ?: return@mapNotNull null
                val xy=fields.claim("P625")?.jsonObject ?: return@mapNotNull null
                if(!xy.str("globe").orEmpty().endsWith("/Q2"))return@mapNotNull null
                val p=GeoPoint(xy.getValue("latitude").jsonPrimitive.double,xy.getValue("longitude").jsonPrimitive.double)
                val entity=claims.getValue(id).jsonObject
                val desc=listOf("labels","descriptions").joinToString(" "){(entity[it] as? JsonObject)?.get("zh")?.jsonObject?.str("value").orEmpty()}
                if(!plausibleSite(city,name,center,known,p,desc))return@mapNotNull null
                Triple(id,p,fields)
            }.singleOrNull() ?: return@withLock
            if(pageMatch!=null && pageMatch.first.entity!=id)return@withLock
            val record=OpenEvidence(id,p.latitude,p.longitude,now)
            if(old==null || old.image==null)publish(record)
            val photos=fields.rows("P18").mapNotNull{claim->
                val row=claim.jsonObject
                if(row.str("rank")=="deprecated")null else row["mainsnak"]?.jsonObject?.get("datavalue")?.jsonObject?.str("value")
            }.distinct().filterNot{it==pageMatch?.second}
            for(file in photos.take(3)){
                val verified=photo(record,file)
                if(verified!=null){publish(verified);break}
            }
            }catch(e:CancellationException){
                completed=false
                throw e
            }catch(e:Exception){
                phase=if(e.message=="source paused" || e.message=="HTTP 429")"资料源限流，稍后再试" else "公开资料暂不可用"
                throw e
            }finally{
                if(completed && currentCoroutineContext().isActive){
                    pref.edit().putString("lookup:$key",phase).putLong("try:$key",System.currentTimeMillis()).commit()
                    revision.value++
                }
            }
        }
    }
    private suspend fun licensed(ctx:Context,record:OpenEvidence,file:String):OpenEvidence?{
            if(!Regex("(?i)[.](jpg|jpeg|png|webp)$").containsMatchIn(file) ||
                Regex("(?i)logo|map|diagram|poster|地图|平面图|标志|徽标|示意|广告").containsMatchIn(file))return null
            val result=json("https://commons.wikimedia.org/w/api.php?action=query&format=json&prop=imageinfo&iiprop=url%7Cextmetadata%7Csize&iiurlwidth=800&titles=File:"+file.encoded())
            val info=result.getValue("query").jsonObject.getValue("pages").jsonObject.values.single().jsonObject.rows("imageinfo").single().jsonObject
            val meta=info.getValue("extmetadata").jsonObject
            fun field(n:String)=Jsoup.parse(meta[n]?.jsonObject?.str("value").orEmpty()).text().take(350)
            val license=field("LicenseShortName")
            val terms=field("LicenseUrl").replace("http://","https://").let{if(it.startsWith("//creativecommons.org/"))"https:$it" else it}
            val artist=field("Artist")
            val page=info.str("descriptionurl").orEmpty()
            require(artist.isNotBlank() && license.matches(Regex("CC (BY|BY-SA) [1-4][.][0-9]|CC0")) &&
                terms.startsWith("https://creativecommons.org/") && page.startsWith("https://commons.wikimedia.org/wiki/File:"))
            val url=info.str("thumburl") ?: return null
            require(commonsThumbnail(url) && info.getValue("width").jsonPrimitive.int>=480)
            val data=fetch(url,"image/",3_000_000)
            checkPhoto(data)
            val sha=data.fingerprint()
            ctx.storePicture(sha,data)
            currentCoroutineContext().ensureActive()
            return record.copy(image=sha,artist=artist,license=license,terms=terms,page=page)
    }

    suspend fun forecast(ctx:Context,city:String,date:LocalDate):String?=withContext(Dispatchers.IO){
        if(!CityAtlas.chinaTime(city))return@withContext null
        val p=CityAtlas.center(city) ?: return@withContext null
        val today=LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
        if(date<today || date>today.plusDays(6))return@withContext null
        val key="weather:$city:$date"
        entities[key.hashCode().mod(entities.size)].withLock {
            val now=System.currentTimeMillis()
            val pref=disk(ctx)
            if(now-pref.getLong("time:$key",0)<3600000)return@withLock pref.getString(key,null)
            val result=json("https://api.open-meteo.com/v1/forecast?latitude=${p.latitude}&longitude=${p.longitude}&daily=temperature_2m_min,temperature_2m_max,precipitation_probability_max&timezone=Asia%2FShanghai")
            val day=result.getValue("daily").jsonObject
            val i=day.rows("time").indexOf(JsonPrimitive(date.toString()))
            fun value(k:String)=day.rows(k)[i].jsonPrimitive.double.toString()
            val stamp=java.time.LocalTime.now(java.time.ZoneId.of("Asia/Shanghai")).withSecond(0).withNano(0)
            val text="$date · $city  ${value("temperature_2m_min")}–${value("temperature_2m_max")} °C  降水概率最高 ${value("precipitation_probability_max")}% · 北京时间 $stamp 更新"
            pref.edit().putLong("time:$key",now).putString(key,text).apply()
            text
        }
    }

    suspend fun article(link:String)=withContext(Dispatchers.IO){
        val uri=URI(link)
        require(uri.scheme=="https" && uri.host in setOf("www.szmuseum.com","www.nanhaimuseum.org","zh.wikivoyage.org") &&
            uri.userInfo==null && uri.port==-1 && uri.query==null && uri.fragment==null && uri.normalize()==uri &&
            uri.path.startsWith(if(uri.host=="zh.wikivoyage.org")"/wiki/" else if(uri.host=="www.szmuseum.com")"/News/" else "/n1/"))
        val html=fetch(link,"text/html",700000)
        val doc=Jsoup.parse(html.decodeToString())
        doc.select("script,style,form,nav,header,footer,iframe,noscript").remove()
        doc.select("p,article li,main li").map{it.text()}.distinct().filter{it.length in 9..500 && com.example.tripexecutor.domain.safeText(it)}.joinToString("\n").take(6500)
    }
}

internal fun Context.publicInfoEnabled():Boolean=getSharedPreferences("layers04",0).let{
    it.getBoolean("research",it.getBoolean("online",false))
}
