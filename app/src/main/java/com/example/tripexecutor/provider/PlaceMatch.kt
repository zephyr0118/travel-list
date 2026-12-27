package com.example.tripexecutor.provider

import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale

/** Coordinates here and in the POI index are WGS84. A subject point is not a gate. */
enum class PlaceRole { SUBJECT, AREA, STREET, ENTRANCE, EXIT, VISITOR, TICKET, PEAK, STATION, BRANCH }

enum class PlaceIssue(val label: String) {
    NOT_CHECKED("尚未查询"), READY("已匹配"), PRIVATE("仅在本机查看"), DISABLED("公开资料检索已关闭"),
    INVALID("地点名称缺少可检索信息"), NO_CITY("缺少城市信息"), NO_INDEX("当地暂无离线索引"),
    NONE("没有找到同名地点"), OTHER_CITY("同名地点位于其他地区"), FILTERED("候选地点与名称或类别不符"),
    MULTIPLE("有多个同名地点"), BRANCHES("需要确认分店或馆区"), MULTIPLE_ENTRIES("有多个出入口"), ENTRY_AVAILABLE("有可选的出入口"), EXIT_ONLY("仅查到出口，入口未核实"),
    SUBJECT_ONLY("已找到主体，入口未核实"), REGION("已匹配片区，入口未核实"), CONFLICT("来源标注不一致"),
    OFFLINE("网络不可用"), TIMEOUT("资料查询超时"), LIMITED("资料源限流，稍后再试"), SEARCH_BUSY("公开检索繁忙，稍后再试"),
    UNAVAILABLE("资料源暂时不可用"), DECLINED("资料源未接受这项请求"), NO_IMAGE("未找到对应实景图"), WRONG_SUBJECT("候选图片与主体不符"),
    NO_LICENSE("候选图片缺少明确许可"), DOWNLOAD("图片下载失败"), DECODE("图片无法读取"),
    STORAGE("本地缓存写入失败"), METERED("已节约流量，仅加载首图")
}

@Serializable
data class PlaceOption(
    val id: String, val name: String, val area: String, val kind: String,
    val lat: Double, val lon: Double, val source: String, val reference: String,
    val role: PlaceRole = PlaceRole.SUBJECT, val entity: String = "",
    val confidence: Int = 0
) {
    val point get() = GeoPoint(lat, lon)
}

@Serializable
data class PlaceDiagnostics(
    val location: PlaceIssue = PlaceIssue.NOT_CHECKED,
    val entrance: PlaceIssue = PlaceIssue.NOT_CHECKED,
    val media: PlaceIssue = PlaceIssue.NOT_CHECKED,
    val candidates: List<PlaceOption> = emptyList(),
    val checked: Long = 0, val retryAt: Long = 0, val pictures: Int = 0,
    val rejected: Int = 0, val considered: Int = 0,
    val placeId: String = "", val version: Int = PLACE_VERSION
) {
    fun summary(): String = when {
        location !in setOf(PlaceIssue.READY, PlaceIssue.REGION) -> location.label
        pictures > 0 -> "已缓存 " + pictures + " 张实景图" + if (media.retryableMedia()) " · "+media.label else ""
        media == PlaceIssue.NOT_CHECKED -> entrance.label
        else -> media.label
    }
}

internal const val PLACE_VERSION = 614

// Ordinal name evidence, not a probability. Labelled pairs retain possible
// competitors through a 9-point lead. A full name leads a merely derived
// spelling by 11 or more. Independent role and geography checks still apply.
internal const val NAME_COMPETITION_MARGIN=9

internal val stations = setOf("station", "train_station", "halt", "metro", "terminal", "ferry_terminal")
internal val streetKinds = setOf("street", "pedestrian", "primary", "secondary", "tertiary", "living_street")
private val areas = setOf("quarter", "neighbourhood", "suburb", "village", "hamlet", "town", "wood", "island", "nature_reserve", "protected_area", "national_park")
// Location role only. Do not relax containment, co-location or distance
// requirements for gate matching when a site gains a broader visual role.
private val regionalKinds=areas+setOf("park","forest","lake","river","water","bay","stream",
    "reservoir","theme_park","water_park")
