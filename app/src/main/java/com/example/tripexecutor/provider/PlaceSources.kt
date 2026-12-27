package com.example.tripexecutor.provider

import com.example.tripexecutor.domain.str
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

private const val COMMONS = "https://commons.wikimedia.org/w/api.php?format=json&maxlag=5&"
private const val DATA = "https://www.wikidata.org/w/api.php?format=json&maxlag=5&"
internal const val METADATA = "prop=imageinfo%7Ccoordinates&colimit=10&iiprop=url%7Csize%7Csha1%7Cextmetadata&iiurlwidth=960" +
    "&iiextmetadatafilter=Artist%7CLicense%7CLicenseShortName%7CLicenseUrl%7CCopyrighted%7CAttributionRequired" +
    "%7CImageDescription%7CCategories%7CRestrictions%7CObjectName%7CDateTimeOriginal%7CAttribution"
private val qid = Regex("Q[1-9][0-9]{0,11}")
private fun String.encoded() = URLEncoder.encode(this,"UTF-8")
private fun JsonObject.list(key: String) = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
private fun JsonObject.objects(key: String) = (this[key] as? JsonObject)?.values?.filterIsInstance<JsonObject>().orEmpty()
private fun JsonObject.pages() = (this["query"] as? JsonObject)?.objects("pages").orEmpty()
private fun JsonObject.claims(key: String): List<JsonElement> =
    ((this["claims"] ?: this["statements"]) as? JsonObject)?.list(key).orEmpty().asSequence()
        .filterNot { it.str("rank") == "deprecated" }.sortedByDescending { it.str("rank") == "preferred" }
        .mapNotNull { ((it["mainsnak"] as? JsonObject)?.get("datavalue") as? JsonObject)?.get("value") }
        .distinct().toList()
private fun JsonObject.texts(key: String) = claims(key).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
// Only supplementary photographs of this object. Related images, views
// *from* a location, banners and 360-degree projections do not qualify.
private val viewProperties=listOf("P3451","P8592","P5252","P4291","P5775")
private fun JsonObject.supplementaryViews():List<String> {
    val claims=this["claims"] as? JsonObject ?: return emptyList()
    return viewProperties.flatMap { property ->
        claims.list(property).mapNotNull { row ->
            if (row.str("rank") !in setOf("normal","preferred")) return@mapNotNull null
            // A caption does not constrain the subject. A valid-through
            // date, part of a building or other qualifier may do so.
            if ("qualifiers" in row) {
                val qualifiers=row["qualifiers"] as? JsonObject ?: return@mapNotNull null
                if (qualifiers.keys.any { it!="P2096" }) return@mapNotNull null
            }
            val snak=row["mainsnak"] as? JsonObject ?: return@mapNotNull null
            if (snak.str("property")!=property || snak.str("snaktype")!="value" ||
                snak.str("datatype")!="commonsMedia") return@mapNotNull null
            (snak["datavalue"] as? JsonObject)?.str("value")?.takeIf(::realSceneFile)
        }
    }.distinctBy { it.fileKey() }
}

private fun JsonObject.point(lat: String, lon: String): GeoPoint? {
    val y = str(lat)?.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
    val x = str(lon)?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
    return GeoPoint(y,x).takeUnless { y==0.0 && x==0.0 }
}
private val commonsFolder=Regex("[0-9a-f]{2}")

// Openverse may link to a Commons thumbnail. Its last segment is the
// renderer's derivative name, not the title accepted by imageinfo.
internal fun openverseFile(row:JsonObject):String? {
    if (row.str("source")!="wikimedia" || row.str("mature").equals("true",true)) return null
    fun source(url:String):String? {
        if (!commonsThumbnail(url)) return null
        val parts=URI(url).path.removePrefix("/wikipedia/commons/").split('/')
        val base=when {
            parts.size==3 -> 0
            parts.size==5 && parts.first()=="thumb" && parts.last().isNotBlank() -> 1
            else -> return null
        }
        val folder=parts[base+1]
        if (!folder.matches(commonsFolder) || parts[base]!=folder.take(1)) return null
        return parts[base+2]
    }
    return listOfNotNull(row.str("url")?.let(::source),
        row.str("foreign_landing_url")?.let(::commonsFile),row.str("thumbnail")?.let(::source))
        .filter(::realSceneFile).distinctBy { it.replace('_',' ') }.singleOrNull()
}

private val large = Regex("""景区|古城|公园|风景|山$|湖$|岛$|街$|石窟$|大学$|遗址$|park$|island$|mountain$|university$""")
private fun radius(name: String): Int = if (large.containsMatchIn(name.placeKey())) 3000 else 650

internal fun plausibleSite(city: String, name: String, center: GeoPoint?, known: GeoPoint?, p: GeoPoint, description: String): Boolean {
    val qualified = city.adminStem().placeKey() in description.placeKey()
    if (PlaceAreas.blocked(city)) return false
    if (known!=null) return known.metres(p) <= radius(name)
    val district=PlaceAreas.proofDistrict(city)
    if (district!=null) {
        // A viewport rectangle can rule out a name match, never prove it.
        // A qualified district still requires explicit administrative text.
        val proof=description.placeKey()
        if (district.name.placeKey() !in proof) return false
        if (district.city!=district.name && district.city.adminStem().placeKey() !in proof &&
            PlaceAreas.ambiguous(district.name)) return false
        val bounds=PlaceBounds(district.south,district.west,district.north,district.east)
        if (district.north>district.south && district.east>district.west && bounds.distanceTo(p)>1000.0) return false
    }
    if (center==null) return qualified
    return center.metres(p) <= if (qualified) 150_000.0 else 22_000.0
}

internal data class LinkedPlace(
    val id: String, val names: Set<String>, val points: List<GeoPoint>, val reference: String,
    val context: String = "", val files: List<String> = emptyList(), val categories: Set<String> = emptySet(),
    val article: Boolean = false, val redirectedFrom: String? = null, val disambiguation: Boolean = false,
    val passengerStation:Boolean=false, val classes:Set<String> = emptySet(),
    val countries:Set<String> = emptySet(), val primaryNames:Set<String> = names,
    val publication:Boolean=false, val parent:String?=null, val ambiguousParent:Boolean=false,
    val rejectedCoordinate:Boolean=false, val supplementary:List<String> = emptyList()
)
internal data class SubjectMatch(
    val selected: PlaceOption?, val candidates: List<PlaceOption>, val location: PlaceIssue,
    val gallery: PhotoSubject?, val rejected: Int, val conflicts: Boolean = false
)
private fun String.inCity(city: String) = removeSuffix(" ($city)").removeSuffix(" ("+city+"市)")
    .removeSuffix("（$city）").removeSuffix("（"+city+"市）").removeSuffix(", $city")
private fun String.isRail() = endsWith("站") || endsWith("station",true) || endsWith("駅") ||
    endsWith("역") || startsWith("Gare de ",true) || endsWith("bahnhof",true)
