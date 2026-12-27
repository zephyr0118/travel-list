package com.example.tripexecutor

import com.example.tripexecutor.data.*
import java.io.File
import org.junit.Test
import org.junit.Assert.*
import org.junit.Assume.*
import kotlinx.serialization.json.*

class GuideReaderTest {
 @Test fun staticHtml(){
  val draft=GuideReader.read("""<title>西安</title><p>09:30–10:10 钟楼</p><script>fetch("https://example.org")</script>""".toByteArray())
  assertEquals("钟楼",draft.visits.single().title)
  assertEquals(40,draft.visits.single().minutes)
  assertTrue(runCatching{GuideReader.read("损坏".toByteArray())}.isFailure)
 }
 @Test fun compareOriginal(){
  val dir=File(System.getenv("ALONG_QA_LAB") ?: "../lab")
  val file=File(dir,"03-review").listFiles()?.singleOrNull{it.extension=="html"}
  assumeTrue(file!=null)
  val input=file!!.readBytes()
  val d=GuideReader.read(input)
  val ref=Json.parseToJsonElement(File(dir,"prompts").listFiles()!!.single{it.name.endsWith(".json") && "03-" in it.name}.readText()).jsonObject
  assertEquals(ref["sha256"]!!.jsonPrimitive.content,d.guide.hash)
  val actual=Json.encodeToJsonElement(d.guide).jsonObject
  fun compare(a:JsonElement?,b:JsonElement?){
   if(a is JsonArray){assertEquals(a.size,b!!.jsonArray.size);a.forEachIndexed{i,v->compare(v,b.jsonArray[i])}}
   else assertEquals(a!!.jsonPrimitive.content,b!!.jsonPrimitive.content)
  }
  for(k in listOf("rail","dates","headers","blocks","hot","tips","maps","night","groups"))compare(ref[k],actual[k])
  assertEquals(32,d.guide.assets.size)
  for((key,v) in ref.getValue("assets").jsonObject)compare(v.jsonObject["sha256"],JsonPrimitive(d.guide.assets[key]))
  val (trip,days,items)=d.rows("test","2026-01-01T00:00:00Z")
  assertEquals("海南一路向北 · 2027元旦",trip.name)
  assertEquals(3,days.size)
  assertEquals(54,items.size)
  assertEquals(7,items.count{it.service!=null})
  assertEquals(162,items.sumOf{it.beats().size})
  assertEquals(745,items[1].durationMinutes)
  assertEquals(760,items.last().durationMinutes)
  assertEquals(-1,items[1].dateShift)
  for((i,row) in ref.getValue("stops").jsonArray.withIndex()){
   val v=items[i].visit()!!
   val obj=Json.encodeToJsonElement(v).jsonObject
   for((k,x) in row.jsonObject)compare(x,if(k=="steps")Json.encodeToJsonElement(v.steps.map{listOf(it.time,it.action)})else obj[k])
  }
  val raw=input.decodeToString()
  for(bad in listOf(raw.replaceFirst("id=\"a-1\"","id=\"a-2\""),raw.replaceFirst("data:image/webp;base64,","invalid,"),raw.take(raw.length/2)))assertTrue(runCatching{GuideReader.read(bad.toByteArray())}.isFailure)
 }
}
