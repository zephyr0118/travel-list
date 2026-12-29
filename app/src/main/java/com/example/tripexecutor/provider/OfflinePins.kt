package com.example.tripexecutor.provider

import android.content.Context
import com.example.tripexecutor.data.fingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val digest=Regex("[a-f0-9]{64}")
private const val SAFETY_RESERVE=20L*1024*1024

/** References to licensed shared files only. Room remains the owner of each trip. */
@Serializable internal data class OfflinePin(val stamp:String,val images:Set<String>,val savedAt:Long){
    fun valid()=savedAt>0 && stamp.matches(digest) && images.all{it.matches(digest)}
    fun matches(revision:String,files:Set<String>)=revision==stamp && files==images
}

internal fun offlineDownloads(wanted:List<String>,cached:Set<String>,allowed:Boolean,available:Long):List<String>{
    if(!allowed || available<=SAFETY_RESERVE)return emptyList()
    val count=((available-SAFETY_RESERVE)/PhotoCache.MAX_BYTES).coerceAtMost(wanted.size.toLong()).toInt()
    return wanted.asSequence().filter{it !in cached && it.matches(digest)}.distinct().take(count).toList()
}

/** A pause affects only new public photo downloads. Always register files that
 * already passed attribution, withdrawal and local integrity checks. */
internal inline fun <T:Any> offlinePicture(cached:T?,paused:()->Boolean,download:()->T?):T? =
    cached ?: if(paused())null else download()

internal object OfflinePins {
    private val revision=MutableStateFlow(0L)
    val changes=revision.asStateFlow()
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("offline_days90",Context.MODE_PRIVATE)
    private fun hash(text:String)=text.encodeToByteArray().fingerprint()
    private fun key(trip:String,day:String)=hash(trip)+"."+hash(day)
    // A trip-scoped flag survives leaving this screen, reconnect and process
    // death. The suffix cannot collide with the hash of a day. No labels or URLs.
    fun picturesPaused(ctx:Context,trip:String?):Boolean =
        trip!=null && prefs(ctx).getBoolean(hash(trip)+".paused",false)

    fun pausePictures(ctx:Context,trip:String,pause:Boolean){
        val k=hash(trip)+".paused"
        val editor=prefs(ctx).edit()
        if(pause)editor.putBoolean(k,true) else editor.remove(k)
        // apply changes in memory synchronously, before queued IO checks again.
        editor.apply()
        revision.value++
    }
    private fun decode(value:Any?)=(value as? String)?.let{
        runCatching{Json.decodeFromString(OfflinePin.serializer(),it)}.getOrNull()?.takeIf(OfflinePin::valid)
    }
    fun protectedImages(ctx:Context)=prefs(ctx).all.values.mapNotNull(::decode).flatMap{it.images}.toSet()
    fun saved(ctx:Context,trip:String,days:List<String>):Map<String,OfflinePin>{
        val values=prefs(ctx).all
        if(values.isEmpty())return emptyMap()
        return days.mapNotNull{id->decode(values[key(trip,id)])?.let{id to it}}.toMap()
    }

    /** Automatic updates can only replace the exact record they read. In
     * particular they cannot undo a day removal or a public cache purge. */
    suspend fun update(ctx:Context,trip:String,generation:Long,previous:Map<String,OfflinePin>,
                       records:Map<String,OfflinePin>)=withContext(Dispatchers.IO){
        publicWrites.save(generation){
            val store=prefs(ctx)
            val edit=store.edit()
            var changed=false
            for((day,pin) in records){
                require(pin.valid())
                val k=key(trip,day)
                val current=decode(store.getString(k,null))
                if(current!=previous[day] || current?.matches(pin.stamp,pin.images)==true)continue
                edit.putString(k,Json.encodeToString(OfflinePin.serializer(),pin))
                changed=true
            }
            if(changed){
                check(edit.commit())
                revision.value++
            }
        }
    }
    suspend fun release(ctx:Context,trip:String,day:String?=null)=withContext(Dispatchers.IO){
        publicWrites.save(publicWrites.generation()){
            val store=prefs(ctx)
            val prefix=hash(trip)+"."
            val keys=store.all.keys.filter{it.startsWith(prefix) && (day==null || it==key(trip,day))}
            if(keys.isNotEmpty()){
                val edit=store.edit()
                keys.forEach{edit.remove(it)}
                check(edit.commit())
                revision.value++
            }
        }
    }
    /** Called under the public cache writer. No other attachments are touched. */
    fun clear(ctx:Context){
        check(prefs(ctx).edit().clear().commit())
        revision.value++
    }
}