private val sensitive=Regex("""[东西南北主本新老]馆|分店|路店|街店|校区|院区|[东西南北]门|出口|入口|航站楼|分馆|地铁站""")
internal fun validPublicRedirect(from:String,to:String,city:String):Boolean {
    val a=from.inCity(city)
    val b=to.inCity(city)
    val left=a.placeKey()
    val right=b.placeKey()
    if (a.isRail()!=b.isRail() || a.institutionWing()!=b.institutionWing()) return false
    if (left.endsWith("群")!=right.endsWith("群")) return false
    return sensitive.findAll(left).none { it.value !in right }
}
private val stationDescription=Regex("""(?i)\b(?:railway|train|subway|metro|rapid transit) station\b|地[铁鐵]站|[铁鐵]路[车車]站|[轨軌]道交通[车車]站|地下[铁鐵][车車]站""")
private val unavailableRail=Regex("""(?i)\b(?:(?:proposed|former|disused|abandoned|freight(?: only)?|closed|planned) (?:metro |railway |train )?station|station under construction)\b|仅(?:办|办理)货运|暂停客运|停止(?:办理)?客运|已停运|已废弃|已拆除|货运站|规划中的车站|建设中的车站|廢棄車站|廢站""")
// Supported public P31 classes. Use them for a geographic role, never to
// infer a particular gate or establish that a station is currently open.
private val hydrography=setOf("Q4022","Q355304")
private val broadPlaces=hydrography+setOf("Q46169","Q8502","Q13100073","Q22698","Q123705","Q456876","Q75135432")
private val namedRoads=setOf("Q79007","Q34442","Q83620")
private val railwayClasses=setOf("Q55488","Q928830")
private val administrativeLabel=Regex("""(?i)^(?:an? |the )?(?:subdistrict|human settlement|neighbou?rhood|administrative district) (?:of|in)\b""")
private val explicitArea=Regex("""(?i)[(（](?:neighbou?rhood|subdistrict|district|administrative area|borough|municipality|metropolitan area|街道|社区|社區|行政区|行政區)[)）]$""")
private val regionalLabel=Regex("""(?i)^(?:an? |the )?(?:river|stream|national park|nature reserve|mountain range|mountain|island|lake) (?:of|in|within)\b|国家公园$|國家公園$|自然保护区$|自然保護區$""")
private val riverName=Regex("""(?i)(?:江|河|溪|川|河流|支流|[ ]river|[ ]stream)$""")
private val mountainName=Regex("""(?i)(?:山|峰|山脉|山脈|[ ]mountain|[ ]peak)$""")
private val parkName=Regex("""(?i)(?:公园|公園|[ ]park)$""")

private fun List<LinkedPlace>.role(label:String):PlaceRole = when {
    any { row -> row.classes.any { it in namedRoads } } -> PlaceRole.STREET
    any { row -> row.classes.any { it in broadPlaces } || administrativeLabel.containsMatchIn(row.context) ||
        regionalLabel.containsMatchIn(row.context) } -> PlaceRole.AREA
    any { it.passengerStation || stationDescription.containsMatchIn(it.context) } -> PlaceRole.STATION
    else -> label.roleFor("linked")
}

/** Match a missing district label only against the actual public item with
 * the exact name, physical class and its own P625 coordinate. A search hit,
 * another article with the same title, or a city-centre point cannot supply it. */
private fun LinkedPlace.inCounty(proof:CountyProof,city:String,name:String,point:GeoPoint):Boolean {
    if (article || !id.matches(qid) || points.singleOrNull()!=point ||
        countries!=setOf("Q148") || names.none { it.placeKey()==name.placeKey() } ||
        primaryNames.none { it.placeKey()==name.placeKey() }) return false
    if (classes.any { it in railwayClasses } || disambiguation) return false
    val consistent=when {
        classes.any { it in hydrography } -> riverName.containsMatchIn(name)
        "Q8502" in classes -> mountainName.containsMatchIn(name)
        "Q46169" in classes || "Q22698" in classes -> parkName.containsMatchIn(name)
        else -> false
    }
    return consistent && proof.contains(city,point)
}

// Source search sometimes omits diacritics from an alias. Fold only for
// retrieval of an additional public record; the final name check stays exact.
private val accentMarks=Regex("""\p{M}+""")
private fun String.searchSpelling():String =
    accentMarks.replace(Normalizer.normalize(this,Normalizer.Form.NFD),"")
private val nonSite = Regex("""消歧义|消歧義|disambiguation|Wikimedia list article|姓氏|人名用字|维基列表""",RegexOption.IGNORE_CASE)

// Non-places can have the same title as a museum or street. A published
// paper's title and even a page image are not a physical location. Check
// the statement for the whole identifier, including other pages linked to it.
private val nonPlaceClasses=setOf(
    "Q4167410","Q13406463","Q5", // disambiguation, list, person
    "Q13442814","Q7725634","Q3305213","Q93184","Q478798", // publication, literary work, visual work
    "Q134556","Q11424","Q131436","Q215380","Q482994","Q18127", // media, games and music
    "Q29654788","Q1049294","Q26817508","Q13358528" // characters, cultivars, historical subdivisions
)
private fun LinkedPlace.nonPlace()=disambiguation || publication ||
    classes.any { it in nonPlaceClasses } || nonSite.containsMatchIn(context)

/** A current, unqualified, single P131 statement. Never follow names,
 * inherited boundaries, time-qualified or competing statements. */
internal fun JsonObject.directParent():Pair<String?,Boolean> {
    val statements=(this["claims"] as? JsonObject)?.list("P131").orEmpty()
    if (statements.isEmpty()) return null to false
    val current=statements.filterNot { it.str("rank")=="deprecated" }.singleOrNull()
        ?: return null to true
    if ("qualifiers" in current && (current["qualifiers"] as? JsonObject)?.isEmpty()!=true) return null to true
    val value=claims("P131").singleOrNull() as? JsonObject
    val id=value?.str("id")?.takeIf { it.matches(qid) }
    return id to (id==null)
}

/** A non-spatial record can provide a photo category for an existing
 * public subject. Neither the parent authority nor a road centroid becomes
 * a new map candidate. An alias, a business, or a shared brand is insufficient. */
