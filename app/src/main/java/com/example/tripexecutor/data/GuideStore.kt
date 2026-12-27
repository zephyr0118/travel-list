package com.example.tripexecutor.data

import android.content.Context
import android.graphics.BitmapFactory
import android.os.StatFs
import androidx.room.withTransaction
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.*
import java.time.temporal.ChronoUnit
import java.util.UUID

fun Context.guideAsset(hash:String):File {
 require(hash.matches(Regex("[a-f0-9]{64}")))
 return File(filesDir,"attachments/g-$hash")
}
fun checkPhoto(data:ByteArray){
 val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
 BitmapFactory.decodeByteArray(data,0,data.size,opts)
 require(opts.outWidth in 1..6400 && opts.outHeight in 1..6400 && opts.outHeight.toLong()*opts.outWidth<=12500000){"图片尺寸无效"}
 (BitmapFactory.decodeByteArray(data,0,data.size) ?: error("图片不完整")).recycle()
}
fun Context.storePicture(sha:String,data:ByteArray):File? {
 require(data.fingerprint()==sha)
 val target=guideAsset(sha)
 if(target.exists() && target.readBytes().fingerprint()==sha)return null
 target.parentFile!!.mkdirs()
 val tmp=File.createTempFile("img",".part",target.parentFile)
 try{
  tmp.outputStream().use{it.write(data);it.fd.sync()}
  check(tmp.renameTo(target))
  return target
 }finally{tmp.delete()}
}
fun Visit.kind(rail:Boolean):ItemType=when{
 rail->ItemType.TRANSIT
 dest.startsWith("@") && "入住" in type->ItemType.HOTEL
 listOf("晚餐","吃饭","早餐","午餐","午饭","宵夜","夜宵").any{it in title}->ItemType.FOOD
 listOf("快车","公交","地铁","专线","预约车","等车","候车","国铁安检").any{it in type}->ItemType.TRANSPORT
 type=="资料"->ItemType.NOTE
 else->ItemType.SIGHTSEEING
}
fun Visit.query(g:FieldGuide)=if(dest.startsWith("@"))g.hot[dest.drop(1).toInt()] else dest
fun GuideDraft.rows(id:String,now:String):Triple<TripEntity,List<DayEntity>,List<ItemEntity>>{
 val g=guide
 val trip=TripEntity(id,g.title.replace(Regex("(?<=\\d) +(?=元旦)"),""),if(plain)TripStatus.DRAFT else TripStatus.UPCOMING,
  if(plain)null else visits.minOf{it.start}.take(10),if(plain)null else visits.maxOf{it.end}.take(10),g.zone,
  cities=g.dates.map{it.substringAfter("·","").trim()}.filter{it.isNotBlank()}.joinToString("、"),
  createdAt=now,updatedAt=now,guideHash=g.hash,guideInfo=Json.encodeToString(g))
 val dates=days.mapIndexed{i,day->DayEntity(UUID.nameUUIDFromBytes("$id-d$i".toByteArray()).toString(),id,i+1,day?.toString(),g.headers[i][0],g.dates[i].substringAfter("·","").trim(),g.zone,(i+1)*1000)}
 val stops=visits.map{v->
  val ticket=g.rail.singleOrNull{it[1]==v.title && v.type.substringBefore(" ")==it[2] && v.time.endsWith(it[3])}
  val target=v.query(g)
  ItemEntity(UUID.nameUUIDFromBytes("$id-s${v.id}".toByteArray()).toString(),id,dates[v.day].id,if(v.start.isBlank()) PoolState.UNSCHEDULED_DAY else PoolState.SCHEDULED,v.kind(ticket!=null),v.title,
   address=target.ifBlank{null},startLocalTime=v.start.substringAfter('T').ifBlank{null},endLocalTime=v.end.substringAfter('T').ifBlank{null},
   durationMinutes=v.minutes.takeIf{it>0},fixedLevel=if(ticket!=null)FixedLevel.HARD else FixedLevel.FLEXIBLE,
   timezoneId=g.zone,sourceType="HTML",priceNote=ticket?.let{"原计划参考 ¥${it[5]}，请核对实际票价"},expectedCostMinor=ticket?.get(5)?.toBigDecimal()?.movePointRight(2)?.longValueExact(),
   currency="CNY",sortOrder=v.seq*1000,createdAt=now,updatedAt=now,
   boarding=ticket?.get(1)?.substringBefore("→")?.trim(),dropoff=ticket?.get(1)?.substringAfter("→")?.trim(),
   service=ticket?.get(2),section=g.groups[v.day][v.group][2],sourceVisit=Json.encodeToString(v),
   dateShift=days[v.day]?.let{ChronoUnit.DAYS.between(it,LocalDate.parse(v.start.take(10))).toInt()})
 }
 return Triple(trip,dates,stops)
}
suspend fun AppDatabase.installGuide(context:Context,draft:GuideDraft):String {
 val created=mutableListOf<File>()
 val (trip,days,items)=draft.rows(UUID.randomUUID().toString(),Instant.now().toString())
 try{
  return withTransaction{
   dao().imported(draft.guide.hash)?.let{return@withTransaction it}
   require(StatFs(context.filesDir.absolutePath).availableBytes>draft.pictures.values.sumOf{it.size.toLong()}+16L*1024*1024){"空间不足，请先腾出存储空间"}
   draft.pictures.forEach{(key,data)->context.storePicture(draft.guide.assets.getValue(key),data)?.let{created+=it}}
   dao().upsertTrip(trip)
   dao().upsertDays(days)
   dao().upsertItems(items)
   trip.id
  }
 }catch(e:Exception){if(e !is kotlinx.coroutines.CancellationException)created.forEach{it.delete()};throw e}
}
