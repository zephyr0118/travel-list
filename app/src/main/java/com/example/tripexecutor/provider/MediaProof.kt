package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.str
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import java.net.URI
import java.util.Locale

/** A reviewed public media file, independent of guide attachments and personal photos.
 * Store attribution for the exact source file. Never borrow it from its parent page. */
@Serializable
data class OpenPhoto(
    val image: String, val entity: String, val file: String, val page: String,
    val artist: String, val license: String, val terms: String,
    val width: Int, val height: Int, val checked: Long,
    val original: String = "", val sourceId: String = "", val sourceHash: String = "",
    val visualHash: Long? = null, val confidence: Int = 0, val bytes: Int = 0,
    val cropAllowed: Boolean = false, val redistribution: Boolean = false,
    val legacy: Boolean = false, val proof: String = "", val preview: String = "",
    val shotYear: Int? = null, val type: String = "", val attribution: String = "", val displayScore:Int = 0,
    val toneHash:Long?=null, val lightAdjustment:Int=0, val focusX:Float=.5f, val focusY:Float=.5f,
    val cropHints:List<Float> = emptyList()
) {
    internal fun samePicture(other: OpenPhoto): Boolean =
        image == other.image || page == other.page ||
            file.isNotBlank() && file.fileKey() == other.file.fileKey() ||
            sourceId.isNotBlank() && sourceId == other.sourceId ||
            sourceHash.isNotBlank() && sourceHash == other.sourceHash ||
            visualHash != null && other.visualHash != null &&
                (java.lang.Long.bitCount(visualHash xor other.visualHash)<=5 ||
                 toneHash!=null && other.toneHash!=null && (
                    java.lang.Long.bitCount(visualHash xor other.visualHash)<=9 &&
                        java.lang.Long.bitCount(toneHash xor other.toneHash)<=5 ||
                    java.lang.Long.bitCount(visualHash xor other.visualHash)<32 &&
                        java.lang.Long.bitCount(toneHash xor other.toneHash)<=19 &&
                        isReframedSequence(other)))

    // A portrait and landscape crop of one scene produce different hashes.
    // A weaker comparison is allowed only for adjacent numbered exposures
    // by the same photographer in a single Commons upload sequence.
    private fun isReframedSequence(other:OpenPhoto):Boolean {
        if (entity!=other.entity || artist.isBlank() || artist!=other.artist ||
            shotYear==null || shotYear!=other.shotYear ||
            width<=0 || height<=0 || other.width<=0 || other.height<=0 ||
            (width-height).toLong()*(other.width-other.height)>=0) return false
        fun page(raw:String)=raw.takeIf { it.startsWith("M") && it.length in 2..14 }
            ?.drop(1)?.toLongOrNull()?.takeIf { it>0 }
        val a=page(sourceId) ?: return false
        val b=page(other.sourceId) ?: return false
        if (kotlin.math.abs(a-b) !in 1L..12L) return false
        val first=seriesName.matchEntire(file.fileKey())?.groupValues ?: return false
        val next=seriesName.matchEntire(other.file.fileKey())?.groupValues ?: return false
        return first[1]==next[1] && kotlin.math.abs(first[2].toInt()-next[2].toInt())==1
    }
}

private val seriesName=Regex("""^(.{8,150}?)[ -]+([0-9]{1,3})\.(?:jpe?g|png|webp)$""")

internal fun Iterable<OpenPhoto>.distinctPictures()=buildList<OpenPhoto> {
    for (image in this@distinctPictures) if (none { it.samePicture(image) }) add(image)
}

internal fun OpenPhoto.needsReview(now:Long)=checked>now || now-checked>=30*DAY_MS

internal fun String.fileKey() = removePrefix("File:").replace('_', ' ').trim().lowercase(Locale.ROOT)

internal fun commonsFile(page: String): String? = runCatching {
    val uri = URI(page)
    if (uri.scheme != "https" || uri.host != "commons.wikimedia.org" || uri.port != -1 ||
        uri.userInfo != null || uri.normalize() != uri || uri.fragment != null || uri.query != null ||
        !uri.path.startsWith("/wiki/File:")) return null
    uri.path.removePrefix("/wiki/File:").takeIf { it.length in 5..255 && '/' !in it && it.none(Char::isISOControl) }
}.getOrNull()

// An encoded URL and an underscored, human-readable Commons link may point
// at the same original. Never collapse two unrelated links on a parse miss.
fun String.samePublicSource(other:String):Boolean {
    if (isBlank() || other.isBlank()) return false
    if (this==other) return true
    val file=commonsFile(this) ?: return false
    return file.fileKey()==commonsFile(other)?.fileKey()
}

private fun PublicCover.matchesOriginal(id:String,hash:String,file:String,page:String):Boolean =
    sourceId.isNotBlank() && id==sourceId ||
        originalSha1.isNotBlank() && hash==originalSha1 ||
        title.isNotBlank() && title.fileKey()==file.fileKey() || source.samePublicSource(page)

fun PublicCover.samePicture(photo:OpenPhoto):Boolean =
    sha256.isNotBlank() && sha256==photo.image ||
        matchesOriginal(photo.sourceId,photo.sourceHash,photo.file,photo.page)

internal fun PublicCover.samePicture(photo:ImageClaim):Boolean =
    matchesOriginal(photo.id,photo.sha1,photo.file,photo.page)

/** An OSM-only cover has no external identity. The already resolved
 * location may have a separate, corroborated Wikidata gallery. Its
 * existing local feature ID and original coordinates must still agree. */