private fun List<LinkedPlace>.attestsExisting(
    city:String,name:String,site:Site,local:LocalResolution,oneStreet:Boolean,
    agrees:(String,Site,String)->Boolean
):Boolean {
    if (site.entity.isNotEmpty() || site.parentId.isNotEmpty() || site.kind in vendors ||
        site.kind in stations || site.area.isBlank() || site.id.firstOrNull() !in setOf('n','w','r') ||
        local.issue !in setOf(PlaceIssue.READY,PlaceIssue.REGION)) return false
    if (local.candidates.singleOrNull()?.id!=site.id && (!oneStreet || site.kind !in streetKinds)) return false
    val explicit=this.filterNot { it.article }.singleOrNull() ?: return false
    val parent=explicit.parent ?: return false
    if (explicit.countries!=setOf("Q148") || explicit.ambiguousParent || explicit.rejectedCoordinate ||
        explicit.nonPlace() || explicit.passengerStation || explicit.points.isNotEmpty()) return false
    val label=name.placeKey()
    val official=site.name.placeKey()
    if (label!=official && label !in site.name.indexForms(site.kind).map { it.placeKey() }) return false
    if (explicit.primaryNames.none { it.inCity(city).placeKey() in setOf(label,city.removeSuffix("市").placeKey()+label) }) return false
    val compatible=when {
        site.kind in streetKinds -> explicit.classes.any { it in namedRoads }
        "Q33506" in explicit.classes -> site.kind=="museum"
        "Q44539" in explicit.classes -> site.kind in setOf("temple","place_of_worship","attraction") &&
            name.lastOrNull() in setOf('寺','祠','庙','廟','宫','宮','观','觀')
        "Q10300916" in explicit.classes -> site.kind in setOf("park","garden","heritage","museum",
            "attraction","archaeological_site","castle","monument","place_of_worship")
        else -> false
    }
    return compatible && local.candidates.all { agrees(city,it,parent) }
}

/** A Wikipedia page and its Wikidata statement are one item, not two independent
 * votes. Keep the local geometry when an online source fails or disagrees. */
internal fun chooseSubject(
    city: String, name: String, center: GeoPoint?, anchor: GeoPoint?, local: LocalResolution,
    landmark: Landmark?, pages: List<LinkedPlace>, county:CountyProof?=null,
    oneStreet:Boolean=false, agrees:(String,Site,String)->Boolean=PlaceAreas::agrees
): SubjectMatch {
    val redirects = pages.mapNotNull { row -> row.redirectedFrom?.let { it to row.id } }.toMap()
    val invalidIds = pages.filter { it.nonPlace() }.mapTo(hashSetOf()) { redirects[it.id] ?: it.id }
    for (id in local.excluded) invalidIds.add(redirects[id] ?: id)
    fun invalid(id:String)=(redirects[id] ?: id) in invalidIds
    // A bad external identifier must not remove independent OSM geometry,
    // or leave its names and media as evidence for a different subject.
    fun Site.cleanLink():Site?=when {
        invalid(id) -> null
        invalid(entity) -> copy(entity="",files=emptyList(),commons="",aliases=emptyList())
        else -> this
    }
    val site = local.chosen?.cleanLink()
    val verifiedLandmark=landmark?.takeUnless { invalid(it.source) }
    val localPin = verifiedLandmark?.let { PlaceOption(it.source,it.name,city,"landmark",it.point.latitude,it.point.longitude,
        "Wikidata","https://www.wikidata.org/wiki/"+it.source,it.name.roleFor("landmark"),it.source,100) }
        ?: site?.let { it.option(local.scores[it.id] ?: 98) }
    val known = anchor ?: localPin?.point
    val labels = (listOfNotNull(name,verifiedLandmark?.name,site?.name)+site?.aliases.orEmpty()).toSet()
    val forms = labels.flatMapTo(linkedSetOf()) { it.subjectKeys(city) }
    val venue=name.institutionWing()
    val linked = localPin?.entity?.takeIf { it.matches(qid) }?.let { redirects[it] ?: it }?.takeUnless { it in invalidIds }
    val scope=site?.takeIf {
        it.id==localPin?.id && it.entity==linked && !PlaceAreas.blocked(city) &&
            (anchor==null || anchor.metres(it.point)<=25)
    }?.let { PoiCatalogue.interior(it) }
    val localChoices = local.candidates.mapNotNull { it.cleanLink()?.option(local.scores[it.id] ?: 0) }
    val options = mutableListOf<Pair<PlaceOption, List<LinkedPlace>>>()
    val overlapping = mutableSetOf<String>()
    var conflicts = false
    var otherCity = local.issue==PlaceIssue.OTHER_CITY
    var rejected = 0
    for ((id, group) in pages.groupBy { redirects[it.id] ?: it.id }) {
        if (id in invalidIds) { rejected++; continue }
        val allNames = group.flatMap { it.names }.distinct()
        val same = allNames.any { n -> n.inCity(city).placeKey() in forms &&
            (n.inCity(city).isRail() == name.isRail() || site?.kind in stations && name.isRail()) }
        val desc = group.joinToString(" ") { it.context+" "+it.names.joinToString(" ") }
        if ((!same && linked != id) || nonSite.containsMatchIn(desc) ||
            name.isRail() && unavailableRail.containsMatchIn(desc)) { rejected++; continue }
        // A redirect to the parent institution, or an alias attached to its
        // Wikidata item, cannot prove which of its buildings the user meant.
        val principal=group.flatMap { it.primaryNames }.map { it.inCity(city) }
        if (venue!=null && principal.none { it.institutionWing()==venue } ||
            venue==null && principal.any { it.institutionWing()!=null } &&
                principal.none { it.institutionWing()==null && it.placeKey() in forms }) {
            if (id==linked) conflicts=true
            rejected++
            continue
        }
        // Stations are often named after the adjacent park, museum or town.
        // An exact nickname must not make the station their destination.
        if (!name.isRail() && site?.kind !in stations &&
            group.any { it.passengerStation || stationDescription.containsMatchIn(it.context) }) {
            if (id==linked) conflicts=true
            rejected++
            continue
        }
        if (county!=null && group.any { row -> row.countries.any { it!="Q148" } }) {
            otherCity=true
            rejected++
            continue
        }
        val points = group.flatMap { it.points }.distinct()
        if (points.isEmpty()) {
            val actual=localPin
            val supported=id==linked || linked==null && same && site!=null &&
                (anchor==null || site.point.metres(anchor)<=25) &&
                group.attestsExisting(city,name,site,local,oneStreet,agrees)
            if (actual==null || !supported) { rejected++; continue }
            // Alias only. Never publish the OSM or viewport coordinate
            // under a Wikidata ID which supplied no P625 of its own.
            options.add(actual to group)
            continue
        }
        val matching = points.filter {
            plausibleSite(city,name,center,known,it,desc) ||
                id==linked && same && known!=null && (it.metres(known)<=1200 || scope?.contains(it)==true) ||
                county!=null && same && known==null && local.candidates.isEmpty() &&
                    group.any { row -> row.inCounty(county,city,name,it) }
        }
        if (matching.isEmpty()) {
            rejected++
            if (linked == id) conflicts = true else if (center!=null || known!=null) {
                // A plausible point lacking a district document is unverified.
                // It is not evidence that the venue is in another city.
                val region=PlaceAreas.proofDistrict(city)
                if (known!=null || region==null || region.south<region.north && points.all {
                        PlaceBounds(region.south,region.west,region.north,region.east).distanceTo(it)>1000
                    }) otherCity=true
            }
            continue
        }
        if (linked!=null && linked!=id) {
            if (same) overlapping.add(id)
            rejected++
            continue
        }
        if (points.any { a -> points.any { b -> a.metres(b)>radius(name) } }) {
            conflicts = true; rejected++; continue
        }
        val winner = matching.minByOrNull { known?.metres(it) ?: 0.0 } ?: continue
        val official = group.firstOrNull { it.article } ?: group.first()
        val representative = allNames.firstOrNull { it.inCity(city).placeKey() in forms } ?: localPin?.name ?: name
        val score = when {
            id == linked -> 100
            known != null -> 95
            city.adminStem().placeKey() in desc.placeKey() -> 92
            else -> 84
        }
        options.add(PlaceOption(id,representative,city,"linked",winner.latitude,winner.longitude,
            if (official.article) "Wikipedia" else "Wikidata",official.reference,
            group.role(representative),id,score) to group)
    }
    val selected = options.singleOrNull()
    if (overlapping.isNotEmpty() && selected==null) conflicts = true
    val qualified = selected?.let { (candidate, sources) ->
        sources.any { source -> source.names.any { it!=it.inCity(city) } } &&
            local.candidates.count { it.point.metres(candidate.point)<500 && it.kind in setOf(
                "place_of_worship","attraction","heritage","archaeological_site","memorial","temple","monument") }==1 &&
            local.candidates.count { it.point.metres(candidate.point)<5000 }==1
    }==true
    val conflictingBranches = local.chosen==null && local.candidates.isNotEmpty() && (
        local.issue in setOf(PlaceIssue.BRANCHES,PlaceIssue.CONFLICT) ||
        local.issue==PlaceIssue.MULTIPLE && !qualified && local.candidates.any { it.kind !in streetKinds })
    val place = localPin ?: selected?.first?.takeUnless { conflicts || conflictingBranches }
    // Retain the local coordinate and source identity. A verified P31 for
    // this exact ID can make it unsuitable as a precise transfer endpoint.
    val roles=setOf(PlaceRole.AREA,PlaceRole.STREET,PlaceRole.PEAK)
    val selectedId=selected?.second?.firstOrNull()?.id?.let { redirects[it] ?: it }
    val sameRegion=!conflicts && linked!=null && selectedId==linked &&
        selected?.second?.role(name) in roles && localPin?.role==PlaceRole.SUBJECT
    val issue = when {
        place != null -> if (local.issue==PlaceIssue.REGION || place.role in roles || sameRegion)
            PlaceIssue.REGION else PlaceIssue.READY
        conflictingBranches -> local.issue
        conflicts -> PlaceIssue.CONFLICT
        options.size>1 -> PlaceIssue.MULTIPLE
        otherCity -> PlaceIssue.OTHER_CITY
        rejected>0 -> PlaceIssue.FILTERED
        local.issue in setOf(PlaceIssue.NO_INDEX,PlaceIssue.NOT_CHECKED) -> PlaceIssue.NONE
        else -> local.issue
    }
    val candidates = (localChoices+options.map { it.first }).distinctBy { it.id }
    val group = selected?.second.orEmpty()
    val gallery = if (place==null || conflicts || options.size>1) null else {
        val relatedNames = group.flatMap { it.names }.map { it.inCity(city) }.filter {
            it.usablePlace() && (!it.isRail() || name.isRail()) && !nonSite.containsMatchIn(it)
        }
        val media = site?.commons.orEmpty()
        val files = group.flatMap { it.files } + site?.files.orEmpty() + listOfNotNull(media.takeIf { it.startsWith("File:") }?.removePrefix("File:"))
        val categories = group.flatMap { it.categories } + listOfNotNull(media.takeIf { it.startsWith("Category:") })
        PhotoSubject(selectedId ?: linked ?: place.id,city,name,labels+relatedNames,
            categories.map { it.removePrefix("Category:") }.toSet(),files.distinctBy { it.fileKey() },place.point,
            cityNames=CityAtlas.publicAliases(city),kind=place.kind,
            interior=scope?.takeIf { selectedId==it.entity },
            supplementary=group.flatMap { it.supplementary })
    }
    return SubjectMatch(place,candidates,issue,gallery,rejected+local.rejected,
        conflicts || localPin!=null && options.size>1)
}

