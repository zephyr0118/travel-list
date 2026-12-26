package com.example.tripexecutor.provider

import android.content.Context
import android.graphics.Path
import com.example.tripexecutor.data.ItemEntity
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Site(val name:String,val point:GeoPoint,val id:String,val rank:Int,val kind:String)
class CitySheet(val center:GeoPoint,val paths:List<Path>,val names:Map<String,List<Site>>,val labels:List<Site>){
    // Low-resolution street preview while the full labelled viewport is rendered.
    val overview=android.graphics.Bitmap.createBitmap(720,720,android.graphics.Bitmap.Config.ARGB_8888).also{bmp->
        val c=android.graphics.Canvas(bmp)
        c.translate(360f,360f);c.scale(.56f,.56f)
        val brush=android.graphics.Paint(1)
        fun draw(index:Int,color:Long,width:Float=0f){
            brush.color=color.toInt()
            brush.style=if(width==0f)android.graphics.Paint.Style.FILL else android.graphics.Paint.Style.STROKE
            brush.strokeWidth=width
            c.drawPath(paths[index],brush)
        }
        draw(2,0xffcee6d7);draw(1,0xffa6d8f1);draw(3,0xff9cd4ee,2f)
        draw(5,0xfffcfcfb,1.1f);draw(6,0xffe4d6b9,1.8f);draw(7,0xffb9c4d0,1f)
    }
}

fun GeoPoint.project()=((longitude+180)/360) to
    ((1-asinh(tan(Math.toRadians(latitude.coerceIn(-85.0,85.0))))/PI)/2)
fun GeoPoint.metres(other:GeoPoint):Double = 111195*hypot(latitude-other.latitude,
    (longitude-other.longitude)*cos(Math.toRadians(latitude)))

