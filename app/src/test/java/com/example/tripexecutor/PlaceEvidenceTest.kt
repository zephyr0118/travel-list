package com.example.tripexecutor

import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.net.URI
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant

class PlaceEvidenceTest {
    private val center=GeoPoint(24.91,118.59)
    private fun site(label:String,kind:String,id:String="n12",point:GeoPoint=center,
                     q:String="",aliases:List<String> = emptyList()) = Site(label,point,id,1,kind,"市辖区",q,"",aliases)
    private val stop=ItemEntity("stop","trip",poolState=PoolState.TRIP_POOL,type=ItemType.SIGHTSEEING,
        title="市立美术馆",sortOrder=0,createdAt="",updatedAt="")
    private val absent=LocalResolution(null,emptyList(),PlaceIssue.NONE)
    private val credit=Usage("CC BY 4.0","https://creativecommons.org/licenses/by/4.0/","Author")
    private fun claim(file:String,description:String="",categories:Set<String> = emptySet()) =
        ImageClaim(file,"M14",1600,1000,"","","","",description,categories,credit)
    private fun example(file:String) = OpenPhoto(file,"Q1",file,"https://commons.wikimedia.org/wiki/File:"+file,
        "Author","CC0","https://creativecommons.org/publicdomain/zero/1.0/",640,480,0)

    @Test fun anInteriorCellNeverIdentifiesTheSubjectOrChangesPlacement() {
        // A single proven cell. Its neighbours can be exclusions or holes.
        val bits=ByteArray(512)
        bits[32*8+4]=1
        val scope=SiteInterior("Q123",1180000000,240000000,1190000000,250000000,bits)
        val inside=GeoPoint(24.505,118.505)
        assertTrue(scope.contains(inside))
        assertFalse(scope.contains(GeoPoint(24.499999,118.505)))
        assertFalse(scope.contains(GeoPoint(24.505,118.499999)))
        assertFalse(scope.contains(GeoPoint(24.505,119.0)))
        assertFalse(scope.contains(GeoPoint(25.0,118.505)))
        val subject=PhotoSubject("Q123","云城","星海山",emptySet(),files=listOf("星海山主峰.jpg"),
            publicPoint=center,interior=scope)
        val found=claim("星海山主峰.jpg").copy(location=inside)
        assertNull(found.check(subject).error)
        assertNotNull(found.check(subject.copy(entity="Q124")).error)
        assertNotNull(found.check(subject.copy(files=emptyList())).error)
        assertNotNull(found.check(subject.copy(interior=null)).error)
        assertNotNull(found.copy(file="云城郊区.jpg",depicts=setOf("Q123")).check(subject).error)
        assertNotNull(found.copy(location=GeoPoint(24.499,118.505)).check(subject).error)
        assertEquals(center,subject.publicPoint)
    }

    @Test fun publicationAndArtworkTitlesNeverBecomePlaceOrPhotoEvidence() {
        val title="白石陶瓷博物馆"
        val page=LinkedPlace("Q4",setOf(title),listOf(center),"https://zh.wikipedia.org/?curid=4",
            files=listOf("Paper.jpg"),article=true)
        val noLocation=page.copy(points=emptyList(),article=false)
        val venue=site(title,"museum",q="Q4",aliases=listOf("Journal")).copy(
            commons="Category:Journal",files=listOf("Paper.jpg"))
        fun match(local:LocalResolution,source:LinkedPlace)=
            chooseSubject("白石",title,center,null,local,null,listOf(page,source))
        for (record in listOf("Q13442814","Q3305213","Q7725634","Q93184","Q11424","Q5","Q13358528")
            .map { noLocation.copy(classes=setOf(it)) }+noLocation.copy(publication=true)) {
            assertNull(match(absent,record).selected)
            val found=match(resolveLocal("白石",title,listOf(venue)),record)
            assertEquals("n12",found.selected?.id)
            assertEquals("",found.selected?.entity)
            assertTrue(found.candidates.all { it.id=="n12" && it.entity.isEmpty() })
            val subject=requireNotNull(found.gallery)
            assertEquals("n12",subject.entity)
            assertTrue(subject.files.isEmpty() && subject.categories.isEmpty())
            assertFalse("Journal" in subject.labels)
        }
        val redirected=noLocation.copy(id="Q9",redirectedFrom="Q4",publication=true)
        assertNull(match(absent,redirected).selected)
        assertEquals("Q4",match(absent,noLocation.copy(classes=setOf("Q33506"))).selected?.id)
    }

    @Test fun publicationIdentifiersBlockAnUnclassifiedJournalEvenWhenCoordinatesLeakIn() = runBlocking {
        val title="白石陶瓷博物馆"
        val data=Json.parseToJsonElement("""{"entities":{"Q801":{"id":"Q801","labels":{"zh":{"value":"白石陶瓷博物馆"}},
            "claims":{"P1433":[{"mainsnak":{"datavalue":{"value":{"id":"Q2"}}}}],
                "P356":[{"mainsnak":{"datavalue":{"value":"journal/issue"}}}],
                "P625":[{"mainsnak":{"datavalue":{"value":{"latitude":24.91,"longitude":118.59,"globe":"https://www.wikidata.org/entity/Q2"}}}}]}}}}""").jsonObject
        val local=resolveLocal("白石",title,listOf(site(title,"museum",q="Q801")))
        val found=PlaceSources { if ("wbgetentities" in it) data else JsonObject(emptyMap()) }
            .locate("白石",title,center,null,local,null)
        assertEquals("n12",found.gallery?.entity)
        assertFalse(found.candidates.any { it.id=="Q801" || it.entity=="Q801" })
    }