/** Choose only language identifiers, never wiki hosts, from the script.
 * Chinese characters alone do not distinguish Japanese from Chinese. */
internal fun sourceLanguage(name:String,zone:String?):String = when {
    name.any { it in '가'..'힣' || it in 'ㄱ'..'ㆎ' } -> "ko"
    name.any { it in 'ぁ'..'ヿ' } -> "ja"
    name.any { it in '一'..'龥' } -> if (zone=="Asia/Tokyo") "ja" else "zh"
    name.any { it in 'ก'..'๛' } -> "th"
    name.any { it in 'Α'..'ω' } -> "el"
    name.any { it in 'א'..'ת' } -> "he"
    name.any { it in 'ა'..'ჰ' } -> "ka"
    name.any { it in 'ក'..'៹' } -> "km"
    name.any { it in 'Ա'..'ֆ' } -> "hy"
    else -> "en"
}

/** A homogeneous run of rejected captures can fill multiple alphabetical
 * pages. One different ordering can find independent photos from the same
 * verified category. It must not become a crawl through unrelated subcats. */
internal class CategoryRun {
    private val captures=mutableMapOf<String,GeoPoint?>()
    var more=false
    fun add(items:List<ImageClaim>) {
        for (item in items) captures.putIfAbsent(item.id,item.location)
    }
    fun oneSeries():Boolean {
        if (!more || captures.size<12) return false
        val most=captures.values.filterNotNull().groupingBy { it }.eachCount().values.maxOrNull() ?: 0
        return most*5>=captures.size*4
    }
}