internal fun PublicCover.appliesTo(place:PlaceOption?,subject:PhotoSubject):Boolean =
    if (entity.startsWith("Q")) entity==subject.entity
    else place!=null && entity==place.id && place.entity.isBlank() && place.point==subject.publicPoint

internal fun List<OpenPhoto>.visibleImages(bundled:String?,cover:PublicCover?):Int {
    val archive=bundled?.takeIf { it.isNotBlank() }
    val separateCover=cover?.takeUnless { archive?.samePublicSource(it.source)==true }
    return count { media -> archive?.samePublicSource(media.page)!=true && separateCover?.samePicture(media)!=true } +
        (if (archive!=null) 1 else 0) + (if (separateCover!=null) 1 else 0)
}

internal fun commonsThumbnail(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme == "https" && uri.host in setOf("upload.wikimedia.org","thumb.wikimedia.org") &&
        uri.userInfo == null && uri.port == -1 && uri.fragment == null && uri.normalize() == uri &&
        uri.path.startsWith("/wikipedia/commons/") && uri.path.split('/').none { it == ".." || it == "." } &&
        uri.path.none { it == '\\' || it.isISOControl() }
}.getOrDefault(false)

private val freeLicense = Regex("""CC (BY|BY-SA) (1\.0|2\.0|2\.5|3\.0|4\.0)""")
private val publicLicense = Regex("""^https://creativecommons\.org/publicdomain/(zero|mark)/1\.0/?(?:deed\.[a-zA-Z-]+)?$""")
internal data class Usage(val label: String, val terms: String, val by: String, val attribution: String = "")

/** Prefer an explicit license link. Resolve a missing link only for an unambiguous
 * identifier, and never repair inconsistent metadata or assume an unknown license. */
internal fun usage(meta: Map<String, String>): Usage? {
    if (!meta["Restrictions"].isNullOrBlank()) return null
    val short = meta["LicenseShortName"].orEmpty().trim()
    val template = meta["License"].orEmpty().lowercase(Locale.ROOT)
    val author = meta["Artist"].orEmpty().trim()
    val attribution=meta["Attribution"].orEmpty().trim()
    if (attribution.length>650 || author.length>650) return null
    val credit=when {
        attribution.isBlank() || attribution==author -> author
        author.isBlank() || author in attribution -> attribution
        else -> author+" · "+attribution
    }
    val terms = meta["LicenseUrl"].orEmpty().trim()
        .replace(Regex("^http://"), "https://").let { if (it.startsWith("//")) "https:$it" else it }
    val required = meta["AttributionRequired"].equals("true", true)
    val attributed = credit.isNotEmpty() && credit.length <= 650 &&
        credit.lowercase(Locale.ROOT) !in setOf("unknown","unknown author","anonymous","未知","未知作者","不详")
    if (required && !attributed) return null
    if (short == "CC0" || short == "CC0 1.0" || template == "cc-zero" && short.isBlank()) {
        if (template.isNotBlank() && template !in setOf("cc-zero","cc0","cc-zero-1.0")) return null
        if (terms.isNotBlank() && publicLicense.matchEntire(terms)?.groupValues?.get(1) != "zero") return null
        return Usage("CC0 1.0","https://creativecommons.org/publicdomain/zero/1.0/",credit.ifBlank { "未署名" },attribution)
    }
    if (short.equals("Public domain", true) && meta["Copyrighted"].equals("false", true)) {
        if (template.isNotBlank() && !template.startsWith("pd") && template != "public-domain") return null
        if (terms.isNotBlank() && publicLicense.matchEntire(terms)?.groupValues?.get(1) != "mark") return null
        return Usage("公有领域","https://creativecommons.org/publicdomain/mark/1.0/",credit.ifBlank { "作者未载" },attribution)
    }
    val (_, kind, version) = freeLicense.matchEntire(short)?.groupValues ?: return null
    if (!attributed) return null
    val slug = kind.lowercase(Locale.ROOT)
    val id = "cc-$slug-$version"
    val canonical = "https://creativecommons.org/licenses/$slug/$version/"
    if (terms.isEmpty()) return if (template == id) Usage(short,canonical,credit,attribution) else null
    val suffix = terms.removeSuffix("/").replace(Regex("""/deed\.[a-zA-Z-]+$"""),"") + "/"
    if (!suffix.startsWith(canonical)) return null
    val port = suffix.removePrefix(canonical)
    if (port.isNotBlank() && !port.matches(Regex("[a-z]{2}/"))) return null
    if (template.isNotBlank() && template != id && template != id+"-"+port.removeSuffix("/")) return null
    return Usage(short,suffix,credit,attribution)
}

