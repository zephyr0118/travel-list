package com.example.tripexecutor.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.tripexecutor.domain.Book
import com.example.tripexecutor.domain.Delta
import com.example.tripexecutor.domain.str
import com.example.tripexecutor.domain.versionBytes
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPOutputStream

@Entity(tableName="plan_versions",
    foreignKeys=[ForeignKey(entity=TripEntity::class,parentColumns=["id"],childColumns=["tripId"],onDelete=ForeignKey.CASCADE)],
    indices=[Index("tripId")])
data class PlanVersion(
    @PrimaryKey(autoGenerate=true) val seq:Long=0,
    val tripId:String, val createdAt:Long, val label:String, val departure:Boolean,
    val fingerprint:String, val payload:String
)

data class PlanStamp(val seq:Long,val createdAt:Long,val label:String,val departure:Boolean)

internal fun Book.packVersion(label:String,departure:Boolean=false):PlanVersion {
    val raw=versionBytes()
    val fingerprint=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(raw))
    val bytes=ByteArrayOutputStream()
    GZIPOutputStream(bytes).use{it.write(raw)}
    return PlanVersion(tripId=trip.id,createdAt=System.currentTimeMillis(),label=label,
        departure=departure,fingerprint=fingerprint,payload=Base64.getEncoder().encodeToString(bytes.toByteArray()))
}

// Call only within the same Room transaction as the edit. Capturing the
// before image also covers plans created on earlier releases or imported.
internal suspend fun AppDao.capture(book:Book,label:String,departure:Boolean=false) {
    if(departure && hasDeparture(book.trip.id))return
    val version=book.packVersion(label,departure)
    if(!departure && lastFingerprint(book.trip.id)==version.fingerprint)return
    saveVersion(version)
    trimVersions(book.trip.id)
}

internal suspend fun AppDao.captureDeparture(id:String) {
    if(hasDeparture(id))return
    val trip=getTrip(id) ?: return
    val items=getTripItems(id)
    if(items.none{it.dayId!=null})return
    capture(Book(trip,getDays(id),items),"出发时计划",true)
}

private val incidental=setOf("notes","updatedAt","notePhotos","photoUri","actualCostMinor",
    "payer","actualCompletedAt","arrivedAt","status","skippedAt","purchased")
private val scheduleKeys=setOf("startDate","endDate","defaultTimezoneId")
internal fun Delta.altersPlan():Boolean=when(kind){
    "day"->before==null || after==null || before.keys.any{it !in setOf("viewMode","title") && before[it]!=after[it]}
    "trip"->scheduleKeys.any{before?.get(it)!=after?.get(it)}
    "stop"->before==null || after==null || before.keys.any{it !in incidental && before[it]!=after[it]} ||
        before.str("status")!=after.str("status") && "SKIPPED" in setOf(before.str("status"),after.str("status"))
    else->false
}

internal fun List<Delta>.versionLabel(ai:Boolean):String {
    val first=first{it.altersPlan()}
    val count=count{it.kind=="stop" && it.altersPlan()}
    val action=when {
        ai->"采纳调整"
        first.kind!="stop"->"调整日期"
        first.before==null->"新增"
        first.after==null->"移除"
        first.after.str("status")=="SKIPPED"->"跳过"
        first.after.str("dayId")==null && first.before.str("dayId")!=null->"移到待安排"
        first.after.str("title")!=first.before.str("title")->"更换地点"
        first.after.str("approach")!=first.before.str("approach")->"调整接驳"
        else->"调整行程"
    }
    return action+" · "+if(count>1)"$count 站" else first.label.take(60)
}