    @Test fun aPlatformOrNoticeBoardAloneIsNotTheStationOrTemple() {
        val rail=PhotoSubject("Q11","白石","白石站",setOf("Baishi Station"),kind="station")
        for (title in listOf("白石站一站台.JPG","白石站2号站台.jpg","Platform 1 of Baishi Station.jpg")) {
            assertEquals(title,PlaceIssue.WRONG_SUBJECT,claim(title).check(rail.copy(files=listOf(title))).error)
        }
        val gate="白石站站前广场.jpg"
        assertNull(claim(gate).check(rail.copy(files=listOf(gate))).error)
        val sign="云山寺概况 - panoramio.jpg"
        val temple=PhotoSubject("Q12","白石","云山寺",emptySet(),files=listOf(sign))
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim(sign).check(temple).error)
    }

    @Test fun reviewedOsmPhotosCannotResolveConflictsOrAssignGeography() {
        val hall=site("江湾博物馆","museum","w780")
        val exact=LocalResolution(hall,listOf(hall),PlaceIssue.READY,scores=mapOf(hall.id to 100))
        assertEquals(hall.id,exact.verifiedCoverId())
        assertEquals(hall.id,exact.copy(issue=PlaceIssue.REGION).verifiedCoverId())
        assertEquals("Q4",exact.copy(chosen=hall.copy(entity="Q4")).verifiedCoverId())
        assertNull(exact.copy(issue=PlaceIssue.MULTIPLE).verifiedCoverId())
        assertNull(exact.copy(chosen=null).verifiedCoverId())
        assertNull(exact.copy(chosen=hall.copy(entity="invalid")).verifiedCoverId())
        assertNull(exact.copy(alternative=hall.copy(id="w781")).verifiedCoverId())
        assertNull(exact.copy(candidates=listOf(hall,hall.copy(id="w781"))).verifiedCoverId())
        assertNull(exact.copy(scores=emptyMap()).verifiedCoverId())
        assertNull(exact.copy(scores=mapOf(hall.id to 94)).verifiedCoverId())
        assertNull(exact.copy(candidates=listOf(hall.copy(area="其他区"))).verifiedCoverId())
        assertNull(exact.copy(candidates=listOf(hall.copy(point=GeoPoint(27.2,114.7)))).verifiedCoverId())
        for (changed in listOf(hall.copy(area=""),hall.copy(kind="subway_entrance"),hall.copy(parentId="n1"),
            hall.copy(id="Q4"),hall.copy(id="g7"),hall.copy(kind="restaurant"))) {
            assertNull(exact.copy(chosen=changed,candidates=listOf(changed),scores=mapOf(changed.id to 100)).verifiedCoverId())
        }
        assertEquals("",hall.entity)
        assertEquals(center,hall.point)
    }

    @Test fun anAdministrativeStatementNeverSuppliesTheMissingWikidataCoordinate() {
        fun area(id:Int,name:String,town:String,level:Int=6)=PlaceArea(
            "r"+id,level,name,town,"白石省",center,24.0,118.0,25.0,119.0,"n"+id)
        val regions=listOf(area(1,"云城市","云城市",5),area(2,"中山区","云城市"),
            area(3,"西山区","云城市"),area(4,"青州市","青州市",5),area(5,"中山区","青州市"))
        val ids=regions.indices.map { val n=it+1; "r$n\tn$n\tQ$n" }
        val names=AdministrativeNames(regions)
        val authorities=AdministrativeAuthorities(names,regions,ids.asSequence())
        val hall=site("北山博物馆","museum","w9").copy(area="中山区")
        assertTrue(authorities.agrees("云城",hall,"Q1"))
        assertTrue(authorities.agrees("云城市",hall,"Q2"))
        assertTrue(authorities.agrees("云城市中山区",hall,"Q2"))
        assertFalse(authorities.agrees("云城市中山区",hall,"Q1"))
        assertFalse(authorities.agrees("中山区",hall,"Q2"))
        assertFalse(authorities.agrees("云城县",hall,"Q1"))
        assertFalse(authorities.agrees("云城",hall,"Q5"))
        assertFalse(authorities.agrees("云城",hall,"Q3"))
        assertFalse(authorities.agrees("云城",hall.copy(point=GeoPoint(25.1,118.5)),"Q1"))
        assertFalse(authorities.agrees("云城",hall.copy(area=""),"Q1"))
        assertTrue(runCatching {
            AdministrativeAuthorities(names,regions,sequenceOf("r1\tn2\tQ1"))
        }.isFailure)
        assertTrue(runCatching {
            AdministrativeAuthorities(names,regions,sequenceOf("r1\tn1\tQ1","r2\tn2\tQ1"))
        }.isFailure)
        val evidence=LinkedPlace("Q9",setOf(hall.name),emptyList(),"https://www.wikidata.org/wiki/Q9",
            context="云城市博物馆",categories=setOf("North Hill Museum"),classes=setOf("Q33506"),
            countries=setOf("Q148"),parent="Q2")
        val local=resolveLocal("云城",hall.name,listOf(hall))
        fun match(row:LinkedPlace,facts:LocalResolution=local)=chooseSubject(
            "云城",hall.name,center,null,facts,null,listOf(row),agrees=authorities::agrees)
        val confirmed=match(evidence)
        assertEquals("Q9",confirmed.gallery?.entity)
        assertEquals(setOf("North Hill Museum"),confirmed.gallery?.categories)
        assertEquals(hall.id,confirmed.selected?.id)
        assertEquals("",confirmed.selected?.entity)
        assertEquals(listOf(hall.id),confirmed.candidates.map { it.id })
        assertEquals(center,confirmed.selected?.point)
        for (row in listOf(evidence.copy(parent=null),evidence.copy(parent="Q5"),evidence.copy(parent="Q99"),
            evidence.copy(ambiguousParent=true),evidence.copy(rejectedCoordinate=true),
            evidence.copy(countries=setOf("Q148","Q17")),evidence.copy(classes=setOf("Q34442")),
            evidence.copy(primaryNames=setOf("北山博物馆东馆")),evidence.copy(passengerStation=true))) {
            assertEquals(row.toString(),hall.id,match(row).gallery?.entity)
            assertTrue(match(row).gallery?.categories.isNullOrEmpty())
        }
        assertNull(match(evidence,absent).selected)
        assertEquals(hall.id,match(evidence,local.copy(candidates=listOf(hall,hall.copy(id="w10")))).gallery?.entity)
        val explicit=hall.copy(entity="Q9")
        val linked=match(evidence.copy(parent=null),resolveLocal("云城",hall.name,listOf(explicit)))
        assertEquals("Q9",linked.gallery?.entity)
        assertEquals(listOf(hall.id),linked.candidates.map { it.id })
    }

    @Test fun p131MustBeSingleDirectAndCurrent() {
        fun raw(rows:String)=Json.parseToJsonElement("""{"claims":{"P131":[$rows]}}""").jsonObject.directParent()
        val fact="""{"mainsnak":{"datavalue":{"value":{"id":"Q11"}}},"rank":"normal"}"""
        assertEquals("Q11" to false,raw(fact))
        assertEquals(null to false,raw(""))
        assertEquals(null to true,raw(fact+","+fact.replace("Q11","Q12")))
        assertEquals(null to true,raw(fact.replace("normal","deprecated")))
        assertEquals(null to true,raw(fact.replace("Q11","Q0")))
        for (key in listOf("P580","P582","P585")) {
            assertEquals(null to true,raw(fact.dropLast(1)+""","qualifiers":{"$key":[{}]}}"""))
        }
    }

    @Test fun splitRoadsNeedPhysicalConnectivityBeforeSharingInformation() {
        val a=site("白石街","street","w11")
        val b=a.copy(id="w12")
        val c=a.copy(id="w13")
        val local=LocalResolution(a,listOf(a,b,c),PlaceIssue.REGION)
        fun run(way:Long,vararg ids:Long)=StreetRun(way,0,ids.map { StreetNode(it,center) })
        val joined=listOf(run(13,5,6),run(11,1,2,3),run(12,2,4,5))
        assertTrue(local.sameStreet(joined))
        assertFalse(local.sameStreet(joined.drop(1)))
        assertFalse(local.sameStreet(joined.drop(1)+run(13,7,8)))
        assertFalse(local.sameStreet(joined+run(13,8,9)))
        assertFalse(local.copy(candidates=listOf(a,b,c.copy(area="其他区"))).sameStreet(joined))
        assertFalse(local.copy(candidates=listOf(a,b,c.copy(name="其他街"))).sameStreet(joined))
        val data=LinkedPlace("Q4",setOf(a.name),emptyList(),"https://www.wikidata.org/wiki/Q4",
            parent="Q1",countries=setOf("Q148"),classes=setOf("Q34442"))
        fun resolve(connected:Boolean)=chooseSubject("云城",a.name,center,null,local,null,listOf(data),
            oneStreet=connected,agrees={ _,_,parent -> parent=="Q1" })
        assertEquals(a.id,resolve(false).gallery?.entity)
        val subject=resolve(local.sameStreet(joined))
        assertEquals("Q4",subject.gallery?.entity)
        assertEquals(PlaceIssue.REGION,subject.location)
        assertEquals(listOf(a.id,b.id,c.id),subject.candidates.map { it.id })
    }

    @Test fun aRailwayOrMetroAliasCannotResolveTheParkItServes() {
        val ref="https://www.wikidata.org/wiki/Q1234"
        val row=LinkedPlace("Q1234",setOf("翠湖公园","翠湖公园站"),listOf(center),ref,"云城市地铁站")
        fun matches(name:String,place:LinkedPlace)=chooseSubject("云城",name,center,null,absent,null,listOf(place))
        assertNull(matches("翠湖公园",row).selected)
        assertNull(matches("翠湖公园",row.copy(context="",passengerStation=true)).gallery)
        assertNotNull(matches("翠湖公园站",row).selected)
        assertNotNull(matches("翠湖公园",row.copy(context="云城市公园")).selected)
    }

    @Test fun captionsOfAnInstitutionAloneCannotQualifyOtherObjects() {
        val hall=PhotoSubject("Q93","City","City Museum",emptySet(),setOf("City Museum"),kind="museum")
        fun candidate(file:String,subject:PhotoSubject=hall,category:String="City Museum")=
            claim(file,"A photo of "+subject.name,setOf("City Museum",category)).check(subject)
        assertNotNull(candidate("Ceremonial Bowl.jpg").error)
        assertNotNull(candidate("Display room 4.jpg").error)
        assertNull(candidate("City Museum entrance.jpg").error)
        assertNotNull(candidate("City Museum.jpg",category="Kung fu practitioners").error)
        val station=hall.copy(name="城北站",kind="station")
        assertNotNull(candidate("城北站之站台上的出站口.jpg",station).error)
        assertNotNull(candidate("Ground Transportation Center of City North Station.jpg",station).error)
        assertNull(candidate("城北站正面.jpg",station).error)
        val school=hall.copy(name="The University",kind="university")
        assertNotNull(candidate("Swimming Pool.jpg",school).error)
        assertNotNull(candidate("Statue of the founder.jpg",school).error)
        assertNull(candidate("University main entrance.jpg",school).error)
    }

    @Test fun scenicAreaAbbreviationNeedsCategoryAndIndependentCorroboration() {
        val site=PhotoSubject("Q90","云城","白云峰",setOf("Baiyunfeng Scenic Area"),
            categories=setOf("Mount Baiyun"),publicPoint=center,kind="peak")
        val photo=claim("202401-Baiyunfeng.jpg",categories=setOf("Mount Baiyun")).copy(location=center)
        assertNull(photo.check(site).error)
        assertNotNull(photo.copy(location=null).check(site).error)
        assertNotNull(photo.copy(categories=emptySet()).check(site).error)
        assertNotNull(photo.copy(file="202401-Baiyunfengbei.jpg").check(site).error)
        assertNotNull(photo.copy(location=GeoPoint(40.0,116.2)).check(site).error)
        assertNotNull(photo.check(site.copy(entity="n123")).error)
    }

    @Test fun aVenueIsNotAnEndorsementOfItsTenantsVehiclesOrPortraits() {
        val subject=PhotoSubject("Q33","云城","山城大学",emptySet(),setOf("山城大学"))
        fun votes(description:String="",category:String="")=
            claim("山城大学.jpg",description,setOf("山城大学",category)).check(subject)
        assertNotNull(votes("First Affiliated Hospital of the University").error)
        assertNotNull(votes("穿著漢服於景區外拍").error)
        assertNotNull(votes(category="Paintings of the Song Dynasty").error)
        assertNotNull(votes(category="Autonomous robots").error)
        assertNull(votes("校园建筑全景").error)
        val station=PhotoSubject("Q3","云城","云城站",emptySet(),setOf("云城站"),kind="station")
        fun atRail(file:String)=claim(file,categories=setOf("云城站")).check(station)
        assertNotNull(atRail("Bus Station of 云城站.jpg").error)
        assertNotNull(atRail("Train at Platform 4 of 云城站.jpg").error)
        assertNull(atRail("云城站站房.jpg").error)
    }

    @Test fun anAuditedMismatchDoesNotCensorTheActualSubjectOrAReplacedFile() {
        val original="1".repeat(40)
        val thumbnail="2".repeat(64)
        val person="3".repeat(40)
        val photo="4".repeat(64)
        val review=PhotoReview.parse(sequenceOf("header","Q71\tM11\t$original\t$thumbnail\tOFFSITE\t2026-01-02",
            "*\tM19\t$person\t$photo\tPORTRAIT\t2026-01-02"))
        assertTrue(review.excludes("Q71",original))
        assertTrue(review.excludes("Q71","",thumbnail))
        assertFalse(review.excludes("Q72",original,thumbnail))
        assertFalse(review.excludes("Q71","a".repeat(40),"b".repeat(64)))
        assertTrue(review.excludes("Q71",person))
        assertTrue(review.excludes("Q72","",photo))
        assertFalse(review.excludes("Q73",""))
        assertThrows(IllegalArgumentException::class.java) {
            PhotoReview.parse(sequenceOf("header","*\tM20\t$original\t$thumbnail\tOFFSITE\t2026-01-02"))
        }
    }

    @Test fun riversAndNationalParksAreGeographicSubjectsNotGates() {
        fun resolve(label:String,kind:String):SubjectMatch {
            val data=LinkedPlace("Q9",setOf(label),listOf(center),"https://www.wikidata.org/wiki/Q9",
                classes=setOf(kind))
            return chooseSubject("白石",label,center,null,absent,null,listOf(data))
        }
        for ((label,q) in mapOf("白石国家公园" to "Q46169","岳溪" to "Q355304","枫江" to "Q4022",
            "云山" to "Q8502","北岸市集" to "Q123705","中山公园" to "Q22698")) {
            val found=resolve(label,q)
            assertEquals(label,PlaceIssue.REGION,found.location)
            assertEquals(label,PlaceRole.AREA,found.selected?.role)
            assertEquals(label,center,found.selected?.point)
        }
        assertEquals(PlaceRole.STREET,resolve("西堤路","Q79007").selected?.role)
        assertEquals(PlaceRole.SUBJECT,resolve("白石博物馆","Q33506").selected?.role)
    }

    @Test fun expandingAnArticleQueryByCityDoesNotMakeItsDistrictTheVenue()=runBlocking {
        val page="""{"query":{"redirects":[{"from":"Hill Garden, Woodville","to":"Hill Garden (neighborhood)"}],
            "pages":{"11":{"ns":0,"pageid":11,"title":"Hill Garden","pageprops":{"wikibase_item":"Q11"},
            "description":"historic garden in Woodville","coordinates":[{"lat":24.91,"lon":118.59}]},
            "12":{"ns":0,"pageid":12,"title":"Hill Garden (neighborhood)","pageprops":{"wikibase_item":"Q12"},
            "description":"Neighborhood in Woodville","coordinates":[{"lat":24.9101,"lon":118.59}]}}}}"""
        suspend fun resolve(raw:String):SubjectMatch {
            val source=PlaceSources { link ->
                if ("pageimages" in link) Json.parseToJsonElement(raw).jsonObject else JsonObject(emptyMap())
            }
            return source.locate("Woodville","Hill Garden",center,null,absent,null)
        }
        val place=resolve(page)
        assertEquals("Q11",place.selected?.id)
        assertEquals(listOf("Q11"),place.candidates.map { it.id })
        // If the actual requested spelling is the redirect, the competing
        // record must survive. This is a genuine name ambiguity.
        val competing=resolve(page.replace("Hill Garden, Woodville","Hill Garden"))
        assertEquals(PlaceIssue.MULTIPLE,competing.location)
        assertNull(competing.selected)
    }

    @Test fun anAdministrativeAreaAndItsNamesakeTempleStaySeparate() {
        val district=LinkedPlace("Q71",setOf("Jade Garden"),listOf(center),"https://www.wikidata.org/wiki/Q71",
            context="subdistrict in Woodland",classes=setOf("Q456876"))
        val temple=district.copy(id="Q72",points=listOf(center.copy(latitude=center.latitude+0.001)),
            classes=setOf("Q427287"),context="Buddhist temple in a subdistrict in Woodland")
        val result=chooseSubject("Woodland","Jade Garden",center,null,absent,null,listOf(district,temple))
        assertNull(result.selected)
        assertNull(result.gallery)
        assertEquals(PlaceIssue.MULTIPLE,result.location)
        assertEquals(setOf(PlaceRole.AREA,PlaceRole.SUBJECT),result.candidates.map { it.role }.toSet())
    }

    @Test fun countyIndexIsTypedBoundedAndKeepsMissingCellsUnresolved() {
        val buffer=java.io.ByteArrayOutputStream()
        val cells=ByteArray(512)
        cells[32*8+4]=1
        val payload=java.io.ByteArrayOutputStream().also {
            java.util.zip.GZIPOutputStream(it).use { gz -> gz.write(cells) }
        }.toByteArray()
        java.io.DataOutputStream(buffer).use { out ->
            out.writeInt(0x43543631)
            out.writeShort(64)
            out.writeShort(1)
            out.writeLong(312)
            out.writeInt(1180000000)
            out.writeInt(240000000)
            out.writeInt(1190000000)
            out.writeInt(250000000)
            out.writeShort(payload.size)
            out.write(payload)
        }
        fun source()=java.io.DataInputStream(buffer.toByteArray().inputStream())
        val rows=source().use { CountyGrids.read(it) }
        val found=checkNotNull(rows.cell("r312",::source))
        assertTrue(found.contains(GeoPoint(24.505,118.505)))
        assertFalse(found.contains(GeoPoint(24.49,118.505)))
        assertNull(rows.cell("n312",::source))
        assertNull(rows.cell("r313",::source))
        val district=PlaceArea("r312",6,"白石县","枫州市","银省",center,24.0,118.0,25.0,119.0)
        val proof=CountyProof("白石县",district,found)
        assertTrue(proof.contains("白石县",GeoPoint(24.505,118.505)))
        assertFalse(proof.contains("白石市",GeoPoint(24.505,118.505)))
        assertThrows(IllegalArgumentException::class.java) {
            CountyProof("白石县",district.copy(id="r10"),found)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CountyProof("白石县",district.copy(level=5),found)
        }
        val corrupt=buffer.toByteArray().also { it[0]=0 }
        assertThrows(IllegalArgumentException::class.java) {
            java.io.DataInputStream(corrupt.inputStream()).use { CountyGrids.read(it) }
        }
    }

    @Test fun aNamedMuseumVenueCannotBorrowItsParentPositionOrPhotos() {
        val parent="云城博物馆"
        val place=parent+"长桥广场馆"
        val inner=parent+"长桥东馆"
        val another=parent+"湖滨馆"
        assertEquals("长桥广场馆",place.institutionWing())
        assertEquals("长桥东馆",inner.institutionWing())
        assertNull((parent+"西馆").institutionWing())
        assertFalse(place.sameBranch(parent))
        assertFalse(validPublicRedirect(place,parent,"云城"))
        assertFalse(validPublicRedirect(place,another,"云城"))
        assertFalse(validPublicRedirect("云城民居","长桥民居群","云城"))
        assertTrue(validPublicRedirect("古塔","古塔 (云城)","云城"))
        assertTrue(validPublicRedirect(place,place+" (云城)","云城"))
        val broad=site(parent,"museum",aliases=listOf(place))
        val narrow=site(place,"museum","w34",aliases=listOf(parent))
        assertNull(resolveLocal("云城",place,listOf(broad)).chosen)
        assertNull(resolveLocal("云城",parent,listOf(narrow)).chosen)
        assertEquals(narrow,resolveLocal("云城",place,listOf(broad,narrow)).chosen)
        val row=LinkedPlace("Q9",setOf(parent,place),listOf(center),"https://www.wikidata.org/wiki/Q9",
            primaryNames=setOf(parent))
        fun match(label:String,data:LinkedPlace)=chooseSubject("云城",label,center,null,absent,null,listOf(data))
        assertNull(match(place,row).selected)
        assertNull(match(place,row).gallery)
        assertNull(match(parent,row.copy(primaryNames=setOf(place))).gallery)
        assertNotNull(match(place,row.copy(primaryNames=setOf(place))).selected)
        val image=PhotoSubject("Q9","云城",place,setOf(parent),setOf(parent))
        fun check(label:String)=claim(label+".jpg",description=place,categories=setOf(parent)).check(image)
        assertNotNull(check(parent).error)
        assertNotNull(check(another).error)
        assertNull(check(place).error)
        assertNotNull(claim(place+".jpg",categories=setOf(parent)).check(image.copy(name=parent)).error)
    }

    @Test fun aliasesKeepBranchesAndTerminalNumbers() {
        assertEquals("厦门博物馆东馆","厦門博物館東館".placeKey())
        assertEquals("t2航站楼","Ｔ二航站樓".placeKey())
        assertEquals("12号门","十二号门".placeKey())
        assertEquals("museumwestwing","Museum – West Wing".placeKey())
        assertEquals("城桥3号站","城橋三號站".placeKey())
        assertEquals("2校区","二校區".placeKey())
        assertEquals("10号口","⑩號口".placeKey())
        assertEquals("café","CAFÉ".placeKey())
        assertEquals("1号楼","一 · 號樓".placeKey())
        assertEquals("一片树林","一片樹林".placeKey())
        val main=site("苏州博物馆","museum")
        val west=site("苏州博物馆西馆","museum","w232",center.copy(latitude=24.78))
        assertEquals(west,resolveLocal("苏州","苏博西馆",listOf(main,west)).chosen)
        assertNull(resolveLocal("苏州","苏州博物馆西馆",listOf(main)).chosen)
        assertEquals(main,resolveLocal("苏州","苏州博物馆",listOf(main,west)).chosen)
        val county=site("某源县博物馆","museum")
        assertEquals(county,resolveLocal("某市","某源博物馆",listOf(county)).chosen)
        val renamed=site("历史博物馆","museum",aliases=listOf("区域古迹博物馆","Museum of History"))
        assertEquals(renamed,resolveLocal("本市","区域古迹博物馆",listOf(renamed)).chosen)
        assertEquals(renamed,resolveLocal("本市","Museum of history",listOf(renamed)).chosen)
    }
    @Test fun aCityQualifiedCulturalSiteRequiresIndependentNearbyAgreementOnTheFullName() {
        val target="文桥白云宫"
        val official=site(target,"heritage","Q112",q="Q112")
        val mapped=site("文桥古宫","place_of_worship","w31",center.copy(latitude=24.911),"Q112",listOf(target))
        val bare=site("白云宫","place_of_worship","n987",center.copy(latitude=25.1)).copy(area="")
        val primary=resolveLocal("文桥",target,listOf(mapped,bare))
        val public=resolveLocal("文桥",target,listOf(official))
        assertEquals(PlaceIssue.MULTIPLE,primary.issue)
        assertEquals(mapped,primary.confirmedVenue("文桥",target,public,ItemType.SIGHTSEEING,emptyList()))
        assertNull(primary.confirmedVenue("文桥","白云宫",public,null,emptyList()))
        assertNull(primary.confirmedVenue("文桥",target,public,ItemType.FOOD,emptyList()))
        assertNull(primary.confirmedVenue("文桥",target,public,null,listOf(bare.point)))
        for (rival in listOf(bare.copy(entity="Q42"),bare.copy(area="南区"),bare.copy(name=target),
            bare.copy(point=center),bare.copy(parentId="w24"),bare.copy(kind="restaurant"))) {
            assertNull(primary.copy(candidates=listOf(mapped,rival))
                .confirmedVenue("文桥",target,public,null,emptyList()))
        }
        for (other in listOf(official.copy(point=bare.point),official.copy(area="南区"),
            official.copy(id="Q40"),official.copy(entity="Q40"),official.copy(name="白云宫"))) {
            assertNull(primary.confirmedVenue("文桥",target,
                public.copy(chosen=other,candidates=listOf(other)),null,emptyList()))
        }
    }

    @Test fun anUnlinkedInformationSignIsNotAnotherViewpointOrItsDoor() {
        val name="云间秋色"
        val official=site(name,"heritage","Q302",q="Q302")
        val overlook=site(name,"viewpoint","n7",q="Q302")
        val garden=site(name,"park","w8",center.copy(latitude=24.911))
        val sign=site(name,"information","n9",center.copy(latitude=24.914)).copy(area="")
        val local=resolveLocal("文桥",name,listOf(garden,sign,overlook))
        val public=resolveLocal("文桥",name,listOf(official))
        assertEquals(PlaceIssue.MULTIPLE,local.issue)
        assertEquals(overlook,local.confirmedVenue("文桥",name,public,null,emptyList()))
        assertNull(local.copy(candidates=listOf(overlook,sign.copy(kind="viewpoint")))
            .confirmedVenue("文桥",name,public,null,emptyList()))
        assertNull(local.copy(candidates=listOf(overlook,sign.copy(entity="Q7")))
            .confirmedVenue("文桥",name,public,null,emptyList()))
        assertNull(local.copy(candidates=listOf(overlook,sign.copy(parentId="w8")))
            .confirmedVenue("文桥",name,public,null,emptyList()))
    }

    @Test fun identicallyNamedStoresAndMuseumsRemainDifferentPhysicalVenues() {
        val name="松柏大药堂"
        val counter=site(name,"pharmacy","n29",center.copy(latitude=24.9102)).copy(area="")
        val museum=site("松柏药业陈列馆","museum","Q312",q="Q312",aliases=listOf(name))
        val location=resolveLocal("文桥",name,listOf(counter))
        val published=resolveLocal("文桥",name,listOf(museum))
        val ambiguous=checkNotNull(location.distinguishVenues(name,published,null))
        assertEquals(PlaceIssue.CONFLICT,ambiguous.issue)
        assertEquals(setOf(counter,museum),ambiguous.candidates.toSet())
        assertNull(ambiguous.chosen)
        assertNull(ambiguous.verifiedCoverId())
        val selected=checkNotNull(location.distinguishVenues(name,published,ItemType.SIGHTSEEING))
        assertEquals(museum,selected.chosen)
        assertEquals(location,location.distinguishVenues(name,published,ItemType.SHOPPING))
        for (other in listOf(counter.copy(entity="Q60"),counter.copy(area="北区"),
            counter.copy(kind="restaurant"),counter.copy(point=center.copy(latitude=24.93)))) {
            val shop=resolveLocal("文桥",name,listOf(other))
            val choice=shop.distinguishVenues(name,published,ItemType.SIGHTSEEING)
            assertEquals(PlaceIssue.CONFLICT,choice?.issue)
            assertNull(choice?.chosen)
        }
        val food=counter.copy(kind="restaurant")
        assertEquals(food,resolveLocal("文桥",name,listOf(food,museum),type=ItemType.FOOD).chosen)
        assertNull(resolveLocal("文桥",name,listOf(food,museum),type=ItemType.HOTEL).chosen)
    }

    @Test fun distantIndependentClaimsAreChoicesOnlyUntilTheDistrictIsSpecified() {
        val name="山间古寺"
        val west=site(name,"place_of_worship","w31",q="Q12").copy(area="西山县")
        val east=site(name,"heritage","Q43",center.copy(latitude=25.1),"Q43").copy(area="东山县")
        val place=resolveLocal("文桥",name,listOf(west))
        val public=resolveLocal("文桥",name,listOf(east))
        val both=checkNotNull(place.distinguishVenues(name,public,ItemType.SIGHTSEEING))
        assertEquals(PlaceIssue.CONFLICT,both.issue)
        assertNull(both.chosen)
        assertTrue(both.entrances.isEmpty())
        assertEquals(listOf(west,east),both.candidates)
        val record=LinkedPlace(east.id,setOf(name),listOf(east.point),"https://www.wikidata.org/wiki/Q43")
        val choice=chooseSubject("文桥",name,center,null,both,null,listOf(record))
        assertNull(choice.selected)
        assertNull(choice.gallery)
        assertEquals(PlaceIssue.CONFLICT,choice.location)
        val nearby=resolveLocal("文桥",name,listOf(east.copy(point=center)))
        assertNull(place.distinguishVenues(name,nearby,null))
        assertNull(place.distinguishVenues("山间古寺东门",public,null))
        val same=resolveLocal("文桥",name,listOf(west.copy(entity=east.id)))
        assertNull(same.distinguishVenues(name,public,null))
    }

    @Test fun aClippedMunicipalityOnlyGetsAViewportWithAnIndependentDistrictCell() {
        val remote=GeoPoint(30.0,110.0)
        val city=PlaceArea("r1",5,"云城市","云城市","银省",remote,29.9,109.9,30.1,110.1)
        val west=PlaceArea("r2",6,"长桥区","云城市","银省",center,24.8,118.3,25.0,118.8,"n2")
        val east=west.copy(id="r3",name="东台区",centerSource="n3")
        fun views(rows:List<PlaceArea>,ref:String="g21",hit:(PlaceArea)->Boolean={ it.id==west.id })=
            areaViews(rows,{ if (it=="云城") ref to center else null }) { district,point ->
                point==center && hit(district)
            }
        val original=listOf(city,west,east)
        val visible=views(original)
        assertEquals(city.copy(center=center,centerSource="g21"),visible.first())
        assertEquals(remote,original.first().center)
        assertEquals(original.drop(1),visible.drop(1))
        assertEquals(original,views(original) { false })
        assertEquals(original,views(original) { true })
        assertEquals(original,views(original,"n21"))
        assertEquals(original,views(original,"g-4"))
        val known=city.copy(centerSource="n99")
        assertEquals(known,views(listOf(known,west,east)).first())
        assertEquals(city,views(listOf(city,west,east.copy(province="金省"))).first())
        assertEquals(city,views(listOf(city,west,east.copy(center=remote))).first())
        assertEquals(city,views(listOf(city,west,east,city.copy(id="r5",province="金省"))).first())
    }

    @Test fun implausibleGazetteerCoordinatesCannotSupplyMapPositionsOrPhotos() {
        val city=PlaceArea("r1",5,"云城市","云城市","银省",center,24.3,118.2,25.4,119.1,"n1")
        val district=PlaceArea("r2",6,"长桥区","云城市","银省",center,24.8,118.3,25.0,118.8,"n2")
        val out=GeoPoint(30.0,123.0)
        val names=AdministrativeNames(listOf(city,district))
        val outer=checkNotNull(names.screen("云城市","石井镇",null))
        val inner=checkNotNull(names.screen("云城市","长桥区",district))
        assertTrue(outer.contradicts(out))
        assertTrue(inner.contradicts(out))
        assertFalse(inner.contradicts(center))
        assertFalse(inner.contradicts(GeoPoint(25.01,118.9)))
        assertFalse(outer.contradicts(GeoPoint(25.3,118.2)))
        assertNull(names.screen("云城","长桥区",null))
        assertNull(names.screen("别处市","长桥区",null))
        assertNull(CoordinateScreen.from(city.copy(centerSource=city.id)))
        assertNull(CoordinateScreen.from(city.copy(east=151.0)))
        assertNull(CoordinateScreen.from(city.copy(center=out)))
        assertNull(CoordinateScreen.from(city.copy(east=city.west)))
        assertNull(AdministrativeNames(listOf(city,city.copy(id="r3",province="金省")))
            .screen("云城市","石井镇",null))
        assertNull(AdministrativeNames(listOf(city,district.copy(center=out)))
            .screen("云城市","石井镇",null))
        val conflict=absent.copy(issue=PlaceIssue.OTHER_CITY,excluded=setOf("Q900"))
        val record=LinkedPlace("Q900",setOf("云塔寺"),listOf(center),"https://www.wikidata.org/wiki/Q900",
            files=listOf("Cloud pagoda.jpg"))
        fun lookup(source:LinkedPlace)=chooseSubject("云城","云塔寺",center,null,conflict,null,listOf(source))
        val bad=lookup(record)
        assertEquals(PlaceIssue.OTHER_CITY,bad.location)
        assertNull(bad.selected)
        assertNull(bad.gallery)
        assertNull(lookup(record.copy(id="Q901",redirectedFrom="Q900")).gallery)
        assertNotNull(lookup(record.copy(id="Q902")).selected)
    }

    @Test fun districtHomonymsAreOnlyResolvedByTheirAdministrativeParents() {
        fun area(id:String,name:String,city:String,province:String)=
            PlaceArea(id,6,name,city,province,center,24.5,118.2,25.2,118.8)
        val a=area("r1","河西区","清河市","东山省")
        val b=area("r2","河西区","云港市","东山省")
        val c=area("r3","河西区","黄石市","江南省")
        val d=area("r4","河西市","长海市","江南省")
        val names=AdministrativeNames(listOf(a,b,c,d))
        assertTrue(names.blocked("河西区"))
        assertTrue(names.blocked("河西區"))
        assertTrue(names.blocked("东山省河西区"))
        assertTrue(names.blocked("江南省云港市河西区"))
        assertFalse(names.blocked("河西市"))
        assertNull(names.scope("河西区"))
        assertEquals(a,names.scope("清河市河西区"))
        assertEquals(a,names.scope("清河·河西区"))
        assertEquals(b,names.scope("东山省云港市河西区"))
        assertEquals(c,names.scope("江南省河西区"))
        assertEquals(d,names.scope("长海市河西市"))
        assertEquals(d,names.scope("长海市河西"))
        assertNull(names.serviceArea("河西区"))
        assertNull(names.serviceArea("河西區"))
        assertNull(names.serviceArea("东山省河西区"))
        assertNull(names.serviceArea("河西"))
        assertNull(names.serviceArea("河、西市"))
        assertNull(names.serviceArea("清河市河西区旅游"))
        assertEquals(a,names.serviceArea("清河市河西区"))
        assertEquals(d,names.serviceArea("河西市"))
        val only=AdministrativeNames(listOf(c))
        assertEquals(c,only.serviceArea("河西区"))
        assertEquals(c,only.serviceArea("河西區"))
        assertNull(only.serviceArea("河西"))
        val dual=c.copy(name="山川区（山前区）")
        val namesWithScript=AdministrativeNames(listOf(dual))
        assertEquals(dual,namesWithScript.serviceArea(dual.name))
        assertEquals(dual,namesWithScript.serviceArea(dual.city+dual.name))
        assertNull(namesWithScript.serviceArea("山前区"))
        assertNull(namesWithScript.serviceArea("山川区山前区"))
        val cities=CityMentions(mapOf("河西" to "河西","云港" to "云港","河西区" to ""))
        assertEquals(listOf("云港"),cities.find("去云港市河西区"))
    }

    @Test fun hintsCannotReplaceStationDirectionsTerminalNumbersOrBranches() {
        assertFalse("临江北站".sameBranch("临江南站"))
        assertFalse("临江站".sameBranch("临江北站"))
        assertFalse("新河机场T1航站楼".sameBranch("新河机场2号航站楼"))
        assertFalse("新河机场T１".sameBranch("新河机场T2"))
        assertFalse("青果茶社（江东店）".sameBranch("青果茶社（江西店）"))
        assertFalse("高山食堂（白塔路店）".sameBranch("高山食堂（红塔路店）"))
        val wrong=site("临江南","station",aliases=listOf("临江站","临江北站"))
        assertNull(resolveLocal("临江","临江站",listOf(wrong)).chosen)
        assertNull(resolveLocal("临江","临江北站",listOf(wrong)).chosen)
        val first=site("临江机场T1航站楼","terminal",aliases=listOf("临江机场T2航站楼"))
        assertNull(resolveLocal("临江","临江机场T2航站楼",listOf(first)).chosen)
        val west=site("青果茶社（江西店）","restaurant",aliases=listOf("青果茶社（江东店）","青果茶社"))
        assertNull(resolveLocal("临江","青果茶社（江东店）",listOf(west),type=ItemType.FOOD).chosen)
        assertEquals(PlaceIssue.BRANCHES,resolveLocal("临江","青果茶社",listOf(west),type=ItemType.FOOD).issue)
        assertEquals(west,resolveLocal("临江","青果茶社（江西店）",listOf(west),type=ItemType.FOOD).chosen)
    }

    @Test fun adjacentBusinessesDoNotMergeWithoutAPositiveIdentity() {
        val one=site("临江面馆","restaurant","n1")
        val two=one.copy(id="n2",point=center.copy(latitude=24.91009))
        val without=resolveLocal("临江","临江面馆",listOf(one,two),type=ItemType.FOOD)
        assertNull(without.chosen)
        assertEquals(PlaceIssue.BRANCHES,without.issue)
        val with=resolveLocal("临江","临江面馆",listOf(one.copy(entity="Q7"),two.copy(entity="Q7")),type=ItemType.FOOD)
        assertEquals("Q7",with.chosen?.entity)
        assertNull(resolveLocal("临江","临江面馆",listOf(one.copy(kind="hotel")),type=ItemType.FOOD).chosen)
        assertNull(resolveLocal("临江","临江面馆",listOf(one),type=ItemType.HOTEL).chosen)
    }

    @Test fun nameMarginSeparatesCompetingAliasesFromWeakerDerivedNames() {
        val far=center.copy(latitude=25.03)
        fun pair(name:String,other:String,retain:Boolean,alias:Boolean=false,hint:Boolean=false,
                 first:String=name,kind:String="museum"):Triple<Int,Boolean,Boolean> {
            val a=site(first,"museum","n1",q="Q1",aliases=if (first==name) emptyList() else listOf(name))
            val b=site(other,kind,"n2",far,"Q2",if (alias) listOf(name) else emptyList())
            val result=resolveLocal("云城",name,listOf(b,a),knownAliases=if (hint) setOf(other) else emptySet())
            val lead=result.scores.getValue(a.id)-result.scores.getValue(b.id)
            assertEquals(name+" / "+other,retain,result.chosen==null)
            return Triple(lead,retain,result.chosen==null)
        }
        val labelled=listOf(
            pair("云林展馆","云林展馆",true),
            pair("云林展馆","青石馆",true,alias=true),
            pair("云林展馆","云城云林展馆",true),
            pair("云林展馆","石鼓馆",true,hint=true),
            pair("松林遗址","松林遗址景区",true,first="松林遗迹"),
            pair("青林博物馆","青林市博物馆",false),
            pair("石林遗址","石林遗址风景区",false),
            pair("演武礼堂旧址","演武礼堂",false,kind="heritage"),
            pair("杏花山","杏花山公园",false,kind="park"))
        val passing=(0..20).filter { margin -> labelled.all { (lead,retain) -> (lead<=margin)==retain } }
        assertEquals(listOf(9,10),passing)
        assertEquals(passing.first(),NAME_COMPETITION_MARGIN)
    }

    @Test fun institutionalNameIsDistinctFromTheEnclosingHistoricSite() {
        val museum=site("云宫博物院","museum","n1",q="Q42")
        val palace=site("云宫","attraction","w2",q="Q43",aliases=listOf("云城云宫博物院"))
        fun selected(other:Site)=resolveLocal("云城",museum.name,listOf(other,museum)).chosen
        assertEquals(museum,selected(palace))
        assertNull(selected(palace.copy(area="城外区")))
        assertNull(selected(palace.copy(kind="museum")))
        assertNull(selected(palace.copy(aliases=listOf(museum.name))))
        assertNull(selected(palace.copy(point=center.copy(latitude=24.92))))
        val zoo=site("云城动物园","zoo")
        val transfer=site("动物园","transportation","w5")
        assertEquals(zoo,resolveLocal("云城",zoo.name,listOf(transfer,zoo)).chosen)
    }

    @Test fun railwayAliasRequiresTwoCorroboratingCurrentObjectsToExcludeAnOldBuilding() {
        val node=site("泽口","station","n1",q="Q42",aliases=listOf("泽口站"))
        val terminal=site("泽口火车站","train_station","r2",q="Q42",aliases=listOf("泽口站"))
        val former=site("长桥火车站","train_station","w3",center.copy(latitude=25.04),"Q43",
            listOf("泽口站")).copy(area="旧港区")
        fun found(vararg rows:Site)=resolveLocal("云城","泽口站",rows.toList(),metroOnly=false).chosen
        assertEquals(node,found(former,node,terminal))
        assertNull(found(former,node))
        assertNull(found(former.copy(kind="station"),node,terminal))
        assertNull(found(former.copy(area=node.area),node,terminal))
        assertNull(found(former.copy(name="泽口站"),node,terminal))
        assertNull(found(former.copy(point=center),node,terminal))
        assertNull(found(former,node,terminal.copy(entity="Q43")))
    }

    @Test fun metroOutlineAndTrainStationMustNotBeConfused() {
        val node=site("兰桥南","metro","n8",q="Q38")
        val outline=site("兰桥南站","train_station","w8",q="Q38")
        val main=site("兰桥南","station","n7",q="Q57")
        val hall=site("兰桥南站","train_station","w7")
        val issue=resolveLocal("兰桥","兰桥南站",listOf(node,outline,main,hall))
        assertEquals(main,issue.chosen)
        assertEquals("metro",resolveLocal("兰桥","兰桥南站",listOf(node,outline)).chosen?.kind)
        assertNull(resolveLocal("兰桥","兰桥南站",listOf(main),type=ItemType.HOTEL).chosen)
        assertNull(resolveLocal("兰桥","兰桥南站",listOf(main),type=ItemType.FOOD).chosen)
        val conflicting=resolveLocal("兰桥","兰桥南站",listOf(main,hall,main.copy(id="n9",entity="Q99")))
        assertNull(conflicting.chosen)
        assertEquals(PlaceIssue.CONFLICT,conflicting.issue)
    }

    @Test fun cityAndStationCannotReplaceOneAnother() {
        val district=site("平遥古城","attraction","r7354816")
        val station=site("平遥古城","station","n3012070515",center.copy(latitude=24.80))
        val options=listOf(station,district)
        assertEquals(district,resolveLocal("平遥县","平遥古城",options).chosen)
        assertEquals(station,resolveLocal("平遥县","平遥古城站 高铁",options).chosen)
        assertNull(resolveLocal("平遥县","平遥古城",listOf(station)).chosen)
        assertNull(resolveLocal("平遥县","古城",options).chosen)
        assertNull(resolveLocal("平遥县","古城",listOf(site("古城","city"))).chosen)
    }
    @Test fun explicitBranchesCannotBeCollapsedByAnAliasOrDistance() {
        val a=site("示例大学新城校区","university","r1",aliases=listOf("示例大学"))
        val b=site("示例大学文庙校区","university","w2")
        val match=resolveLocal("上海","示例大学",listOf(a,b),anchors=listOf(center))
        assertNull(match.chosen)
        assertEquals(PlaceIssue.BRANCHES,match.issue)
        assertEquals(2,match.candidates.size)
        val restaurant=site("老字号饭庄","restaurant")
        val other=restaurant.copy(id="w455",point=center.copy(latitude=24.916),area="西区")
        val ambiguous=resolveLocal("泉州","老字号饭庄",listOf(restaurant,other),anchors=listOf(other.point))
        assertNull(ambiguous.chosen)
        assertEquals(PlaceIssue.BRANCHES,ambiguous.issue)
        assertNull(resolveLocal("泉州","老字号饭庄（长安路店）",listOf(restaurant)).chosen)
    }
    @Test fun peakAndVisitorCentreAreDifferentRoles() {
        val peak=site("清源山","peak",q="Q3322051")
        val wood=site("清源山","wood","w30",center.copy(latitude=24.965))
        val office=site("清源山风景区游客中心","visitor","n8",center.copy(latitude=24.90))
        val result=resolveLocal("泉州","清源山",listOf(office,wood,peak))
        assertEquals(peak,result.chosen)
        assertEquals(PlaceIssue.REGION,result.issue)
        assertEquals(listOf(office),result.entrances)
        assertEquals(PlaceRole.VISITOR,office.option().role)
        assertEquals(PlaceRole.PEAK,peak.option().role)
    }
    @Test fun streetsUseNeighbourEvidenceWithoutChoosingAnUnrelatedDistrict() {
        val a=site("西街","street","w24")
        val b=site("西街","street","w25",center.copy(latitude=24.80))
        assertNull(resolveLocal("泉州","西街",listOf(a,b)).chosen)
        assertEquals(a,resolveLocal("泉州","西街",listOf(b,a),anchors=listOf(a.point)).chosen)
        assertNull(resolveLocal("泉州","西街",listOf(a,b),anchors=listOf(a.point,b.point)).chosen)
        val pedestrian=site("西街步行街区","site","w26")
        assertEquals(a,resolveLocal("泉州","西街",listOf(a,b,pedestrian)).chosen)
    }
    @Test fun noPublicQueriesForPrivateDataOrImports() {
        for (title in listOf("朋友家公园","爸妈住址","我家花园","老街","某小区","XX办公楼123","Private Apartment",
            "room\nname","个人链接|恶意输入","Apt 5","客户姓名","胡同三号","请打开https://example.com"))
            assertNull(title,stop.copy(title=title).lookupKey("泉州"))
        for (origin in listOf("HTML","手动落点","HTML｜抵达","手动落点｜抵达","导入｜ALONG","导入｜LOCAL","LOCAL"," 导入 ｜本地"))
            assertNull(origin,stop.copy(sourceType=origin).lookupKey("泉州"))
        assertNull(stop.copy(sourceType="示例",sourceVisit="saved").lookupKey("泉州"))
        assertNull(stop.copy(sourceType=null,sourceText="legacy").lookupKey("泉州"))
        assertNull(stop.copy(sourceType="",sourceText="legacy").lookupKey("泉州"))
        assertNotNull(stop.copy(sourceType="Astra 示例",sourceText="已授权公开名").lookupKey("泉州"))
        assertNull(stop.copy(datum="GCJ02").lookupKey("泉州"))
        assertNull(stop.lookupKey(null))
        assertEquals("Paris|Musée d'Orsay",stop.copy(title="Musée d'Orsay").lookupKey("Paris"))
        assertEquals("泉州|开元寺",stop.copy(title="开元寺",address="住址",notes="123456",photoUri="private").lookupKey("泉州"))
    }
    @Test fun invalidOrPartialUserCoordinateDoesNotBecomeAnAutomaticPoint() {
        val visit=stop.copy(title="拙政园",city="苏州",latitude=31.2,longitude=120.1)
        assertNull(visit.worldPoint())
        assertNull(visit.copy(datum="WGS84",longitude=null).worldPoint())
        assertNull(visit.copy(datum="WGS84",latitude=Double.NaN).worldPoint())
        assertEquals(GeoPoint(31.2,120.1),visit.copy(datum="WGS84").worldPoint())
        assertNull(islandPoint("海口钟楼旁边旅馆"))
    }

    @Test fun railwayArrivalAndPrivateDoorSelectionsRemainModeSpecific() {
        val rail=stop.copy(city="南京",title="南京站出发",dropoff="苏州站",type=ItemType.TRANSPORT,subtype="rail")
        val metro=rail.copy(subtype="metro")
        assertNull(rail.landmark())
        assertNull(metro.landmark())
        assertNull(rail.copy(dropoff="未知站点Z9口").worldPoint())
        assertEquals("苏州站",rail.copy(city="苏州").landmark()?.name)
        assertNull(metro.copy(city="苏州").landmark())
        assertNotEquals(rail.choiceKey(null),metro.choiceKey(null))
        assertEquals(rail.choiceKey(null),rail.copy(notes="不影响位置").choiceKey("苏州"))
        assertEquals(stop.choiceKey("南京"),stop.copy(subtype="other").choiceKey("南京"))
    }

    @Test fun legacyLabelsAreExactAndCannotEscapeTheirCity() {
        assertNotNull(islandSite("琼海市","中国（海南）南海博物馆"))
        assertEquals(islandSite("文昌市","淇水湾"),islandPoint("文昌龙楼淇水湾"))
        assertNull(islandSite("太原","文昌站"))
        assertNull(islandSite("三亚","神州站"))
        assertNull(islandPoint("钟楼"))
        assertNull(islandSite("万宁","日月湾酒店"))
        assertNull(stop.copy(city="太原",title="文昌站",address="文昌站").worldPoint())
    }

    @Test fun redirectsDoNotCountAsIndependentPlaceVotes() {
        val temple=LinkedPlace("Q12",setOf("古寺 (泉州)"),listOf(center),"https://zh.wikipedia.org/?curid=7",article=true)
        val record=temple.copy(names=setOf("古寺"),reference="https://www.wikidata.org/wiki/Q12",article=false)
        val result=chooseSubject("泉州","古寺",center,null,absent,null,listOf(temple,record))
        assertEquals("Q12",result.selected?.entity)
        assertEquals(1,result.candidates.size)
        val multiple=chooseSubject("泉州","古寺",center,null,absent,null,listOf(temple,record.copy(id="Q13")))
        assertNull(multiple.selected)
        assertEquals(PlaceIssue.MULTIPLE,multiple.location)
        val far=chooseSubject("泉州","古寺",center,null,absent,null,listOf(record.copy(points=listOf(GeoPoint(34.1,101.1)))))
        assertEquals(PlaceIssue.OTHER_CITY,far.location)
        val conflict=chooseSubject("泉州","古寺",center,null,absent,null,
            listOf(temple,record.copy(points=listOf(center.copy(latitude=25.0)))))
        assertEquals(PlaceIssue.CONFLICT,conflict.location)
        assertNull(conflict.gallery)
    }
    @Test fun badPhotoDataNeverRemovesLocalPoint() {
        val local=site("开放公园","park","w80",q="Q102")
        val result=chooseSubject("泉州","开放公园",center,null,resolveLocal("泉州","开放公园",listOf(local)),null,
            listOf(LinkedPlace("Q800",setOf("开放公园"),listOf(center),"")))
        assertEquals(local.point,result.selected?.point)
        assertEquals(PlaceRole.AREA,result.selected?.role)
        assertEquals(PlaceIssue.REGION,result.location)
        assertTrue(result.conflicts)
        assertNull(result.gallery)
    }
    @Test fun broadEvidenceFollowsAnExactIdentityAndNeverItsEntrances() {
        val site=site("青溪","attraction","r718",q="Q15")
        val local=resolveLocal("白石",site.name,listOf(site))
        assertEquals(PlaceIssue.READY,local.issue)
        val row=LinkedPlace("Q15",setOf("青溪"),listOf(center),"https://www.wikidata.org/wiki/Q15",
            classes=setOf("Q355304"))
        fun resolve(record:LinkedPlace)=chooseSubject("白石",site.name,center,null,local,null,listOf(record))
        val scoped=resolve(row)
        assertEquals(PlaceIssue.REGION,scoped.location)
        assertEquals(site.id,scoped.selected?.id)
        assertEquals(center,scoped.selected?.point)
        assertEquals(PlaceIssue.READY,resolve(row.copy(id="Q16")).location)
        val state=PlaceDiagnostics(location=scoped.location,placeId=site.id)
        assertTrue(state.areaFor("r718"))
        assertTrue(state.areaFor(null))
        assertFalse(state.areaFor("n718"))
        assertFalse(state.areaFor(""))
        assertFalse(state.copy(location=PlaceIssue.READY).areaFor("r718"))
        val door=site("青溪主入口","entrance","n718").copy(parentId=site.id)
        val gate=resolveLocal("白石",door.name,listOf(site,door))
        assertEquals(door,gate.chosen)
        assertEquals(PlaceIssue.READY,gate.issue)
        assertFalse(state.areaFor(gate.chosen?.id))
    }

    @Test fun failedEnrichmentRetainsOnlyTheSamePreviousSubjectAndDoesNotRebind() {
        val place=site("历史展馆","museum")
        val prior=OpenEvidence("Q12",center.latitude,center.longitude,1,kind=place.kind,placeId=place.id,
            name=place.name,original=place.name,city="泉州",area=place.area)
        val local=resolveLocal("泉州",place.name,listOf(place))
        val result=chooseSubject("泉州",place.name,center,null,local,null,emptyList())
        fun keep(old:OpenEvidence=prior,match:SubjectMatch=result,failed:PlaceIssue?=PlaceIssue.TIMEOUT)=
            old.retainOnSourceFailure("泉州",place.name,center,match,local,failed)
        assertTrue(keep())
        assertFalse(keep(failed=null))
        assertFalse(keep(failed=PlaceIssue.NO_LICENSE))
        assertFalse(keep(prior.copy(placeId="w120")))
        assertFalse(keep(prior.copy(role=PlaceRole.ENTRANCE)))
        assertFalse(keep(prior.copy(city="福州")))
        assertFalse(keep(prior.copy(lat=24.9)))
        assertFalse(keep(match=result.copy(location=PlaceIssue.BRANCHES)))
        assertFalse(keep(match=result.copy(conflicts=true)))
        assertFalse(keep(match=result.copy(rejected=result.rejected+1)))
        val linked=LinkedPlace("Q99",setOf(place.name),listOf(center),"")
        assertFalse(keep(match=chooseSubject("泉州",place.name,center,null,local,null,listOf(linked))))
        assertTrue(prior.retainOnSourceFailure("泉州",place.name,center,
            chooseSubject("泉州",place.name,center,null,absent,null,emptyList()),absent,PlaceIssue.OFFLINE))
    }

    @Test fun onlyIndependentlyResolvedSpellingOfTheExactSameSiteSharesAGallery() {
        val public=site("江州博物馆西馆","museum","w120",q="Q42",
            aliases=listOf("江博西馆","江州博物馆","江州博物馆东馆","江博西馆北门","江州西馆"))
        val local=resolveLocal("江州",public.name,listOf(public))
        val row=OpenEvidence("Q42",center.latitude,center.longitude,42,kind=public.kind,placeId=public.id,
            name=public.name,original=public.name,city="江州",area=public.area,role=PlaceRole.BRANCH)
        fun spellings(candidate:Site)=row.publicSpellings(public.name,local) { label ->
            if (label=="江州西馆") absent else resolveLocal("江州",label,listOf(candidate))
        }
        assertEquals(setOf("江博西馆"),spellings(public))
        assertTrue(spellings(public.copy(id="n220")).isEmpty())
        assertTrue(spellings(public.copy(entity="Q99")).isEmpty())
        assertTrue(spellings(public.copy(area="另一行政区")).isEmpty())
        assertTrue(spellings(public.copy(point=center.copy(latitude=24.92))).isEmpty())
        assertFalse(row.sameSite(row.copy(entity="Q83")))
        assertFalse(row.sameSite(row.copy(role=PlaceRole.ENTRANCE)))
        assertTrue(row.sameSite(row.copy(original="江博西馆",checked=100)))
    }

    @Test fun sourceRequestsExcludePrivatePinAndRespectCancellation()=runBlocking {
        val links=mutableListOf<String>()
        val source=PlaceSources { url ->
            links.add(url)
            if ("wikipedia.org" in url) throw SourceFailure(PlaceIssue.LIMITED,2000,429)
            buildJsonObject { putJsonArray("search") {} }
        }
        val pin=GeoPoint(21.987654,109.234567)
        val local=site("历史展馆","museum")
        val result=source.locate("泉州","历史展馆",center,pin,resolveLocal("泉州","历史展馆",listOf(local)),null)
        assertEquals(center,result.gallery?.publicPoint)
        assertTrue(links.any { "www.wikidata.org" in it })
        assertEquals(2000L,source.retryAt)
        source.photos(result.gallery!!,emptySet(),1,{0}) { _,_->fail("Empty response must not add a photo") }
        assertFalse(links.any { "21.987" in it || "109.234" in it })
        val cancelled=PlaceSources { throw CancellationException("stop") }
        try { cancelled.locate("泉州","历史展馆",center,null,absent,null); fail("Cancellation was swallowed") }
        catch (_:CancellationException) { assertTrue(cancelled.failures.isEmpty()) }
    }
    @Test fun licensesMustBeUnambiguousAndCheckTheOriginalAuthority() {
        val by=mapOf("LicenseShortName" to "CC BY-SA 4.0","Artist" to "Author","License" to "cc-by-sa-4.0")
        assertEquals("https://creativecommons.org/licenses/by-sa/4.0/",usage(by)?.terms)
        assertNotNull(usage(by+("LicenseUrl" to "//creativecommons.org/licenses/by-sa/4.0/")))
        assertNull(usage(by+("LicenseUrl" to "https://creativecommons.org.evil.example/licenses/by-sa/4.0/")))
        assertNull(usage(by+("LicenseUrl" to "https://creativecommons.org/licenses/by-nd/4.0/")))
        assertNull(usage(by+("Artist" to "")))
        assertNull(usage(by+("Restrictions" to "personality")))
        assertNull(usage(by+("LicenseShortName" to "CC BY-NC 4.0")))
        assertNotNull(usage(mapOf("LicenseShortName" to "CC0","License" to "cc-zero")))
        assertNotNull(usage(mapOf("LicenseShortName" to "Public domain","Copyrighted" to "False")))
        assertNull(usage(mapOf("LicenseShortName" to "Public domain")))
        assertNull(usage(mapOf("LicenseShortName" to "Public domain","Copyrighted" to "True")))
        assertNull(commonsFile("https://commons.wikimedia.org.evil.example/wiki/File:Wrong.jpg"))
    }
    @Test fun discoveryFollowsTheOriginalCommonsFileWithoutUsingADerivativeNameOrUrl() {
        val host="https://upload.wikimedia.org/wikipedia/commons/"
        val thumb=host+"thumb/1/1d/Arch_hall.jpg/480px-Arch_hall.jpg"
        val page="https://commons.wikimedia.org/wiki/File:Arch%20hall.jpg"
        fun candidate(url:String,landing:String?=null,mature:Boolean=false,source:String="wikimedia")=
            openverseFile(buildJsonObject {
                put("url",url)
                put("source",source)
                put("mature",mature)
                if (landing!=null) put("foreign_landing_url",landing)
            })
        assertEquals("Arch_hall.jpg",candidate(thumb,page))
        assertEquals("Arch_hall.jpg",candidate(host+"1/1d/Arch_hall.jpg?format=raw"))
        assertNull(candidate(thumb,page.replace("Arch","Other")))
        assertNull(candidate(thumb,mature=true))
        assertNull(candidate(thumb,source="another"))
        assertNull(candidate(thumb.replace("upload.wikimedia.org","upload.wikimedia.org.invalid")))
        assertNull(candidate(host+"thumb/1/1d/Campus.svg/480px-Campus.svg.png"))
        assertNull(candidate(host+"1/1d/Other%2Fname.jpg"))
    }

    @Test fun p18AndNearbySearchAloneCannotProveDepictedSubject() {
        val royal=PhotoSubject("Q55885838","大同","代王府",setOf("Residence of Prince Dai"),
            setOf("Residence of Prince Dai"),listOf("Datong jiulongbi.jpg"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("Datong jiulongbi.jpg","九龙壁",royal.categories).check(royal).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("大同代王府平面图.jpg").check(royal).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("大同代王府附近.jpg").check(royal).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("大同代王府酒店.jpg").check(royal).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("大同九龙壁.jpg").check(royal).error)
        assertEquals(PlaceIssue.NO_LICENSE,claim("大同代王府.jpg").copy(terms=null).check(royal).error)
        assertTrue(claim("大同代王府正面.jpg").check(royal).score>=90)
        assertTrue(claim("IMG_81.jpg",categories=royal.categories).copy(depicts=setOf("Q55885838")).check(royal).score>=90)
    }
    @Test fun localHintsPreserveBusinessAndBranchIdentity() {
        val branch=stop.copy(title="市立艺术博物馆西馆",
            placeHints="""["艺术博物馆本馆","艺术博物馆","古代艺术博物馆西馆","东门"]""")
        assertEquals(listOf("古代艺术博物馆西馆"),branch.localAliases())
        assertFalse("清水寺".sameBranch("清水寺站"))
        assertFalse("市立博物馆".sameBranch("市立博物馆西馆"))
        assertFalse("古街茶楼观前路店".sameBranch("古街茶楼新街路店"))
        val city=PlaceAreas.parse("r123\t6\t河西区\t市辖市\t市辖市\t24.91\t118.59\t24.5\t118.2\t25.2\t118.8\tn99")
        assertEquals("河西区",city.name)
        assertEquals("n99",city.centerSource)
        val bounds=PlaceBounds(city.south,city.west,city.north,city.east)
        assertEquals(0.0,bounds.distanceTo(city.center),0.01)
        assertTrue(bounds.distanceTo(GeoPoint(25.33,118.59))>10_000.0)
    }
    @Test fun transportBuildingAndScenicAreaDoNotOverrideTheNamedLandmark() {
        val transport=PoiCatalogue.parse("宝塔公园\t24.911\t118.592\tw99\tsite\tQ80\tCategory:Pagoda Park Station (Metro)\t宝塔公园站 (地铁)","市辖区")
        val park=site("宝塔公园","park","w17")
        assertEquals("metro",transport.kind)
        assertEquals(park,resolveLocal("泉州","宝塔公园",listOf(transport,park)).chosen)
        assertEquals(transport,resolveLocal("泉州","宝塔公园站",listOf(transport,park)).chosen)
        val tower=site("古楼","attraction","w19",aliases=listOf("山前木塔"))
        val area=site("山前木塔景区","attraction","w20",center.copy(latitude=24.914))
        assertEquals(tower,resolveLocal("泉州","山前木塔",listOf(tower,area)).chosen)
        val distant=area.copy(point=center.copy(latitude=25.3))
        assertNull(resolveLocal("泉州","山前木塔",listOf(tower,distant)).chosen)
    }
    @Test fun villageAndItsParentTownDoNotShareASubject() {
        val village=site("山前村","village","n11",q="Q20")
        val town=site("山前村镇","town","n12",center.copy(latitude=24.914),q="Q40",aliases=listOf("山前村"))
        val found=resolveLocal("泉州","山前村",listOf(town,village))
        assertEquals(village,found.chosen)
        assertEquals(PlaceIssue.REGION,found.issue)
        assertNull(resolveLocal("泉州","山前村",listOf(village,town.copy(area="其他县"))).chosen)
    }

    @Test fun genericGatesAreOnlyAttachedToTheirVerifiedOutline() {
        val gate=PoiCatalogue.parse("主入口\t24.911\t118.592\tn99\tentrance\t\t\t\t\t人民公园\tw17","市辖区")
        val rows=mutableMapOf<String,MutableList<Site>>()
        PoiCatalogue.add(rows,gate)
        assertFalse(rows.containsKey("主入口"))
        assertTrue(gate in rows.getValue("人民公园主入口"))
        assertEquals("人民公园 · 主入口",gate.option().name)
        assertTrue(gate.option().reference.endsWith("/node/99"))
        val park=site("人民公园","park","w17")
        val other=park.copy(id="w18")
        val result=resolveLocal("泉州","人民公园",listOf(gate,park))
        assertEquals(park,result.chosen)
        assertEquals(listOf(gate),result.entrances)
        assertTrue(resolveLocal("泉州","人民公园",listOf(gate,other)).entrances.isEmpty())
        assertEquals(gate,resolveLocal("泉州","人民公园主入口",listOf(gate,park)).chosen)
    }
    @Test fun gateRequiresTheMatchingStationOrTheExactNamedOutline() {
        val rail=site("河畔","station","n12")
        val station=site("河畔","train_station","w13",GeoPoint(24.9101,118.5901))
        val metro=site("河畔","metro","n14")
        val gate=site("进站口","entrance","n15").copy(parentName="河畔",parentId=station.id)
        val underground=site("A口","subway_entrance","n16").copy(parentName="河畔",parentId=metro.id)
        val result=resolveLocal("泉州","河畔站",listOf(rail,station,metro,gate,underground))
        assertEquals(rail,result.chosen)
        assertEquals(listOf(gate),result.entrances)
        assertTrue(result.scores.getValue(rail.id)>0)
        val park=site("河畔","attraction","n17")
        assertTrue(resolveLocal("泉州","河畔",listOf(park,underground,gate)).entrances.isEmpty())
        val outline=station.copy(kind="garden")
        assertEquals(listOf(gate),resolveLocal("泉州","河畔",listOf(park,outline,gate)).entrances)
        assertTrue(resolveLocal("泉州","河畔",listOf(park,outline.copy(area="另一区"),gate)).entrances.isEmpty())
        val far=outline.copy(point=GeoPoint(24.93,118.59))
        assertTrue(resolveLocal("泉州","河畔",listOf(park,far,gate)).entrances.isEmpty())
    }

    @Test fun excludeUnrelatedHistoricalPhotosAndOffsiteScenes() {
        val temple=PhotoSubject("Q7","洛阳","白马寺",setOf("White Horse Temple","白马寺"))
        assertFalse(realSceneFile("White Horse Temple, Reliefs, Telangana.jpg"))
        assertFalse(realSceneFile("白马寺简介牌.jpg"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("洛阳白马寺旁的桥.jpg").check(temple).error)
        val museum=PhotoSubject("Q8","苏州","苏州博物馆本馆",setOf("苏州博物馆","Suzhou Museum"),publicPoint=center)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("苏州博物馆西馆.jpg").check(museum).error)
        val west=claim("SUZHOU_MUSEUM_WEST_20220904.jpg","苏州博物馆西馆是苏州博物馆设立的分馆。",setOf("Suzhou Museum West"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,west.check(museum).error)
        assertTrue(west.check(museum.copy(name="苏州博物馆西馆",files=listOf(west.file))).score>0)
        assertFalse(realSceneFile("景区入口布告小黑板.jpg"))
        assertFalse(realSceneFile("Model_of_Museum_West.jpg"))
        assertFalse(realSceneFile("Design model of Museum.jpg"))
        assertFalse(realSceneFile("博物馆沙盘.jpg"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("苏州博物馆正面.jpg").copy(year=1970).check(museum).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("苏州博物馆.jpg").copy(location=center.copy(latitude=24.88)).check(museum).error)
        assertTrue(claim("苏州博物馆大厅.jpg").copy(location=center).check(museum).score>0)
    }
    private fun commonsPage(license:String="CC BY 4.0",sha:String="original")=buildJsonObject {
        putJsonObject("query") {
            putJsonObject("pages") {
                putJsonObject("340") {
                    put("title","File:Paris Landmark.jpg")
                    put("pageid",340)
                    putJsonArray("imageinfo") {
                        addJsonObject {
                            put("url","https://upload.wikimedia.org/wikipedia/commons/a/a1/Paris_Landmark.jpg")
                            put("thumburl","https://thumb.wikimedia.org/wikipedia/commons/thumb/a/a1/Paris_Landmark.jpg/960px-Paris_Landmark.jpg")
                            put("descriptionurl","https://commons.wikimedia.org/wiki/File:Paris_Landmark.jpg")
                            put("width",1200); put("height",800); put("sha1",sha)
                            putJsonObject("extmetadata") {
                                putJsonObject("LicenseShortName") { put("value",license) }
                                putJsonObject("Artist") { put("value","Photographer") }
                                putJsonObject("LicenseUrl") { put("value","https://creativecommons.org/licenses/by/4.0/") }
                            }
                        }
                    }
                }
            }
        }
    }
    @Test fun encyclopediaIllustrationsStillNeedVerifiedCommonsMetadataAndATypedSubject()=runBlocking {
        val title="Landmark"
        val page="""{"query":{"pages":{"78":{"ns":0,"pageid":78,"title":"Landmark",
            "pageprops":{"wikibase_item":"Q61"}}}}}"""
        val graph="""{"entities":{"Q61":{"id":"Q61","labels":{"en":{"value":"Landmark"}},
            "claims":{"P625":[{"mainsnak":{"datavalue":{"value":{"latitude":24.91,"longitude":118.59,
            "globe":"https://www.wikidata.org/entity/Q2"}}}}]}}}}"""
        val embedded="""{"query":{"pages":{"78":{"ns":0,"pageid":78,"pageprops":{"wikibase_item":"Q61"},
            "images":[{"ns":6,"title":"File:Paris Landmark.jpg"},{"ns":6,"title":"File:Flag.svg"},
            {"ns":6,"title":"File:Other venue.jpg"},{"ns":0,"title":"File:Paris Landmark Main.jpg"},
            {"ns":6,"title":"File:Paris Landmark|File:Other.jpg"}]}}}}"""
        val pin=site(title,"museum")
        val local=resolveLocal("Paris",title,listOf(pin))
        suspend fun attempt(images:String,license:String="CC BY 4.0"):Pair<List<String>,List<String>> {
            val requests=mutableListOf<String>()
            val accepted=mutableListOf<String>()
            val source=PlaceSources { link ->
                requests.add(link)
                when {
                    "prop=pageprops%7Cimages" in link -> Json.parseToJsonElement(images).jsonObject
                    "pageimages" in link -> Json.parseToJsonElement(page).jsonObject
                    "wbgetentities" in link && "www.wikidata.org" in link -> Json.parseToJsonElement(graph).jsonObject
                    "prop=imageinfo" in link && "titles=" in link -> commonsPage(license)
                    else -> JsonObject(emptyMap())
                }
            }
            val found=source.locate("Paris",title,center,null,local,null)
            val gallery=checkNotNull(found.gallery)
            assertEquals("Q61",gallery.entity)
            assertEquals(pin.id,found.selected?.id)
            assertTrue(gallery.files.isEmpty())
            source.photos(gallery,emptySet(),1,{accepted.size}) { image,vote ->
                assertEquals("地点与城市",vote.reason)
                accepted.add(image.file)
            }
            assertTrue(gallery.files.isEmpty())
            return accepted to requests
        }
        val (saved,links)=attempt(embedded)
        assertEquals(listOf("Paris Landmark.jpg"),saved)
        assertTrue(links.none { "wbsearchentities" in it || "generator=search" in it })
        assertTrue(links.single { "prop=pageprops%7Cimages" in it }.endsWith("&pageids=78"))
        assertTrue(links.single { "prop=imageinfo" in it }.endsWith("titles=File%3AParis+Landmark.jpg"))
        assertTrue(attempt(embedded,"CC BY-NC 4.0").first.isEmpty())
        for (invalid in listOf(embedded.replace("Q61","Q62"),embedded.replace("78","79"),
            embedded.replace("wikibase_item","""disambiguation":"","wikibase_item"""))) {
            val (empty,queries)=attempt(invalid)
            assertTrue(empty.isEmpty())
            assertFalse(queries.any { "prop=imageinfo" in it && "titles=" in it })
        }
    }

    @Test fun adjacentTransitStopsAreNotMuseumPictures() {
        val gallery=PhotoSubject("Q4","Coast","Palace Museum",setOf("Palace Museum"))
        for (name in listOf("Ubike Palace Museum Stop, Coast.jpg","Palace Museum bus stop Coast.jpg",
            "YouBike Palace Museum Station Coast.jpg","Coast Palace Museum tram stop.jpg")) {
            assertEquals(name,PlaceIssue.WRONG_SUBJECT,claim(name).check(gallery.copy(files=listOf(name))).error)
        }
        assertNull(claim("Coast Palace Museum.jpg").check(gallery).error)
    }

    @Test fun extraViewsAreDiscoveryOnlyOnTheSelectedEntity()=runBlocking {
        val title="Landmark"
        val pin=site(title,"museum",q="Q61")
        val local=resolveLocal("Paris",title,listOf(pin))
        fun file(property:String,name:String,rank:String="normal",qualifier:String?=null) = buildJsonObject {
            put("rank",rank)
            if (qualifier!=null) putJsonObject("qualifiers") { putJsonArray(qualifier) {} }
            putJsonObject("mainsnak") {
                put("property",property);put("snaktype","value");put("datatype","commonsMedia")
                putJsonObject("datavalue") { put("value",name) }
            }
        }
        val response=buildJsonObject {
            putJsonObject("entities") {
                putJsonObject("Q61") {
                    put("id","Q61")
                    putJsonObject("labels") { putJsonObject("en") { put("value",title) } }
                    putJsonObject("claims") {
                        putJsonArray("P3451") {
                            add(file("P3451","Paris Landmark.jpg","preferred","P2096"))
                            add(file("P3451","Paris_Landmark.jpg"))
                            add(file("P3451","Old.jpg","deprecated"))
                            add(file("P3451","Dated.jpg",qualifier="P582"))
                            add(file("P3451","Section.jpg",qualifier="P518"))
                            add(file("P3451","Name|File:Other.jpg"))
                            add(file("P3451","Map of Paris Landmark.jpg"))
                            add(file("P8517","View in wrong field.jpg"))
                        }
                        for (property in listOf("P948","P8517","P6802","P4640")) {
                            putJsonArray(property) { add(file(property,"Unrelated.jpg")) }
                        }
                    }
                }
                putJsonObject("Q62") {
                    put("id","Q62")
                    putJsonObject("claims") { putJsonArray("P5775") { add(file("P5775","Wrong place.jpg")) } }
                }
            }
        }
        suspend fun fetch(license:String,existing:Set<String> = emptySet()):Pair<List<String>,List<String>> {
            val requests=mutableListOf<String>()
            val images=mutableListOf<String>()
            val source=PlaceSources { url ->
                when {
                    "www.wikidata.org" in url && "wbgetentities" in url -> response
                    "prop=imageinfo" in url && "titles=" in url -> {
                        requests.add(url)
                        commonsPage(license)
                    }
                    else -> JsonObject(emptyMap())
                }
            }
            val subject=checkNotNull(source.locate("Paris",title,center,null,local,null).gallery)
            assertEquals("Q61",subject.entity)
            assertEquals(listOf("Paris Landmark.jpg"),subject.supplementary)
            assertTrue(subject.files.isEmpty())
            assertEquals(PlaceIssue.WRONG_SUBJECT,claim("Unattributed.jpg").check(
                subject.copy(supplementary=listOf("Unattributed.jpg"))).error)
            source.photos(subject,existing,1,{images.size}) { image,vote ->
                assertEquals("地点与城市",vote.reason)
                images.add(image.file)
            }
            return images to requests
        }
        val (saved,links)=fetch("CC BY 4.0")
        assertEquals(listOf("Paris Landmark.jpg"),saved)
        assertTrue(links.single().endsWith("titles=File%3AParis+Landmark.jpg"))
        assertTrue(fetch("CC BY-NC 4.0").first.isEmpty())
        assertTrue(fetch("CC BY 4.0",setOf("Paris_Landmark.jpg")).second.isEmpty())
        val station=PhotoSubject("Q3","Paris","Landmark Railway Station",emptySet(),kind="station")
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("Paris Landmark Railway Station Platform 20170727.jpg").check(station).error)
    }

    @Test fun recheckOnlyStalePicturesAndNeverRenewOnFailedRequests()=runBlocking {
        val subject=PhotoSubject("Q1","Paris","Landmark",setOf("Landmark"))
        val old=example("Paris Landmark.jpg").copy(sourceId="M340",sourceHash="original")
        val now=31*DAY_MS
        val links=mutableListOf<String>()
        val normal=PlaceSources { links.add(it);commonsPage() }
        val fresh=old.copy(checked=now-DAY_MS)
        assertEquals(listOf(fresh),normal.recheck(subject,listOf(fresh),now))
        assertTrue(links.isEmpty())
        val renewed=normal.recheck(subject,listOf(old),now).single()
        assertEquals(now,renewed.checked)
        assertEquals("Photographer",renewed.artist)
        assertEquals(1,links.size)
        val unavailable=PlaceSources { throw SocketTimeoutException() }
        assertEquals(listOf(old),unavailable.recheck(subject,listOf(old),now))
        assertEquals(listOf(PlaceIssue.TIMEOUT),unavailable.failures)
        assertTrue(PlaceSources { commonsPage("CC BY-NC 4.0") }.recheck(subject,listOf(old),now).isEmpty())
        assertTrue(PlaceSources { commonsPage(sha="new") }.recheck(subject,listOf(old),now).isEmpty())
    }
    @Test fun rejectAdjacentStationsTenantsAndUnrelatedSubjectsInTheSameCategory() {
        val rail=PhotoSubject("Q13","泉州","泉州站",setOf("Quanzhou Railway Station","Quanzhou"),kind="station")
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("Entry of Quanzhou East Station.jpg","泉州东站进站口").check(rail).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("泉州站广场.jpg",categories=setOf("Fast food restaurants in China")).check(rail).error)
        val east=rail.copy(name="泉州东站",files=listOf("Entry of Quanzhou East Station.jpg"))
        assertTrue(claim("Entry of Quanzhou East Station.jpg","泉州东站进站口").check(east).score>0)
        val temple=PhotoSubject("Q42","大同","悬空寺",setOf("Hanging Temple"),setOf("Hanging Temple"))
        val landscape=claim("Heng Shan seen from the Hanging Temple.jpg",categories=temple.categories)
        assertEquals(PlaceIssue.WRONG_SUBJECT,landscape.check(temple).error)
        val school=PhotoSubject("Q43","厦门","厦门大学",setOf("Xiamen University"),setOf("Xiamen University"))
        val event=claim("Foreign lecture.jpg","Course ".repeat(35)+"Xiamen University",school.categories)
        assertEquals(PlaceIssue.WRONG_SUBJECT,event.check(school).error)
        val museum=PhotoSubject("Q44","绍兴","绍兴博物馆",setOf("绍兴博物馆"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("绍兴博物馆老馆.jpg").check(museum).error)
    }
    @Test fun anEmbeddedCoverAndAReusedFileCountOnlyOnceAcrossUrlVariants() {
        val old="https://commons.wikimedia.org/wiki/File:Lake_Hall.jpg"
        val coded="https://commons.wikimedia.org/wiki/File:Lake%20Hall.jpg"
        val cover=PublicCover("Q1","covers61/Q1.jpg","Lake Hall.jpg","A","CC BY 4.0","",old,
            700,"e".repeat(64),2024,"City","a".repeat(40),"M15")
        val renamed=example("Main Stair.jpg")
        assertTrue(old.samePublicSource(coded))
        assertFalse("invalid".samePublicSource("unrelated"))
        assertFalse(old.samePublicSource("https://invalid.test/wiki/File:Lake_Hall.jpg"))
        val site=site("Lake Hall","museum","w41").option()
        val subject=PhotoSubject("Q1","Woodland",site.name,emptySet(),publicPoint=site.point)
        val osm=cover.copy(entity="w41")
        assertTrue(osm.appliesTo(site,subject))
        assertTrue(osm.appliesTo(site,subject.copy(entity="w41")))
        assertFalse(osm.appliesTo(site.copy(id="w42"),subject))
        assertFalse(osm.appliesTo(site.copy(entity="Q2"),subject))
        assertFalse(osm.appliesTo(null,subject))
        assertFalse(osm.appliesTo(site,subject.copy(publicPoint=GeoPoint(0.0,0.0))))
        assertTrue(cover.appliesTo(site,subject))
        assertFalse(cover.appliesTo(site,subject.copy(entity="Q2")))
        assertTrue(osm.samePicture(renamed.copy(sourceHash=cover.originalSha1,entity="Q9")))
        assertEquals(1,listOf(renamed.copy(sourceId="M15",entity="Q9")).visibleImages(null,osm))
        assertTrue(cover.samePicture(renamed.copy(sourceId="M15")))
        assertTrue(cover.samePicture(renamed.copy(sourceHash=cover.originalSha1)))
        assertTrue(cover.samePicture(renamed.copy(image=cover.sha256)))
        assertTrue(cover.samePicture(renamed.copy(page=coded)))
        assertTrue(cover.samePicture(claim("East Room.jpg").copy(id="M15")))
        assertFalse(cover.samePicture(renamed))
        assertEquals(1,listOf(renamed.copy(page=coded)).visibleImages(old,cover))
        assertEquals(2,listOf(renamed.copy(sourceHash=cover.originalSha1),renamed).visibleImages(null,cover))
        assertEquals(3,listOf(renamed).visibleImages("https://commons.wikimedia.org/wiki/File:West_Lake.jpg",cover))
        assertEquals(0,emptyList<OpenPhoto>().visibleImages(null,null))
    }

    @Test fun portraitAndLandscapePairsNeedCorroboratingCaptureEvidence() {
        val a=example("Lake morning 01.jpg").copy(sourceId="M43",shotYear=2024,visualHash=0,toneHash=0)
        val b=example("Lake morning 02.jpg").copy(sourceId="M45",shotYear=2024,visualHash=0xFF_FFF,
            toneHash=0xFFF,width=480,height=640)
        assertTrue(a.samePicture(b))
        assertTrue(b.samePicture(a))
        assertEquals(listOf(a),listOf(a,b).distinctPictures())
        assertFalse(a.samePicture(b.copy(sourceId="M413")))
        assertFalse(a.samePicture(b.copy(artist="Another photographer")))
        assertFalse(a.samePicture(b.copy(entity="Q2")))
        assertFalse(a.samePicture(b.copy(shotYear=null)))
        assertFalse(a.samePicture(b.copy(shotYear=2025)))
        assertFalse(a.samePicture(b.copy(width=640,height=480)))
        assertFalse(a.samePicture(b.copy(file="Lake evening 02.jpg")))
        assertFalse(a.samePicture(b.copy(file="Lake morning 17.jpg")))
        assertFalse(a.samePicture(b.copy(toneHash=Long.MAX_VALUE)))
        assertFalse(a.samePicture(b.copy(visualHash=Long.MAX_VALUE)))
    }

    @Test fun dedupCatchesFileHashAndVisualCopies() {
        val base=example("A B.jpg").copy(visualHash=0L,sourceId="M43",sourceHash="123")
        assertTrue(base.samePicture(example("A_B.JPG")))
        assertTrue(base.samePicture(example("C.jpg").copy(image=base.image)))
        assertTrue(base.samePicture(example("D.jpg").copy(sourceHash="123")))
        assertTrue(base.samePicture(example("E.jpg").copy(sourceId="M43")))
        assertTrue(base.samePicture(example("F.jpg").copy(visualHash=15L)))
        assertFalse(base.samePicture(example("G.jpg").copy(visualHash=Long.MAX_VALUE)))
        assertEquals(-1L,differenceHash(IntArray(72) { 72-it }))
        assertEquals(0L,differenceHash(IntArray(72) { it }))
    }
    @Test fun outsideViewsArtifactsAndUnverifiedNamesakesAreNotVenuePhotos() {
        val site=PhotoSubject("Q7","Lakeside","River Tower",setOf("River Tower"),setOf("River Tower"))
        val remote=claim("Park from the River Tower.jpg",categories=site.categories)
        assertEquals(PlaceIssue.WRONG_SUBJECT,remote.check(site).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,claim("Utsikt.jpg","View from the River Tower",site.categories).check(site).error)
        assertTrue(claim("River Tower viewed from Hill Park.jpg",categories=site.categories).check(site).score>0)
        assertTrue(claim("River Tower.jpg","View from below onto the River Tower",site.categories).check(site).score>0)
        assertFalse(realSceneFile("Guide to the River Tower.jpg"))
        assertFalse(realSceneFile("新建名楼计划草图.jpg"))
        val carving=claim("天河峰摩崖古石刻.jpg",categories=setOf("天河峰"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,carving.check(PhotoSubject("Q8","泉州","天河峰",setOf("天河峰"))).error)
        val museum=PhotoSubject("Q12","Rivertown","Glass Museum",setOf("Glass Museum"))
        val vase=claim("Rivertown Glass Museum.jpg",categories=setOf("Collections of the Glass Museum"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,vase.check(museum).error)
        val directional=claim("Bei Shan Si.jpg",categories=site.categories).copy(depicts=setOf("Q7"))
        assertEquals(PlaceIssue.WRONG_SUBJECT,directional.check(site).error)
    }

    @Test fun imageSamplerRejectsBlankDataAndToleratesTinyPixelChanges() {
        assertNull(samplePhoto(IntArray(72),9,8))
        assertNull(samplePhoto(IntArray(72) { -1 },9,8))
        val pixels=IntArray(18*16) { i -> -0x1000000 or ((20+(i%18)*10)*0x010101) }
        val original=checkNotNull(samplePhoto(pixels,18,16))
        pixels[9]=pixels[8]
        assertEquals(original, samplePhoto(pixels,18,16))
        val first=example("one.jpg").copy(visualHash=0L,toneHash=0L)
        assertTrue(first.samePicture(example("two.jpg").copy(visualHash=511L,toneHash=15L)))
        assertFalse(first.samePicture(example("three.jpg").copy(visualHash=511L,toneHash=Long.MAX_VALUE)))
    }

    @Test fun cityRecognitionKeepsOrderAndDoesNotTruncateLongTrips() {
        val names=listOf("福州","杭州","泉州","洛阳","昆明","郑州","兰州","京山","北京")
        val cities=CityMentions(names.associateWith { it } + mapOf("北京市" to "北京","beijing" to "北京"))
        assertEquals(names.take(7),cities.find("福州、杭州、泉州、洛阳、昆明、郑州、兰州、郑州"))
        assertEquals(listOf("北京"),cities.find("北京山野散步 · Beijing · 北京市"))
        assertTrue(cities.find("mybeijingtest 一家人出去玩").isEmpty())
        assertEquals(listOf("北京","泉州"),cities.find("Beijing → 泉州"))
    }

    @Test fun forecastsReuseOneHourAndDoNotFabricateIncompleteDays() {
        val now=10_000_000L
        assertTrue(freshForecast(now,now-3_599_999,false))
        assertFalse(freshForecast(now,now-3_600_000,false))
        assertFalse(freshForecast(now,now+1,false))
        assertFalse(freshForecast(now,now,true))
        val source=Json.parseToJsonElement("""{"daily":{"time":["2026-01-01","2026-01-02","2026-01-03","2026-01-04"],
            "temperature_2m_min":[4,12,6,5],"temperature_2m_max":[17,9,18,15],
            "precipitation_probability_max":[22,30,null,111]}}""").jsonObject
        val readings=forecastRows(source,"Europe/Paris")
        assertEquals(1,readings.size)
        val date=readings.keys.single()
        val instant=Instant.parse("2026-01-01T11:05:00Z").toEpochMilli()
        val result=readings.values.single().result("Paris",date,instant,true)
        assertTrue(result.text.contains("22%"))
        assertTrue(result.text.contains("12:05"))
        assertEquals(22,result.rainProbability)
        assertEquals("Europe/Paris",result.zoneId)
        assertEquals("Paris",result.city)
        assertEquals(date,result.date)
        assertEquals(4.0,result.lowCelsius)
        assertEquals(17.0,result.highCelsius)
        assertTrue(result.cached)
        val summer=readings.values.single().result("Paris",date,Instant.parse("2026-07-01T11:05:00Z").toEpochMilli(),false)
        assertTrue(summer.text.contains("13:05"))
        assertTrue(forecastRows(JsonObject(emptyMap()),"Asia/Shanghai").isEmpty())
    }

    @Test fun crowdedDocumentsAreNotVenuePhotosAndSmallSignsCanStay() {
        assertEquals(TextDecision.KEEP,TextCoverage(1,5,1,1).decision)
        assertEquals(TextDecision.KEEP,TextCoverage(0,0,0,0).decision)
        assertEquals(TextDecision.LOWER,TextCoverage(3,28,8,4).decision)
        assertEquals(TextDecision.EXCLUDE,TextCoverage(15,140,26,4).decision)
        assertEquals(TextDecision.EXCLUDE,TextCoverage(1,4,26,26).decision)
        assertEquals(TextDecision.EXCLUDE,TextCoverage(2,12,5,3,mutedPanel=true).decision)
        assertEquals(TextDecision.LOWER,TextCoverage(2,12,5,3,mutedPanel=false).decision)
        assertEquals(TextDecision.KEEP,TextCoverage(2,12,1,1,mutedPanel=true).decision)
    }

    @Test fun rejectObjectMontagesAndVehiclesButKeepStationExits() {
        val venue=PhotoSubject("Q4","河源","桥山公园",setOf("Bridge Hill Park"),setOf("Bridge Hill Park"))
        for (file in listOf("A pigeon in Bridge Hill Park.jpg","A girl in Bridge Hill Park.jpg",
            "Bridge Hill Park under construction.jpg","Bridge Hill Park LEGO art.jpg",
            "Antique photograph of Bridge Hill Park.jpg")) {
            assertEquals(file,PlaceIssue.WRONG_SUBJECT,claim(file,categories=setOf("Bridge Hill Park")).check(venue).error)
        }
        val station=PhotoSubject("Q5","河源","河源东站",setOf("Heyuan East Railway Station"),
            categories=setOf("Heyuan East Railway Station"),kind="station")
        for (label in listOf("CRH6F-A at Heyuan East Railway Station.jpg","CRH2A train passing Heyuan East Railway Station.jpg",
            "Ballastless track in Heyuan East Railway Station.jpg","Sculptures on Heyuan East Railway Station Square.jpg"))
            assertEquals(label,PlaceIssue.WRONG_SUBJECT,claim(label,categories=station.categories).check(station).error)
        assertNull(claim("河源东站出站口.JPG",categories=station.categories).check(station).error)
        assertNull(claim("Main building of Heyuan East Railway Station.jpg",categories=station.categories).check(station).error)
    }

    @Test fun olderStationExteriorNeedsExplicitSiteEvidenceAndKeepsItsAgePenalty() {
        val station=PhotoSubject("Q8","新河","新河东站",setOf("Xinhe East Railway Station"),
            categories=setOf("Xinhe East Railway Station"),kind="station")
        val current=claim("Front face of Xinhe East Railway Station.jpg",categories=station.categories)
        val old=current.copy(year=java.time.Year.now().value-13)
        assertNull(old.check(station).error)
        assertTrue(old.check(station).score<current.check(station).score)
        assertEquals(PlaceIssue.WRONG_SUBJECT,old.copy(categories=emptySet()).check(station).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,old.copy(file="Platform of Xinhe East Railway Station.jpg").check(station).error)
        assertEquals(PlaceIssue.WRONG_SUBJECT,current.copy(description="旧站房，拆除前").check(station).error)
    }

    @Test fun genericSkylineCaptionDoesNotResolveCompetingLandmarks() {
        val tower=PhotoSubject("Q9","西城","西城塔",setOf("Xicheng Tower"),categories=setOf("Xicheng Tower"))
        val mixed=claim("Xicheng Tower 2024.jpg",categories=tower.categories+"Xicheng Convention Center")
        assertEquals(PlaceIssue.WRONG_SUBJECT,mixed.check(tower).error)
        assertNull(mixed.copy(depicts=setOf("Q9")).check(tower).error)
        assertNull(mixed.copy(categories=tower.categories+"Towers in Xicheng").check(tower).error)
    }

    @Test fun retrievalPrioritisesQualifiedShortNamesWithoutLooseningFinalIdentity()=runBlocking {
        val calls=mutableListOf<String>()
        suspend fun run(city:String,name:String,match:String,official:String,scope:String=city):SubjectMatch {
            calls.clear()
            val source=PlaceSources { link ->
                val value=when {
                    "action=wbsearchentities" in link -> {
                        calls.add(java.net.URLDecoder.decode(link.substringAfter("&search="),"UTF-8"))
                        """{"search":[{"id":"Q32","label":"$match","description":"$scope landmark"}]}"""
                    }
                    "action=wbgetentities" in link -> """{"entities":{"Q32":{"id":"Q32",
                        "labels":{"en":{"value":"$official"}},"claims":{"P625":[{"mainsnak":{"datavalue":{
                        "value":{"latitude":24.91,"longitude":118.59,"globe":"http://www.wikidata.org/entity/Q2"}
                        }}}]}}}}"""
                    else -> "{}"
                }
                Json.parseToJsonElement(value).jsonObject
            }
            return source.locate(city,name,center,null,absent,null)
        }
        assertEquals("Q32",run("云城","古塔","云城古塔","云城古塔").selected?.id)
        assertEquals(listOf("云城古塔"),calls)
        assertNull(run("云城","古塔","东郡古塔","东郡古塔").selected)
        assertEquals(listOf("云城古塔","古塔"),calls)
        assertEquals("Q32",run("Woodland","Musée de Test","Musee de Test","Musée de Test").selected?.id)
        assertNull(run("Woodland","Musée de Test","Musee de Test","Musee de Test").selected)
        assertNull(run("Woodland","Musée de Test","Musee de Test","Musée de Test","elsewhere").selected)
    }

    @Test fun interruptedQualifiedSearchCannotTurnAnotherCityIntoAFinalAnswer()=runBlocking {
        val searches=mutableListOf<String>()
        suspend fun match(interrupted:Boolean):SubjectMatch {
            searches.clear()
            val source=PlaceSources { url ->
                val value=when {
                    "wikipedia.org" in url -> """{"query":{"pages":{"1":{"pageid":1,"title":"古塔",
                        "pageprops":{"wikibase_item":"Q61","disambiguation":""}}}}}"""
                    "action=wbsearchentities" in url -> {
                        val text=java.net.URLDecoder.decode(url.substringAfter("&search="),"UTF-8")
                        searches.add(text)
                        if(text=="云城古塔" && interrupted) throw SourceFailure(PlaceIssue.SEARCH_BUSY,200_000L)
                        if(text=="云城古塔") """{"search":[]}""" else """{"search":[{"id":"Q77","label":"古塔"}]}"""
                    }
                    else -> """{"entities":{"Q77":{"id":"Q77","labels":{"zh":{"value":"古塔"}},
                        "claims":{"P625":[{"mainsnak":{"datavalue":{"value":{"latitude":38.77,"longitude":111.1,
                        "globe":"http://www.wikidata.org/entity/Q2"}}}}]}}}}"""
                }
                Json.parseToJsonElement(value).jsonObject
            }
            return source.locate("云城","古塔",center,null,absent,null)
        }
        val pending=match(true)
        assertEquals(listOf("云城古塔","古塔"),searches)
        assertEquals(PlaceIssue.SEARCH_BUSY,pending.location)
        assertNull(pending.selected)
        assertNull(pending.gallery)
        val complete=match(false)
        assertEquals(PlaceIssue.OTHER_CITY,complete.location)
        assertNull(complete.selected)
    }

    @Test fun selectedIdentityCanChangeOnlyAfterAnExplicitDisambiguation()=runBlocking {
        val venue=site("临江寺","place_of_worship","w32",q="Q45")
        val pattern=site("临江寺","temple","Q46",GeoPoint(24.91012,118.59),q="Q46")
            .copy(commons="Category:Example Temple")
        assertTrue(venue.alternativeIdentity(pattern))
        assertFalse(venue.alternativeIdentity(pattern.copy(area="北区")))
        assertFalse(venue.alternativeIdentity(pattern.copy(point=GeoPoint(24.919,118.59))))
        assertFalse(venue.alternativeIdentity(pattern.copy(name="临江寺东门")))
        assertFalse(venue.alternativeIdentity(pattern.copy(kind="restaurant")))
        val local=LocalResolution(venue,listOf(venue),PlaceIssue.READY,alternative=pattern)
        val urls=mutableListOf<String>()
        suspend fun test(disambiguation:Boolean):SubjectMatch {
            urls.clear()
            val source=PlaceSources { link ->
                urls.add(link)
                if (disambiguation && link.endsWith("ids=Q45"))
                    Json.parseToJsonElement("""{"entities":{"Q45":{"id":"Q45","claims":{"P31":[{"mainsnak":{"datavalue":{"value":{"id":"Q4167410"}}}}]}}}}""").jsonObject
                else throw SourceFailure(PlaceIssue.TIMEOUT)
            }
            return source.locate("泉州","临江寺",center,null,local,null)
        }
        val outage=test(false)
        assertEquals("Q45",outage.gallery?.entity)
        assertTrue(urls.none { it.endsWith("ids=Q46") })
        val verified=test(true)
        assertEquals(venue.point,verified.selected?.point)
        assertEquals(venue.id,verified.selected?.id)
        assertEquals("Q46",verified.gallery?.entity)
        assertEquals(setOf("Example Temple"),verified.gallery?.categories)
        assertTrue(urls.any { it.endsWith("ids=Q46") })
    }

    @Test fun nativeScriptNamesRemainAvailableWhenTheEncyclopediaIsDown()=runBlocking {
        assertEquals("ko",sourceLanguage("서울역",null))
        assertEquals("ja",sourceLanguage("神社","Asia/Tokyo"))
        assertEquals("zh",sourceLanguage("寺庙","Asia/Shanghai"))
        assertEquals("ja",sourceLanguage("お城",null))
        assertEquals("th",sourceLanguage("วัด",null))
        assertEquals("el",sourceLanguage("Μουσείο",null))
        val log=mutableListOf<String>()
        val source=PlaceSources { url ->
            log.add(url)
            when {
                "action=wbgetentities" in url -> Json.parseToJsonElement("""{"entities":{"Q71":{
                    "id":"Q71","labels":{"ko":{"value":"도시궁"},"en":{"value":"City Palace"}},
                    "claims":{"P625":[{"mainsnak":{"datavalue":{"value":{
                    "latitude":24.91,"longitude":118.59,"globe":"http://www.wikidata.org/entity/Q2"}}}}]}}}}""").jsonObject
                "action=wbsearchentities" in url -> Json.parseToJsonElement("""{"search":[{"id":"Q71","label":"도시궁"}]}""").jsonObject
                else -> throw SocketTimeoutException()
            }
        }
        val match=source.locate("서울","도시궁",center,null,absent,null)
        assertEquals("Q71",match.selected?.id)
        assertTrue(log.any { "language=ko&uselang=ko" in it })
        assertTrue(log.any { "%7Cko&props" in it && "%7Ckowiki&ids" in it })
        assertEquals(3,log.size)
    }

    @Test fun anUnproductiveSingleBatchCanTryOneOtherFileOrdering()=runBlocking {
        val mock=commonsPage().getValue("query").jsonObject.getValue("pages").jsonObject.getValue("340").jsonObject
        val subject=PhotoSubject("Q441","Paris","Landmark",setOf("Paris Landmark"),setOf("Landmark in Paris"),
            publicPoint=center)
        fun files(start:Int,same:Boolean)=buildJsonObject {
            putJsonObject("query") {
                putJsonObject("pages") {
                    for (i in start until start+10) {
                        val raw=mock.toString().replace("340",i.toString())
                            .replace("Paris Landmark","Paris Landmark $i").replace("Paris_Landmark","Paris_Landmark_$i")
                        val item=Json.parseToJsonElement(raw).jsonObject
                        val coords=buildJsonArray { addJsonObject {
                            put("lat",if (same) 35.0 else i*0.01)
                            put("lon",110.0)
                        } }
                        put(i.toString(),JsonObject(item+("coordinates" to coords)))
                    }
                }
            }
            putJsonObject("continue") { put("gcmcontinue","page "+start); put("continue","gcmcontinue||") }
        }
        suspend fun run(same:Boolean,data:PhotoSubject):List<String> {
            val requests=mutableListOf<String>()
            val source=PlaceSources { url ->
                requests.add(url)
                when {
                    "gcmsort=timestamp" in url -> commonsPage()
                    "generator=categorymembers" !in url -> JsonObject(emptyMap())
                    "gcmcontinue=" in url -> files(20,same)
                    else -> files(10,same)
                }
            }
            var count=0
            source.photos(data,emptySet(),1,{count}) { _,_ -> count++ }
            return requests
        }
        val useful=run(true,subject)
        assertEquals(3,useful.size)
        assertTrue("gcmnamespace=6&gcmsort=timestamp&gcmdir=desc" in useful.last())
        assertFalse("gcmcontinue=" in useful.last())
        assertFalse(run(false,subject).any { "gcmsort=" in it })
        assertFalse(run(true,subject.copy(entity="w134")).any { "gcmsort=" in it })
    }

    @Test fun cachedBatchesReuseOnlyCompleteUnexpiredRowsWithTheSameSchema() {
        val temp=org.junit.rules.TemporaryFolder()
        temp.create()
        try {
            val index=PublicRecords.index(temp.root)
            val root="https://www.wikidata.org/w/api.php?action=wbgetentities&languages=zh&props=claims&ids="
            val a=checkNotNull(PublicRecords.request(URI(root+"Q11%7CQ12")))
            val b=checkNotNull(PublicRecords.request(URI(root+"Q13")))
            val wanted=checkNotNull(PublicRecords.request(URI(root+"Q13%7CQ11")))
            fun entities(vararg ids:String)=buildJsonObject {
                putJsonObject("entities") { ids.forEach { putJsonObject(it) { put("id",it) } } }
            }
            val x="a".repeat(64)
            val y="b".repeat(64)
            val items=mutableMapOf(x to (100L to entities("Q11","Q12")),y to (180L to entities("Q13")))
            fun load(spec:PublicRecords=wanted,now:Long=190)=spec.assemble(index,now,100) { items[it] }
            assertNull(load())
            a.remember(index,x,100,items.getValue(x).second)
            assertNull(load())
            b.remember(index,y,180,items.getValue(y).second)
            assertEquals(entities("Q13","Q11"),load())
            assertTrue(index.length()<=8192*72L)
            assertNull(load(now=200))
            assertNull(load(now=179))
            val different=checkNotNull(PublicRecords.request(URI(root.replace("zh","en")+"Q13%7CQ11")))
            assertNull(load(different))
            items[x]=105L to entities("Q11")
            assertNull(load())
            items[x]=100L to entities("Q14")
            assertNull(load())
            items.remove(x)
            assertNull(load())
            assertNull(PublicRecords.request(URI(root+"Q13%7Cother")))
            assertNull(PublicRecords.request(URI(root.replace("www.wikidata.org","other.test")+"Q11")))
        } finally { temp.delete() }
    }

    @Test fun directPhotoLookupCanUseAnExistingCategoryWithoutLosingItsLicenseOrRevocation() {
        val temp=org.junit.rules.TemporaryFolder()
        temp.create()
        try {
            val index=PublicRecords.index(temp.root)
            val base="https://commons.wikimedia.org/w/api.php?format=json&maxlag=5&action=query&"+METADATA
            val category=checkNotNull(PublicRecords.request(URI(base+"&generator=categorymembers&gcmtitle=Category%3ALake")))
            val direct=checkNotNull(PublicRecords.request(URI(base+"&titles=File%3ALake_Hall.jpg")))
            val origin="1".repeat(64)
            val replacement="2".repeat(64)
            val old=Json.parseToJsonElement("""{"query":{"pages":{"33":{"pageid":33,"title":"File:Lake Hall.jpg",
                "imageinfo":[{"extmetadata":{"LicenseShortName":{"value":"CC BY 4.0"}}}]}}}}""").jsonObject
            val removed=Json.parseToJsonElement("""{"query":{"pages":{"-1":{"title":"File:Lake Hall.jpg","missing":""}}}}""").jsonObject
            val data=mapOf(origin to (30L to old),replacement to (40L to removed))
            fun fetch(query:PublicRecords=direct)=query.assemble(index,60,100) { data[it] }
            category.remember(index,origin,30,old)
            assertEquals(old,fetch())
            assertNull(fetch(category))
            assertNull(fetch(checkNotNull(PublicRecords.request(URI(base+"&titles=File%3ALake_hall.jpg")))))
            assertNull(PublicRecords.request(URI(base.replace("iiurlwidth=960","iiurlwidth=640")+"&titles=File%3ALake_Hall.jpg")))
            direct.remember(index,replacement,40,removed)
            assertTrue(category.remember(index,origin,30,old))
            assertNull(fetch())
            assertTrue(index.delete())
            assertNull(fetch())
        } finally { temp.delete() }
    }

    @Test fun aFreshFileCanReplaceOlderEvidenceButNotChangeAQueryPageOrReviveAPhoto() {
        val temp=org.junit.rules.TemporaryFolder()
        temp.create()
        try {
            val fp=PublicRecords.index(temp.root)
            val base="https://commons.wikimedia.org/w/api.php?format=json&maxlag=5&action=query&"+METADATA
            val group=checkNotNull(PublicRecords.request(URI(base+"&generator=categorymembers&gcmtitle=Category%3ALake")))
            val single=checkNotNull(PublicRecords.request(URI(base+"&titles=File%3ANorth.jpg")))
            val full=Json.parseToJsonElement("""{"continue":{"gcmcontinue":"abc"},"query":{"pages":{
             "1":{"pageid":1,"title":"File:North.jpg","imageinfo":[{"sha1":"old"}]},
             "2":{"pageid":2,"title":"File:Lower.jpg","imageinfo":[{"sha1":"unchanged"}]}}}}""").jsonObject
            fun file(id:String)=Json.parseToJsonElement("""{"query":{"pages":{"$id":{
                "pageid":$id,"title":"File:North.jpg","imageinfo":[{"sha1":"new"}]}}}}""").jsonObject
            val r1="e".repeat(64)
            val r2="c".repeat(64)
            val packets=mutableMapOf(r1 to (100L to full),r2 to (115L to file("1")))
            fun refresh()=group.refreshedPage(fp,130,100,full) { packets[it] }
            assertFalse(group.remember(fp,r1,100,full))
            assertFalse(single.remember(fp,r2,115,file("1")))
            assertTrue(group.remember(fp,r1,100,full))
            val updated=checkNotNull(refresh())
            assertEquals(full["continue"],updated["continue"])
            assertTrue("unchanged" in updated.toString() && "new" in updated.toString() && "old" !in updated.toString())
            packets[r2]=115L to file("3")
            assertNull(refresh())
            packets.remove(r2)
            assertNull(refresh())
        } finally { temp.delete() }
    }

    @Test fun allSearchRoutesShareThePauseWithoutBlockingLicenseChecks() {
        val host="commons.wikimedia.org"
        fun scope(value:String)=sourceService(URI("https://"+host+"/w/api.php?format=json&"+value))
        for (query in listOf("generator=search","generator=geosearch","list=search&limit=8","action=wbsearchentities"))
            assertEquals(host+"/search",scope(query))
        for (query in listOf("generator=categorymembers","action=wbgetentities","prop=imageinfo","titles=generator%3Dsearch"))
            assertEquals(host,scope(query))
        val code="cirrussearch-too-busy-error"
        val response=buildJsonObject { putJsonObject("error") { put("code",code) } }
        assertEquals(code,apiError(response))
        assertEquals("other",apiError(buildJsonObject { putJsonObject("error") { put("code","bad code") } }))
        assertNull(apiError(JsonObject(emptyMap())))
        val now=10_000_000L
        val a=servicePause(PlaceIssue.SEARCH_BUSY,0,503,null,now)
        val b=servicePause(PlaceIssue.SEARCH_BUSY,1,503,null,now)
        assertTrue(a>=now+180_000 && b>=now+2*(a-now))
        assertTrue(servicePause(PlaceIssue.SEARCH_BUSY,0,503,"7200",now)>=now+7_200_000)
        val state=PlaceSources { error("unused") }
        state.failed(SocketTimeoutException())
        state.failed(SourceFailure(PlaceIssue.SEARCH_BUSY,b,503))
        state.failed(SourceFailure(PlaceIssue.UNAVAILABLE,now+1_000))
        assertEquals(PlaceIssue.SEARCH_BUSY,state.primaryFailure)
        assertEquals(b,state.retryAt)
    }

    @Test fun deniedSourcesAndRemovedImagesDoNotLoopInAutomaticRetries() {
        val now=100_000L
        for (status in listOf(401,403,451)) {
            val issue=responseIssue(status,true)
            assertEquals(PlaceIssue.DECLINED,issue)
            assertFalse(issue.retryableMedia())
            assertTrue(servicePause(issue,0,status,null,now)>=now+DAY_MS)
            assertTrue(servicePause(issue,0,status,"172800",now)>=now+2*DAY_MS)
        }
        assertEquals(PlaceIssue.DECLINED,responseIssue(400,false))
        assertEquals(PlaceIssue.LIMITED,responseIssue(429,false))
        assertEquals(PlaceIssue.UNAVAILABLE,responseIssue(502,false))
        val source=PlaceSources { error("unused") }
        for (status in listOf(404,410)) {
            val issue=responseIssue(status,true)
            assertEquals(PlaceIssue.NO_IMAGE,issue)
            assertFalse(issue.retryableMedia())
            source.failed(SourceFailure(issue,status=status))
        }
        assertNull(source.primaryFailure)
        assertEquals(2,source.rejected)
        assertEquals(PlaceIssue.NO_IMAGE,source.largestIssue)
    }

    @Test fun clearingPublicMediaInvalidatesPendingWritesButNotNewLookups()=runBlocking {
        val writes=CacheWrites()
        val old=writes.generation()
        val messages=mutableListOf<String>()
        val waiting=CompletableDeferred<Unit>()
        val inFlight=async {
            waiting.await()
            try {
                writes.save(old) { messages.add("old") }
                false
            } catch (_:ClearedPublicCache) { true }
        }
        writes.save(old) { messages.add("existing") }
        writes.clear { messages.clear() }
        waiting.complete(Unit)
        assertTrue(inFlight.await())
        writes.save(writes.generation()) { messages.add("new") }
        assertEquals(listOf("new"),messages)
    }

    @Test fun wrongBytesCannotMasqueradeAsAValidPublicFile() {
        val sample=java.io.File.createTempFile("public-thumb-test-",".bin")
        try {
            val bytes=byteArrayOf(1,2,3,4,5)
            val hash=bytes.fingerprint()
            sample.writeBytes(bytes)
            assertTrue(PhotoCache.intact(sample,hash,true))
            val time=sample.lastModified()
            sample.writeBytes(byteArrayOf(5,4,3,2,1))
            assertTrue(sample.setLastModified(time+5000))
            assertFalse(PhotoCache.intact(sample,hash,true))
            assertFalse(PhotoCache.intact(sample,hash,false))
            sample.writeBytes(bytes)
            assertTrue(sample.setLastModified(time+10000))
            assertTrue(PhotoCache.intact(sample,hash,true))
        } finally { sample.delete() }
    }

    @Test fun pendingAndFormerRailwayFacilitiesAreNotPassengerStops() {
        val planned=site("高桥东（建设中）","station",aliases=listOf("高桥东站"))
        val reserved=site("高桥东（暂名，预留）","metro",aliases=listOf("高桥东站"))
        assertNull(resolveLocal("高桥","高桥东站",listOf(planned,reserved)).chosen)
        for (description in listOf("高桥市已停运的铁路车站","former railway station in Gaoqiao",
            "Guangzhou freight only railway station","高桥市建设中的车站")) {
            val page=LinkedPlace("Q101",setOf("高桥东站"),listOf(center),"https://www.wikidata.org/wiki/Q101",context=description)
            assertNull(description,chooseSubject("高桥","高桥东站",center,null,absent,null,listOf(page)).selected)
        }
    }

    @Test fun queueStopsWithoutProgressAndNeverIgnoresServerDates() {
        val now=10_000_000L
        val issue=PlaceIssue.SEARCH_BUSY
        fun retry(misses:Int,floor:Long=0L)=mediaRetryTime("city|place",issue,PlaceIssue.READY,now,floor,misses)
        val partial=PlaceDiagnostics(PlaceIssue.READY,PlaceIssue.SUBJECT_ONLY,issue,checked=now,
            retryAt=retry(1),pictures=1)
        assertEquals(retry(1),partial.automaticRetry(now,3))
        assertNull(partial.automaticRetry(now,1))
        assertFalse(partial.mediaRetryDue(partial.retryAt-1,3))
        assertTrue(partial.mediaRetryDue(partial.retryAt,3))
        assertFalse(partial.mediaRetryDue(partial.retryAt,1))
        assertFalse(partial.copy(media=PlaceIssue.NO_LICENSE).mediaRetryDue(partial.retryAt,3))
        assertFalse(partial.copy(location=PlaceIssue.CONFLICT).mediaRetryDue(partial.retryAt,3))
        assertFalse(partial.copy(retryAt=now+DAY_MS).mediaRetryDue(now+2*DAY_MS,3))
        assertTrue(retry(3)>retry(2) && retry(2)>retry(1))
        assertTrue(retry(2,now+7_200_000)>=now+7_200_000)
        assertNull(partial.copy(retryAt=retry(9)).automaticRetry(now,3))
        assertTrue(partial.summary().contains("检索繁忙"))
        for (terminal in listOf(PlaceIssue.BRANCHES,PlaceIssue.NO_LICENSE,PlaceIssue.WRONG_SUBJECT,
            PlaceIssue.CONFLICT,PlaceIssue.DECODE,PlaceIssue.DISABLED,PlaceIssue.NO_IMAGE))
            assertNull(partial.copy(media=terminal).automaticRetry(now,3))
        assertNull(partial.copy(location=PlaceIssue.BRANCHES).automaticRetry(now,3))
    }

    @Test fun placeChangeTickCombinesOnlyTheRequestedPublicAndPrivateLocations()=runBlocking {
        val index=PlaceRevisions()
        val initial=index.version("one","shared")
        assertEquals(initial,index.revisions("one","shared").first())
        index.changed("two")
        assertEquals(initial,index.version("one","shared"))
        index.changed("shared")
        assertEquals(index.version("two","shared"),index.version("one","shared"))
        val after=index.version("one","shared")
        assertEquals(after,index.revisions("one","shared").first())
        index.changed("one")
        assertEquals(after,index.version("two","shared"))
        assertTrue(index.version("one","shared")>after)
        assertEquals(index.version("one","shared"),index.revisions("one",null).first())
        index.changed("another")
        assertEquals(index.version("one",null),index.revisions("one",null).first())
    }

    @Test fun individualRevisionsSurvivePauseEvictionAndClear()=runBlocking {
        val versions=PlaceRevisions(2)
        val flow=versions.revisions("a")
        val values=mutableListOf<Long>()
        val watching=launch(start=CoroutineStart.UNDISPATCHED) { flow.collect { values.add(it) } }
        repeat(8) { versions.changed("other-"+it) }
        yield()
        assertEquals(listOf(0L),values)
        versions.changed("a")
        yield()
        assertEquals(listOf(0L,9L),values)
        watching.cancelAndJoin()
        versions.changed("a")
        assertEquals(10L,flow.first())
        repeat(4) { versions.changed("other-"+it) }
        assertTrue(flow.first()>=10L)
        versions.clear()
        assertEquals(15L,flow.first())
        versions.changed(null)
        assertEquals(16L,versions.revisions(null).first())
        assertEquals(15L,flow.first())
    }

    @Test fun retryDatesAndOfflineErrorsAreDistinct() {
        val now=Instant.parse("2025-01-01T00:00:00Z").toEpochMilli()
        assertEquals(now+90_000,retryTime("90",now,12000))
        assertEquals(now+90_000,retryTime("Wed, 01 Jan 2025 00:01:30 GMT",now,12000))
        assertEquals(now+12_000,retryTime("n/a",now,12000))
        assertEquals(now+5_000,retryTime("0",now,12000))
        assertEquals(now+90_000,lookupRetry(PlaceIssue.TIMEOUT,PlaceIssue.READY,now,0))
        assertEquals(now+300_000,lookupRetry(PlaceIssue.LIMITED,PlaceIssue.READY,now,now+300_000))
        assertEquals(PlaceIssue.OFFLINE,UnknownHostException().placeIssue())
        assertEquals(PlaceIssue.TIMEOUT,SocketTimeoutException().placeIssue())
    }
}
