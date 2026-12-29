package com.example.tripexecutor.platform

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.tripexecutor.MainActivity
import com.example.tripexecutor.R
import com.example.tripexecutor.data.DayEntity
import com.example.tripexecutor.data.ItemEntity
import com.example.tripexecutor.data.ItemStatus
import com.example.tripexecutor.data.TripStatus
import com.example.tripexecutor.data.fingerprint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.*
import com.example.tripexecutor.data.AppDao
import dagger.hilt.android.AndroidEntryPoint

private const val REMINDER_CHANNEL="trip_reminders"
private const val REMINDER_TAG="along-stop-"
private const val REMINDER_AT="along.reminder.at"

private const val REMINDER_BINDING="along.reminder.binding"

/** A user-selected alert time is not a route calculation. Bind a pending
 * broadcast and a displayed notice to this stop even if an edit preserves
 * the trigger instant by changing both the start and the lead time. */
internal data class ReminderSlot(val trigger:Long,val start:Long,val end:Long,val binding:String,val localStart:String){
    fun notice(target:Long,key:String?,now:Long,permitted:Boolean):String?=when{
        !permitted || key!=binding || target!=trigger || now !in trigger until end->null
        now<start->"行程提醒"
        else->"已到计划时间"
    }
}

private fun Context.permitsStopNotice():Boolean{
    val manager=getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(REMINDER_CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE &&
        (Build.VERSION.SDK_INT<33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
}

internal fun ItemEntity.reminderSlot(day:DayEntity):ReminderSlot {
    require(dayId==day.id && tripId==day.tripId && reminderEnabled && startLocalTime!=null &&
        status==ItemStatus.PLANNED) { "该项目未开启提醒或缺少时间" }
    val date=day.date?.let(LocalDate::parse) ?: error("请先设置当天日期")
    val zone=ZoneId.of(timezoneId ?: day.timezoneId ?: error("缺少时区"))
    val local=LocalDateTime.of(date.plusDays(dateShift?.toLong() ?: 0),LocalTime.parse(startLocalTime))
    require(zone.rules.getValidOffsets(local).size==1) { "请先核对夏令时切换时刻" }
    val scheduled=local.atZone(zone)
    val start=scheduled.toInstant().toEpochMilli()
    val trigger=start-(reminderMinutesBefore ?: 0)*60_000L
    val end=start+maxOf(1,durationMinutes ?: 1)*60_000L
    val binding=listOf(tripId,dayId,id,title,boarding,dropoff,service,zone.id,start,trigger,end)
        .joinToString("\u0000").encodeToByteArray().fingerprint()
    val localStart=scheduled.format(java.time.format.DateTimeFormatter.ofPattern("MM/dd HH:mm OOOO"))
    return ReminderSlot(trigger,start,end,binding,localStart)
}

private suspend fun ItemEntity.reminderDay(dao:AppDao):DayEntity? {
    val day=dayId?.let{dao.getDay(it)} ?: return null
    val trip=dao.getTrip(tripId) ?: return null
    if(trip.archived || trip.status in setOf(TripStatus.COMPLETED,TripStatus.ARCHIVED) ||
        status!=ItemStatus.PLANNED || !reminderEnabled)return null
    return day.copy(timezoneId=day.timezoneId ?: trip.defaultTimezoneId)
}

class ReminderScheduler @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun restore(dao: AppDao) {
        val current=mutableMapOf<String,ReminderSlot>()
        dao.reminders().forEach { item ->
            cancelAlarm(item.id)
            val day=item.reminderDay(dao) ?: return@forEach
            val slot=runCatching{item.reminderSlot(day)}.getOrNull() ?: return@forEach
            if(slot.end>System.currentTimeMillis())current[REMINDER_TAG+item.id]=slot
            if(slot.trigger>System.currentTimeMillis())schedule(item,day)
        }
        // An unrelated edit also invokes restore. Keep still-current notices
        // and retire those whose day, timezone or underlying stop changed.
        val manager=context.getSystemService(NotificationManager::class.java)
        runCatching{manager.activeNotifications}.getOrNull()?.filter{it.notification.channelId==REMINDER_CHANNEL}?.forEach{notice->
            val extras=notice.notification.extras
            if(current[notice.tag]?.notice(extras.getLong(REMINDER_AT),extras.getString(REMINDER_BINDING),
                    System.currentTimeMillis(),context.permitsStopNotice())==null)
                manager.cancel(notice.tag,notice.id)
        }
    }

    fun schedule(item: ItemEntity, day: DayEntity): Result<Long> = runCatching {
        val slot=item.reminderSlot(day)
        val instant=slot.trigger
        require(instant > System.currentTimeMillis()) { "提醒时间已经过去，请调整项目时间或关闭提醒" }
        val intent=Intent(context,ReminderReceiver::class.java)
            .setData(android.net.Uri.fromParts("trip",item.id,null))
            .putExtra("itemId",item.id).putExtra(REMINDER_AT,instant).putExtra(REMINDER_BINDING,slot.binding)
        val pending=PendingIntent.getBroadcast(context,item.id.hashCode(),intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val alarms=context.getSystemService(AlarmManager::class.java)
        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.S || alarms.canScheduleExactAlarms())
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,instant,pending)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,instant,pending)
        instant
    }

    private fun cancelAlarm(itemId:String) {
        val intent=Intent(context,ReminderReceiver::class.java)
        // Include alarms scheduled before item-specific data URIs were introduced.
        for(uri in listOf(null,android.net.Uri.fromParts("trip",itemId,null))){
            PendingIntent.getBroadcast(context,itemId.hashCode(),intent.setData(uri),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let{
                context.getSystemService(AlarmManager::class.java).cancel(it)
                it.cancel()
            }
        }
    }

    fun cancel(itemId:String) {
        cancelAlarm(itemId)
        runCatching{context.getSystemService(NotificationManager::class.java).cancel(REMINDER_TAG+itemId,itemId.hashCode())}
    }
}

