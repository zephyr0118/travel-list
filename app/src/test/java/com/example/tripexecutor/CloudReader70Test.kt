package com.example.tripexecutor

import com.example.tripexecutor.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CloudReader70Test {
    private val links=listOf(CloudSource("开放安排","https://www.example.org/news"),
        CloudSource("门票","https://tickets.example.org/booking"))

    @Test fun proseTablesAndAnchorsStayReadable(){
        val guide="""
            # 正定的一天
            先看**古建**，再找烧饼。(example.org)

            | 顺序 | 地点 | 要点 |
            | :--- | ---: | :---: |
            | ① | 古塔 | 屋檐 \| 斗拱 |
            | ② | 古城 | [购票](https://tickets.example.org/booking) |
            ---
            ## 上午
            1. 先到车站。
            - 记得带水
            > 预留返程时间。
            @@PLAN
            {"days":[{"id":42}]}
        """.trimIndent().safeCloudGuide(links)
        val blocks=guide.cloudGuide(links)
        assertEquals(listOf(GuideType.HEADING,GuideType.PARAGRAPH,GuideType.TABLE,GuideType.LINE,
            GuideType.HEADING,GuideType.LIST,GuideType.LIST,GuideType.QUOTE),blocks.map{it.kind})
        assertEquals(1,blocks.first().level)
        assertEquals("古建",blocks[1].text?.runs?.single{it.strong}?.text)
        assertEquals(listOf(0),blocks[1].links)
        assertEquals(3,blocks[2].table.size)
        assertEquals("屋檐 | 斗拱",blocks[2].table[1][2].plain)
        assertEquals("购票",blocks[2].table[2][2].plain)
        assertEquals(listOf(1),blocks[2].links)
        assertEquals("1.",blocks[5].prefix)
        assertEquals("•",blocks[6].prefix)
        assertFalse(guide.contains("@@"))
        assertFalse(guide.contains("days"))
    }

    @Test fun linksOnlyOpenAnExistingSource(){
        val guide="""
            请查阅[官网](https://www.example.org/news)。
            参阅[网络传言](https://test.invalid/news)。
            臆测来源。(www.example.org.other.invalid)
            [登录](https://localhost/?token=abcd)
            Bearer private
            function_call arguments
            接下来继续游览
        """.trimIndent().safeCloudGuide(links)
        assertFalse(guide.contains("https"))
        assertFalse(guide.contains("Bearer"))
        assertFalse(guide.contains("abcd"))
        assertFalse(guide.contains("function_call"))
        assertTrue(guide.endsWith("接下来继续游览"))
        val paragraphs=guide.cloudGuide(links)
        assertEquals(listOf(0),paragraphs.first().links)
        assertTrue(paragraphs.drop(1).all{it.links.isEmpty()})
    }

    @Test fun longTextSplitsWithoutChangingSurrogatePairsOrStrongSpans(){
        val first="食".repeat(1199)
        val next="🌮".repeat(1100)
        val pieces=(first+"**"+next+"**").safeCloudGuide(links).cloudGuide(links)
        assertTrue(pieces.size>2)
        assertEquals(first+next,pieces.joinToString(""){it.text?.plain.orEmpty()})
        assertTrue(pieces.all{it.text!!.plain.length<=1200 &&
            !it.text!!.plain.last().isHighSurrogate() && !it.text!!.plain.first().isLowSurrogate()})
        assertEquals(next,pieces.flatMap{it.text!!.runs}.filter{it.strong}.joinToString(""){it.text})
    }

    @Test fun malformedTableAndLongSeparatorCannotHideFollowingProse(){
        val text="标题 | 小标题\n--|not-a-divider\n甲|乙\n\n最后一天。"
        val blocks=text.cloudGuide(emptyList())
        assertTrue(blocks.none{it.kind==GuideType.TABLE})
        assertEquals("最后一天。",blocks.last().text?.plain)
        val wide="|A|B|\n|--|--|\n|a|b|c|\n正文"
        assertEquals("b · c",wide.cloudGuide(emptyList()).first().table[1][1].plain)
    }

    @Test fun anEmptyResultCannotBecomeACompletedGuide(){
        val packet=JsonObject(testResult(buildJsonObject{})-setOf("guide"))
        assertTrue(runCatching{testJob().copy(version=1,status="completed").decodeResult(packet)}.isFailure)
    }

    @Test fun localPublicServerSampleWhenAvailable(){
        val path=System.getenv("ALONG_READER_SAMPLE")?.takeIf{it.isNotBlank()} ?: return
        val packet=Json.parseToJsonElement(File(path).readText()).jsonObject
        val job=testJob().copy(version=checkNotNull(packet.cloudLong("version")).toInt(),status="completed")
        val result=job.decodeResult(packet)
        val tables=result.blocks.count{it.kind==GuideType.TABLE}
        val headings=result.blocks.count{it.kind==GuideType.HEADING}
        val cited=result.blocks.count{it.links.isNotEmpty()}
        println("Public sample · "+result.blocks.size+" blocks, "+tables+" tables, "+headings+
            " headings, "+cited+" citations, "+result.brief.points+" points, "+result.brief.pictures+" photos")
        assertTrue("结果未通过日程导入检查",result.draft!=null)
        assertTrue(result.guide.length>3000 && tables>=2 && headings>=4 && cited>=2)
        assertTrue(result.brief.points>=4 && result.brief.pictures>=1)
        assertTrue(result.blocks.all{it.text?.plain?.contains("**")!=true})
        assertTrue(result.blocks.all{it.links.all{ref->ref in result.sources.indices}})
    }
}
