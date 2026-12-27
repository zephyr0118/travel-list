package com.example.tripexecutor

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import com.example.tripexecutor.ui.gallery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** All names come from the public test asset, never from an itinerary. Online
 * trials are opt-in and restricted to an isolated debug emulator. */
class PlaceEvidenceDeviceTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private fun isolated():Context {
        val ctx=instrumentation.targetContext
        assumeTrue(ctx.packageName.endsWith(".debug") && (Build.MODEL.contains("sdk",true) ||
            Build.HARDWARE in setOf("ranchu","goldfish")))
        return ctx
    }
    private fun sample(city:String,name:String)=ItemEntity("qa-"+UUID.randomUUID(),"public-places-qa",
        poolState=PoolState.TRIP_POOL,type=ItemType.SIGHTSEEING,title=name,city=city,
        createdAt="",updatedAt="",sortOrder=0)

    @Test fun currentDistrictAndConnectedRoadOnlySupplementExistingCoordinates()=runBlocking {
        val ctx=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val requests=PublicSources.requests.get()
        CityAtlas.index(ctx)
        Districts.load(ctx,"绍兴")
        val local=CityAtlas.match("绍兴","仓桥直街")
        val site=checkNotNull(local.chosen)
        assertEquals(PlaceIssue.REGION,local.issue)
        assertTrue(local.candidates.size>=2)
        assertTrue(local.sameStreet(ctx))
        assertTrue(PlaceAreas.agrees("绍兴",site,"Q42666"))
        assertFalse(PlaceAreas.agrees("绍兴",site,"Q208471"))
        assertFalse(PlaceAreas.agrees("绍兴市越城区",site,"Q42666"))
        val row=LinkedPlace("Q18651513",setOf(site.name),emptyList(),"https://www.wikidata.org/wiki/Q18651513",
            classes=setOf("Q34442"),countries=setOf("Q148"),parent="Q42666")
        val result=chooseSubject("绍兴",site.name,CityAtlas.center("绍兴"),null,local,null,listOf(row),
            oneStreet=local.sameStreet(ctx))
        assertEquals("Q18651513",result.gallery?.entity)
        assertEquals(site.point,result.selected?.point)
        assertEquals(site.id,result.selected?.id)
        assertEquals(PlaceIssue.REGION,result.location)
        assertTrue(result.candidates.none { it.id==row.id })
        assertEquals(requests,PublicSources.requests.get())
    }

    @Test fun releaseTablesResolveAliasesAndAdministrativeBoundaries()=runBlocking {
        val ctx=isolated()
        CityAtlas.index(ctx)
        assertNotNull(PhotoReview.load(ctx))
        assertTrue(PlaceAreas.all().any { it.level==4 })
        assertTrue(PlaceAreas.all().any { it.level==5 })
        assertTrue(PlaceAreas.all().any { it.level==6 })
        assertEquals("Europe/Paris",CityAtlas.forecastZone("Paris"))
        assertEquals("Asia/Hong_Kong",CityAtlas.forecastZone("香港"))
        assertEquals("Asia/Taipei",CityAtlas.forecastZone("台北"))
        assertEquals("Asia/Shanghai" to "CN",CityAtlas.temporalRegion("乌鲁木齐"))
        assertEquals("Asia/Shanghai" to "CN",CityAtlas.temporalRegion("福州市鼓楼区"))
        assertEquals("Asia/Hong_Kong" to "HK",CityAtlas.temporalRegion("香港"))
        assertEquals("Asia/Macau" to "MO",CityAtlas.temporalRegion("澳门"))
        assertEquals("Asia/Taipei" to "TW",CityAtlas.temporalRegion("台北"))
        assertEquals("Asia/Tokyo" to "JP",CityAtlas.temporalRegion("Tokyo"))
        assertEquals("Europe/Paris",CityAtlas.temporalRegion("Paris")?.first)
        assertEquals("America/New_York" to "US",CityAtlas.temporalRegion("纽约"))
        assertEquals(CityAtlas.temporalRegion("紐約"),CityAtlas.temporalRegion("New York"))
        assertEquals("Europe/London" to "GB",CityAtlas.temporalRegion("伦敦"))
        assertEquals("Asia/Bangkok" to "TH",CityAtlas.temporalRegion("曼谷"))
        assertNull(CityAtlas.temporalRegion("上海至东京"))
        assertNull(CityAtlas.temporalRegion("鼓楼区"))
        assertNull(CityAtlas.forecastZone("鼓楼区"))
        assertNull(CityAtlas.temporalRegion("南宁市大新县"))
        assertNull(CityAtlas.temporalRegion("大新县德天跨国瀑布"))
        for (district in listOf("大新县","崇左市大新县","广西壮族自治区崇左市大新县")) {
            assertEquals("Asia/Shanghai" to "CN",CityAtlas.temporalRegion(district))
            assertEquals("Asia/Shanghai",CityAtlas.forecastZone(district))
        }
        assertEquals("Asia/Hong_Kong" to "HK",CityAtlas.temporalRegion("湾仔区"))
        assertEquals("Asia/Hong_Kong",CityAtlas.forecastZone("香港湾仔区"))
        assertEquals("Asia/Macau",CityAtlas.forecastZone("澳门嘉模堂区"))
        assertEquals(CityAtlas.center("泉州"),CityAtlas.center("Quanzhou"))
        Districts.load(ctx,"平遥县")
        val station=CityAtlas.match("平遥县","平遥古城站")
        assertTrue(station.entrances.any { it.kind=="entrance" })
        assertTrue(station.entrances.any { it.kind=="exit" })
        val historic=CityAtlas.match("平遥县","平遥古城")
        assertFalse(historic.entrances.any { it in station.entrances })
    }

    @Test fun publishedNamesWorkForDifferentScriptsAndRegionsWithoutNetwork()=runBlocking {
        val ctx=isolated()
        val begin=PublicSources.requests.get()
        CityAtlas.index(ctx)
        val spellings=listOf(
            Triple("呼和浩特市","大召寺","Q1179294"), Triple("重庆市","釣魚城遺址","Q195821"),
            Triple("上海市","靜安寺","Q403189"), Triple("成都市","Museum of Sichuan","Q10924774"),
            Triple("大同市","阳高云林寺","Q10881233")
        )
        for ((city,query,entity) in spellings) {
            Districts.load(ctx,city)
            val match=CityAtlas.match(city,query,type=ItemType.SIGHTSEEING)
            assertEquals(query,entity,match.chosen?.entity)
            assertTrue(match.issue in setOf(PlaceIssue.READY,PlaceIssue.REGION))
            assertNotEquals(entity,CityAtlas.match(city,query+"附近",type=ItemType.SIGHTSEEING).chosen?.entity)
            assertNotEquals(entity,CityAtlas.match(city,query+"酒店",type=ItemType.HOTEL).chosen?.entity)
            assertNotEquals(entity,CityAtlas.match(city,query+"西馆",type=ItemType.SIGHTSEEING).chosen?.entity)
        }
        assertEquals(begin,PublicSources.requests.get())
    }

    @Test fun cityViewportCorrectionsNeverChangeAdministrationsOrPois()=runBlocking {
        val ctx=isolated()
        CityAtlas.index(ctx)
        val originals=PlaceAreas.all().associateBy { it.id }
        val views=PlaceAreas.forMap()
        assertEquals(originals.keys,views.map { it.id }.toSet())
        for ((name,ref,county) in listOf(Triple("福州市","g1810821","台江区"),
            Triple("日喀则市","g1279715","桑珠孜区"))) {
            val view=views.single { it.name==name && it.level==5 }
            val source=originals.getValue(view.id)
            assertEquals(ref,view.centerSource)
            assertEquals(source.id,source.centerSource)
            assertEquals(source.copy(center=view.center,centerSource=ref),view)
            assertTrue(view.center.metres(source.center)>10_000)
            val key=name+county
            assertTrue(checkNotNull(CountyGrids.proof(ctx,key)).contains(key,view.center))
        }
        Districts.load(ctx,"福州")
        val museum=checkNotNull(CityAtlas.resolve("福州","福州市博物馆"))
        assertEquals("w606130417",museum.id)
        assertNotEquals(views.single { it.name=="福州市" }.center,museum.point)
        assertNull(CityAtlas.resolve("福州","不存在的官方观景庭院"))
    }

    @Test fun publishedVenuesAndConflictingCountiesStaySeparateAcrossMapLoads()=runBlocking {
        val ctx=isolated()
        val begin=PublicSources.requests.get()
        CityAtlas.index(ctx)
        for (city in listOf("上饶","玉山县","上饶市玉山县")) {
            Districts.load(ctx,city)
            val mountain=CityAtlas.match(city,"三清山")
            assertEquals(PlaceIssue.REGION,mountain.issue)
            assertEquals("r13286411",mountain.chosen?.id)
            assertEquals("Q873358",mountain.chosen?.entity)
        }
        Districts.load(ctx,"重庆市")
        for (name in listOf("三清山","Mount Sanqing")) {
            val wrong=CityAtlas.match("重庆市",name)
            assertNull(wrong.chosen)
            assertEquals(PlaceIssue.OTHER_CITY,wrong.issue)
            assertTrue("Q873358" in wrong.excluded)
            assertNull(wrong.publicCover())
        }
        Districts.load(ctx,"吕梁市")
        val pair=CityAtlas.match("吕梁市","后土圣母庙")
        assertEquals(PlaceIssue.CONFLICT,pair.issue)
        assertEquals(setOf("汾阳市","石楼县"),pair.candidates.map { it.area }.toSet())
        assertNull(pair.chosen)
        for ((city,ref) in listOf("汾阳市" to "Q10917833","石楼县" to "Q10917834")) {
            Districts.load(ctx,city)
            assertEquals(ref,CityAtlas.resolve(city,"后土圣母庙")?.entity)
        }
        for ((town,label,id) in listOf(
            Triple("泉州","泉州天后宮","Q11143136"),
            Triple("杭州","胡庆余堂","Q5924742"), Triple("杭州","曲院风荷","Q11090831"))) {
            Districts.load(ctx,town)
            val before=CityAtlas.match(town,label,type=ItemType.SIGHTSEEING)
            CityAtlas.load(ctx,town)
            val after=CityAtlas.match(town,label,type=ItemType.SIGHTSEEING)
            assertEquals(id,before.chosen?.entity)
            assertEquals(id,after.chosen?.entity)
            assertEquals(before.chosen?.point,after.chosen?.point)
            assertNotEquals(id,CityAtlas.match(town,label,type=ItemType.FOOD).chosen?.entity)
            if (town=="泉州") assertNull(CityAtlas.resolve(town,"天后宫"))
        }
        assertEquals(PlaceIssue.CONFLICT,CityAtlas.match("杭州","胡庆余堂").issue)
        assertEquals(begin,PublicSources.requests.get())
    }

    @Test fun knownSceneInteriorsRequireBothReferencesAndAProvenCell()=runBlocking {
        val ctx=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val start=PublicSources.requests.get()
        CityAtlas.index(ctx)
        suspend fun checkArea(city:String,name:String,point:GeoPoint,shouldAgree:Boolean) {
            Districts.load(ctx,city)
            val local=CityAtlas.match(city,name)
            val site=checkNotNull(local.chosen)
            assertTrue(site.point.metres(point)>5000)
            assertEquals(shouldAgree,PoiCatalogue.interior(site)?.contains(point))
            assertNull(PoiCatalogue.interior(site.copy(entity="Q2")))
            assertNull(PoiCatalogue.interior(site.copy(id="r1")))
            val record=LinkedPlace(site.entity,setOf(name),listOf(point),"https://www.wikidata.org/wiki/"+site.entity)
            fun check(row:LinkedPlace,anchor:GeoPoint=site.point)=
                chooseSubject(city,name,CityAtlas.center(city),anchor,local,null,listOf(row))
            val result=check(record)
            assertEquals(site.point,result.selected?.point)
            assertEquals(shouldAgree,result.gallery!=null)
            assertEquals(!shouldAgree,result.conflicts)
            assertNull(check(record.copy(names=setOf("其他地名"))).gallery)
            assertNull(check(record,GeoPoint(site.point.latitude+0.2,site.point.longitude)).gallery)
        }
        checkArea("上饶","三清山",GeoPoint(28.951944444444,118.05194444444),true)
        checkArea("九江","庐山",GeoPoint(29.56666667,115.96666667),false)
        assertEquals(start,PublicSources.requests.get())
    }

    @Test fun publicHydrographyUsesOnlyAnExactDistrictWithStructuredEvidence()=runBlocking {
        val ctx=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val start=PublicSources.requests.get()
        CityAtlas.index(ctx)
        val city="永嘉县"
        val center=CityAtlas.center(city)
        val local=LocalResolution(null,emptyList(),PlaceIssue.NONE)
        val scope=checkNotNull(CountyGrids.proof(ctx,city))
        val point=GeoPoint(28.0381,120.673)
        val record=LinkedPlace("Q3335815",setOf("楠溪江"),listOf(point),
            "https://www.wikidata.org/wiki/Q3335815",context="river in China",
            classes=setOf("Q4022"),countries=setOf("Q148"))
        fun resolve(row:LinkedPlace,proof:CountyProof?=scope)=
            chooseSubject(city,"楠溪江",center,null,local,null,listOf(row),proof)
        assertTrue(scope.contains(city,point))
        assertFalse(scope.contains("永嘉县",GeoPoint(scope.area.north,scope.area.west)))
        assertFalse(scope.contains("永春县",point))
        assertNull(CountyGrids.proof(ctx,"鼓楼区"))
        assertNull(CountyGrids.proof(ctx,"福建省南京市鼓楼区"))
        assertNull(resolve(record,null).selected)
        assertNull(resolve(record.copy(article=true)).selected)
        assertNull(resolve(record.copy(names=setOf("另一条河"))).selected)
        assertNull(resolve(record.copy(countries=setOf("Q30"))).selected)
        assertNull(resolve(record.copy(countries=emptySet())).selected)
        assertNull(resolve(record.copy(primaryNames=setOf("另一条河"))).selected)
        assertNull(resolve(record.copy(classes=emptySet())).selected)
        assertNull(resolve(record.copy(points=listOf(point,point.copy(latitude=point.latitude+0.2)))).selected)
        val result=resolve(record)
        assertEquals(PlaceIssue.REGION,result.location)
        assertEquals(PlaceRole.AREA,result.selected?.role)
        assertEquals(point,result.selected?.point)
        assertEquals("Q3335815",result.gallery?.entity)
        assertEquals(start,PublicSources.requests.get())
    }

    @Test fun bundledPhotosKeepTheirOwnCreditsAndCannotMoveCoordinates()=runBlocking {
        val ctx=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val start=PublicSources.requests.get()
        val matches=mutableSetOf<String>()
        val rows=ctx.assets.open("covers61/CREDITS.tsv").bufferedReader().use { it.readLines() }
        for (line in rows.drop(1)) {
            val r=line.split('	')
            val city=r[17]
            val item=sample(city,r[18])
            assertTrue(ensureCoverReady(ctx,city))
            val before=CityAtlas.point(item,city)
            val photo=checkNotNull(item.publicCover(city))
            assertTrue(matches.add(photo.entity))
            assertEquals(publicCovers[r[1]],photo)
            if (photo.entity=="Q873358") {
                for (district in listOf("玉山县","上饶市玉山县")) {
                    assertTrue(ensureCoverReady(ctx,district))
                    assertEquals(photo,item.copy(city=district).publicCover())
                }
                assertNull(item.copy(city="重庆市").publicCover())
                assertNull(item.copy(city="玉山").publicCover())
            }
            val match=CityAtlas.match(city,item.title,type=item.type)
            val site=checkNotNull(match.chosen)
            if(site.id==r[1]) {
                assertEquals(publicCovers[site.id],photo)
            } else {
                // The directory may load before the full city map. The
                // independent identity and exact file must both be present.
                assertEquals(r[0],site.id)
                assertEquals(site.entity,site.id)
                assertTrue(site.entity.startsWith("Q"))
                assertTrue(r[2] in site.files)
                assertNull(match.copy(chosen=site.copy(files=emptyList())).publicCover())
                assertNull(match.copy(chosen=site.copy(parentId="w1")).publicCover())
            }
            assertEquals(r[0],match.verifiedCoverId())
            if (!photo.entity.startsWith("Q")) {
                assertEquals(site.id,photo.entity)
                assertTrue(site.entity.isEmpty() && site.area.isNotBlank())
                assertEquals(site.id,match.candidates.single().id)
                assertTrue(checkNotNull(match.scores[site.id])>=95)
                assertNull(match.copy(candidates=match.candidates+site.copy(id="n1")).publicCover())
                assertNull(match.copy(scores=mapOf(site.id to 94)).publicCover())
                assertNull(match.copy(chosen=site.copy(entity="Q1")).publicCover())
                assertEquals(before,CityAtlas.point(item,city))
            }
            assertEquals(listOf(r[0],r[2],r[3],r[4],r[5],r[6]),
                listOf(photo.entity,photo.title,photo.author,photo.license,photo.terms,photo.source))
            val data=ctx.assets.open(photo.path).use { it.readBytes() }
            assertEquals(photo.bytes,data.size)
            assertEquals(photo.sha256,data.fingerprint())
            assertEquals(r[10],photo.sha256)
            val trip=TripEntity("public-places-qa",city,TripStatus.DRAFT,createdAt="",updatedAt="")
            val gallery=item.gallery(ctx,trip,city)
            val view=gallery.single { it.source==photo.source }
            assertEquals("asset://"+photo.path,view.uri)
            assertTrue(photo.author in view.label && photo.license in view.label)
            assertEquals(1,item.placeDiagnostics(ctx,city).pictures)
            assertEquals(before,item.confirmedPoint(ctx,city))
            assertNull(item.copy(city="未匹配地点").publicCover(null))
            assertNull(item.copy(type=ItemType.FOOD).publicCover(city))
            assertNull(item.copy(latitude=0.0,longitude=0.0).publicCover(city))
            assertNull(item.copy(sourceType="手动落点｜抵达").publicCover(city))
        }
        assertEquals(publicCovers.size,matches.size)
        assertEquals(start,PublicSources.requests.get())
    }

    @Test fun offlineRolesAndPrivateChoice()=runBlocking {
        val ctx=isolated()
        CityAtlas.index(ctx)
        suspend fun load(city:String) {
            if (city in CityAtlas.options) CityAtlas.load(ctx,city) else Districts.load(ctx,city)
        }
        load("平遥县")
        val ancient=CityAtlas.resolve("平遥县","平遥古城")
        val rail=CityAtlas.resolve("平遥县","平遥古城站")
        assertEquals("attraction",ancient?.kind)
        assertTrue(rail?.kind in setOf("station","train_station"))
        assertTrue(ancient!!.point.metres(rail!!.point)>3000)
        load("苏州")
        val main=sample("苏州","苏州博物馆本馆").confirmedPoint(ctx,"苏州")
        val west=sample("苏州","苏博西馆").confirmedPoint(ctx,"苏州")
        assertNotNull("本馆应有主体点",main)
        assertNotNull("地级市简称不得遮蔽分馆索引",west)
        assertEquals("虎丘区",CityAtlas.resolve("苏州","苏博西馆")?.area)
        assertTrue(main!!.metres(west!!)>3000)
        load("泉州")
        val temple=CityAtlas.resolve("泉州","开元寺")
        assertEquals("鲤城区",temple?.area)
        val road=CityAtlas.resolve("泉州","泉州西街")
        assertTrue(road!!.point.metres(temple!!.point)<1500)
        val hill=sample("泉州","清源山").placeDiagnostics(ctx,"泉州")
        assertEquals(PlaceIssue.REGION,hill.location)
        assertTrue(hill.candidates.any { it.role==PlaceRole.VISITOR })
        assertNull(CityAtlas.resolve("泉州","泉州西街附近酒店"))
        load("开封")
        val s=sample("开封","河南大学")
        val options=s.placeOptions(ctx,"开封")
        assertTrue(options.size>=2)
        assertTrue(options.any{ "校区" in it.name })
        val pick=options.first { "校区" in it.name }
        val unrelated=s.copy(id="unrelated",tripId="another")
        val old=PublicData.choiceRevision(ctx,s,"开封")
        val other=PublicData.choiceRevision(ctx,unrelated,"开封")
        val tick=PublicData.choiceRevisionTick.value
        try {
            assertFalse(PublicData.choose(ctx,s,"开封",pick.copy(lat=0.0)))
            assertTrue(PublicData.choose(ctx,s,"开封",pick))
            assertTrue(PublicData.choiceRevision(ctx,s,"开封")>old)
            assertEquals(other,PublicData.choiceRevision(ctx,unrelated,"开封"))
            assertEquals(tick+1,PublicData.choiceRevisionTick.value)
            assertTrue(PublicData.choose(ctx,s,"开封",pick))
            assertEquals(tick+1,PublicData.choiceRevisionTick.value)
            assertEquals(pick.point,s.confirmedPoint(ctx,"开封"))
            assertEquals(pick,PublicData.choice(ctx,s.copy(notes="private"),"开封"))
            assertNull(PublicData.choice(ctx,s.copy(title="另一所大学"),"开封"))
            assertNull(PublicData.choice(ctx,s.copy(tripId="other"),"开封"))
            assertNull(PublicData.choice(ctx,s.copy(city="郑州"),"郑州"))
        } finally {
            assertTrue(PublicData.choose(ctx,s,"开封",null))
        }
        assertNull(PublicData.choice(ctx,s,"开封"))
    }

    @Test fun qualifiedDistrictsDoNotCrossCitiesOrGuessARoadStation()=runBlocking {
        val ctx=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val start=PublicSources.requests.get()
        CityAtlas.index(ctx)
        val grouped=PlaceAreas.all().groupBy { it.name }.filterValues { it.size>1 }
        assertTrue(grouped.isNotEmpty())
        for ((label,items) in grouped) {
            assertNull(label,CityAtlas.city(label))
            assertNull(label,CityAtlas.center(label))
            assertFalse(label,PoiCatalogue.has(label))
            assertNull(label,sample(label,"中心花园").lookupKey(label))
            for (area in items) {
                val qualified=area.city+label
                assertEquals(qualified,qualified,CityAtlas.city(qualified))
                assertEquals(qualified,area.center,CityAtlas.center(qualified))
            }
        }
        assertTrue(CityAtlas.publicCities("北京市朝阳区").none { it=="朝阳" })
        assertNull(CityAtlas.city("江苏省福州市鼓楼区"))
        for (area in listOf("福建省福州市鼓楼区","南京市鼓楼区","泉州市鲤城区","泉州市丰泽区"))
            Districts.load(ctx,area)
        val fuzhou=CityAtlas.resolve("福州鼓楼区","开元寺")
        val quanzhou=CityAtlas.resolve("福建省泉州市鲤城区","鲤城区开元寺")
        assertEquals("鼓楼区",fuzhou?.area)
        assertEquals("鲤城区",quanzhou?.area)
        assertTrue(fuzhou!!.point.metres(quanzhou!!.point)>50_000)
        assertNull(CityAtlas.resolve("鼓楼区","开元寺"))
        assertNull(CityAtlas.resolve("南京市鼓楼区","三坊七巷"))
        assertNull(CityAtlas.resolve("泉州市丰泽区","开元寺"))
        Districts.load(ctx,"上海")
        assertEquals("metro",CityAtlas.resolve("上海","南京西路站")?.kind)
        assertEquals("metro",CityAtlas.resolve("上海","南京东路站")?.kind)
        Districts.load(ctx,"广州")
        assertEquals("metro",CityAtlas.resolve("广州","北京路站")?.kind)
        assertEquals("station",CityAtlas.resolve("广州","广州南站")?.kind)
        assertNull(CityAtlas.resolve("广州","上海虹桥站"))
        assertEquals(start,PublicSources.requests.get())
    }

    /** Keep benchmark data away from application state. Use the same batch
     * for online + warm, a fresh empty directory for every cold offline run.
     * FileProvider still resolves photos under the allowed attachments root.
     * Host Retry-After belongs to the device and is shared across runs. */
    private class Sandbox(base:Context,private val id:String,private val full:Boolean):ContextWrapper(base) {
        override fun getFilesDir() = File(baseContext.filesDir,"attachments/places-qa/"+id)
        override fun getCacheDir() = File(baseContext.cacheDir,"places-qa/"+id)
        override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences =
            baseContext.getSharedPreferences(if (name=="public_sources61") name else "places_qa_"+id+"_"+name,mode)
        override fun getSystemService(name:String):Any? =
            if (full && name==CONNECTIVITY_SERVICE) null else super.getSystemService(name)
    }

    /** Replay synthetic API packets in a private sandbox. Block the network
     * before the first lookup without touching actual device cooldowns. */
    @Test fun categoryMetadataCanServeAnIndependentLookupAndCannotSurviveClear()=runBlocking {
        val root=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val ctx=object:ContextWrapper(root) {
            override fun getSharedPreferences(name:String?,mode:Int):SharedPreferences =
                root.getSharedPreferences(if(name=="public_sources61") "offline_hosts61" else name,mode)
        }
        val flags=ctx.getSharedPreferences("layers04",0)
        val state=ctx.getSharedPreferences("public_sources61",0)
        check(state.edit().putLong("commons.wikimedia.org",Long.MAX_VALUE).commit())
        check(flags.edit().putBoolean("research",true).commit())
        val start=PublicSources.requests.get()
        val hits=PublicSources.joinedHits.get()
        val dir=File(ctx.cacheDir,"public61/metadata").apply { mkdirs() }
        val base="https://commons.wikimedia.org/w/api.php?format=json&maxlag=5&action=query&"+METADATA
        val link=base+"&titles=File%3ANorth_arch.jpg%7CFile%3ASouth_arch.jpg"
        fun packet(url:String,json:String,time:Long) {
            val file=File(dir,url.encodeToByteArray().fingerprint()+".gz")
            java.io.DataOutputStream(java.util.zip.GZIPOutputStream(file.outputStream())).use {
                val bytes=json.encodeToByteArray()
                it.writeLong(time)
                it.writeUTF("")
                it.writeUTF("")
                it.writeInt(bytes.size)
                it.write(bytes)
            }
        }
        suspend fun read(url:String)=PublicSources.json(ctx,url,publicWrites.generation())
        try {
            val stamp=System.currentTimeMillis()-100
            for ((index,direction) in listOf("North","South").withIndex()) {
                val id=index+1
                val url=base+"&generator=categorymembers&gcmtype=file&gcmtitle=Category%3A"+direction
                packet(url,"""{"query":{"pages":{"$id":{"pageid":$id,"title":"File:$direction arch.jpg","imageinfo":[{"sha1":"test$id"}]}}}}""",stamp)
                read(url)
            }
            assertFalse(File(dir,link.encodeToByteArray().fingerprint()+".gz").exists())
            val result=read(link).toString()
            assertTrue("test1" in result && "test2" in result)
            assertEquals(hits+1,PublicSources.joinedHits.get())
            assertTrue(PublicRecords.index(dir).length() in 1..589824L)
            check(flags.edit().putBoolean("research",false).commit())
            assertEquals(PlaceIssue.DISABLED,runCatching { read(link) }.exceptionOrNull()?.placeIssue())
            check(flags.edit().putBoolean("research",true).commit())
            PublicSources.trim(ctx,0)
            assertFalse(PublicRecords.index(dir).exists())
            assertEquals(PlaceIssue.LIMITED,runCatching { read(link) }.exceptionOrNull()?.placeIssue())
            assertEquals(start,PublicSources.requests.get())
            assertEquals(hits+1,PublicSources.joinedHits.get())
        } finally {
            PublicSources.trim(ctx,0)
            state.edit().clear().commit()
            flags.edit().clear().commit()
        }
        Unit
    }

    @Test fun locatedStopDoesNotFetchMediaWhilePlanning()=runBlocking {
        val ctx=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val flags=ctx.getSharedPreferences("layers04",0)
        check(flags.edit().putBoolean("research",true).commit())
        val start=PublicSources.requests.get()
        try {
            val key=sample("泉州","开元寺").lookupKey("泉州")!!
            PublicData.find(ctx,key,wanted=0)
            assertNotNull(PublicData.cached(ctx,key))
            assertEquals(PlaceIssue.NOT_CHECKED,PublicData.diagnostics(ctx,key)?.media)
            assertTrue(PublicData.media(ctx,key).isEmpty())
            assertEquals(start,PublicSources.requests.get())
        } finally {
            flags.edit().clear().commit()
            ctx.getSharedPreferences("open_evidence61",0).edit().clear().commit()
        }
        Unit
    }

    @Test fun independentTripsReuseAConfirmedPublicAliasWithoutASecondLookup()=runBlocking {
        val context=Sandbox(isolated(),UUID.randomUUID().toString(),false)
        val prefs=context.getSharedPreferences("layers04",0)
        val start=PublicSources.requests.get()
        check(prefs.edit().putBoolean("research",true).commit())
        try {
            val full=sample("苏州","苏州博物馆西馆")
            val short=sample("苏州市","苏博西馆").copy(tripId="other-trip")
            val key=full.lookupKey(null)!!
            val alias=short.lookupKey(null)!!
            PublicData.find(context,key,wanted=0)
            val record=PublicData.cached(context,key)!!
            val second=PublicData.cached(context,alias)!!
            assertEquals(record.placeId,second.placeId)
            assertEquals(record.checked,second.checked)
            assertEquals("苏博西馆",second.original)
            assertEquals("苏州博物馆西馆",record.original)
            assertEquals("虎丘区",record.area)
            assertNull(PublicData.cached(context,"苏州|苏州博物馆"))
            assertNull(PublicData.cached(context,"苏州|苏州博物馆东馆"))
            assertNull(PublicData.cached(context,"杭州|苏博西馆"))
            PublicData.find(context,alias,wanted=0)
            assertEquals(record.checked,PublicData.cached(context,alias)?.checked)
            assertEquals(start,PublicSources.requests.get())
        } finally {
            prefs.edit().clear().commit()
            context.getSharedPreferences("open_evidence61",0).edit().clear().commit()
        }
        Unit
    }

    /** Local test against the emulator's named public QA files. No network
     * permission is enabled and no recognized text or filenames are exported. */
    @Test fun publicThumbnailAudit()=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("places61")=="audit")
        val app=isolated()
        val batch=args.getString("batch","")
        require(batch.matches(Regex("[a-zA-Z0-9_-]{1,32}")))
        val ctx=Sandbox(app,batch,false)
        val start=PublicSources.requests.get()
        val dir=File(ctx.filesDir,"attachments/public61")
        val files=dir.listFiles().orEmpty().filter { it.isFile && it.name.matches(Regex("[a-f0-9]{64}")) }
        assumeTrue(files.isNotEmpty())
        val out=File(app.cacheDir,"places61-photo-audit.tsv")
        out.writeText("hash\tquality\tcandidate\tlines\tcharacters\tpercent\tlargest\tdecision\telapsed_ms\n")
        for (file in files.sortedBy { it.name }) {
            val began=android.os.SystemClock.elapsedRealtime()
            val bytes=file.readBytes()
            check(file.name==bytes.fingerprint())
            val sample=PhotoCache.visual(bytes)
            val vote=if (sample.checkText) PublicPhotoText.inspect(bytes,sample.mutedPanel) else null
            out.appendText(listOf(file.name,sample.light,sample.checkText,vote?.lines,vote?.characters,
                vote?.percent,vote?.largest,vote?.decision,android.os.SystemClock.elapsedRealtime()-began)
                .joinToString("\t")+"\n")
        }
        assertEquals(start,PublicSources.requests.get())
    }

    @Test fun publicBenchmark()=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        val mode=args.getString("places61")
        assumeTrue(mode in setOf("cold","offline","online","warm","due","reviewed"))
        val app=isolated()
        val batch=args.getString("batch","default")
        require(batch.matches(Regex("[a-zA-Z0-9_-]{1,32}")))
        val bandwidth=app.getSystemService(ConnectivityManager::class.java)
        val kbps=bandwidth?.getNetworkCapabilities(bandwidth.activeNetwork)?.linkDownstreamBandwidthKbps
        val offline=mode=="cold" || mode=="offline"
        val due=mode=="due"
        val reviewed=mode=="reviewed"
        val resume=due || reviewed
        if (resume) require(batch!="default")
        val allow=mode=="online" || resume
        val full=allow && args.getString("policy")=="full"
        val id=if (offline) UUID.randomUUID().toString() else batch
        val ctx=Sandbox(app,id,full)
        val cohort=args.getString("cohort","hundred")
        require(cohort in setOf("hundred","prior","national","smoke"))
        val wanted=args.getString("wanted","1").toInt().coerceAtLeast(1)
        val prefs=ctx.getSharedPreferences("layers04",0)
        val before=prefs.contains("research")
        val research=prefs.getBoolean("research",false)
        val startRequests=PublicSources.requests.get()
        val asset=if (cohort=="smoke") "hundred" else cohort
        val entries=instrumentation.context.assets.open("place61-"+asset+".tsv").bufferedReader().use { it.readLines() }
        val picks=args.getString("rows")?.split(',')?.map { token ->
            token.trim().toInt().also { require(it in entries.indices) }
        }?.toSet() ?: if (cohort=="smoke") setOf(0,1,10,11,23,30,31,32,38,48,68,88,99) else entries.indices.toSet()
        CityAtlas.index(ctx)
        val out=File(app.cacheDir,"places61-"+cohort+"-"+mode+".tsv")
        out.writeText("index\tcity\tplace\tosm\tlocal_role\tpoint\tentity\tlocation\tentrance\tmedia\tvisible\treadable\tcandidates\tsources\tlicenses\trequests\tcache_hits\telapsed_ms\trequested\tkbps\tmetered\tpolicy\tmedia_raw\thost_timings\tbundled\tterms\thashes\tretry_at\tpaused_sources\tbest_score\trunner_score\tlead\tchosen_score\tprior_retry_at\tattempted\tprior_photos\tpublic_photos\treviewed_out\tjoined_hits\n")
        var prior=""
        val timings=java.util.concurrent.CopyOnWriteArrayList<String>()
        try {
            PublicSources.observe={ host,status,ms -> timings.add(host+"="+status+"@"+ms) }
            if (allow) check(prefs.edit().putBoolean("research",true).commit())
            for ((i,line) in entries.withIndex()) {
                if (i !in picks) continue
                val (city,name)=line.split('\t')
                if (city!=prior) {
                    val key=CityAtlas.city(city) ?: city
                    if (key in CityAtlas.options) CityAtlas.load(ctx,key) else Districts.load(ctx,key)
                    if (key!=city) Districts.load(ctx,city)
                    prior=city
                }
                val started=android.os.SystemClock.elapsedRealtime()
                timings.clear()
                val requests=PublicSources.requests.get()
                val hits=PublicSources.hits.get()
                val joined=PublicSources.joinedHits.get()
                val item=sample(city,name)
                val key=item.lookupKey(city)
                val local=CityAtlas.match(city,name)
                val here=CityAtlas.point(item,city)
                val priorRecord=if (resume) PublicData.diagnostics(ctx,key) else null
                val removed=if (reviewed) PublicData.reviewGap(ctx,key,wanted) else 0
                val attempted=allow && key!=null && when {
                    due -> PublicData.mediaRetryDue(ctx,key,wanted)
                    reviewed -> removed>0
                    else -> true
                }
                if (attempted) PublicData.find(ctx,key,here,wanted)
                if (resume && !attempted) check(requests==PublicSources.requests.get())
                val point=item.confirmedPoint(ctx,city)
                val evidence=PublicData.cached(ctx,key)
                val diagnostics=item.placeDiagnostics(ctx,city)
                val media=PublicData.media(ctx,key)
                if (offline) {
                    check(evidence==null && media.isEmpty() && PublicData.diagnostics(ctx,key)==null)
                    check(point==here)
                }
                val scores=local.scores.values.sortedDescending()
                val best=scores.firstOrNull()
                val runner=scores.getOrNull(1)
                val ui=item.gallery(ctx,TripEntity("public-places-qa",city,TripStatus.DRAFT,createdAt="",updatedAt=""),city)
                val bundled=item.landmark(city)?.source?.let { credits[it] }
                val cover=item.publicCover(city)
                val visible=ui.filter { it.specific && it.source!=null }
                if (offline) check(visible.all { it.uri.startsWith("asset://") })
                val licenses=visible.map { photo ->
                    if (photo.source==bundled?.source) bundled?.license.orEmpty()
                    else if (photo.source==cover?.source) cover?.license.orEmpty()
                    else media.firstOrNull { it.page==photo.source }?.license
                        ?: wayPhotos.values.firstOrNull { it.source==photo.source }?.license.orEmpty()
                }
                val hashes=mutableListOf<String>()
                val read=visible.count { photo ->
                    val options=BitmapFactory.Options().apply { inSampleSize=6 }
                    val stream=if (photo.uri.startsWith("asset://")) ctx.assets.open(photo.uri.removePrefix("asset://"))
                        else ctx.contentResolver.openInputStream(Uri.parse(photo.uri))
                    val bytes=checkNotNull(stream).use { it.readBytes() }
                    hashes.add(bytes.fingerprint())
                    val image=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                    val ok=image!=null && image.width>0 && image.height>0
                    image?.recycle()
                    ok
                }
                check(visible.size==read)
                check(hashes.size==hashes.toSet().size)
                check(licenses.none { it.isBlank() } && visible.none { it.licenseUrl.isNullOrBlank() })
                for (file in media) {
                    check(file.terms.isNotBlank() && file.available(ctx,verify=true))
                    if (cover?.samePicture(file)==true) {
                        check(visible.count { it.source?.samePublicSource(cover.source)==true }==1)
                        check(cover.sha256 in hashes)
                    } else {
                        check(visible.count { it.source?.samePublicSource(file.page)==true }==1)
                        check(file.image in hashes)
                    }
                }
                val values=listOf(i,city,name,local.chosen?.id,local.issue,point?.let { it.latitude.toString()+","+it.longitude },
                    evidence?.entity,diagnostics.location,diagnostics.entrance,diagnostics.media,
                    visible.size,read,local.candidates.joinToString("|") { it.id },visible.joinToString("|") { it.source.orEmpty() },
                    licenses.joinToString("|"),PublicSources.requests.get()-requests,PublicSources.hits.get()-hits,
                    android.os.SystemClock.elapsedRealtime()-started,wanted,kbps,bandwidth?.isActiveNetworkMetered,
                    if (full) "full" else "normal",PublicData.diagnostics(ctx,key)?.media,timings.joinToString("|"),
                    visible.count { it.uri.startsWith("asset://") },visible.joinToString("|") { it.licenseUrl.orEmpty() },
                    hashes.joinToString("|"),if (allow) PublicData.nextMediaAttempt(ctx,key,wanted) else null,
                    if (allow) PublicData.sourceHealth(ctx).joinToString("|") {
                        it.service+"="+it.issue.name+"@"+it.retryAt
                    } else "",best,runner,if (best!=null && runner!=null) best-runner else null,
                    local.chosen?.id?.let { local.scores[it] },priorRecord?.retryAt,attempted,priorRecord?.pictures,media.size,removed,PublicSources.joinedHits.get()-joined)
                out.appendText(values.joinToString("\t")+"\n")
            }
            if (!allow) assertEquals(startRequests,PublicSources.requests.get())
        } finally {
            PublicSources.observe=null
            if (allow) {
                val edit=prefs.edit()
                if (before) edit.putBoolean("research",research) else edit.remove("research")
                check(edit.commit())
            }
        }
    }
}