@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {
    @Inject lateinit var dao: AppDao

    override fun onReceive(context:Context,intent:Intent) {
        val id=intent.getStringExtra("itemId") ?: return
        val target=intent.getLongExtra(REMINDER_AT,Long.MIN_VALUE)
        val binding=intent.getStringExtra(REMINDER_BINDING) ?: return
        val task=goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // A cancelled broadcast may already be in the delivery queue.
                // Re-read the authoritative version before posting its title.
                val item=dao.getItem(id) ?: return@launch
                val day=item.reminderDay(dao) ?: return@launch
                val slot=item.reminderSlot(day)
                if(slot.notice(target,binding,System.currentTimeMillis(),context.permitsStopNotice())==null)return@launch
                val manager=context.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel(REMINDER_CHANNEL,
                    context.getString(R.string.notification_channel),NotificationManager.IMPORTANCE_HIGH))
                val open=PendingIntent.getActivity(context,0,Intent(context,MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                if(dao.getItem(id)!=item || item.reminderDay(dao)!=day)return@launch
                val now=System.currentTimeMillis()
                val label=slot.notice(target,binding,now,context.permitsStopNotice()) ?: return@launch
                val content=NotificationCompat.Builder(context,REMINDER_CHANNEL)
                    .setSmallIcon(R.drawable.ic_app).setContentTitle(label)
                    .setContentText(item.title+" · "+slot.localStart).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(slot.end-now)
                    .addExtras(android.os.Bundle().apply{putLong(REMINDER_AT,target);putString(REMINDER_BINDING,binding)}).build()
                manager.notify(REMINDER_TAG+id,id.hashCode(),content)
                val latest=dao.getItem(id)
                if(latest!=item || latest.reminderDay(dao)!=day || !context.permitsStopNotice())manager.cancel(REMINDER_TAG+id,id.hashCode())
            } catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){ /* A missing, invalid or revoked alarm must not post stale data. */ }
            finally { task.finish() }
        }
    }
}

@AndroidEntryPoint
class RecoverAlarms : BroadcastReceiver() {
    @Inject lateinit var dao: AppDao
    @Inject lateinit var scheduler: ReminderScheduler
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> Unit
            else -> return
        }
        val task = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { scheduler.restore(dao) } finally { task.finish() }
        }
    }
}