internal data class PhotoSubject(
    val entity: String, val city: String, val name: String, val labels: Set<String>,
    val categories: Set<String> = emptySet(), val files: List<String> = emptyList(),
    val publicPoint: GeoPoint? = null, val cityNames: Set<String> = emptySet(), val kind: String = "",
    val interior:SiteInterior?=null, val supplementary:List<String> = emptyList()
) {
    val cityWords = (cityNames + city).map { it.placeKey() }.filter { it.length >= 2 }
    val words = (setOf(name) + labels).map { it.placeKey() }.filterTo(linkedSetOf()) {
        it.usablePlace() && it !in cityWords && it.removeSuffix("市") !in cityWords &&
            !it.matches(Regex("^[0-9]+$")) && !it.matches(Regex("^q[0-9]+$"))
    }
    // A published Latin-script scenic-area name can also appear unqualified
    // on a photograph. Keep it out of the global identity/alias vocabulary.
    val scenicNames=if (!entity.startsWith("Q")) emptySet() else labels.mapNotNullTo(linkedSetOf()) {
        val base=scenicQualifier.matchEntire(it.trim())?.groupValues?.get(1) ?: return@mapNotNullTo null
        base.placeKey().takeIf { key -> key.length>=7 && key !in cityWords && key !in genericScenery }
    }
    val namedVenue=name.institutionWing()
    val primaryBranch=namedVenue ?: Regex("""([东南西北新主]馆|[东西南北]校区|分店|分馆)$""").find(name.placeKey())?.value
    val districtScale = kind in setOf("peak","wood","forest","protected_area","nature_reserve","street","island",
        "quarter","neighbourhood","village","suburb","town","bay","lake","theme_park") ||
        name.endsWith("古城") || name.endsWith("公园") || name.endsWith("大学")
    val categoryWords = categories.map { it.removePrefix("Category:").placeKey() }.filter { it.length >= 3 }
}