object CityAtlas {
    @Volatile private var cities:Map<String,GeoPoint> = linkedMapOf(
        "太原" to GeoPoint(37.795,112.505),
        "扬州" to GeoPoint(32.395,119.43),
        "苏州" to GeoPoint(31.311,120.615),
        "南京" to GeoPoint(32.05,118.79),
        "无锡" to GeoPoint(31.575,120.3),
        "常州" to GeoPoint(31.78,119.97),
        "镇江" to GeoPoint(32.19,119.44),
        "杭州" to GeoPoint(30.25,120.16),
        "绍兴" to GeoPoint(30.0,120.58),
        "宁波" to GeoPoint(29.87,121.55),
        "嘉兴" to GeoPoint(30.75,120.75),
        "温州" to GeoPoint(28.01,120.66),
        "福州" to GeoPoint(26.08,119.3),
        "泉州" to GeoPoint(24.91,118.59),
        "厦门" to GeoPoint(24.48,118.1),
        "平潭" to GeoPoint(25.5,119.79),
        "漳州" to GeoPoint(24.51,117.65),
        "潮州" to GeoPoint(23.67,116.635),
        "广州" to GeoPoint(23.13,113.27),
        "深圳" to GeoPoint(22.55,114.06),
        "佛山" to GeoPoint(23.03,113.12),
        "汕头" to GeoPoint(23.36,116.69),
        "上海" to GeoPoint(31.23,121.47),
        "海口" to GeoPoint(20.03,110.33),
        "万宁" to GeoPoint(18.71,110.32),
        "琼海" to GeoPoint(19.2,110.52),
        "文昌" to GeoPoint(19.61,110.82),
        "三亚" to GeoPoint(18.25,109.5),
    )
    val options get()=cities.keys.toList()
    private data class Town(val point:GeoPoint,val zone:String)
    @Volatile private var towns:Map<String,Town> = emptyMap()
    val indexed=kotlinx.coroutines.flow.MutableStateFlow(false)
    suspend fun index(ctx:Context)=withContext(Dispatchers.IO){
        if(indexed.value)return@withContext
        val data=mutableMapOf<String,Town>()
        ctx.assets.open("cities/towns.tsv").bufferedReader().forEachLine{row->
            val c=row.split('\t')
            data[c[0]]=Town(GeoPoint(c[2].toDouble(),c[3].toDouble()),c[5])
        }
        // Publish only pairs shipped with a complete street and name pack.
        val assets=ctx.assets.list("cities").orEmpty().toSet()
        val shipped=linkedMapOf<String,GeoPoint>()
        ctx.assets.open("cities/index.tsv").bufferedReader().forEachLine{line->
            val fields=line.split('\t')
            if(fields.size==3 && fields[0]+".pack" in assets && fields[0]+".tsv.pack" in assets)
                shipped[fields[0]]=GeoPoint(fields[1].toDouble(),fields[2].toDouble())
        }
        cities=cities+shipped
        Districts.index(ctx).forEach{(name,point)->data.putIfAbsent(name,Town(point,"Asia/Shanghai"))}
        towns=data
        indexed.value=true
    }
    private val suffix=Regex("""(?:市)?(?:[一二三四五六七八九十0-9]+[天日]|周末|之旅|旅行|自由行|游玩|出行|慢游|旅游|假期|行程|亲子游|游).*""")
    fun city(hint:String?):String? {
        val h=hint?.trim()?.removeSuffix("市") ?: return null
        if(h in cities || h in towns)return h
        val local=h.replace(Regex("[省市县区镇乡村]$"),"")
        if(local in towns || local in cities)return local
        val admin=h.substringAfterLast("省").removeSuffix("市").substringAfterLast("市")
        if(admin!=h && admin in towns)return admin
        val head=h.takeWhile{it !in " 、，,→·/-"}
        if(head in towns || head in cities)return head
        for(n in minOf(9,h.length-1) downTo 2){
            val name=h.take(n)
            if((name in towns || name in cities) && suffix.matches(h.drop(n)))return name
        }
        return cities.keys.firstOrNull{h.startsWith(it)} ?: cities.keys.singleOrNull{it in h}
    }
    internal fun publicCities(q:String)=(cities.keys+towns.keys.filter{it.length>=2 && towns[it]?.zone=="Asia/Shanghai"})
        .filter{it in q && publicName(it)}.sortedBy{q.indexOf(it)}.distinct().take(6)
    fun center(name:String?)=cities[name] ?: towns[name]?.point
    fun chinaTime(name:String)=name in cities || towns[name]?.zone=="Asia/Shanghai"
    private val lock=Mutex()
    private val cache by lazy { android.util.LruCache<String,CitySheet>(5) }
    fun sheet(city:String?)=city?.let{cache.get(it)}
    suspend fun load(ctx:Context,key:String):CitySheet=withContext(Dispatchers.IO){
        lock.withLock {
            Districts.load(ctx,key)
            cache.get(key)?.let{return@withLock it}
            val center=cities.getValue(key)
            val (x,y)=center.project()
            val paths=List(8){Path()}
            fun open(suffix:String)=GZIPInputStream(ctx.assets.open("cities/$key$suffix.pack").buffered()).buffered()
            DataInputStream(open("")).use { input->
                while(true){
                    val type=input.read()
                    if(type<0)break
                    val path=paths[type]
                    repeat(input.readUnsignedShort()){i->
                        val (u,v)=GeoPoint(input.readInt()/1e5,input.readInt()/1e5).project()
                        val px=((u-x)*1e6).toFloat()
                        val py=((v-y)*1e6).toFloat()
                        if(i==0)path.moveTo(px,py) else path.lineTo(px,py)
                    }
                }
            }
            val names=mutableMapOf<String,MutableList<Site>>()
            val labels=mutableListOf<Site>()
            open(".tsv").bufferedReader().forEachLine { line->
                val c=line.split('\t')
                val site=Site(c[0],GeoPoint(c[1].toDouble(),c[2].toDouble()),c[3],c[4].toInt(),c[5])
                if(site.rank>0 && site.name.length in 2..9)labels.add(site)
                if(site.name.endsWith("屿") || site.kind !in setOf("stop","bus_station","platform","suburb","neighbourhood","quarter")){
                    names.getOrPut(site.name){mutableListOf()}.add(site)
                }
            }
            CitySheet(center,paths,names,labels.distinctBy{it.name}.sortedBy{it.rank}).also{cache.put(key,it)}
        }
    }
    private val alternateNames=mapOf(
        "太原|晋祠博物馆" to "晋祠","太原|永祚寺" to "双塔寺","太原|永祚寺（双塔寺）" to "双塔寺",
        "福州|林觉民·冰心故居" to "冰心故居/林觉民故居","福州|林觉民故居" to "冰心故居/林觉民故居",
        "福州|乌山历史风貌区" to "乌山风景区","福州|于山风景名胜公园" to "于山风景区",
        "福州|三坊七巷南后街" to "南后街","厦门|中山路步行街" to "中山路","厦门|鼓浪屿三丘田码头" to "三丘田码头",
        "泉州|关岳庙" to "通淮关岳庙","厦门|鼓浪屿历史国际社区" to "鼓浪屿"
    )
    fun resolve(city:String?,query:String,loaded:List<CitySheet> = emptyList()):Site? =
        resolveSheet(city,query,loaded) ?: Districts.find(city,query.trim())
    private fun resolveSheet(city:String?,query:String,loaded:List<CitySheet>):Site? {
        val explicit=this.city(city)
        val inferred=this.city(query)
        val key=when{
            explicit==null -> inferred ?: return null
            inferred==null || explicit==inferred -> explicit
            query.endsWith("站") && query.startsWith(inferred) -> inferred
            else -> explicit
        }
        val title=query.trim().removePrefix("抵达").removeSuffix("抵达").removeSuffix("出发")
            .replace(Regex("""(?<=站)\s+(?:高铁|动车|火车|候车|检票|取票)$"""),"")
            .replace(Regex("""(?<=街|巷|商场)购物$"""),"")
        val index=(sheet(key) ?: loaded.firstOrNull{it.center==center(key)})?.names ?: return null
        if(title in setOf("老街","酒店","火车站","车站","餐厅","公园","当地小吃","市中心","早餐","午餐","晚餐","民宿","博物馆","海鲜"))return null
        val rail=title.endsWith("站")
        val basic=title.removePrefix(key+"市").removePrefix(key)
        val aliases=listOfNotNull(title,basic,key+title,alternateNames["$key|$title"],alternateNames["$key|$basic"],
            basic.removeSuffix("历史文化街区").takeIf{it.length>=3},basic.removeSuffix("风景名胜区").takeIf{it.length>=3}).distinct().filter{it.length>=2}
        for(name in aliases){
            val rows=if(rail)(index[name].orEmpty()+index[name.dropLast(1)].orEmpty()).filter{it.kind in setOf("station","train_station")}
                else index[name].orEmpty().filter{it.kind !in setOf("station","train_station","town","village","district","county","city","region","hamlet")}
            val first=rows.minByOrNull{when{it.kind=="park" && it.id.startsWith("w")->0;it.rank==1->1;else->2}} ?: continue
            if(rows.size>1 && rows.all{it.rank==2})return streetRepresentative(rows,emptyList())
            if(rows.any{it.point.metres(first.point)>if(first.kind=="park" && it.kind=="attraction")950 else 600})return null
            return first
        }
        return null
    }
    fun point(s:ItemEntity,hint:String?,loaded:List<CitySheet> = emptyList()):GeoPoint? {
        if(s.latitude!=null || s.longitude!=null)return s.worldPoint(hint)
        return s.worldPoint(hint) ?: resolve(s.city?.ifBlank{null} ?: hint,s.dropoff ?: s.title,loaded)?.point
    }
}

