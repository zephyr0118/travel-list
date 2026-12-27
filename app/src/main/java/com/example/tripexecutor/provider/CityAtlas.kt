package com.example.tripexecutor.provider

import android.content.Context
import android.graphics.Path
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.data.unconfirmedCloudPlace
import com.example.tripexecutor.domain.StopLayout
import com.example.tripexecutor.domain.layout
import java.io.DataInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Only explicit passenger destinations have a mode-specific arrival point. */
internal fun ItemEntity.passengerMode():StopLayout? {
    if (dropoff.isNullOrBlank() || type !in setOf(ItemType.TRANSIT,ItemType.TRANSPORT)) return null
    return layout().takeIf { it==StopLayout.RAIL || it==StopLayout.METRO }
}

/** A city name can be part of another city or a longer unbroken Latin word.
 * Prefer the longest non-overlapping match and keep itinerary order. */
internal class CityMentions(names:Map<String,String>) {
    private val initial=names.entries.asSequence().filter { it.key.length>=2 }.map { it.key.lowercase() to it.value }
        .sortedByDescending { it.first.length }.groupBy { it.first.first() }
    fun find(text:String):List<String> {
        val q=text.lowercase()
        val results=linkedSetOf<String>()
        var i=0
        while (i<q.length) {
            val picked=initial[q[i]]?.firstOrNull { (name,_) ->
                q.startsWith(name,i) && (name.first() !in 'a'..'z' ||
                    (q.getOrNull(i-1) !in 'a'..'z' && q.getOrNull(i+name.length) !in 'a'..'z'))
            }
            if (picked==null) i++ else {
                if (picked.second.isNotBlank()) results.add(picked.second)
                i+=picked.first.length
            }
        }
        return results.toList()
    }
}