private val scenicQualifier=Regex("""(?i)^([a-z][a-z -]{5,42}) (?:scenic area|scenic zone|scenic spot)$""")
private val genericScenery=setOf("mountain","waterfall","beautiful","nationalpark","heritage","oldtown","scenery","natural")
private val captionWord=Regex("""[a-zA-Z]{7,}""")
private val photoSuffix = Regex("""(?i)\.(?:jpe?g|png|webp)$""")
private val illustration = Regex("""(?i)(?<![a-z])(models?[ _]+of|scale[ _]+models?|mockups?|architectural[ _]+models?|maquette|logo|emblem|icon|map|maps|diagram|plan|poster|flag|seal|drawing|engraving|painting|fresco|sketch|reliefs?|mural|tickets?|signage|pictogram|advertisement|screenshot|postcard|plaque|inscription|signboard|coat of arms|route|plan of|posters?|signs?|signboards?|signpost|blueprints?|illustrations?|brochures?|leaflets?|guide[ _]+to|reproductions?|reproduced|murals?|engravings?|calligraphy)(?![a-z])|模型|沙盘|沙盤|计划草图|計劃草圖|草图|草圖|建筑图|建築圖|复原图|復原圖|资料展板|平面[。，]|黑板|布告|公告栏|告示牌|站牌|信息板|毕业作品|畢業作品|毕业展|书法作品|平面作品|浮雕拓片|复制品|地图|地圖|导览图|平面图|示意|标志|徽标|广告|海报|手绘|截图|导览手册|操作手册|文字说明|碑文拓片|藏品编号|国保碑|文保碑|保护标志|公告栏|标识牌|站名牌|站台标志|铭牌|线路图|示意圖|路線圖|说明牌|門票|门票|二维码|简介牌|导游图|導向標識|导向标识|门禁卡|チケット""")
private val related = Regex("""(?i)(?:[ _-](?:near|around|opposite|outside|adjacent to)\s|附近|周边|对面|隔壁|毗邻|毗邻的|周围|远眺|旁边|前面的|旁的小|街对面|旧址已拆|上跨|聯絡線|联络线|施工围挡|建设中)""")
private val markerCategory = Regex("""(?i)(?:^|\s)(?:blackboards?|notice boards|pigeons in|cats in|dogs in|plants in|flora of|birds in|insects of|wildlife of|animals of|signs? of|signs? at|information boards|plaques?|road signs|maps? of|logos? of|inscriptions? at|advertisements? for|historical markers|posters of|artistic depictions of|route diagrams|construction of|entrance tickets|tickets of|ticket stubs|queues in|PD-Art|reproductions of|book covers|stamp images|postcards of)(?:\s|$)""")
private val commercial=Regex("""(?i)(?:restaurants? in|fast[- ]food|restaurants? of|coffee shops? in|stores? at|[ _]malls?[ _]|便利店|餐饮店|食品柜台)""")
private val stationDirection=Regex("""(?i)(?<![a-z])(west|east|north|south)\s+(?:railway\s+|train\s+)?station\b""")
private val chineseStation=Regex("""([东南西北])(?:高铁|火车|铁路)?站(?:入口|出口|进站|出站|站台|候车|车站|外景|站房|门口|广场|建筑|$)""")
private val fromView=Regex("""(?i)\b(?:from|depuis|desde|från)\s+|拍摄于|从(.{2,18})看(?:向|到)?""")
private val angleOrigin=Regex("""(?i)^(?:below|above|beneath|underneath|ground level|the front|the side|the rear|behind|inside|outside)\b""")
private val looksAway=Regex("""(?i)眺望|遠眺|遥望|俯瞰|view\s+towards?\s+|looking\s+(?:towards?|at)\s+""")
private val unverifiedDirection=Regex("""(?i)^(?:bei|dong|nan|xi|northern|southern|eastern|western)\s+[\p{L} ]{3,}""")
private val artworkCategory=Regex("""(?i)^(?:collections of|artworks in|sculptures in|paintings in|pottery in|ceramics in|clocks in|artifacts in)\s+""")
private val exhibitLabel=Regex("""(?i)馆藏|藏品|展柜|雕塑藏|馆内文物|museum collection|museum artefact|museum artifact""")
private val markings=Regex("""(?i)摩崖(?:古)?石刻|碑铭|碑刻|石壁题字|墨迹|题刻|題刻|雕刻文字|\b(?:inscribed text|prophecy|quotation|epigraph|inscriptions|memorial plaque)\b""")
private val stockNumber=Regex("""(?i)(?<![a-z])(?:CRH|CR|HXD|SS|DF)[0-9][a-z0-9]*(?:-[a-z0-9]+){0,3}\b""")
// A file title frequently names the location of a different photograph.
// Prefer evidence about the depicted structure or landscape over its venue.
private val sceneObstruction=Regex("""(?i)\b(?:under (?:construction|renovation|restoration)|temporary (?:entrance|building|station)|soldiers? on duty|staff only)\b|临时站房|施工中|尚未完工|未完工|施工围栏|装修中|围挡施工|停用前""")
private val archival=Regex("""(?i)\b(?:1[0-9](?:th|st|nd|rd)[ -]century|albumen print|antique photograph|archive scan|glass negative|daguerreotype|hand[ -]colou?red photograph|manuscripts?|papyrus|antique print)\b|手稿|古籍|老照片|歷史照片|历史照片|拓印件""")
private val foreground=Regex("""(?i)(?:^|[ ,])(?:a |an |the )?(?:man|woman|men|women|boy|girl|tourists?|visitors?|photographers?|children|pigeons?|seagulls?|cats?|dogs?|butterfl(?:y|ies))\s+(?:at|on|by|in|with|near|walking|posing|following|taking)\b|を撮影する人|人像特写|游客合影|人群排队""")
private val secondaryObject=Regex("""(?i)\b(?:banknotes?|sculptures? of|guide boards?|direction boards?|queues? for|queueing for|queuing for|portrait of|lego (?:art|sculptures?|models?)|postage stamps?|talisman|traditional dress|detail of (?:a|the) (?:brick|tile|carving))\b|建筑细部|雕花细节|细部特写|城砖|明信片|通行证""")
private val incidentalVenue=Regex("""(?i)\b(?:primary schools?|elementary schools?|middle schools?|residents.? committee|neighbou?rhood committee|barber shop|convenience store|guiding room|ticket counter)\b|居委会|居民委员会|警务室|售票窗口|便民服务站|派出所""")
private val incidentalCategory=Regex("""(?i)^(?:buses in |bus routes in |vehicles in |automobiles in |trucks in |banknotes of |coins of |lego sculptures |textiles? in |textile arts$|drapery in art$|postage stamps of |stone lions in |chinese stone lions in |portraits of |cyclists in |people waiting in )""")
// Reject language-independent category evidence as well as captions. An
// institution, its collection and a person visiting it are different subjects.
private val portraitEvidence=Regex("""(?i)\b(?:portrait (?:of|session)|photo shoot|fashion (?:model|photography)|posing (?:in|at|near)|selfies?)\b|写真拍摄|写真拍攝|汉服写真|漢服寫真|外拍|游客自拍|遊客自拍|人物特写|人物特寫""")
private val secondaryTopic=Regex("""(?i)\b(?:bus stops?|tram stops?|bike[ -]sharing stations?|bicycle rental stations?|(?:you|u)bike .{2,80} (?:stops?|stations?)|(?:bike|bicycle) racks?|affiliated hospitals?|patrol robots?|amusement rides?|steles? (?:at|in|of)|guide panels?|nameboards?)\b|公交[车車]?站|公共自行[车車]租[赁賃][点點]|共享[单單][车車]停[放靠][点點]|[简簡]介牌|介[绍紹]牌|(?:概况|概況)(?:$|[ .，,：、（）-])|附属医院|附屬醫院|巡逻机器人|巡邏機器人""")
private val nonSceneCategory=Regex("""(?i)^(?:(?:[a-z -]{2,30}) practitioners|fashion models|martial artists|wedding portraits|paintings (?:of|in|by)|drawings of|reliefs$|murals in|sculptures of|autonomous robots|steles in|cheerleaders from|portraits (?:in|of)|selfies|low-height platform screen doors|railway vehicles in)(?:\s|$)""")
private val transportDetail=Regex("""(?i)\b(?:ground transportation cent(?:er|re)|platforms? (?:[0-9]+[a-z]? )?(?:of|at) (?:the )?|station platforms?|bus (?:station|terminal)|coach terminal|(?:at|on) (?:the )?platform [0-9]+|platform screen doors?|trains? at platform)\b|公交[车車]?站|[长長]途汽[车車]站|站台屏蔽[门門]|站台上|[一二三四五六七八九十0-9]+[号號]?站[台臺]|[綜综]合交通[枢樞][紐纽]""")
private val stationName=Regex("""(?i)\bstations?\b|车站|車站|站房|车站广场|站台|[一-龥]站(?:$|[ .，,：、（）]|候车|站前|南广场|北广场|东广场|西广场|入口|出口|进站口|出站口|外景|接驳|正面|建筑)""")
private val stationBuilding=Regex("""(?i)\b(?:front face|front entrance|entrance of|concourse|station plaza|station entrance|ticket hall|departures hall|arrivals hall)\b|[东南西北]广场|[进出]站口|候车大厅|站前广场|站房|駅舎""")
private val formerStation=Regex("""(?i)\b(?:(?:former|old|disused|abandoned|temporary|closed|demolished) (?:railway |train )?station|old station building)\b|(?:旧|老|原|临时)站房|拆除前|停运前|现已拆除""")
private val competingLandmark=Regex("""(?i)^.{2,70}\b(?:tower|opera house|concert hall|convention center|stadium|bridge|palace|cathedral|hotel|shopping mall|monument|observatory|skyscraper)(?: \(.{2,35}\))?$""")
private val railwayObject=Regex("""(?i)\b(?:ballastless tracks?|locomotives?|train (?:passing|entering|departing|leaving|approaching)|service team|turnaround depot|railway yard|shunting yard|signals?|track slab|sculptures? on|trainset|railway junction)\b|站前广场上的雕塑|轨道板|铁轨|动车组|次列车|接触网|车辆段|机务段|信号机|服务队|(?:[a-z]+ )?yard (?:above|at|in)\b""")
private val nearbyFacility=Regex("""(?i)\b(?:swimming pools?|outdoor pools?|fitness centres?|statues? (?:of|at|in))\b|泳池|塑像特写""")
private val smallObject=Regex("""(?i)\b(?:display rooms?|bowls?|small dishes?|bronze (?:vessel|bell|jar|jin|ding|plate|axe|mirror|statue)|textiles?|vases?|figurines?|porcelain (?:bowl|plate|vase)|ceramic (?:jar|bowl|vase)|pottery shards?)\b|青铜[器簋鼎剑壶礼鏡镜]|瓷片|出土文物|青花瓷|鎏金[铜銀银]|馆藏文物|馆藏西周|入藏|典藏品|博物馆内展品|博物館內展品|博物馆.*展区|博物館.*展區|藏品特写""")
private val views=Regex("""(?i)\b(?:facade|façade|exterior|front view|main entrance|aerial view|main building|station building|courtyard|main hall|night view|skyline|overall view|square|roofline|garden view)\b|正门|主入口|正立面|全景|正殿|航拍|俯拍|外景|站房|外观|大雄宝殿""")
private val shotDate = Regex("""(?<![0-9])((?:19|20)[0-9]{2})(?:[-_年.]|[01][0-9][0-3][0-9]|$)""")
private val museumWords = Regex("""(?i)博物馆|美术馆|博物院|纪念馆|展览馆|museum|gallery""")
private val exteriorWords = Regex("""(?i)全景|正门|前门|外景|主楼|站前广场|站房|广场|正立面|正面|门楼|夜景|远景|外观|外景|大门|鸟瞰|航拍|门口|panoram|front|facade|façade|entrance|exterior|aerial|overview|landscape""")
private val interiors = Regex("""(?i)陶片|陶瓷片|瓷片|石刻|玉器|文物|铜钱|铜镜|纹剑|格纹剑|青铜剑|青铜器|站台|接驳口|检票口|换乘|軌道|交汇处|广告牌|陈列品|藏品|出土|瓦当|文物展|展柜|platform|waiting hall|rolling stock|artifact|exhibit|artefact|service counter|ticket booth|railway junction""")
private val directions=mapOf('东' to "east",'西' to "west",'南' to "south",'北' to "north",'新' to "new",'主' to "main")
private val englishDirection=Regex("""(?i)\b(west|east|north|south|new|main)\s+(?:wing|branch|campus|hall|gallery|museum)\b""")
private val postDirection=Regex("""(?i)\b(?:museum|gallery|university)\s+(west|east|north|south|new|main)\b""")
private val chineseBranch=Regex("""[东西南北新主老旧]馆|[东西南北]校区""")
private val wrongRole = Regex("""(?i)(地铁站|公交站|停车场|售票处|酒店|宾馆|[东南西北]馆|餐厅|商店|购物中心|火车站|railway[ _]station|metro[ _]station|subway[ _]station|bus[ _]stop|hotel|restaurant|parking[ _]lot)""")