internal val vendors = setOf("hotel", "guest_house", "hostel", "restaurant", "food_court", "cafe", "bakery", "ice_cream", "pastry", "mall", "books", "department_store")
private val notDestinations = setOf("city", "county", "district", "region", "transportation", "platform", "bus_station", "stop", "stop_position", "bus_stop", "parking", "signal", "traffic_signals", "hospital", "school")
private val unavailableLabel=Regex("""[（(][^（）()]{0,10}(?:预留站?|预留地址|在建|待建|拟建|建设中|尚未开通|未开放|停业|停止运营|已停运|已停用|已拆除)[）)]|预留地块$""")
private val branchEnd = Regex("""([东南西北中主本新老总分左右一二三四五六七八九十0-9](?:分?馆|门|校区|院区|站房|入口|出口)|(?:[一-龥0-9]{1,8})校区|(?:[一-龥0-9]{1,8})分店|航站楼|分馆|分院|总店|旗舰店)$""")
private val generic = setOf("museum","park","hotel","station","airport","oldtown","cafe","café","mainstreet","restaurant","老街","书屋","酒店","火车站","车站","餐厅","公园","当地小吃","市中心","早餐","午餐","晚餐","民宿","博物馆","海鲜","古城","景区","古镇","图书馆","美术馆","小吃","休息","入口","出口","商场","广场","寺庙","市场","酒店区","游客中心","地铁站","花园","车站附近")
private val sharedCampus = Regex("""^(.+?(?:大学|学院|学校|博物馆|美术馆|医院))(.{1,8})(校区|院区|分馆)$""")
private val shopBranch = Regex("""^(.{2,}?(?:楼|园|居|家|馆|庄|坊|厅|社|店|斋|阁|铺|堂|轩|记|轩|舍))(.{1,8})(?:街|路|巷|商场|广场|校区|中心|大厦|分)店$""")
private val namedBranch=Regex("""^([^()（）]{2,})[(（]([^()（）]{1,24}(?:店|校区|分馆|院区|站房|航站楼|入口|出口))[)）]$""")
// A proper name (e.g. a square or a neighbourhood) can designate an
// institution's individual venue even without a direction or the word 分馆.
// Single-direction names are handled separately to keep short aliases valid.
private val namedInstitution=Regex("""^(.{1,20}?(?:博物馆|博物院|图书馆|美术馆|艺术馆|纪念馆|科技馆|博览馆|文化馆|展览馆))([一-龥a-z0-9]{2,12}?馆)$""")
internal fun String.institutionWing():String? {
    if (length<6 || none { it=='馆' || it=='館' }) return null
    return namedInstitution.matchEntire(placeKey())?.groupValues?.get(2)
}
private val terminalNumber=Regex("""(?:t?([0-9]{1,2})号?航站楼|(?:terminal|航站楼t?)([0-9]{1,2})|t([0-9]{1,2}))$""")
private fun String.terminalId()=terminalNumber.find(this)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
internal fun String.parentLabel(): String? {
    namedBranch.matchEntire(trim())?.let { return it.groupValues[1].placeKey().takeIf { key -> key.usablePlace() } }
    val venue=institutionWing()
    if (venue!=null) return placeKey().removeSuffix(venue)
    return (sharedCampus.matchEntire(this) ?: shopBranch.matchEntire(this))?.groupValues?.get(1)
}
private fun String.branchLabel():String? {
    namedBranch.matchEntire(trim())?.let { return it.groupValues[2].placeKey() }
    val value=placeKey()
    return value.parentLabel()?.let { value.removePrefix(it) }
}

private fun stationConflict(a:String,b:String):Boolean {
    val left=a.removeSuffix("站")
    val right=b.removeSuffix("站")
    if (left==right || left.length<2 || right.length<2) return false
    fun root(label:String)=if (label.length>2 && label.last() in "东南西北") label.dropLast(1) else label
    return root(left)==root(right)
}
private val numericSuffix = Regex("""([零〇一二三四五六七八九十]{1,3})(?=号(?:门|馆|楼|站)|号线|航站楼|号口|校区|号桥)""")
private val punctuation = Regex("""[\s\p{Z}·•‧、().,，_（）\-‐–]""")
private val compactSuffix = Regex("""(历史文化街区|历史风貌区|风景名胜区|旅游风景区|风景区|旅游景区|国家考古遗址公园|遗址公园|景区|步行街区)$""")
private val shoppingSuffix=Regex("""(?<=街|巷|商场)购物$""")
private val trailMode = Regex("""(?<=站)\s+(高铁|动车|火车|候车|检票|取票)$""")
private val characterTable = CharArray('\u9fff'-'一'+1).also { table ->
    val pairs = "別别臺台灣湾閩闽門门東东華华廣广萬万國国園园館馆區区鄉乡鎮镇縣县島岛廟庙龍龙樓楼長长遺遗蹟迹宮宫藝艺觀观橋桥蘇苏開开壇坛鐵铁遊游峽峡體体歷历運运亞亚鳳凤風风雲云嶺岭車车樹树場场莊庄盧卢麵面麥麦頭头廳厅書书邊边戲戏紀纪線线慶庆記记號号牆墙兒儿樂乐階阶總总義义濱滨濟济鄭郑漢汉陽阳陳陈齊齐瑪玛電电藥药術术環环學学醫医貿贸畫画寶宝廠厂遠远貴贵濕湿鐘钟崗岗滬沪錄录豐丰興兴寧宁爾尔鋪铺愛爱嶼屿鷺鹭黃黄張张麼么寬宽極极劇剧櫻樱壽寿難难鹽盐閣阁隱隐積积陸陆騎骑銅铜庫库覽览參参點点準准圓圆濃浓舊旧買买鄧邓連连壩坝蓮莲網网飛飞雞鸡紅红綠绿獅狮飯饭鳥鸟櫃柜變变蕩荡鹹咸濤涛紹绍蘭兰傳传聖圣壺壶雜杂碼码輪轮導导禮礼內内雙双葉叶藍蓝樞枢機机澤泽棧栈創创讀读陣阵倫伦紐纽約约羅罗維维賓宾奧奥馬马納纳薩萨裡里貝贝萊莱頓顿蘊蕴達达澗涧爐炉謨谟瀋沈聶聂賽赛"
    for (i in pairs.indices step 2) table[pairs[i]-'一']=pairs[i+1]
}

/** Keep the NFKC path for mixed scripts, compatibility ideographs, width and
 * spacing. Basic Han, lowercase Latin and digits are already in normal form.
 * No input (including a user's private label) is retained in a key cache. */