internal class PlaceSources(
    private val county:CountyProof?=null,
    private val connected:suspend (LocalResolution)->Boolean={ false },
    private val get: suspend (String) -> JsonObject
) {
    val failures = mutableListOf<PlaceIssue>()
    var primaryFailure:PlaceIssue?=null
        private set
    var retryAt = 0L
        private set
    var rejected = 0
        private set
    var considered = 0
        private set
    var largestIssue: PlaceIssue? = null
        private set
    private val seen = mutableSetOf<String>()
    private var articleQueried=false
    private data class Article(val id:String,val host:String,val page:Long,val points:List<GeoPoint>)
    private val articlesById=mutableMapOf<String,Article>()
    private var gazetteer:Site?=null
    private var pendingQualifiedName:PlaceIssue?=null

    private suspend fun query(link: String): JsonObject? = try { get(link) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed(e); null }

    fun failed(e: Exception) {
        val issue = e.placeIssue()
        if (issue==PlaceIssue.WRONG_SUBJECT || issue==PlaceIssue.NO_IMAGE) {
            rejected++
            if (largestIssue==null) largestIssue=issue
            return
        }
        failures.add(issue)
        val next = (e as? SourceFailure)?.until ?: 0L
        // A failed optional article lookup must not mask a busy image
        // search service, revoked permission or a failure to save a picture.
        fun priority(value:PlaceIssue?)=when (value) {
            PlaceIssue.DISABLED,PlaceIssue.STORAGE -> 7
            PlaceIssue.SEARCH_BUSY -> 6
            PlaceIssue.LIMITED -> 5
            PlaceIssue.DOWNLOAD,PlaceIssue.DECODE -> 4
            PlaceIssue.OFFLINE,PlaceIssue.TIMEOUT -> 3
            null -> 0
            else -> 1
        }
        if (priority(issue)>priority(primaryFailure)) {
            primaryFailure=issue
            retryAt=next
        } else if (priority(issue)==priority(primaryFailure)) retryAt=maxOf(retryAt,next)
    }

    private suspend fun articles(city: String, name: String, site: Site?): List<LinkedPlace> {
        articleQueried=true
        val host = when (sourceLanguage(name,CityAtlas.zone(city))) {
            "ko" -> "ko.wikipedia.org"
            "ja" -> "ja.wikipedia.org"
            "zh" -> "zh.wikipedia.org"
            else -> "en.wikipedia.org"
        }
        val english = host=="en.wikipedia.org"
        val titles = linkedSetOf(name,"$name ($city)")
        if (english) titles.add("$name, $city") else {
            titles.add("$name ("+city+"市)")
            if (!name.startsWith(city)) titles.add(city+name)
        }
        val inferred=titles.minus(name).minus(site?.name.orEmpty()).minus(site?.aliases.orEmpty().toSet())
        if (site!=null && publicName(site.name)) titles.add(site.name)
        // Include only aliases published by the local public gazetteer, never
        // free-form hints from notes, model output or the private itinerary.
        site?.aliases?.filter { publicName(it) && it.length<=50 && it.any { c -> c in '一'..'龥' } }
            ?.take(5)?.let(titles::addAll)
        val language=if (english) "zh" else "en"
        val data = query("https://$host/w/api.php?format=json&maxlag=5&action=query&redirects=1&converttitles=1"+
            "&prop=coordinates%7Cpageprops%7Cpageimages%7Cdescription%7Clanglinks&lllang=$language&lllimit=12&piprop=name&pilicense=free&colimit=12&pilimit=12&titles="+titles.joinToString("|").encoded())
        val query = data?.get("query") as? JsonObject
        val rewrites = listOf("normalized","converted","redirects").flatMap { query?.list(it).orEmpty() }
        fun aliasesFor(title: String): Set<String> {
            val aliases = mutableSetOf(title)
            // Recover only exact API-reported redirects. Never let an
            // unqualified page absorb a branch, campus or terminal.
            for (item in rewrites.asReversed()) {
                val from = item.str("from") ?: continue
                val to = item.str("to") ?: continue
                if (to !in aliases || from !in titles && rewrites.none { it.str("to")==from }) continue
                if (!validPublicRedirect(from,to,city)) continue
                aliases.add(from)
            }
            return aliases
        }
        return data?.pages().orEmpty().mapNotNull { page ->
            val properties = page["pageprops"] as? JsonObject ?: return@mapNotNull null
            val id = properties.str("wikibase_item")?.takeIf { it.matches(qid) } ?: return@mapNotNull null
            if ("disambiguation" in properties) return@mapNotNull LinkedPlace(id,emptySet(),emptyList(),"",disambiguation=true)
            val article = page.str("pageid")?.toLongOrNull()?.takeIf { it>0 } ?: return@mapNotNull null
            val label = page.str("title") ?: return@mapNotNull null
            val aliases=aliasesFor(label)
            // Appending a city is a retrieval convenience. A redirect from
            // that synthetic spelling alone must not introduce a namesake
            // administrative district as an alias of the requested venue.
            val origins=aliases.intersect(titles)
            if (explicitArea.containsMatchIn(label) && origins.isNotEmpty() && origins.all { it in inferred })
                return@mapNotNull null
            val points = page.list("coordinates").filter { it.str("globe") in setOf(null,"earth") }
                .mapNotNull { it.point("lat","lon") }
            val translated = page.list("langlinks").mapNotNull { it.str("*")?.takeIf { alias -> alias.length in 2..100 } }
            if (page.str("ns")=="0") articlesById[id]=Article(id,host,article,points)
            LinkedPlace(id,aliases+translated,points,"https://$host/?curid=$article",context=page.str("description").orEmpty(),
                files=listOfNotNull(page.str("pageimage")),article=true,primaryNames=setOf(label))
        }
    }
    /** Article galleries are retrieval hints only. Never promote an embedded
     * file to P18 or treat a local wiki's copyright status as a Commons license. */
    private suspend fun illustrations(subject:PhotoSubject):List<String> {
        val article=articlesById[subject.entity] ?: return emptyList()
        val anchor=subject.publicPoint ?: return emptyList()
        if (article.points.any { it.metres(anchor)>radius(subject.name) }) return emptyList()
        val data=query("https://"+article.host+"/w/api.php?format=json&maxlag=5&action=query"+
            "&prop=pageprops%7Cimages&ppprop=wikibase_item%7Cdisambiguation&imlimit=50&pageids="+article.page)
            ?: return emptyList()
        val page=data.pages().singleOrNull() ?: return emptyList()
        val props=page["pageprops"] as? JsonObject ?: return emptyList()
        if (page.str("ns")!="0" || page.str("pageid")?.toLongOrNull()!=article.page ||
            props.str("wikibase_item")!=article.id || "disambiguation" in props) return emptyList()
        return page.list("images").mapNotNull { row ->
            if (row.str("ns")!="6") return@mapNotNull null
            val file=row.str("title")?.substringAfter(':',"")?.trim() ?: return@mapNotNull null
            if (!realSceneFile(file)) return@mapNotNull null
            val key=file.substringBeforeLast('.').placeKey()
            file.takeIf { subject.words.any { n -> n in key } && file.fileKey() !in seen }
        }
    }

    private suspend fun search(city:String, name: String, accepted: Set<String>): List<String> {
        val lang=sourceLanguage(name,CityAtlas.zone(city))
        val data = query(DATA+"action=wbsearchentities&language=$lang&uselang=$lang&limit=12&search="+name.encoded())
        if (data==null && name.startsWith(city) && name.length>city.length) {
            pendingQualifiedName=failures.lastOrNull()?.takeIf { it.retryableMedia() }
        }
        val extra=accepted.map { it.searchSpelling() }.toSet()
        return data?.list("search").orEmpty().filter { row ->
            val label = (row["match"] as? JsonObject)?.str("text")
            listOfNotNull(row.str("label"),label).any {
                val key=it.inCity(city).placeKey()
                key in accepted || key.searchSpelling() in extra &&
                    city.placeKey() in row.str("description").orEmpty().placeKey()
            }
        }.mapNotNull { row -> row.str("id")?.takeIf { it.matches(qid) } }.distinct()
    }
    private suspend fun records(ids:Collection<String>,language:String):List<LinkedPlace> {
        if (ids.isEmpty()) return emptyList()
        val native=if (language=="zh" || language=="en") "" else "%7C"+language
        val extraSite=if (native.isEmpty()) "" else native+"wiki"
        val link = DATA+"action=wbgetentities&languages=zh%7Czh-hans%7Czh-hant%7Cen"+native+
            "&props=claims%7Clabels%7Caliases%7Cdescriptions%7Csitelinks&sitefilter=commonswiki%7Czhwiki%7Cenwiki"+extraSite+"&ids="
        val data = query(link+ids.sorted().joinToString("%7C"))
        return data?.objects("entities").orEmpty().mapNotNull { entity ->
            val redirected = (entity["redirects"] as? JsonObject)?.str("from")?.takeIf { it in ids }
            val id = entity.str("id")?.takeIf { it.matches(qid) && (it in ids || redirected!=null) } ?: return@mapNotNull null
            val labels = entity.objects("labels").mapNotNull { it.str("value") }
            val aliases = (entity["aliases"] as? JsonObject)?.values.orEmpty().flatMap { row ->
                (row as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().mapNotNull { it.str("value") }
            }
            val points = entity.claims("P625").filterIsInstance<JsonObject>()
                .filter { it.str("globe").orEmpty().endsWith("/Q2") }.mapNotNull { it.point("latitude","longitude") }
            fun itemRefs(key:String)=entity.claims(key).filterIsInstance<JsonObject>().mapNotNullTo(mutableSetOf()) { it.str("id") }
            val (parent,ambiguousParent)=entity.directParent()
            val classes=itemRefs("P31")
            val descriptions = entity.objects("descriptions").mapNotNull { it.str("value") }.joinToString(" ")
            val sites = entity.objects("sitelinks").mapNotNull { it.str("title") }
            val categories = entity.texts("P373")+sites.filter { it.startsWith("Category:") }
            val names = labels+aliases+sites.filterNot { it.startsWith("Category:") }
            LinkedPlace(id,names.filter { it.length in 2..120 }.toSet(),points,"https://www.wikidata.org/wiki/$id",
                descriptions,entity.texts("P18"),categories.toSet(),redirectedFrom=redirected,
                disambiguation=classes.any { it=="Q4167410" || it=="Q13406463" },
                passengerStation=classes.any { it in railwayClasses },classes=classes,countries=itemRefs("P17"),
                primaryNames=(labels+sites.filterNot { it.startsWith("Category:") }).toSet(),
                parent=parent,ambiguousParent=ambiguousParent,supplementary=entity.supplementaryViews(),
                rejectedCoordinate=points.isEmpty() && (entity["claims"] as? JsonObject)?.containsKey("P625")==true,
                publication=entity.claims("P1433").isNotEmpty() && (entity.claims("P356").isNotEmpty() ||
                    entity.claims("P1476").isNotEmpty() && entity.claims("P577").isNotEmpty()))
        }
    }

    suspend fun locate(
        city: String, name: String, center: GeoPoint?, known: GeoPoint?, local: LocalResolution, landmark: Landmark?
    ): SubjectMatch {
        val site = local.chosen
        gazetteer=site
        articlesById.clear()
        articleQueried=false
        pendingQualifiedName=null
        val language=sourceLanguage(name,CityAtlas.zone(city))
        suspend fun entities(ids:Collection<String>)=records(ids,language)
        val link = (landmark?.source ?: site?.entity)?.takeIf { it.matches(qid) }
        if (link!=null && site!=null && site.entity==link && site.files.isNotEmpty()) {
            // Offline Wikidata identifiers, names and P18 labels still require
            // per-file verification of current Commons license and identity.
            val seed = LinkedPlace(link,(listOf(site.name)+site.aliases).toSet(),listOf(site.point),
                "https://www.wikidata.org/wiki/"+link,files=site.files,
                categories=setOfNotNull(site.commons.takeIf { it.startsWith("Category:") }))
            return chooseSubject(city,name,center,known,local,landmark,listOf(seed))
        }
        // A subject already linked by OSM or the licensed local catalogue
        // can use that identifier first. Defer a second host until necessary.
        val linked=if (link==null) emptyList() else entities(setOf(link))
        fun disallowsLink(records:List<LinkedPlace>)=records.any { row ->
            (row.id==link || link!=null && row.redirectedFrom==link) && row.nonPlace()
        }
        suspend fun verifiedReplacement(records:List<LinkedPlace>):SubjectMatch? {
            val other=local.alternative ?: return null
            if (landmark!=null || site==null || !site.alternativeIdentity(other) ||
                records.none { it.id==link && it.disambiguation }) return null
            val replacement=site.copy(entity=other.entity,commons=other.commons,
                files=other.files,aliases=(site.aliases+other.aliases).distinct())
            gazetteer=replacement
            val proof=records+entities(setOf(other.entity))
            return chooseSubject(city,name,center,known,local.copy(chosen=replacement,alternative=null),null,proof)
        }
        verifiedReplacement(linked)?.let { return it }
        if (linked.isNotEmpty()) {
            val direct=chooseSubject(city,name,center,known,local,landmark,linked)
            if (!direct.conflicts && direct.gallery?.files?.isNotEmpty()==true) return direct
        }
        val pages = articles(city,name,site)
        verifiedReplacement(linked+pages)?.let { return it }
        val invalidLink=disallowsLink(linked+pages)
        val usablePages=pages.filterNot { it.nonPlace() || invalidLink && it.id==link }
        val ids = usablePages.filterNot { it.id==link }.map { it.id }.toMutableSet()
        val alternatives = (listOfNotNull(name,site?.name)+site?.aliases.orEmpty()).flatMap { it.subjectKeys(city) }.toSet()
        val anchor = known ?: landmark?.point ?: site?.point
        val needsMore = (link==null || invalidLink) && usablePages.none { page -> page.points.any {
            plausibleSite(city,name,center,anchor,it,page.names.joinToString(" "))
        } }
        // A known local candidate and a page with its exact or city-qualified
        // name often need just one entity check. Never let a broad namesake
        // search displace an already verified and separately cached record.
        val priority=if (!needsMore || link!=null || site==null || local.candidates.size!=1 ||
            local.issue !in setOf(PlaceIssue.READY,PlaceIssue.REGION)) null else {
            val label=name.placeKey()
            val prefix=city.removeSuffix("市").placeKey()
            val specific=usablePages.filter { row -> row.primaryNames.any { title ->
                title.inCity(city)!=title && title.inCity(city).placeKey()==label ||
                    !label.startsWith(prefix) && title.placeKey()==prefix+label
            } }
            val strongest=specific.ifEmpty {
                usablePages.filter { row -> row.primaryNames.any { it.placeKey()==label } }
            }
            strongest.map { it.id }.distinct().singleOrNull()
        }
        val first=if (priority==null) emptyList() else entities(listOf(priority))
        if (priority!=null && first.isNotEmpty()) {
            val result=chooseSubject(city,name,center,known,local,landmark,first+pages,county)
            if (!result.conflicts && result.gallery?.entity==priority && result.selected?.id==site?.id) return result
        }
        // A short unqualified CJK query often fills the entire result set
        // with namesakes elsewhere. Try the known city first, then the bare
        // name only if necessary. This changes retrieval order, not acceptance.
        val qualifiedFirst=site==null && usablePages.none { page ->
            page.names.any { it.placeKey()==(city+name).placeKey() }
        } && name.length in 2..3 &&
            !name.startsWith(city) && name.all { it in '一'..'龥' } &&
            city.all { it in '一'..'龥' } && !city.endsWith("县") && !city.endsWith("区")
        if (needsMore) {
            ids.addAll(search(city,if (qualifiedFirst) city+name else name,alternatives))
            val compact = name.removePrefix(city)
            if (ids.isEmpty() && compact!=name && compact.usablePlace() && publicName(compact)) ids.addAll(search(city,compact,alternatives))
        }
        ids.remove(link)
        val info = first+entities(ids.filterNot { it==priority })
        val oneStreet=link==null && site?.kind in streetKinds && local.candidates.size>1 &&
            info.any { it.points.isEmpty() && it.parent!=null && it.classes.any { k -> k in namedRoads } } &&
            connected(local)
        fun assess(rows:List<LinkedPlace>):SubjectMatch {
            val result=chooseSubject(city,name,center,known,local,landmark,rows,county,oneStreet)
            val pending=pendingQualifiedName ?: return result
            // An out-of-town namesake does not close a search whose
            // city-qualified request was paused. Keep every rejected result
            // rejected and allow one normal backoff cycle for that request.
            return if (result.location==PlaceIssue.OTHER_CITY && !result.conflicts && result.selected==null)
                result.copy(location=pending) else result
        }
        val result=assess(linked+info+pages)
        if (!needsMore || result.conflicts || result.location in setOf(PlaceIssue.MULTIPLE,PlaceIssue.BRANCHES) ||
            result.gallery?.entity?.matches(qid)==true || name.startsWith(city) || !name.any { it in '一'..'龥' }) return result
        val other=search(city,if (qualifiedFirst) name else city+name,alternatives).filterNot { it in ids }
        if (other.isEmpty() && pendingQualifiedName==null) return result
        return assess(linked+info+pages+entities(other))
    }

    private suspend fun depictions(images:List<ImageClaim>):Map<String,Set<String>>? {
        val ids=images.map { it.id }.distinct().sorted().joinToString("%7C")
        val claims=query(COMMONS+"action=wbgetentities&props=claims&ids="+ids) ?: return null
        return claims.objects("entities").associate { entity ->
            entity.str("id").orEmpty() to entity.claims("P180").filterIsInstance<JsonObject>().mapNotNull { it.str("id") }.toSet()
        }
    }

    /** A successful refresh can remove a deleted, replaced or newly restricted
     * picture. An unavailable server does not erase the last verified file,
     * change its timestamp, or silently renew its license. */
    suspend fun recheck(subject:PhotoSubject,existing:List<OpenPhoto>,now:Long):List<OpenPhoto> {
        val stale=existing.filter { it.needsReview(now) }
        if (stale.isEmpty()) return existing
        val checked=existing.associateBy { it.image }.toMutableMap()
        for (batch in stale.chunked(10)) {
            val titles=batch.joinToString("|") { "File:"+it.file }.encoded()
            val response=query(COMMONS+"action=query&"+METADATA+"&titles="+titles) ?: continue
            val pages=response.pages().associateBy { it.str("title").orEmpty().fileKey() }
            val claims=pages.mapValues { runCatching { imageClaim(it.value) }.getOrNull() }
            val structured=batch.filter { it.proof=="描绘对象" }.mapNotNull { claims[it.file.fileKey()] }
            val depicts=if (structured.isEmpty()) emptyMap() else depictions(structured)
            for (old in batch) {
                val page=pages[old.file.fileKey()] ?: continue
                if ("missing" in page || "invalid" in page) {
                    checked.remove(old.image)
                    continue
                }
                val raw=claims[old.file.fileKey()]
                if (raw==null || raw.terms==null || old.sourceId!=raw.id || old.sourceHash.isBlank() ||
                    old.sourceHash!=raw.sha1) {
                    checked.remove(old.image)
                    continue
                }
                if (old.proof=="描绘对象" && depicts==null) continue
                val claim=raw.copy(depicts=depicts?.get(raw.id).orEmpty())
                val vote=claim.check(subject)
                if (vote.error!=null) {
                    checked.remove(old.image)
                    continue
                }
                checked[old.image]=old.copy(page=raw.page,artist=raw.terms.by,license=raw.terms.label,terms=raw.terms.terms,
                    checked=now,original=raw.original,confidence=vote.score.coerceAtMost(100),proof=vote.reason,
                    preview=raw.preview,shotYear=raw.year,attribution=raw.terms.attribution,displayScore=vote.score+old.lightAdjustment)
            }
        }
        return existing.mapNotNull { checked[it.image] }.sortedByDescending { it.displayScore / 4 }
    }

    /** Follow API pagination tokens only while results add evidence and more
     * pictures are needed. No unrestricted walk of a whole Commons category. */
    private suspend fun readPages(
        link: String, token: String?, subject: PhotoSubject, saved: () -> Int,
        want: Int, save: suspend (ImageClaim, ImageVote) -> Unit, series:CategoryRun?=null
    ) {
        var cursor = ""
        var sparsePages = 0
        val structured = "haswbstatement" in link
        val cursors = mutableSetOf<String>()
        val previous=mutableSetOf<String>()
        while (cursors.add(cursor) && saved()<want) {
            val before = saved()
            val response = query(link+cursor) ?: return
            val all = response.pages().mapNotNull { page -> runCatching { imageClaim(page) }.getOrNull() }
            val batch=all.filter { previous.add(it.id) }
            if (batch.isEmpty()) return
            series?.add(batch)
            val items = batch.filter { seen.add(it.file.fileKey()) }
            considered += items.size
            var ranked = items.map { it to it.check(subject) }
            val ambiguous = ranked.filter { (img,vote) ->
                vote.reason=="主体证据不足" && subject.entity.matches(qid) && (
                    structured || subject.files.any { it.fileKey()==img.file.fileKey() } ||
                        subject.categoryWords.any { n -> img.categories.any { it.placeKey()==n } })
            }.map { it.first }
            if (ambiguous.isNotEmpty() && ranked.count { it.second.score>0 }<want-before) {
                val depicts = depictions(ambiguous).orEmpty()
                ranked = ranked.map { (img,vote) ->
                    val data = depicts[img.id].orEmpty()
                    if (data.isEmpty()) img to vote else img.copy(depicts=data).let { it to it.check(subject) }
                }
            }
            for ((img,vote) in ranked.sortedByDescending { it.second.score }) {
                currentCoroutineContext().ensureActive()
                if (vote.error!=null) {
                    rejected++
                    if (largestIssue==null || vote.error==PlaceIssue.NO_LICENSE) largestIssue = vote.error
                    if (vote.reason=="主体证据不足" && !structured) seen.remove(img.file.fileKey())
                } else if (saved()<want) save(img,vote)
            }
            if (token==null || saved()>=want) return
            // A page of previously seen files is still progress on an
            // incremental gallery. Stop after repeated irrelevant pages.
            sparsePages = if (saved()>before || items.isEmpty()) 0 else sparsePages+1
            val continuation = response["continue"] as? JsonObject ?: return
            val next = continuation.str(token)?.takeIf { it.length in 1..600 } ?: return
            if (sparsePages>=2) {
                series?.more=true
                return
            }
            cursor = "&continue="+continuation.str("continue").orEmpty().encoded()+"&"+token+"="+next.encoded()
        }
    }

    suspend fun photos(
        subject: PhotoSubject, existing: Set<String>, wanted: Int,
        saved: () -> Int, save: suspend (ImageClaim, ImageVote) -> Unit
    ) {
        seen.addAll(existing.map { it.fileKey() })
        val base = COMMONS+"action=query&"+METADATA
        // CirrusSearch must stay within file namespace and photographic media.
        // Otherwise maps, gazetteer scans and PDFs can fill an entire page.
        fun bitmap(text:String) = (text+" filetype:bitmap").encoded()
        suspend fun scan(link: String, token: String? = null) = readPages(base+link,token,subject,saved,wanted,save)
        suspend fun files(files: List<String>) {
            val valid = files.distinctBy { it.fileKey() }.filter { it.fileKey() !in seen && realSceneFile(it) }
            for (batch in valid.chunked(10)) {
                if (saved()>=wanted) break
                scan("&titles="+batch.joinToString("|") { "File:$it" }.encoded())
            }
        }
        files(subject.files)
        // Use categories linked to this subject before optional encyclopedia
        // expansion. They remain available during a search service cooldown.
        for (category in subject.categories) {
            if (saved()>=wanted) return
            if (category.length !in 2..180 || '|' in category || category.any(Char::isISOControl)) continue
            val title=("Category:"+category).encoded()
            val series=if (subject.entity.matches(qid)) CategoryRun() else null
            val before=saved()
            readPages(base+"&generator=categorymembers&gcmtype=file&gcmlimit=10&gcmtitle="+title,
                "gcmcontinue",subject,saved,wanted,save,series)
            // In timestamp order MediaWiki ignores cmtype. Namespace 6
            // restricts this single alternate page to files only.
            if (saved()==before && series?.oneSeries()==true)
                scan("&generator=categorymembers&gcmnamespace=6&gcmsort=timestamp&gcmdir=desc&gcmlimit=10&gcmtitle="+title)
        }
        if (saved()>=wanted) return
        if (subject.entity.matches(qid) && subject.publicPoint!=null && subject.supplementary.isNotEmpty()) {
            // These titles can use the same imageinfo batch even while
            // full-text search is busy. They never count as direct evidence.
            val main=subject.files.mapTo(hashSetOf()) { it.fileKey() }
            files(subject.supplementary.filterNot { it.fileKey() in main })
            if (saved()>=wanted) return
        }
        if (!articleQueried && saved()<wanted && subject.entity.matches(qid) && subject.publicPoint!=null) {
            val pages=articles(subject.city,subject.name,gazetteer)
            val matched=pages.filter { page ->
                !page.disambiguation && page.id==subject.entity &&
                    page.points.all { it.metres(subject.publicPoint)<=radius(subject.name) }
            }
            val more=matched.flatMap { it.files }.filterNot { it.fileKey() in seen }
            if (more.isNotEmpty()) {
                val joined=subject.copy(files=subject.files+more,labels=subject.labels+matched.flatMap { it.names })
                val valid=more.distinctBy { it.fileKey() }.filter(::realSceneFile)
                for (batch in valid.chunked(10)) {
                    if (saved()>=wanted) return
                    val titles=batch.joinToString("|") { "File:$it" }.encoded()
                    readPages(base+"&titles="+titles,null,joined,saved,wanted,save)
                }
            }
        }
        if (saved()>=wanted) return
        if (subject.entity.matches(qid)) {
            // An exact article can still expose verifiable media when the
            // full-text service is unavailable. Use only the primary page.
            if (primaryFailure !in setOf(PlaceIssue.LIMITED,PlaceIssue.DISABLED,PlaceIssue.OFFLINE)) {
                files(illustrations(subject))
                if (saved()>=wanted) return
            }
            val statement=bitmap("haswbstatement:P180="+subject.entity)
            scan("&generator=search&gsrnamespace=6&gsrlimit=10&gsrsearch="+statement,"gsroffset")
            if (saved()>=wanted) return
        }
        val query = if (subject.name.startsWith(subject.city)) subject.name else subject.city+" "+subject.name
        scan("&generator=search&gsrnamespace=6&gsrlimit=10&gsrsearch="+bitmap(query),"gsroffset")
        if (saved()>=wanted) return
        val alias = subject.labels.filter { it!=subject.name && it.length in 6..55 && publicName(it) }
            .filter { it.contains(' ') && it.any { c -> c in 'A'..'Z' } }
            .maxByOrNull { it.length }
        if (alias!=null && alias.placeKey()!=query.placeKey()) {
            scan("&generator=search&gsrnamespace=6&gsrlimit=10&gsrsearch="+bitmap("\""+alias+"\""),"gsroffset")
            if (saved()>=wanted) return
        }
        // Coordinates can only originate from a public article, gazetteer or OSM object.
        // The optional user pin is used exclusively in local distance comparisons.
        val point = subject.publicPoint
        if (point!=null) {
            val xy = String.format(Locale.ROOT,"%.5f|%.5f",point.latitude,point.longitude)
            scan("&generator=geosearch&ggsnamespace=6&ggslimit=10&ggsradius=450&ggscoord="+xy.encoded(),"ggscontinue")
        }
        if (saved()>=wanted) return
        // Openverse is discovery only. Every result goes back through Commons
        // imageinfo and the same per-file, primary-source license checks.
        val found = query("https://api.openverse.org/v1/images/?source=wikimedia&page_size=10&q="+query.encoded())
        val names = found?.list("results").orEmpty().mapNotNull(::openverseFile)
        files(names)
    }
}