// Streets may be many independently named OSM ways. Only accept a compact connected
// stretch or an unambiguous stretch beside an independently identified itinerary stop.
internal fun streetRepresentative(parts:List<Site>,anchors:List<GeoPoint>):Site?{
    if(parts.isEmpty() || parts.size>200 || parts.any{it.kind !in setOf("pedestrian","primary","secondary","tertiary")})return null
    val unseen=parts.toMutableSet()
    val groups=mutableListOf<List<Site>>()
    while(unseen.isNotEmpty()){
        val group=mutableListOf(unseen.first())
        unseen.remove(group[0])
        var cursor=0
        while(cursor<group.size){
            val current=group[cursor++]
            val linked=unseen.filter{current.point.metres(it.point)<950}
            group.addAll(linked);unseen.removeAll(linked.toSet())
        }
        groups.add(group)
    }
    val valid=groups.singleOrNull() ?: groups.singleOrNull{g->
        anchors.any{a->g.any{it.point.metres(a)<1100}} &&
            groups.filter{it!==g}.none{other->anchors.any{a->other.any{it.point.metres(a)<3500}}}
    } ?: return null
    val mid=GeoPoint(valid.map{it.point.latitude}.average(),valid.map{it.point.longitude}.average())
    if(valid.any{it.point.metres(mid)>1700})return null
    return valid.minByOrNull{it.point.metres(mid)}
}
