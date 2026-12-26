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
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.*
import com.example.tripexecutor.data.AppDao
import dagger.hilt.android.AndroidEntryPoint

class ReminderScheduler @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun restore(dao: AppDao) {
        dao.reminders().forEach { item ->
            cancel(item.id)
            val day = item.dayId?.let { dao.getDay(it) } ?: return@forEach
            val trip = dao.getTrip(item.tripId) ?: return@forEach
            if (!trip.archived && item.status.name == "PLANNED") schedule(item, day.copy(timezoneId=day.timezoneId ?: trip.defaultTimezoneId))
        }
    }
    fun schedule(item: ItemEntity, day: DayEntity): Result<Long> = runCatching {
        require(item.reminderEnabled && item.startLocalTime != null) { "该项目未开启提醒或缺少时间" }
        val date = day.date?.let(LocalDate::parse) ?: error("Day 未绑定日期，无法调度提醒")
        val zone = ZoneId.of(item.timezoneId ?: day.timezoneId ?: error("缺少时区"))
        val local = LocalDateTime.of(date.plusDays(item.dateShift?.toLong() ?: 0), LocalTime.parse(item.startLocalTime))
        require(zone.rules.getValidOffsets(local).size == 1) { "请先核对夏令时切换时刻" }
        val instant = local.atZone(zone).minusMinutes((item.reminderMinutesBefore ?: 0).toLong()).toInstant().toEpochMilli()
        require(instant > System.currentTimeMillis()) { "提醒时间已经过去，请调整项目时间或关闭提醒" }
        val intent = Intent(context, ReminderReceiver::class.java).setData(android.net.Uri.fromParts("trip", item.id, null)).putExtra("itemId", item.id).putExtra("title", item.title)
        val pending = PendingIntent.getBroadcast(context, item.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, instant, pending)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, instant, pending)
        instant
    }
    fun cancel(itemId: String) {
        PendingIntent.getBroadcast(context, itemId.hashCode(), Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let { context.getSystemService(AlarmManager::class.java).cancel(it); it.cancel() }
        PendingIntent.getBroadcast(context, itemId.hashCode(), Intent(context, ReminderReceiver::class.java).setData(android.net.Uri.fromParts("trip", itemId, null)), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let { context.getSystemService(AlarmManager::class.java).cancel(it); it.cancel() } }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("trip_reminders", context.getString(R.string.notification_channel), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(intent.getStringExtra("itemId").hashCode(), NotificationCompat.Builder(context, "trip_reminders")
            .setSmallIcon(R.drawable.ic_app).setContentTitle("建议出发").setContentText(intent.getStringExtra("title") ?: "下一项行程")
            .setContentIntent(open).setAutoCancel(true).build())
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
