package com.example.tripexecutor.platform

import android.content.Context
import android.content.SharedPreferences
import androidx.work.*
import com.example.tripexecutor.data.AppDao
import com.example.tripexecutor.data.DepartureDay
import com.example.tripexecutor.provider.*
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A city forecast is shared between trips. There is no itinerary, route,
 * contact or booking data in the snapshot or in WorkManager input/output. */
internal data class ForecastTarget(val city:String,val date:LocalDate,val zone:String)

internal fun forecastTargets(
    days:List<DepartureDay>,
    now:Instant,
    resolve:(String)->Pair<String,String>?
):List<ForecastTarget> = days.mapNotNull { row ->
    val date=runCatching{LocalDate.parse(row.date)}.getOrNull() ?: return@mapNotNull null
    val (city,zone)=resolve(row.city.trim()) ?: return@mapNotNull null
    val here=runCatching{now.atZone(ZoneId.of(zone)).toLocalDate()}.getOrNull() ?: return@mapNotNull null
    if (date<here || date>here.plusDays(2)) null else ForecastTarget(city,date,zone)
}.distinct().sortedBy{it.date}

@Serializable internal data class WeatherNotice(
    val city:String,val date:String,val zone:String,val checked:Long,
    val rain:Int,val low:Double,val high:Double,val previousRain:Int?=null
) {
    fun current(now:Instant):Boolean {
        if (checked<=0 || now.toEpochMilli()-checked !in 0L until 12*3_600_000L) return false
        val local=runCatching { now.atZone(ZoneId.of(zone)).toLocalDate() }.getOrNull() ?: return false
        val target=runCatching { LocalDate.parse(date) }.getOrNull() ?: return false
        return target>=local && target<=local.plusDays(2)
    }
    val needsDecision get()=rain>=60 || high>=35 || low<=0
    val increasedRisk get()=rain>=60 && previousRain!=null && previousRain<60 && rain-previousRain>=20
}

internal fun ForecastTarget.verified(f:ForecastResult,now:Instant,previous:WeatherNotice?):WeatherNotice? {
    val rain=f.rainProbability ?: return null
    val low=f.lowCelsius ?: return null
    val high=f.highCelsius ?: return null
    if (city!=f.city || date!=f.date || f.zoneId!=zone || rain !in 0..100 ||
        !low.isFinite() || !high.isFinite() || low>high || now.toEpochMilli()-f.recorded !in 0L..3_600_000L) return null
    val before=previous?.takeIf{it.city==city && it.date==date.toString() && it.zone==zone && it.current(now)}
    if (before!=null && before.checked>=f.recorded) return before
    return WeatherNotice(city,date.toString(),zone,f.recorded,rain,low,high,before?.rain)
}

@Serializable internal data class DepartureCheck(
    val attempted:Long=0,val wanted:Int=0,val obtained:Int=0,val forecasts:List<WeatherNotice> = emptyList()
)

internal object DepartureChecks {
    private const val NAME="along.public.departure.weather"
    private const val OPT="departureWeather61"
    private const val LAST="weatherCheck61"
    private val lock=Mutex()
    private val json=Json { ignoreUnknownKeys=true }
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("layers04",Context.MODE_PRIVATE)
    private var observer:SharedPreferences.OnSharedPreferenceChangeListener?=null
    private var generation=0L
    val changes=MutableStateFlow(0L)

    fun enabled(ctx:Context)=ctx.publicInfoEnabled() && prefs(ctx).getBoolean(OPT,false)