internal fun realSceneFile(file: String): Boolean = file.length in 5..255 && photoSuffix.containsMatchIn(file) &&
    file.none { it == '/' || it == '\\' || it == '|' || it.isISOControl() } && !illustration.containsMatchIn(file)

internal data class ImageClaim(
    val file: String, val id: String, val width: Int, val height: Int,
    val preview: String, val original: String, val page: String, val sha1: String,
    val description: String, val categories: Set<String>, val terms: Usage?,
    val depicts: Set<String> = emptySet(), val title: String = "", val location: GeoPoint? = null,
    val year: Int? = null
)

/** Commons metadata may contain markup. Never interpret it as HTML in the app. */
internal fun imageClaim(page: JsonObject): ImageClaim? {
    val file = page.str("title")?.takeIf { it.startsWith("File:") }?.removePrefix("File:") ?: return null
    val id = page.str("pageid")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    val info = (page["imageinfo"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
    val width = info.str("width")?.toIntOrNull() ?: return null
    val height = info.str("height")?.toIntOrNull() ?: return null
    val preview = info.str("thumburl") ?: return null
    val original = info.str("url") ?: return null
    val source = info.str("descriptionurl") ?: return null
    if (commonsFile(source)?.fileKey() != file.fileKey() || !commonsThumbnail(preview) || !commonsThumbnail(original)) return null
    val origin=URI(original).path.substringAfterLast('/').fileKey()
    val thumb=URI(preview).path
    val base=if ("/thumb/" in thumb) thumb.substringBeforeLast('/').substringAfterLast('/') else thumb.substringAfterLast('/')
    if (origin!=file.fileKey() || base.fileKey()!=origin) return null
    val data = info["extmetadata"] as? JsonObject ?: return null
    val meta = data.mapValues { (_, row) ->
        val value = (row as? JsonObject)?.str("value").orEmpty()
        if ('<' in value || '&' in value) Jsoup.parseBodyFragment(value).text() else value
    }
    val location = (page["coordinates"] as? JsonArray)?.filterIsInstance<JsonObject>()?.firstNotNullOfOrNull { v ->
        val lat = v.str("lat")?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
        val lon = v.str("lon")?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
        if (lat==null || lon==null || v.str("globe") !in setOf("earth",null)) null else GeoPoint(lat,lon)
    }
    val year = sequenceOf(meta["DateTimeOriginal"],file).filterNotNull().firstNotNullOfOrNull {
        shotDate.find(it)?.groupValues?.get(1)?.toIntOrNull()
    }
    return ImageClaim(file,"M$id",width,height,preview,original,source,info.str("sha1").orEmpty(),
        meta["ImageDescription"].orEmpty().take(800),meta["Categories"].orEmpty().split('|').toSet(),
        usage(meta), title = meta["ObjectName"].orEmpty().take(300),location=location,year=year)
}

internal data class ImageVote(val score: Int, val reason: String, val error: PlaceIssue? = null)

/** A P18, nearby geotag, category membership or search score alone is not proof.
 * This deliberately rejects weak neighbouring subjects even on a linked page. */
internal fun ImageClaim.check(subject: PhotoSubject): ImageVote {
    fun reject(reason: String, issue: PlaceIssue = PlaceIssue.WRONG_SUBJECT) = ImageVote(0,reason,issue)
    if (!realSceneFile(file) || illustration.containsMatchIn(title) ||
        illustration.containsMatchIn(description.take(260)) || categories.any { markerCategory.containsMatchIn(it) })
        return reject("插图、导览或文字标识")
    if (minOf(width,height) < 300 || maxOf(width,height) < 600 || width.toDouble()/height !in .37..4.0)
        return reject("尺寸或比例不合适")
    if (terms == null) return reject("许可不足",PlaceIssue.NO_LICENSE)
    if (PhotoReview.rejected(subject.entity,sha1)) return reject("已复核为非主体画面")
    val primary = file.substringBeforeLast('.') + " " + title
    val normalized = primary.placeKey()
    val text = (primary + " " + description).placeKey()
    val named = subject.words.any { it in text }
    val namedFile = subject.words.any { it in normalized }
    val context = categories.map { it.placeKey() }
    val city = subject.cityWords.any { word -> word in text || context.any { word in it } }
    val depictsSubject = subject.entity.isNotBlank() && subject.entity in depicts
    val direct = subject.files.any { it.fileKey() == file.fileKey() }
    val category = subject.categoryWords.any { it in context }
    val gap = subject.publicPoint?.let { location?.metres(it) }
    val near = gap!=null && gap<=if (subject.districtScale) 1800 else 350
    if (gap!=null && gap>(when {
            subject.districtScale -> 8000
            subject.kind in vendors -> 350
            museumWords.containsMatchIn(subject.name) -> 900
            else -> 2300
        })) {
        val proof=subject.interior
        if (!namedFile || !(direct || depictsSubject || category) || proof==null ||
            proof.entity!=subject.entity || location==null || !proof.contains(location))
            return reject("拍摄坐标位于另一片区")
    }
    if (related.containsMatchIn(primary) || related.containsMatchIn(description.take(140))) return reject("周边景物")
    if (wrongRole.findAll(primary).any { q -> subject.words.none { q.value.placeKey() in it } })
        return reject("主体类型不符")
    val branchEvidence=(primary+" "+description.take(135)+" "+categories.joinToString(" ")).replace('_',' ')
    val focus=(primary+" "+description.take(150)).replace('_',' ')
    if (Regex("""(?i)["”] (?:wooden |stone )?board\b|(?:导向|導向|指示)(?:标志|標識|牌)|(?:interior|exterior) of the .{2,80} - details""")
            .containsMatchIn(focus+" "+categories.joinToString(" "))) return reject("标牌或建筑细部")
    if (portraitEvidence.containsMatchIn(focus) || categories.any { nonSceneCategory.containsMatchIn(it) })
        return reject("人物、作品或设施特写")
    if (subject.kind in setOf("town","village","neighbourhood","university","college","school") &&
        nearbyFacility.containsMatchIn(focus) && !nearbyFacility.containsMatchIn(subject.name))
        return reject("场地内独立设施或纪念物")
    if (secondaryTopic.containsMatchIn(focus) && !secondaryTopic.containsMatchIn(subject.name))
        return reject("场地内独立主题")
    if (sceneObstruction.containsMatchIn(focus)) return reject("临时设施或施工影像")
    if (archival.containsMatchIn(focus) || categories.any { archival.containsMatchIn(it) }) return reject("档案或历史作品")
    if (foreground.containsMatchIn(focus)) return reject("近景人物或动物")
    if (secondaryObject.containsMatchIn(focus) || categories.any { incidentalCategory.containsMatchIn(it) })
        return reject("局部物件或其他主体")
    if (subject.kind !in vendors && (commercial.containsMatchIn(branchEvidence) ||
            incidentalVenue.containsMatchIn(focus) && !incidentalVenue.containsMatchIn(subject.name)))
        return reject("场地内商户或机构")
    if (subject.name.endsWith("站") || subject.kind in stations) {
        if (stockNumber.containsMatchIn(focus) || railwayObject.containsMatchIn(focus) ||
            transportDetail.containsMatchIn(focus) && !transportDetail.containsMatchIn(subject.name) ||
            categories.any { stockNumber.containsMatchIn(it) })
            return reject("列车、轨道或站内设施")
        if (!stationName.containsMatchIn(focus) && !depictsSubject)
            return reject("缺少站房主体证据")
        if (formerStation.containsMatchIn(focus)) return reject("旧站或临时站房")
        // An older photograph of a clearly identified building is still useful.
        // Its age lowers the rank. The platform alone cannot identify an older site.
        if (year!=null && java.time.Year.now().value-year>10 && !depictsSubject) {
            val exterior=views.containsMatchIn(focus) || stationBuilding.containsMatchIn(focus)
            if (!exterior || !named || !(category || direct || near)) return reject("历史站点未核实")
        }
        val at=primary.replace('_',' ').substringBefore(" at ","").placeKey()
        if (at.isNotEmpty() && context.any { it.length>=4 && at.endsWith(it) && it !in subject.words })
            return reject("车站内其他主体")
        val end=subject.name.placeKey().removeSuffix("站").lastOrNull()
        val direction=end?.let { directions[it] }
        if (stationDirection.findAll(branchEvidence).any { it.groupValues[1].lowercase(Locale.ROOT)!=direction } ||
            chineseStation.findAll(branchEvidence.placeKey()).any { it.groupValues[1].first()!=end })
            return reject("车站方位不符")
    }
    // A tight mid-city crop may tag several unrelated buildings; do not
    // promote one of them from a generic caption without stronger evidence.
    if (!near && !direct && !depictsSubject && !subject.districtScale && !views.containsMatchIn(focus) &&
        categories.any { label -> competingLandmark.matches(label) &&
            label.placeKey().let { key -> key !in subject.categoryWords && subject.words.none { it in key } } } &&
        subject.categoryWords.any { word -> categories.any { it.placeKey()==word && competingLandmark.matches(it) } })
        return reject("多处地标同框，主体未核实")
    val perspective=primary.replace('_',' ')
    val caption=description.take(130).replace('_',' ')
    for (sentence in listOf(perspective,caption)) {
        val view=fromView.find(sentence)
        if (view!=null) {
            val behind=sentence.substring(view.range.last+1)
            if (angleOrigin.containsMatchIn(behind)) continue
            val side=behind.placeKey()
            val subjectFirst=subject.words.any { it in sentence.substring(0,view.range.first).placeKey() }
            if (!subjectFirst && (subject.words.any { it in side } || view.range.first<10 && !namedFile))
                return reject("仅为拍摄地点")
        }
    }
    val away=looksAway.find(perspective)
    if (away!=null) {
        val target=perspective.substring(away.range.last+1).substringBeforeLast(" "+title.replace('_',' ')).placeKey()
        if (target.length>=2 && subject.words.none { it in target }) return reject("仅为拍摄地点")
    }
    if (!near && !namedFile && !city && !direct && unverifiedDirection.containsMatchIn(perspective))
        return reject("同名异地方位未核实")
    if (markings.containsMatchIn(perspective) && !markings.containsMatchIn(subject.name))
        return reject("题字或碑文")
    if ((subject.kind=="museum" || museumWords.containsMatchIn(subject.name)) &&
        (categories.any { artworkCategory.containsMatchIn(it) } || exhibitLabel.containsMatchIn(focus) ||
            smallObject.containsMatchIn(focus)) && !views.containsMatchIn(perspective))
        return reject("单件馆藏")
    val directionsInPhoto=listOf(englishDirection,postDirection).flatMap { pattern ->
        pattern.findAll(branchEvidence).map { it.groupValues[1].lowercase(Locale.ROOT) }
    }.toSet()
    val labelsInPhoto=chineseBranch.findAll(branchEvidence.placeKey()).map { it.value }.toSet()
    val expected=subject.primaryBranch
    if (expected!=null) {
        val direction=directions[expected.first()].takeIf { subject.namedVenue==null }
        if (labelsInPhoto.any { it!=expected && !expected.endsWith(it) } || direction!=null && directionsInPhoto.any { it!=direction })
            return reject("分馆不符")
        if (subject.namedVenue!=null && expected !in normalized) return reject("馆址证据不足")
        if (expected !in text && (direction==null || direction !in directionsInPhoto))
            return reject("分馆证据不足")
    } else if (labelsInPhoto.any { it !in subject.name.placeKey() } ||
        museumWords.containsMatchIn(subject.name) && file.substringBeforeLast('.').institutionWing()!=null ||
        directionsInPhoto.any { it!="main" && it !in subject.name.placeKey() }) return reject("分馆不符")
    if (depicts.isNotEmpty() && !depictsSubject && subject.entity.startsWith("Q") && !namedFile)
        return reject("描绘对象不符")
    if (year!=null && java.time.Year.now().value-year>35) return reject("历史影像")
    if (museumWords.containsMatchIn(subject.name) && year!=null && java.time.Year.now().value-year>12 &&
        !near) return reject("历史馆址未核实")
    if (subject.name.endsWith("寺") && !direct && !depictsSubject &&
        Regex("""(?i)桥|橋|\bbridge\b""").containsMatchIn(primary.replace('_',' '))) return reject("邻近地标")
    val signedBranch=subject.primaryBranch!=null && direct && near && directionsInPhoto.isNotEmpty() &&
        museumWords.containsMatchIn(subject.name) && museumWords.containsMatchIn(primary) &&
        context.any { it.length>=8 && it in normalized && museumWords.containsMatchIn(it) }
    val scenic=subject.scenicNames.isNotEmpty() && category && subject.primaryBranch==null &&
        (direct || depictsSubject || near || location!=null && subject.interior?.let {
            it.entity==subject.entity && it.contains(location)
        }==true) && captionWord.findAll(file.substringBeforeLast('.')).any {
            it.value.lowercase(Locale.ROOT) in subject.scenicNames
        }
    val (identity, source) = when {
        signedBranch -> 98 to "分馆名称、主体配图与拍摄位置"
        depictsSubject && (named || direct || category || near) -> 99 to "描绘对象"
        named && direct -> 97 to "主体配图"
        named && category && (namedFile || near || subject.words.any { it in description.take(120).placeKey() }) -> 94 to "主体分类"
        scenic -> 93 to "公开外文名、主体分类与配图或位置"
        named && near && namedFile -> 93 to "文件名与拍摄位置"
        named && city && namedFile -> 90 to "地点与城市"
        named && city && near && subject.words.any { it.length >= 4 && it in description.take(120).placeKey() } &&
            !Regex("""(?i)(?:bridge|statue|gate|tower|pagoda|palace|museum|restaurant|park|temple|wall|shrine|石塔|桥|门楼|园林|馆|宫|围墙|城门|庙|府|殿|寺|庵|门牌)""").containsMatchIn(primary) -> 87 to "描述与城市"
        else -> return reject("主体证据不足")
    }
    val ratio = width.toDouble()/height
    val years=year?.let { (java.time.Year.now().value-it).coerceAtLeast(0) }
    val age=if (years==null) 0 else when {
        subject.kind in stations -> (years*2).coerceAtMost(22)
        museumWords.containsMatchIn(subject.name) -> years.coerceAtMost(15)
        else -> (years/3).coerceAtMost(6)
    }
    val quality = (if (ratio in 1.12..1.95) 3 else 0) + (if (width >= 1200) 1 else 0) +
        (if (views.containsMatchIn(focus)) 9 else if (exteriorWords.containsMatchIn(focus)) 4 else 0) -
        (if (interiors.containsMatchIn(focus)) 9 else 0) - age
    return ImageVote(identity+quality,source)
}

/** 9 by 8 luminance samples. dHash is only a duplicate signal, never a place identifier. */
internal fun differenceHash(gray: IntArray): Long {
    require(gray.size == 72)
    var result = 0L
    for (y in 0..7) for (x in 0..7) {
        val i = y * 9 + x
        result = (result shl 1) or if (gray[i] > gray[i+1]) 1L else 0L
    }
    return result
}

internal data class VisualSample(
    val edges:Long,val tone:Long,val light:Int,val checkText:Boolean=false,val mutedPanel:Boolean=false
)

/** Average whole blocks instead of sampling one texel at the centre. Nearby
 * frames often differ by just a few pixels. Do not count a blank image as a
 * photo, and prefer a normally exposed alternative when evidence is similar. */
internal fun samplePhoto(pixels:IntArray,width:Int,height:Int):VisualSample? {
    require(width>=9 && height>=8 && width.toLong()*height==pixels.size.toLong())
    val cells=IntArray(72)
    val counts=IntArray(72)
    var low=255
    var high=0
    var valid=0
    var monochrome=0
    var brightTop=0
    var sky=0
    var upper=0
    var lower=0
    var plain=0
    var margin=0
    var centreEdges=0
    val above=IntArray(width)
    for (y in 0 until height) {
        var last=0
        val offset=(y*8/height)*9
        for (x in 0 until width) {
            val c=pixels[y*width+x]
            if (c ushr 24 < 128) continue
            val red=c shr 16 and 255
            val green=c shr 8 and 255
            val blue=c and 255
            val l=(red*299+green*587+blue*114)/1000
            if (maxOf(red,green,blue)-minOf(red,green,blue)<18) monochrome++
            if (y<height/4) {
                upper+=l
                if (l>115 && blue>=green+6 && green>=red+3) sky++
                if (l>198 && blue>=red-7 && blue>=green-4) brightTop++
            }
            if (y>=height-height/4) lower+=l
            if (x>0 && y>0) {
                val delta=kotlin.math.abs(l-last)+kotlin.math.abs(l-above[x])
                if (delta<15) plain++
                if (x>width/5 && x<4*width/5 && y>height/5 && y<4*height/5) {
                    if (delta>115) centreEdges++
                } else if (delta<15) margin++
            }
            last=l
            above[x]=l
            val i=offset+x*9/width
            cells[i]+=l
            counts[i]++
            valid++
            if (l<low) low=l
            if (l>high) high=l
        }
    }
    if (valid*2<pixels.size || high-low<8) return null
    val mean=(cells.sumOf { it.toLong() }/valid).toInt()
    for (i in cells.indices) cells[i]=if (counts[i]==0) mean else cells[i]/counts[i]
    var tone=0L
    for (y in 0..7) for (x in 0..7) {
        tone=(tone shl 1) or if ((cells[y*9+x]+cells[y*9+x+1])/2>mean) 1L else 0L
    }
    val light=when (mean) { in 0..28, in 235..255 -> -5; in 80..180 -> 2; else -> 0 }
    // Exposure and framing affect order only. Never infer subject identity
    // from colour. A light, low-detail frame with a busy centre is a common
    // sign or handout; ask the bundled on-device OCR model in this case.
    val mono=100*monochrome/valid
    val top=400*(sky+brightTop)/valid
    val flat=100*plain/valid
    val border=156*margin/valid
    val centre=278*centreEdges/valid
    val mutedPanel=mono>=78 && border>=64 && flat>=48
    val checkText=mutedPanel || top<16 && flat>=51 && border>=58 ||
        border>=72 && centre>=4 || top<12 && centre>=16 && border>=39
    val framing=when {
        mono>88 && flat>=55 -> -5
        400*sky/valid>=40 && upper>lower -> 6
        top>=30 && upper>lower && mono<84 -> 3
        else -> 0
    }
    return VisualSample(differenceHash(cells),tone,light+framing,checkText,mutedPanel)
}