data class Site(
    val name:String, val point:GeoPoint, val id:String, val rank:Int, val kind:String,
    val area:String="", val entity:String="", val commons:String="", val aliases:List<String> = emptyList(),
    val files:List<String> = emptyList(), val parentName:String="", val parentId:String=""
)
class CitySheet(val center:GeoPoint,val paths:List<Path>,val names:Map<String,List<Site>>,val labels:List<Site>){
    // Rasterise only on the low-density street preview worker.
    // Loading local POIs must not also allocate a 720x720 bitmap.
    val overview by lazy {
        android.graphics.Bitmap.createBitmap(720,720,android.graphics.Bitmap.Config.ARGB_8888).also{bmp->
            val c=android.graphics.Canvas(bmp)
            c.translate(360f,360f);c.scale(.56f,.56f)
            val brush=android.graphics.Paint(1)
            fun draw(index:Int,color:Long,width:Float=0f){
                brush.color=color.toInt()
                brush.style=if(width==0f)android.graphics.Paint.Style.FILL else android.graphics.Paint.Style.STROKE
                brush.strokeWidth=width
                c.drawPath(paths[index],brush)
            }
            draw(2,0xffc7efc2);draw(1,0xffc0ecff);draw(3,0xffbde6fb,2f)
            draw(5,0xffffffff,1.1f);draw(6,0xffe8f0ff,1.8f);draw(7,0xffc9cfd4,1f)
        }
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
    private data class Town(val point:GeoPoint,val zone:String,val country:String?=null)
    @Volatile private var towns:Map<String,Town> = emptyMap()
    @Volatile private var global:Map<String,Town> = emptyMap()
    @Volatile private var canonical=emptyMap<String,String>()
    // Original public GeoNames groups, including alternate spellings that
    // never appear in the local POI index. Filter before any external use.
    @Volatile private var aliasGroups=emptyMap<String,Set<String>>()
    @Volatile private var mentions=CityMentions(emptyMap())
    val indexed=kotlinx.coroutines.flow.MutableStateFlow(false)
    private val indexGuard=Mutex()
    suspend fun index(ctx:Context)=withContext(Dispatchers.IO){
        if(indexed.value)return@withContext
        indexGuard.withLock {
            if(!indexed.value) buildIndex(ctx)
        }
    }
    private fun buildIndex(ctx:Context) {
        val data=mutableMapOf<String,Town>()
        val names=mutableMapOf<String,MutableSet<String>>()
        ctx.assets.open("cities/towns.tsv").bufferedReader().forEachLine{row->
            val c=row.split('\t')
            val country=c[4].takeIf { it.length==2 && it.all { ch -> ch in 'A'..'Z' } }
            data[c[0]]=Town(GeoPoint(c[2].toDouble(),c[3].toDouble()),c[5],country)
            names.getOrPut(c[1]) { linkedSetOf() }.add(c[0])
        }
        // Only Chinese spellings with one GeoNames ID can inherit a folded
        // script variant. Never join different IDs by a similar romanisation,
        // punctuation removal, or geographic proximity.
        val scriptAliases=mutableMapOf<String,String?>()
        for ((id,aliases) in names) for (name in aliases) {
            if (name.length<2 || !name.all { it in '一'..'龥' }) continue
            val simple=name.placeKey()
            if (simple in scriptAliases && scriptAliases[simple]!=id) scriptAliases[simple]=null
            else scriptAliases[simple]=id
        }
        for ((simple,id) in scriptAliases) {
            if (id==null || simple in data) continue
            val group=names.getValue(id)
            data[simple]=data.getValue(group.first())
            group.add(simple)
        }
        // Publish only pairs shipped with a complete street and name pack.
        val assets=ctx.assets.list("cities").orEmpty().toSet()
        ctx.cityTable("world61",assets)?.let { table ->
            val world=mutableMapOf<String,Town>()
            val countries=names.mapValues { (_,labels) ->
                labels.mapNotNull { data[it]?.country }.distinct().singleOrNull()
            }
            table.forEachLine { line ->
                val f=line.split('\t')
                world[f[0]]=Town(GeoPoint(f[1].toDouble(),f[2].toDouble()),f[3],countries[f.getOrNull(4)])
                f.getOrNull(4)?.let { id -> names[id]?.add(f[0]) }
            }
            global=world
        }
        val shipped=linkedMapOf<String,GeoPoint>()
        ctx.assets.open("cities/index.tsv").bufferedReader().forEachLine{line->
            val fields=line.split('\t')
            if(fields.size==3 && fields[0]+".pack" in assets && fields[0]+".tsv.pack" in assets)
                shipped[fields[0]]=GeoPoint(fields[1].toDouble(),fields[2].toDouble())
        }
        cities=cities+shipped
        Districts.index(ctx).forEach{(name,point)->data.putIfAbsent(name,Town(point,"Asia/Shanghai","CN"))}
        PlaceAreas.indexViews(ctx) { label ->
            val id=scriptAliases[label]
            val town=data[label]
            if (id!=null && town?.country=="CN" && names[id]?.contains(label)==true)
                ("g"+id) to town.point else null
        }
        towns=data
        indexNames(names.values)
        loadPublicCovers(ctx)
        indexed.value=true
    }
    /** Only connect script variants with the same source ID. Never identify
     * distinct cities by similar romanisations or by a shared viewport centre. */
    private fun indexNames(groups:Collection<Set<String>>) {
        val labels=mutableMapOf<String,String>()
        val local=mutableMapOf<String,String>()
        val aliases=mutableMapOf<String,Set<String>>()
        val lookup=cities.keys.associateByTo(mutableMapOf()) { it.placeKey() }
        cities.keys.forEach { labels[it]=it }
        for (area in PlaceAreas.all()) {
            val stem=area.name.adminStem()
            if (stem.length<2 || !publicName(area.name) || !PoiCatalogue.has(area.name)) continue
            // Shortened district names often coincide with ordinary words.
            // An explicit suffix keeps a district eligible for local search.
            if (area.level==6 && area.name.endsWith("区") && area.city!=area.name) {
                labels[area.name]=area.name
                continue
            }
            val accepted=when {
                area.level==4 && area.city.isBlank() -> false
                area.level==6 && !area.name.endsWith("市") && area.name!=area.city -> false
                else -> true
            }
            if (accepted && center(stem)!=null && PoiCatalogue.has(stem)) {
                val key=lookup.getOrPut(stem.placeKey()) { stem }
                labels[area.name]=key
                labels[stem]=key
            } else if (area.level==6 && center(area.name)!=null) labels[area.name]=area.name
        }
        // Some GeoNames jurisdictions have indexed public POIs but are
        // outside the PBF hierarchy. Keep their explicit city spellings too.
        for ((name,town) in towns) {
            if (town.zone=="Asia/Shanghai" || !PoiCatalogue.has(name) || !publicName(name)) continue
            val key=lookup.getOrPut(name.placeKey()) { name }
            labels[name]=key
        }
        for (group in groups) {
            if (group.size<2) continue
            val options=group.mapNotNull { lookup[it] ?: lookup[it.placeKey()] }.distinct()
            val representative=options.singleOrNull()
            for (n in group) aliases[n]=group
            // Most international names are only used to corroborate a venue
            // during research. They do not need validation on every startup.
            if (representative==null) continue
            val public=group.visibleSpellings()
            if (public.size<2) continue
            for (n in public) {
                local[n]=representative
                labels.putIfAbsent(n,representative)
            }
        }
        // Consume ambiguous full district names before matching a shorter
        // homonymous city in another province. E.g. 朝阳区 is not 朝阳市.
        for (area in PlaceAreas.all()) if (PlaceAreas.ambiguous(area.name)) labels[area.name]=""
        aliasGroups=aliases
        canonical=local
        mentions=CityMentions(labels)
    }
    private fun String.cityHint()=trim().removeSuffix("特别行政区").removeSuffix("特別行政區").removeSuffix("市")
    private fun Set<String>.visibleSpellings()=filterTo(linkedSetOf()) {
        (it.length>=3 || it.firstOrNull() in '一'..'龥') && publicName(it)
    }
    internal fun publicAliases(city:String):Set<String> {
        val key=city.cityHint().lowercase()
        val group=aliasGroups[key]?.visibleSpellings() ?: return emptySet()
        return if (group.size>=2 && key in group) group else emptySet()
    }
    internal fun localName(city:String?):String? {
        if (city.isNullOrBlank() || PlaceAreas.blocked(city)) return null
        PlaceAreas.scope(city)?.let { return it.lookupName() }
        val key=city.cityHint()
        return canonical[key.lowercase()] ?: key
    }

    private val suffix=Regex("""(?:市)?(?:[一二三四五六七八九十0-9]+[天日]|周末|之旅|旅行|自由行|游玩|出行|慢游|旅游|假期|行程|亲子游|游).*""")
    fun city(hint:String?):String? {
        if (hint.isNullOrBlank() || PlaceAreas.blocked(hint)) return null
        PlaceAreas.scope(hint)?.let { return it.lookupName() }
        val h=hint.cityHint()
        canonical[h.lowercase()]?.let { return it }
        if(h in cities || h in towns || h.lowercase() in global || PoiCatalogue.has(h))return h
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
    internal fun publicCities(q:String)=mentions.find(q)
    fun center(name:String?):GeoPoint? {
        val key=localName(name)
        return cities[key] ?: towns[key]?.point ?: global[key?.lowercase()]?.point ?: PlaceAreas.center(key)
    }
    internal fun zone(name:String):String?=towns[name]?.zone ?: global[name.lowercase()]?.zone
    fun chinaTime(name:String)=name in cities || towns[name]?.zone=="Asia/Shanghai"
    /** Exact geographic evidence only. A trip heading containing the name of
     * a country or a second city must not determine service time or currency.
     * Only aliases sharing the published GeoNames ID inherit a country code. */
    fun temporalRegion(hint:String?):Pair<String,String?>? {
        if (!indexed.value || hint.isNullOrBlank() || hint.length>160) return null
        val raw=hint.trim()
        val key=localName(raw) ?: return null
        val scope=PlaceAreas.serviceArea(raw)
        val exact=if (scope==null) towns[key] ?: global[key.lowercase()] else {
            sequenceOf(scope.province,scope.city).mapNotNull { towns[it.cityHint()] }
                .firstOrNull { it.country in setOf("HK","MO","TW") }
        }
        val local=scope!=null || key in cities
        val zone=exact?.zone ?: if (local) "Asia/Shanghai" else return null
        val valid=runCatching { java.time.ZoneId.of(if (zone=="Asia/Urumqi") "Asia/Shanghai" else zone).id }
            .getOrNull() ?: return null
        return valid to (exact?.country ?: if (local) "CN" else null)
    }
    fun forecastZone(name:String):String? {
        // Use the same service day as the planner, including districts
        // whose parent has its own zone and ISO region code.
        if (indexed.value) return temporalRegion(name)?.first
        val local=localName(name) ?: return null
        val area=zone(local) ?: if (local in cities || PlaceAreas.scope(local)!=null) "Asia/Shanghai" else return null
        // Mainland itineraries and their service days use Beijing time.
        return runCatching { java.time.ZoneId.of(if (area=="Asia/Urumqi") "Asia/Shanghai" else area).id }.getOrNull()
    }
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
                if (PoiCatalogue.withheld(c[3],c[5])) return@forEachLine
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
        match(city,query,loaded).chosen

    /** Public city, exact title and local aliases are separate. Hints may retrieve
     * extra candidates but cannot override an explicit branch or an existing pin. */
    internal fun match(
        city:String?,query:String,loaded:List<CitySheet> = emptyList(),anchors:List<GeoPoint> = emptyList(),
        type:ItemType?=null,aliases:List<String> = emptyList(),metroOnly:Boolean?=null
    ):LocalResolution {
        val title=query.cleanPlace()
        if(!title.placeKey().usablePlace())return LocalResolution(null,emptyList(),PlaceIssue.INVALID)
        if (!city.isNullOrBlank() && PlaceAreas.blocked(city))
            return LocalResolution(null,emptyList(),PlaceIssue.NO_CITY)
        val explicit=this.city(city)
        // A station name may start with the name of another city (a road,
        // plaza or campus). It must not silently override an explicit city.
        val key=explicit ?: if (city.isNullOrBlank()) this.city(title)
            ?: return LocalResolution(null,emptyList(),PlaceIssue.NO_CITY)
            else return LocalResolution(null,emptyList(),PlaceIssue.NO_INDEX)
        val sheets=(sheet(key) ?: loaded.firstOrNull{it.center==center(key)})?.names
        val local=Districts.names(key)
        val poi=PoiCatalogue.names(key) ?: if (metroOnly!=null) PoiCatalogue.ticketNames(key) else null
        if(local==null && poi==null && sheets==null)return LocalResolution(null,emptyList(),PlaceIssue.NO_INDEX)
        val basic=title.removePrefix(key+"市").removePrefix(key)
        val linked=listOfNotNull(alternateNames["$key|$title"],alternateNames["$key|$basic"],
            basic.removePrefix("北岳").takeIf{it.length>=2 && it!=basic}).toSet()+aliases.filter { title.sameBranch(it) }
        val main=if (title.endsWith("本馆")) landmarks.singleOrNull {
            it.city==key && it.name==title.removeSuffix("本馆")
        } else null
        val terms=linkedSetOf(title,basic,key+title)
        title.parentLabel()?.let(terms::add)
        title.removeSuffix("旧址").takeIf { it.length>=4 && it!=title }?.let(terms::add)
        terms.addAll(linked)
        main?.let { terms.add(it.name) }
        val search=terms.filter{it.length>=2}.flatMapTo(linkedSetOf()){term->
            val names=term.subjectKeys(key)
            val variants=names.flatMap { n -> listOf(n,n.basePlace(),n.removeSuffix("站"),n+"景区",n+"风景区",n+"风景名胜区", n+"公园", n+"步行街区") }
            listOf(term)+variants
        }
        val rows=buildList<Site>{
            // Prefer a richer copy of the same OSM object regardless of which
            // index, language, or alias retrieved it.
            for(term in search)addAll(poi?.get(term).orEmpty())
            for(term in search){
                addAll(sheets?.get(term).orEmpty())
                addAll(local?.get(term).orEmpty())
            }
            // An alias can find a subject before its original public name.
            // Its separately indexed gates must still reference that object.
            if (poi!=null) {
                val found=mapTo(hashSetOf()) { it.id }
                val originals=mapTo(linkedSetOf()) { it.name.placeKey() }
                for (label in originals) if (label !in search)
                    addAll(poi[label].orEmpty().filter { it.parentId.isNotEmpty() && it.parentId in found })
            }
        }
        // A qualified main gallery can inherit the unqualified local name
        // only when its original identifier and known coordinates also match.
        val matched=if (main==null) rows else rows.map { site ->
            if (site.entity==main.source && site.kind=="museum" && site.point.metres(main.point)<250 &&
                site.name.placeKey()==main.name.placeKey()) site.copy(aliases=site.aliases+title) else site
        }
        val osm=matched.filterNot { it.id.startsWith("Q") || it.id.startsWith("g") }
        val localResult=resolveLocal(key,title,osm,linked,anchors,type,center(key),metroOnly)
        if (metroOnly!=null) return localResult
        val wiki=resolveLocal(key,title,rows.filter { it.id.startsWith("Q") },linked,anchors,type)
        val confirmed=localResult.confirmedVenue(key,title,wiki,type,anchors)
        val primary=if (confirmed==null) localResult else localResult.copy(
            chosen=confirmed,issue=PlaceIssue.READY,
            entrances=osm.filter { it.parentId==confirmed.id && it.kind in setOf("entrance","exit","visitor","ticket") }
                .distinctBy { it.id })
        primary.distinguishVenues(title,wiki,type)?.let { return it }
        val found=primary.chosen
        if (found!=null && wiki.chosen!=null) {
            // Heterogeneous datasets remain separate on disk. Only attach a
            // cross-reference when the subject, branch and location agree.
            val linkedSite=wiki.chosen
            if (found.alternativeIdentity(linkedSite)) return primary.copy(alternative=linkedSite)
            val distance=found.point.metres(linkedSite.point)
            val radius=if (found.entity==linkedSite.entity && found.entity.isNotBlank() &&
                found.kind in setOf("park","national_park","nature_reserve","peak","island","protected_area")) 3500 else 650
            if (distance<=radius && (found.entity.isEmpty() || found.entity==linkedSite.entity) &&
                found.kind !in vendors && found.kind !in stations && found.kind !in streetKinds &&
                found.name.placeKey() in linkedSite.name.subjectKeys(key)) {
                return primary.copy(chosen=found.copy(entity=linkedSite.entity,
                    commons=found.commons.ifBlank { linkedSite.commons },
                    aliases=(found.aliases+linkedSite.aliases).distinct(),files=linkedSite.files))
            }
        }
        if (primary.issue==PlaceIssue.MULTIPLE && wiki.chosen!=null) {
            val record=wiki.chosen
            // A large, named attraction can have both an area and an off-centre
            // label node. Require an independently indexed identifier, a nearby
            // outline and only unlinked, exact namesakes in the same district.
            val outline=primary.candidates.singleOrNull { site ->
                site.entity.isNotEmpty() && site.entity==record.entity &&
                    site.kind in setOf("attraction","park","garden","national_park","protected_area") &&
                    site.id.firstOrNull() in setOf('w','r') && site.name.placeKey()==record.name.placeKey() &&
                    site.name.placeKey()==title.placeKey() && site.point.metres(record.point)<1800
            }
            if (outline!=null && outline.area.isNotBlank() && primary.candidates.all { other ->
                other.id==outline.id || other.id.startsWith("n") && other.entity.isBlank() &&
                    other.name==outline.name && other.area==outline.area && other.kind==outline.kind &&
                    other.point.metres(outline.point)<1600 && other.point.metres(record.point)<1600
            }) return primary.copy(chosen=outline.copy(aliases=(outline.aliases+record.aliases).distinct(),
                commons=outline.commons.ifBlank { record.commons },files=record.files),issue=PlaceIssue.REGION,
                entrances=osm.filter { it.parentId==outline.id && it.kind in setOf("entrance","exit","visitor","ticket") }
                    .distinctBy { it.id })
        }
        if (found!=null || primary.candidates.isNotEmpty())return primary
        if (wiki.chosen!=null || wiki.candidates.isNotEmpty())return wiki.copy(entrances=primary.entrances)
        val geo=resolveLocal(key,title,rows.filter { it.id.startsWith("g") },linked,anchors,type)
        if (geo.chosen!=null || geo.candidates.isNotEmpty())return geo.copy(entrances=primary.entrances)
        val excluded=PoiCatalogue.rejectedIds(key,title)
        if (excluded.isNotEmpty()) return primary.copy(issue=PlaceIssue.OTHER_CITY,
            rejected=primary.rejected+excluded.size,excluded=excluded)
        return primary
    }
    private val streetTerminal=Regex("""(?:路|大街|街道|街|巷|大道|广场|公园|博物馆|学校|大学|学院|医院|小区|公交|汽车|地铁|体育场|体育馆|商业街)站?$""")
    private val modeSuffix=Regex("""\s*[(（](?:地铁|轨道交通|高铁|动车|铁路|火车)[）)]$""")
    private val numberedDoor=Regex("""^(.{2,}?站)\s*([a-zA-Z][0-9]{0,2}|[0-9]{1,2})\s*(?:号)?(出入口|出口|入口|口)$""")
    private fun stationText(station:String)=java.text.Normalizer.normalize(station.cleanPlace(),
        java.text.Normalizer.Form.NFKC).replace(modeSuffix,"").trim()
    private fun stationName(station:String):String {
        val text=stationText(station)
        val raw=numberedDoor.matchEntire(text)?.groupValues?.get(1) ?: text
        if (raw.length<2 || raw.endsWith("站") || raw.endsWith("station",ignoreCase=true)) return raw
        return if (raw.last() in '一'..'龥') raw+"站" else raw
    }
    /** Local indexes to preload for a ticket. Do not infer another city from
     * its namesake road, and do not search the remote network for tickets. */
    internal fun stationCities(station:String):List<String> {
        val name=stationName(station)
        if (streetTerminal.containsMatchIn(name) || !name.placeKey().usablePlace()) return emptyList()
        val exact=publicCities(name).filter { city ->
            (publicAliases(city)+city).any { key -> name.startsWith(key,ignoreCase=true) }
        }
        return exact.distinct()
    }
    internal fun namedPassengerStation(
        explicitCity:String?,station:String,loaded:List<CitySheet> = emptyList(),metro:Boolean=false
    ):Site?=passengerStation(explicitCity,station,loaded,metro).chosen

    private fun passengerStation(
        explicitCity:String?,station:String,loaded:List<CitySheet>,metro:Boolean
    ):LocalResolution {
        val request=numberedDoor.matchEntire(stationText(station))
        val name=stationName(station)
        val city=city(explicitCity)
        val unavailable=LocalResolution(null,emptyList(),PlaceIssue.NO_CITY)
        if (explicitCity!=null && PlaceAreas.blocked(explicitCity)) return unavailable
        if (!name.placeKey().usablePlace()) return unavailable.copy(issue=PlaceIssue.INVALID)
        fun resolveIn(town:String):LocalResolution {
            val variants=linkedSetOf(name)
            val prefix=town.adminStem()
            val rest=name.removePrefix(prefix)
            if (metro) {
                if (name.endsWith("地铁站")) {
                    val bare=name.removeSuffix("地铁站")
                    variants.add(if (bare.endsWith("站")) bare else bare+"站")
                }
                // A rail terminal's connecting metro can use the full 火车站
                // designation. The requested direction must survive the alias.
                if (rest in setOf("站","东站","南站","西站","北站")) {
                    variants.add(prefix+"火车"+rest)
                    variants.add(prefix+rest.removeSuffix("站")+"火车站")
                }
            } else if (name.endsWith("火车站") || name.endsWith("高铁站")) {
                variants.add(name.dropLast(3)+"站")
            }
            var last=unavailable
            for (label in variants) {
                val result=match(town,label,loaded,metroOnly=metro)
                if (request!=null && result.chosen!=null) {
                    val code=request.groupValues[2].placeKey()
                    val entering=request.groupValues[3]=="入口"
                    val doors=result.entrances.filter {
                        it.parentId==result.chosen.id && it.kind in setOf("entrance","subway_entrance","exit") &&
                            (!entering || it.kind!="exit") && it.name.substringBefore("·").trim().placeKey()==code
                    }
                    val door=doors.singleOrNull()
                    return LocalResolution(door,doors,when {
                        door!=null -> PlaceIssue.READY
                        doors.isNotEmpty() -> PlaceIssue.MULTIPLE
                        else -> PlaceIssue.FILTERED
                    })
                }
                if (request!=null && result.candidates.isNotEmpty()) {
                    // An unresolved parent is not a set of candidate exits.
                    // A private correction can only select an actual doorway.
                    return result.copy(candidates=emptyList(),entrances=emptyList(),scores=emptyMap())
                }
                if (result.chosen!=null || result.candidates.isNotEmpty()) return result
                last=result
            }
            return last
        }
        val local=city?.let(::resolveIn)
        if (local?.chosen!=null || !local?.candidates.isNullOrEmpty() || metro && city!=null)
            return local ?: unavailable
        val cross=stationCities(name).singleOrNull()?.takeIf { it!=city } ?: return local ?: unavailable
        val result=resolveIn(cross)
        // An unlabelled building alone cannot establish an intercity ticket.
        val chosen=result.chosen
        if (chosen!=null && !metro && chosen.kind=="train_station" && chosen.entity.isEmpty() &&
            result.candidates.none { it.kind=="station" || it.kind=="halt" })
            return result.copy(chosen=null,issue=PlaceIssue.FILTERED,entrances=emptyList())
        return result
    }

    internal fun ticketMatch(s:ItemEntity,hint:String?,loaded:List<CitySheet> = emptyList()):LocalResolution? {
        val mode=s.passengerMode() ?: return null
        return passengerStation(s.city?.ifBlank { null } ?: hint,s.dropoff.orEmpty(),loaded,mode==StopLayout.METRO)
    }
    fun point(s:ItemEntity,hint:String?,loaded:List<CitySheet> = emptyList()):GeoPoint? {
        if(s.latitude!=null || s.longitude!=null)return s.worldPoint(hint)
        if(s.unconfirmedCloudPlace())return null
        ticketMatch(s,hint,loaded)?.let { return it.chosen?.point }
        return s.worldPoint(hint) ?: match(s.city?.ifBlank{null} ?: hint,s.dropoff ?: s.title,
            loaded,type=s.type,aliases=s.localAliases()).chosen?.point
    }
}

// Streets may be many independently named OSM ways. Only accept a compact connected
// stretch or an unambiguous stretch beside an independently identified itinerary stop.
internal fun streetRepresentative(parts:List<Site>,anchors:List<GeoPoint>):Site?{
    if(parts.isEmpty() || parts.size>200 || parts.any{it.kind !in streetKinds})return null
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
