package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.runtime.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import java.time.Instant

internal data class OfflineMedia(val sizes:Map<String,Long>,val wanted:Map<CloudJob,Set<String>>){
    val missing get()=wanted.values.flatten().toSet()-sizes.keys
    val bytes get()=sizes.values.sum()
}

internal fun Book.offlineMedia(ctx:Context,d:DayEntity,photos:Map<CloudJob,List<CloudPhoto>>):OfflineMedia{
    val rows=on(d.id).filter{it.status!=ItemStatus.SKIPPED}
    val keys=rows.mapNotNull{it.stationAlbumKey(trip,d.primaryCity)}.toSet()
    val wanted=photos.mapValues{(_,list)->list.filter{it.stationKeys.any(keys::contains)}.map{it.photo.image}.toSet()}
        .filterValues{it.isNotEmpty()}
    val sizes=rows.flatMap{PublicData.stationMedia(ctx,it,trip,d.primaryCity)}
        .distinctBy{it.image}.associate{it.image to it.storedSize(ctx)}.filterValues{it>0}
    return OfflineMedia(sizes,wanted)
}

private suspend fun MainViewModel.indexDays(b:Book,days:List<DayEntity>,generation:Long,previous:Map<String,OfflinePin>,
                                          catalogue:Map<CloudJob,List<CloudPhoto>>,now:Instant):OfflineMedia{
    val (records,media)=withContext(Dispatchers.IO){
        val records=mutableMapOf<String,OfflinePin>()
        val saved=mutableMapOf<String,Long>()
        val wishes=mutableMapOf<CloudJob,Set<String>>()
        for(day in days){
            ensureActive()
            publicWrites.check(generation)
            val dayMedia=b.offlineMedia(context,day,catalogue)
            val stamp=b.offlineDay(day,now).stamp
            // Vault restoration on a cold start is asynchronous. Keep the
            // existing file protection while the same plan is being opened.
            // No file can be displayed through the index.
            val prior=previous[day.id]
            val retained=if(catalogue.isEmpty() && prior?.stamp==stamp)prior.images else emptySet()
            records[day.id]=OfflinePin(stamp,dayMedia.sizes.keys+retained,now.toEpochMilli())
            saved.putAll(dayMedia.sizes)
            for((job,images) in dayMedia.wanted)wishes[job]=wishes[job].orEmpty()+images
        }
        records to OfflineMedia(saved,wishes)
    }
    if(book.value!=b.copy(readings=emptyMap()) || chosen.value!=b.trip.id)
        throw CancellationException("Trip changed")
    OfflinePins.update(context,b.trip.id,generation,previous,records)
    return media
}

/** The normal vault/album reconnect is the only background transport.
 * Reconcile references after a Room or media change. No lookup, map tile,
 * refresh of an expired timestamp or new cloud turn is needed here. */
@Composable internal fun RefreshSavedDays(vm:MainViewModel,book:Book){
    val updates by OfflinePins.changes.collectAsState()
    val saved by produceState(emptyMap<String,OfflinePin>(),book.trip.id,book.days,updates){
        value=withContext(Dispatchers.IO){OfflinePins.saved(vm.context,book.trip.id,book.days.map{it.id})}
    }
    if(saved.isEmpty())return
    val resources=vm.cloud.resources
    val current=resources.offlineCatalogue(book.trip.id)
    if(current.keys.any{resources.loading[it.key]==true || it.key !in resources.expected})return
    val b by remember(book,resources){derivedStateOf{resources.timed(book)}}
    val photos=current.keys.map{resources.photos[it.key]?.size}
    LaunchedEffect(b,current,saved,photos,vm.cloud.connected){
        val generation=publicWrites.generation()
        try{
            val days=b.days.filter{it.id in saved}
            if(days.isNotEmpty())vm.indexDays(b,days,generation,saved,current,Instant.now())
        }catch(e:CancellationException){throw e}
        catch(_:Exception){/* A transient storage error cannot block reading or check-in. */}
    }
}

internal fun offlineSaveMessage(days:Int,missing:Int,paused:Boolean)=when{
    paused && missing>0->"公开图片下载已暂停 · 还有 "+missing+" 张待续存"
    paused->"公开图片下载已暂停，已取回的图片保留"
    missing>0->"文字与票务已保存 · 还有 "+missing+" 张待续存"
    else->"已保存 "+days+" 天，公开配图已就绪"
}

internal suspend fun MainViewModel.saveOffline(book:Book,days:List<DayEntity>,progress:(String)->Unit):String {
    fun paused()=OfflinePins.picturesPaused(context,book.trip.id)
    val generation=publicWrites.generation()
    val resources=cloud.resources
    val b=resources.timed(book)
    val catalogue=resources.offlineCatalogue(b.trip.id)
    val saved=withContext(Dispatchers.IO){OfflinePins.saved(context,b.trip.id,days.map{it.id})}
    progress("核对 "+days.size+" 天行程与本机图片")
    val local=indexDays(b,days,generation,saved,catalogue,Instant.now())
    if(paused())return offlineSaveMessage(days.size,local.missing.size,true)
    if(local.missing.isEmpty())return "已保存 "+days.size+" 天 · 行程与现有资料可离线查看"
    val allowed=cloud.connected && cloud.canSync && context.publicInfoEnabled()
    val downloads=withContext(Dispatchers.IO){
        offlineDownloads(local.missing.toList(),local.sizes.keys,allowed,context.filesDir.usableSpace)
    }.toMutableSet()
    if(paused())return offlineSaveMessage(days.size,local.missing.size,true)
    if(downloads.isEmpty())return if(allowed)"空间不足，已先保留文字、票务与现有图片"
        else "已保存本机资料，联网并允许公开图片后可继续保存"
    for((job,images) in local.wanted){
        if(paused())break
        val wanted=images.intersect(downloads)
        if(wanted.isEmpty())continue
        progress("文字和票务已保存 · 还需核对 "+downloads.size+" 张图")
        try{resources.resumePictures(job,wanted,generation)}
        catch(e:CancellationException){throw e}
        catch(_:Exception){continue}
        downloads.removeAll(wanted)
    }
    val next=withContext(Dispatchers.IO){OfflinePins.saved(context,b.trip.id,days.map{it.id})}
    val indexed=indexDays(resources.timed(book),days,generation,next,resources.offlineCatalogue(b.trip.id),Instant.now())
    return offlineSaveMessage(days.size,indexed.missing.size,paused())
}