    /** All public-data switches including the map and onboarding can revoke permission. */
    fun watch(context:Context) {
        val ctx=context.applicationContext
        observer=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
            if (key==null || key=="research" || key=="online" || key=="routes61" || key==OPT) {
                if (!ctx.publicInfoEnabled() && prefs(ctx).getBoolean(OPT,false)) set(ctx,false)
                changes.value++
            }
        }.also{prefs(ctx).registerOnSharedPreferenceChangeListener(it)}
        if (prefs(ctx).getBoolean(OPT,false) && !ctx.publicInfoEnabled()) set(ctx,false)
    }

    @Synchronized fun set(ctx:Context,allow:Boolean) {
        val permit=allow && ctx.publicInfoEnabled()
        generation++
        val work=WorkManager.getInstance(ctx.applicationContext)
        if (!permit) {
            prefs(ctx).edit().remove(OPT).remove(LAST).apply()
            work.cancelUniqueWork(NAME)
        } else {
            val limits=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true).build()
            val request=PeriodicWorkRequestBuilder<DepartureWeatherWorker>(6,TimeUnit.HOURS)
                .setConstraints(limits).build()
            prefs(ctx).edit().putBoolean(OPT,true).apply()
            work.enqueueUniquePeriodicWork(NAME,ExistingPeriodicWorkPolicy.KEEP,request)
        }
        changes.value++
    }

    fun read(ctx:Context):DepartureCheck {
        if (!enabled(ctx)) return DepartureCheck()
        val raw=prefs(ctx).getString(LAST,null) ?: return DepartureCheck()
        return runCatching { json.decodeFromString<DepartureCheck>(raw) }.getOrDefault(DepartureCheck())
    }

    fun city(raw:String):Pair<String,String>? {
        // Do not use fuzzy trip-title extraction for outbound requests.
        val name=CityAtlas.localName(raw) ?: return null
        val zone=CityAtlas.forecastZone(name) ?: return null
        if (CityAtlas.center(name)==null) return null
        return name to zone
    }

    suspend fun check(ctx:Context,dao:AppDao):DepartureCheck?=withContext(Dispatchers.IO) {
        val start=synchronized(this@DepartureChecks){generation}
        fun allowed()=synchronized(this@DepartureChecks){enabled(ctx) && generation==start}
        lock.withLock {
            if (!allowed()) return@withLock null
            CityAtlas.index(ctx)
            val now=Instant.now()
            val utc=now.atZone(ZoneId.of("UTC")).toLocalDate()
            val days=dao.departureDays(utc.minusDays(1).toString(),utc.plusDays(3).toString())
            val cloud=com.example.tripexecutor.ui.DepartureMonitor.covered(ctx,dao)
            val targets=forecastTargets(days,now,::city).filterNot{(it.city to it.date.toString()) in cloud}
            val previous=read(ctx).forecasts.filter{it.current(now)}
            val results=mutableListOf<WeatherNotice>()
            val unavailable=mutableSetOf<String>()
            var obtained=0
            for (target in targets) {
                currentCoroutineContext().ensureActive()
                if (!allowed()) return@withLock null
                val before=previous.find{it.city==target.city && it.date==target.date.toString() && it.zone==target.zone}
                val response=if(target.city in unavailable)null else try{
                    PublicData.forecastEvidence(ctx,target.city,target.date)
                }catch (cancel:CancellationException){throw cancel}
                catch (_:Exception){unavailable.add(target.city);null}
                val fresh=response?.let{target.verified(it,Instant.now(),before)}
                if (fresh!=null){results+=fresh;obtained++}
                else if (before!=null)results+=before
            }
            currentCoroutineContext().ensureActive()
            val outcome=DepartureCheck(System.currentTimeMillis(),targets.size,obtained,results)
            synchronized(this@DepartureChecks) {
                if (!allowed()) return@withLock null
                prefs(ctx).edit().putString(LAST,json.encodeToString(outcome)).apply()
                changes.value++
            }
            outcome
        }
    }
}

@EntryPoint @InstallIn(SingletonComponent::class)
internal interface DepartureData {
    fun dao():AppDao
}

class DepartureWeatherWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork():Result {
        if (!DepartureChecks.enabled(applicationContext)) return Result.success()
        return try {
            val source=EntryPointAccessors.fromApplication(applicationContext,DepartureData::class.java)
            DepartureChecks.check(applicationContext,source.dao())
            Result.success()
        } catch (cancel:CancellationException) { throw cancel }
        catch (_:Exception) { Result.failure() }
    }
}