internal fun String.placeKey(): String {
    val plain=all { it in '一'..'\u9fff' || it in 'a'..'z' || it in '0'..'9' }
    val text=if (plain) this else Normalizer.normalize(trim(),Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val first=text.indexOfFirst { it in '一'..'\u9fff' && characterTable[it-'一']!='\u0000' }
    val folded=if (first<0) text else buildString(text.length) {
        append(text,0,first)
        for (i in first until text.length) {
            val ch=text[i]
            val mapped=if (ch in '一'..'\u9fff') characterTable[ch-'一'] else '\u0000'
            append(if (mapped=='\u0000') ch else mapped)
        }
    }
    val key=if (plain) folded else punctuation.replace(folded,"")
    if ('号' !in key && '航' !in key && '校' !in key) return key
    return numericSuffix.replace(key) { match ->
        val n = match.value.replace('〇','零')
        val digits = "零一二三四五六七八九"
        when {
            n == "十" -> "10"
            n.count { it == '十' } == 1 && n.substringBefore('十').length <= 1 && n.substringAfter('十').length <= 1 ->
                ((n.substringBefore('十').singleOrNull()?.let(digits::indexOf) ?: 1) * 10 +
                    (n.substringAfter('十').singleOrNull()?.let(digits::indexOf) ?: 0)).toString()
            '十' !in n -> n.map { digits.indexOf(it) }.joinToString("")
            else -> match.value
        }
    }
}

internal fun String.adminStem(): String {
    val s = trim()
    if (s.endsWith("特别行政区") || s.endsWith("特別行政區")) return s.dropLast(5)
    return if (s.length > 2) s.removeSuffix("市").removeSuffix("县").removeSuffix("区") else s
}

internal fun String.usablePlace() = length in 2..90 && this !in generic && none(Char::isISOControl)
internal fun String.cleanPlace() = trim().removePrefix("抵达").removeSuffix("抵达").removeSuffix("出发")
    .replace(trailMode, "").replace(shoppingSuffix, "").trim()

internal fun String.basePlace(): String = replace(compactSuffix, "").takeIf { it.length >= 2 } ?: this

internal fun String.roleFor(kind: String): PlaceRole = when {
    kind in stations -> PlaceRole.STATION
    kind in streetKinds || endsWith("步行街区") -> PlaceRole.STREET
    kind == "peak" -> PlaceRole.PEAK
    kind == "entrance" || kind == "subway_entrance" -> PlaceRole.ENTRANCE
    kind == "exit" -> PlaceRole.EXIT
    kind == "visitor" -> PlaceRole.VISITOR
    kind == "ticket" -> PlaceRole.TICKET
    kind in regionalKinds -> PlaceRole.AREA
    branchEnd.containsMatchIn(this) || institutionWing()!=null || kind in vendors -> PlaceRole.BRANCH
    else -> PlaceRole.SUBJECT
}

internal fun Site.option(score: Int = 0): PlaceOption {
    val osmKind = when (id.firstOrNull()) { 'n' -> "node"; 'w' -> "way"; else -> "relation" }
    val source = when (id.firstOrNull()) {
        'Q' -> "Wikidata" to "https://www.wikidata.org/wiki/$id"
        'g' -> "GeoNames" to "https://www.geonames.org/"+id.drop(1)+"/"
        else -> "OpenStreetMap" to "https://www.openstreetmap.org/" + osmKind + "/" + id.drop(1)
    }
    val label=if (parentName.isNotBlank() && !name.startsWith(parentName)) parentName+" · "+name else name
    return PlaceOption(id, label, area, kind, point.latitude, point.longitude, source.first,
        source.second, name.roleFor(kind), entity, score)
}

internal fun String.subjectKeys(city: String): Set<String> {
    val clean = placeKey()
    val scope=PlaceAreas.scope(city)
    val towns=if (scope==null) setOf(city.adminStem().placeKey()) else
        setOf(city.adminStem().placeKey(),scope.name.adminStem().placeKey(),scope.city.adminStem().placeKey())
    val forms = linkedSetOf(clean)
    for (town in towns) if (town.length >= 2) {
        val rest = clean.removePrefix(town)
        if (rest.length >= 2 && rest != clean) {
            forms.add(rest)
            if (rest[0] in "市县区" && rest.length > 2) forms.add(rest.drop(1))
        }
        if (!clean.startsWith(town)) forms.add(town + clean)
    }
    return forms.filterTo(linkedSetOf()) { it.usablePlace() }
}

private val museum = Regex("""^(.{2,8}?)[市县区]?(博物馆|图书馆|美术馆|文化馆|科技馆)([东西南北新老本主]馆)?$""")
private val familyGarden = Regex("""^([一-龥])氏园$""")

/** Derived lookups retain type and every branch qualifier. */
internal fun String.indexForms(kind: String): Set<String> = buildSet {
    val raw = this@indexForms
    if (kind == "park" || kind == "garden") familyGarden.matchEntire(raw)?.let { add(it.groupValues[1] + "园") }
    if (raw.endsWith("国家考古遗址公园")) add(raw.removeSuffix("国家考古遗址公园") + "遗址")
    museum.matchEntire(raw)?.groupValues?.let { g ->
        add(g[1]+g[2]+g[3])
        if (g[2]=="博物馆" && g[3].isNotBlank()) add(g[1].take(1)+"博"+g[3])
    }
}

private val knownGates = setOf("entrance", "exit", "ticket", "visitor", "subway_entrance")
private val gateSuffix=Regex("""(游客服务中心|游客中心|售票处|检票口|[东南西北正侧]门|入口|出口|集散中心|登山口)$""")
internal fun String.accessSubject(): String? {
    val base = replace(gateSuffix, "")
    return base.basePlace().takeIf { base != this && it.usablePlace() }
}

private fun kindAccepts(name: String, kind: String, type: ItemType?): Boolean {
    if (kind in notDestinations) return false
    if (type == ItemType.HOTEL) return kind in setOf("hotel","resort","guest_house","hostel","camp_site")
    if (type == ItemType.FOOD) return kind in setOf("restaurant","cafe","food_court","bakery","pastry","ice_cream",
        "marketplace","street","pedestrian")
    if (name.endsWith("地铁站") || name.endsWith("地鐵站")) return kind=="metro"
    if (name.endsWith("火车站") || name.endsWith("高铁站")) return kind in setOf("station","train_station","halt")
    val rail = name.endsWith("站") && !name.endsWith("汽车站") && !name.endsWith("公交站")
    if (rail) return kind in setOf("station","train_station","halt","metro")
    if (kind in stations && !name.endsWith("码头") && !name.endsWith("航站楼") &&
        !name.endsWith("station") && !name.endsWith("terminal")) return false
    if (kind in knownGates && name.accessSubject() == null) return false
    if (kind in setOf("town", "hamlet", "village") && !name.endsWith("村") && !name.endsWith("镇") && !name.endsWith("乡")) return false
    return true
}

internal data class LocalResolution(
    val chosen: Site?, val candidates: List<Site>, val issue: PlaceIssue,
    val entrances: List<Site> = emptyList(), val rejected: Int = 0, val alternative:Site?=null,
    val scores:Map<String,Int> = emptyMap(), val excluded:Set<String> = emptySet()
)

private val coverEntity=Regex("""Q[1-9][0-9]*""")
private val monumentKinds=setOf("place_of_worship","temple","heritage","attraction","museum",
    "archaeological_site","memorial","monument","ruins","gallery","viewpoint","tower","site")
private val retailCounters=setOf("pharmacy","chemist","shop","convenience")
private val independentStores=vendors+retailCounters+"supermarket"

private fun Site.fullyNamed(label:String)=name.placeKey()==label || aliases.any { it.placeKey()==label }
private fun Site.legacyPoint()=id.startsWith("n") && area.isBlank() && entity.isBlank() &&
    parentId.isBlank() && aliases.isEmpty() && files.isEmpty() && commons.isEmpty()
private fun Site.identifiedVenue()=id==entity && id.matches(coverEntity) && area.isNotBlank() &&
    parentId.isEmpty() && name.roleFor(kind)==PlaceRole.SUBJECT

/** Older map labels contain no aliases, district or item IDs. Do not let a
 * distant shortened name or a nearby information sign overrule an exact
 * two-source agreement. An unqualified query remains unresolved. */
internal fun LocalResolution.confirmedVenue(
    city:String,title:String,public:LocalResolution,type:ItemType?,anchors:List<GeoPoint>
):Site? {
    if (issue!=PlaceIssue.MULTIPLE || candidates.size<2 || anchors.isNotEmpty() ||
        type!=null && type!=ItemType.SIGHTSEEING) return null
    val record=public.chosen ?: return null
    val key=title.placeKey()
    if (public.candidates.singleOrNull()!=record || !record.identifiedVenue() ||
        !record.fullyNamed(key) || record.kind !in monumentKinds || key.parentLabel()!=null) return null
    val subject=candidates.singleOrNull { it.entity==record.entity } ?: return null
    if (subject.kind !in monumentKinds || subject.area!=record.area || subject.parentId.isNotEmpty() ||
        subject.name.roleFor(subject.kind)!=PlaceRole.SUBJECT || !subject.fullyNamed(key)) return null
    val others=candidates.filter { it!=subject }
    val gap=subject.point.metres(record.point)
    val stem=city.adminStem().placeKey()
    val bare=key.removePrefix(stem).removePrefix("市")
    if (gap<=150 && stem.length>=2 && key.startsWith(stem) && bare.length>=3 &&
        record.name.placeKey()==key && others.all { other ->
            other.legacyPoint() && other.name.placeKey()==bare && other.kind==subject.kind &&
                other.point.metres(subject.point)>8_000
        }) return subject
    // A visitor information sign and a park outline can be named after
    // the viewpoint itself. Neither is an additional viewpoint or a gate.
    if (subject.kind=="viewpoint" && gap<=500 && subject.name.placeKey()==key &&
        others.any { it.kind=="information" } && others.all { other ->
            other.name.placeKey()==key && other.entity.isBlank() && other.parentId.isBlank() &&
                other.point.metres(subject.point)<600 &&
                (other.kind=="information" && other.legacyPoint() ||
                    other.kind=="park" && other.area==subject.area && other.point.metres(subject.point)<=220)
        }) return subject
    return null
}

/** Co-located retail and cultural venues retain independent roles. Conflicting
 * published locations in separate districts stay selectable and never inherit
 * each other's photos, aliases, access points or navigation destination. */
internal fun LocalResolution.distinguishVenues(
    title:String,public:LocalResolution,type:ItemType?
):LocalResolution? {
    val found=chosen ?: return null
    if (public.candidates.isEmpty() || type==ItemType.FOOD || type==ItemType.HOTEL) return null
    val label=title.placeKey()
    fun disputed()=LocalResolution(null,(candidates+public.candidates).distinctBy { it.id },
        PlaceIssue.CONFLICT,rejected=rejected+public.rejected,scores=scores+public.scores)
    if (found.kind in independentStores) {
        if (type==ItemType.SHOPPING) return this
        val museum=public.chosen
        if (museum?.kind!="museum" || !museum.identifiedVenue() || !museum.fullyNamed(label) ||
            !found.fullyNamed(label)) return this
        if (type==ItemType.SIGHTSEEING && candidates.singleOrNull()==found && public.candidates.singleOrNull()==museum &&
            found.kind in retailCounters && found.legacyPoint() && found.name.placeKey()==label &&
            label.parentLabel()==null && found.point.metres(museum.point)<50) return public
        return disputed()
    }
    if (found.kind !in monumentKinds && found.kind!="park" && found.kind!="peak" ||
        found.area.isBlank() || found.parentId.isNotEmpty()) return null
    for (record in public.candidates) {
        if (record.id!=record.entity || record.id==found.entity || !record.id.matches(coverEntity) ||
            record.area.isBlank() || !record.fullyNamed(label) ||
            record.kind !in monumentKinds && record.kind!="park") continue
        val separation=found.point.metres(record.point)
        if (separation>2_000 && found.entity.isNotEmpty() ||
            separation>8_000 && found.area!=record.area || separation>30_000) return disputed()
    }
    return null
}

private val coverFeature=Regex("""[nwr][1-9][0-9]*""")
private val coverKinds=setOf("museum","station","attraction","city_gate","park","theme_park","peak")

/** A reviewed OSM-only cover references an existing public feature. Require
 * the same unambiguous subject used in review. Never derive a point, assign
 * an external identifier, or use artwork to settle a choice of locations. */
internal fun LocalResolution.verifiedCoverId():String? {
    if (issue!=PlaceIssue.READY && issue!=PlaceIssue.REGION) return null
    val site=chosen ?: return null
    if (site.entity.isNotBlank()) return site.entity.takeIf { it.matches(coverEntity) }
    if (!site.id.matches(coverFeature) || site.parentId.isNotEmpty() || site.kind !in coverKinds ||
        site.area.isBlank() || alternative!=null || (scores[site.id] ?: 0)<95) return null
    val single=candidates.singleOrNull() ?: return null
    return site.id.takeIf {
        single.id==it && single.entity.isBlank() && single.name==site.name && single.kind==site.kind &&
            single.point==site.point && single.area==site.area && single.parentId.isEmpty()
    }
}

/** Relative map direction distinguishes unnamed doors. It must never look
 * like an official gate name or a walking distance. */
internal fun LocalResolution.accessOptions(title:String):List<PlaceOption> {
    val owner=chosen ?: return emptyList()
    val options=entrances.map { door ->
        val option=door.option()
        if (owner.kind in stations && title.endsWith("站") && door.parentName.isNotBlank() &&
            !door.parentName.endsWith("站")) option.copy(name=title+" · "+door.name) else option
    }
    if (options.size<2) return options
    val counts=options.groupingBy { it.name }.eachCount()
    return options.map { option ->
        if (counts[option.name]==1) option else {
            val horizontal=(option.lon-owner.point.longitude)*kotlin.math.cos(Math.toRadians(owner.point.latitude))
            val vertical=option.lat-owner.point.latitude
            val sector=kotlin.math.round(kotlin.math.atan2(vertical,horizontal)*4/Math.PI).toInt().mod(8)
            val compass=listOf("东","东北","北","西北","西","西南","南","东南")[sector]
            val distance=kotlin.math.round(option.point.metres(owner.point)).toInt()
            if (distance<=2) option else option.copy(name=option.name+"（主体"+compass+"侧约"+distance+"米）")
        }
    }
}

/** Never substitute a namesake's identifier without first proving the original
 * link points at a disambiguation page. The physical point remains unchanged. */
internal fun Site.alternativeIdentity(candidate:Site):Boolean {
    if (id.startsWith("Q") || entity.isBlank() || entity==candidate.entity ||
        candidate.id!=candidate.entity || !candidate.id.matches(Regex("Q[1-9][0-9]{0,11}")) ||
        area.isBlank() || area!=candidate.area || name.placeKey()!=candidate.name.placeKey() ||
        point.metres(candidate.point)>150 || name.roleFor(kind)!=PlaceRole.SUBJECT ||
        candidate.name.roleFor(candidate.kind)!=PlaceRole.SUBJECT) return false
    val worship=setOf("place_of_worship","buddhist_temple","temple","mosque","church")
    return kind==candidate.kind || kind in worship && candidate.kind in worship &&
        (kind=="place_of_worship" || candidate.kind=="place_of_worship")
}

/** A named node and the building outline carrying the same identity can
 * describe one railway station or attraction. Type, exact name, district and
 * role are necessary. A nearby stop, mall or subway never inherits its gates. */
private fun Site.sameAccessSubject(outline:Site):Boolean {
    if (!id.startsWith("n") || outline.id.firstOrNull() !in setOf('w','r') ||
        area.isBlank() || area!=outline.area || entity.isNotBlank() && outline.entity.isNotBlank() && entity!=outline.entity ||
        point.metres(outline.point)>180) return false
    if (kind=="station" && outline.kind=="train_station")
        return name.placeKey().removeSuffix("站")==outline.name.placeKey().removeSuffix("站")
    val scenic=setOf("attraction","park","garden","museum","place_of_worship")
    return name.placeKey()==outline.name.placeKey() && kind in scenic && outline.kind in scenic &&
        (kind==outline.kind || "attraction" in setOf(kind,outline.kind)) &&
        name.roleFor(kind)==PlaceRole.SUBJECT && outline.name.roleFor(outline.kind)==PlaceRole.SUBJECT
}

/**
 * Match named features, never a city centre. Do not collapse buildings, gallery
 * branches or separate restaurants just because they lie inside the same campus.
 * Neighbours may disambiguate a street segment, not a branch or railway terminal.
 */
internal fun resolveLocal(
    city: String, title: String, rows: List<Site>, knownAliases: Set<String> = emptySet(),
    anchors: List<GeoPoint> = emptyList(), type: ItemType? = null, center: GeoPoint? = null,
    metroOnly:Boolean?=null
): LocalResolution {
    val target = title.cleanPlace().placeKey()
    if (!target.usablePlace()) return LocalResolution(null, emptyList(), PlaceIssue.INVALID)
    val forms = target.subjectKeys(city)
    val compact = forms.map { it.basePlace() }.toSet()
    val aliases = knownAliases.filter { title.sameBranch(it) }.map { it.placeKey() }.filter { it.usablePlace() }.toSet()
    val distinctSites=rows.distinctBy { it.id }
    val metro=distinctSites.filter { it.kind=="metro" && it.entity.isNotEmpty() }
    // OSM also uses building=train_station for metro buildings. A subway
    // station node with the same identifier, name and position establishes
    // the mode, unless a separate railway node claims that identifier too.
    val scoped=if (metro.isEmpty()) distinctSites else distinctSites.map { site ->
        if (site.kind=="train_station" && site.entity.isNotEmpty() && metro.any { node ->
            site.entity==node.entity && site.area==node.area && site.point.metres(node.point)<250 &&
                site.name.placeKey().removeSuffix("站")==node.name.placeKey().removeSuffix("站")
        } && distinctSites.none { it.kind=="station" && it.entity==site.entity }) site.copy(kind="metro") else site
    }
    val owners = scoped.mapTo(hashSetOf()) { it.id }
    val options = mutableListOf<Pair<Site,Int>>()
    val entries = mutableListOf<Site>()
    val subPlaces = mutableListOf<Site>()
    val station = target.endsWith("站")
    val requestedParent = title.parentLabel() ?: target.parentLabel()
    val requestedBranch=title.branchLabel()
    val requestedVenue=title.institutionWing()
    val terminal=target.terminalId()
    val railKeys = if (station) forms.map { it.removeSuffix("站") }.toSet() else emptySet()
    for (site in scoped) {
        val parent=site.parentName.placeKey()
        val local = site.name.placeKey().let { if (parent.isEmpty() || it.startsWith(parent)) it else parent+it }
        val names = (listOf(local) + site.aliases).map { it.placeKey() }.toSet()
        if (site.kind in knownGates && local !in forms &&
            (site.parentId in owners || parent.basePlace() in compact || names.any { it.accessSubject() in compact })) {
            entries.add(site)
            continue
        }
        if (unavailableLabel.containsMatchIn(site.name)) continue
        if (metroOnly!=null) {
            if (metroOnly && site.kind!="metro" ||
                !metroOnly && site.kind !in setOf("station","train_station","halt")) continue
            // A ticket terminal is a full station name. Dropping the city
            // prefix would turn many distinct terminals into a generic 南站.
            if (names.none { it==target || it.removeSuffix("站")==target.removeSuffix("站") }) continue
            if (!metroOnly && site.kind=="train_station" && site.entity.isBlank() &&
                metro.any { stop -> stop.area==site.area && stop.point.metres(site.point)<60 &&
                    stop.name.placeKey().removeSuffix("站")==local.removeSuffix("站") }) continue
        } else if (!kindAccepts(target, site.kind, type)) continue
        // A branch which happens to carry its parent as an OSM alias remains a
        // branch. A parent brand alone is never proof of the requested store.
        val branch=site.name.parentLabel() ?: local.parentLabel()
        if (branch in forms || site.kind in vendors && requestedParent!=null && local==requestedParent) {
            subPlaces.add(site)
            continue
        }
        if (requestedVenue!=site.name.institutionWing()) continue
        if (requestedBranch!=null && branch!=null && requestedBranch!=site.name.branchLabel()) continue
        if (station && site.kind in stations && stationConflict(local,target)) continue
        if (terminal!=null && local.terminalId()!=null && terminal!=local.terminalId()) continue
        if (site.kind in setOf("quarter","neighbourhood","suburb") && local.endsWith("街道") && local!=target) continue
        if (names.any { n -> n.startsWith(target) && n != target &&
                    (branchEnd.containsMatchIn(n) || n.removePrefix(target).startsWith("文创街区")) }) {
            subPlaces.add(site)
        }
        val score = when {
            target == local -> 100
            target in names -> 97
            names.any { it in forms } -> 94
            site.kind in setOf("attraction","memorial","ruins","heritage") && target.endsWith("旧址") &&
                local==target.removeSuffix("旧址") && local.length>=4 -> 85
            site.kind=="park" && local.removeSuffix("公园")==target && local!=target -> 83
            names.any { it in aliases } -> 92
            station && names.any { it in railKeys } -> 96
            names.any { it.indexForms(site.kind).any(forms::contains) } -> 89
            names.any { it.basePlace() in compact && it.basePlace().length >= 2 && it.basePlace().usablePlace() } -> 88
            names.any { it.removeSuffix("社区") in forms && site.kind in areas } -> 83
            else -> continue
        }
        options.add(site to score)
    }
    val classified = options.filter { it.first.kind.isNotBlank() || it.first.name.endsWith("步行街区") }.ifEmpty { options }
    val preferred = classified.filter { it.first.kind !in setOf("neighbourhood","suburb","quarter","artwork","wood","forest") }
        .ifEmpty { classified }
    val ranked = preferred.sortedWith(compareByDescending<Pair<Site,Int>> { it.second }
        .thenBy { if (it.first.kind == "metro") 1 else 0 }
        .thenBy { if (it.first.kind == "station") 0 else 1 }
        .thenBy { if (it.first.kind == "peak") 0 else 1 }
        .thenBy { if (it.first.kind == "site") 1 else 0 }
        .thenBy { if (it.first.entity.isNotEmpty()) 0 else 1 }
        .thenBy { if (it.first.kind == "park" && it.first.id.startsWith("w")) 0 else 1 }
        .thenBy { if (it.first.rank == 1) 0 else 1 }
        .thenBy { it.first.id })
    val result = ranked.map { it.first }
    val rejected = (scoped.size - result.size - entries.size - subPlaces.count { it !in result }).coerceAtLeast(0)
    fun resolved(site:Site?,issue:PlaceIssue,display:List<Site> = result):LocalResolution {
        val twin=if (site!=null && entries.isNotEmpty()) result.singleOrNull { site.sameAccessSubject(it) } else null
        val gates=if (site==null) emptyList() else entries.distinctBy { it.id }.filter { gate ->
            when {
                gate.kind=="subway_entrance" && site.kind!="metro" -> false
                gate.parentId.isNotEmpty() -> gate.parentId==site.id || gate.parentId==twin?.id
                site.kind in vendors || site.kind in stations || gate.kind=="subway_entrance" -> false
                gate.area.isNotEmpty() && site.area.isNotEmpty() && gate.area!=site.area -> false
                else -> gate.point.metres(site.point) < if (site.kind in areas || site.kind=="peak") 4_000 else 1_200
            }
        }.sortedWith(compareBy<Site> { when {
            it.kind=="entrance" && it.name.contains("主入口") -> 0
            it.kind=="entrance" || it.kind=="subway_entrance" -> 1
            it.kind=="exit" -> 2
            else -> 3
        } }.thenBy { it.name }.thenBy { it.id })
        val verified=if (site?.kind in streetKinds || site?.kind in regionalKinds ||
            site?.kind=="peak") PlaceIssue.REGION else issue
        return LocalResolution(site,display,verified,gates,rejected,scores=ranked.associate { it.first.id to it.second })
    }
    if (ranked.isEmpty()) {
        val distinct = subPlaces.distinctBy { it.id }
        return resolved(null, when {
            distinct.isNotEmpty() -> if (distinct.any { it.kind in vendors || branchEnd.containsMatchIn(it.name) }) PlaceIssue.BRANCHES else PlaceIssue.MULTIPLE
            rejected > 0 -> PlaceIssue.FILTERED
            else -> PlaceIssue.NONE
        }, distinct)
    }
    val best = ranked.first().first
    val choices = ranked.filter { it.second >= ranked.first().second - NAME_COMPETITION_MARGIN }.map { it.first }
    val streets = result.filter { it.kind in streetKinds }
    if (streets.isNotEmpty() && result.all { it.kind in streetKinds || it.name.endsWith("步行街区") }) {
        val district = result.singleOrNull { it.name.endsWith("步行街区") }
        // An explicitly named pedestrian precinct is useful context, never an entrance.
        val near = anchors.ifEmpty { listOfNotNull(district?.point) }
        val segment = streetRepresentative(streets, near)
        val subject = segment ?: district?.takeIf { anchors.isEmpty() || anchors.any { anchor -> it.point.metres(anchor) < 1100 } }
        return resolved(subject, if (subject != null) PlaceIssue.REGION else PlaceIssue.MULTIPLE)
    }
    val mainline = choices.filter { it.kind in setOf("station", "train_station", "halt") }
    val rankedChoices = if (station && mainline.isNotEmpty()) mainline else choices
    val first = rankedChoices.firstOrNull() ?: best
    // A venue can be mapped inside an attraction which only has its
    // city-qualified name as an alias. Prefer the explicitly named institution
    // when the short outer name, institutional role and location all agree.
    if (rankedChoices.size>1 && first.name.placeKey()==target && first.area.isNotBlank() &&
        first.entity.isNotEmpty() && first.kind in setOf("museum","library","zoo","aquarium")) {
        val endings=when (first.kind) {
            "museum" -> setOf("博物馆","博物院")
            "library" -> setOf("图书馆")
            "zoo" -> setOf("动物园")
            else -> setOf("水族馆")
        }
        if (rankedChoices.drop(1).all { outer ->
            val base=outer.name.placeKey()
            outer.kind in setOf("site","attraction","heritage","park","castle") &&
                outer.area==first.area && outer.entity.isNotEmpty() && base.length>=2 &&
                target.startsWith(base) && target.removePrefix(base) in endings &&
                outer.aliases.none { it.placeKey()==target } && first.point.metres(outer.point)<250
        }) return resolved(first,PlaceIssue.READY)
    }
    // An old station building can retain a line's previous station name as
    // an alias. Require both a present-day station node and a separately
    // mapped terminal with the same ID, full name, district and geometry.
    if (station && mainline.size>=3) {
        fun stem(value:String)=value.placeKey().removeSuffix("火车站").removeSuffix("站")
        val current=stem(target)
        val active=mainline.singleOrNull { it.kind=="station" && it.id.startsWith("n") &&
            it.entity.isNotEmpty() && it.area.isNotEmpty() && stem(it.name)==current }
        if (active!=null && current.length>=2) {
            fun building(site:Site)=site.kind=="train_station" && site.entity==active.entity &&
                site.area==active.area && stem(site.name)==current && active.point.metres(site.point)<500
            if (mainline.any(::building) && mainline.all { site ->
                site.id==active.id || building(site) || site.kind=="train_station" &&
                    site.entity.isNotEmpty() && site.entity!=active.entity && site.area.isNotEmpty() &&
                    site.area!=active.area && stem(site.name)!=current &&
                    active.point.metres(site.point)>1500 && site.aliases.any { it.placeKey()==target }
            }) return resolved(active,PlaceIssue.READY)
        }
    }
    // A prefecture may also include distant county towns with a namesake
    // destination. Require either nearby resolved stops or both a municipal
    // district and a clear administrative/distance split across counties.
    // This preference is never applied to shops, campuses or terminals.
    val cultural=setOf("place_of_worship","attraction","heritage","archaeological_site","memorial","temple","monument")
    // The separately mapped scenic precinct and the named monument inside
    // it are different roles. Use the exact monument alias only when the other
    // labels explicitly say scenic area, never for another branch or landmark.
    if (rankedChoices.size>1 && target.length>=3) {
        val subject=rankedChoices.singleOrNull { item ->
            item.kind in cultural && (item.name.placeKey()==target || item.aliases.any { it.placeKey()==target })
        }
        if (subject!=null && rankedChoices.filter { it!=subject }.all { area ->
            val label=area.name.placeKey()
            area.kind in setOf("attraction","site","park","nature_reserve","national_park") &&
                label!=target && label.endsWith("景区") && label.basePlace()==target &&
                area.point.metres(subject.point)<1200 &&
                (area.area.isEmpty() || subject.area.isEmpty() || area.area==subject.area)
        }) return resolved(subject,PlaceIssue.READY)
    }
    if (rankedChoices.size>1 && target.length>=3 && rankedChoices.all {
            it.kind in cultural && it.name.placeKey() in forms && !branchEnd.containsMatchIn(it.name)
        }) {
        val close=rankedChoices.singleOrNull { site -> anchors.any { site.point.metres(it)<1_500 } }
        if (close!=null && rankedChoices.filter { it.id!=close.id }.all { site -> anchors.all { site.point.metres(it)>8_000 } })
            return resolved(close,PlaceIssue.READY)
        if (center!=null && anchors.isEmpty()) {
            val municipal=rankedChoices.singleOrNull { it.area.endsWith("区") && it.point.metres(center)<6_000 }
            if (municipal!=null && rankedChoices.filter { it.id!=municipal.id }.all {
                (it.area.endsWith("县") || it.area.endsWith("市")) && it.point.metres(center)>30_000
            }) return resolved(municipal,PlaceIssue.READY)
        }
    }
    if (first.kind == "peak" && rankedChoices.all { it.kind in setOf("wood","forest","peak") } &&
        rankedChoices.count { it.kind == "peak" } == 1) {
        return resolved(first,PlaceIssue.REGION)
    }
    // A town's short alias can be identical to a named village inside it.
    // Require the village's full primary label and one nearby parent in the
    // same named district, with no third candidate.
    if (rankedChoices.size==2 && first.kind in setOf("village","hamlet") && first.name.placeKey()==target) {
        val district=rankedChoices.last()
        val town=district.name.placeKey()
        if (town in setOf(target+"镇",target+"乡") && district.kind in setOf("attraction","town","suburb") &&
            first.area.isNotBlank() && first.area==district.area && first.point.metres(district.point)<1800)
            return resolved(first,PlaceIssue.REGION)
    }
    if (rankedChoices.size == 1) return resolved(first,PlaceIssue.READY)
    if (rankedChoices.any { it.kind in vendors || branchEnd.containsMatchIn(it.name) } &&
        rankedChoices.any { it.id != first.id && (it.point.metres(first.point)>30 || it.name!=first.name ||
            it.entity.isBlank() || it.entity!=first.entity) }) return resolved(null,PlaceIssue.BRANCHES)
    if (rankedChoices.mapNotNull { it.entity.ifBlank { null } }.distinct().size>1)
        return resolved(null, PlaceIssue.CONFLICT)
    if (station) {
        val node=rankedChoices.singleOrNull { it.kind=="station" && it.id.startsWith("n") && it.entity.isNotBlank() }
        if (node!=null && rankedChoices.all { part ->
            part.id==node.id || part.kind=="train_station" && part.area==node.area &&
                part.name.placeKey().removeSuffix("站")==node.name.placeKey().removeSuffix("站") &&
                part.point.metres(node.point)<500
        }) return resolved(node,PlaceIssue.READY)
    }
    val sharedId = first.entity.takeIf { it.isNotBlank() && rankedChoices.all { s -> s.entity == it } }
    val primary = rankedChoices.filter { it.kind !in setOf("wood", "forest","protected_area","nature_reserve") }
    if (primary.size == 1 && sharedId != null && rankedChoices.all { it.point.metres(first.point)<8000 }) return resolved(primary.single(), PlaceIssue.REGION)
    val extent = when {
        station -> 700
        sharedId != null && first.kind !in vendors -> 1000
        first.kind == "park" && rankedChoices.all { it.kind in setOf("park", "attraction", "garden") } -> 900
        else -> 220
    }
    if (rankedChoices.all { it.point.metres(first.point) <= extent }) return resolved(first, PlaceIssue.READY)
    return resolved(null, PlaceIssue.MULTIPLE)
}

internal fun String.sameBranch(hint:String):Boolean {
    val source=placeKey()
    val alias=hint.placeKey()
    if (!alias.usablePlace()) return false
    if (source==alias) return true
    if (source.terminalId()!=alias.terminalId() || branchLabel()!=hint.branchLabel()) return false
    if (source.endsWith("站") && stationConflict(source,alias)) return false
    val suffix=branchEnd.find(source)?.value
    val proposed=branchEnd.find(alias)?.value
    return suffix==proposed && source.endsWith("站")==alias.endsWith("站") &&
        (source.parentLabel()==null || source==alias || alias.endsWith(source.takeLast(4)))
}

internal fun ItemEntity.localAliases(): List<String> {
    val hints = placeHints?.takeIf { it.length < 4000 }?.let {
        runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull()
    }.orEmpty()
    return (listOfNotNull(localName) + hints).map { it.trim() }.filter { title.sameBranch(it) }.distinct()
}
