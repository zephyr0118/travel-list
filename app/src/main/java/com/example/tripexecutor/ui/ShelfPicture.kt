package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Only reads the local gazetteer, packaged credits and the validated public
 * media cache. Private attachments can appear here only by an explicit cover
 * choice, handled before this lookup. Never triggers a search. */
internal suspend fun TripHighlight.pictureForShelf(ctx:Context,tripId:String):Photo? {
    if(type!=ItemType.SIGHTSEEING && type!=ItemType.ACTIVITY)return null
    val stop=ItemEntity(id,tripId,poolState=PoolState.TRIP_POOL,type=type,title=title,city=city,
        sourceType=sourceType,sortOrder=0,createdAt="",updatedAt="")
    fun credit(id:String,folder:String,c:Credit)=Photo("asset://$folder/$id.jpg",
        "${c.name} · © ${c.author} · ${c.license}",true,c.source,c.terms)
    stop.landmark(city)?.source?.let{code->credits[code]?.let{return credit(code,"landmarks",it)}}
    waySubject(title,city)?.let{code->wayPhotos[code]?.let{return credit(code,"ways",it)}}
    if (canUseCache) stop.handbookPhotos(city).firstOrNull()?.let { return it }
    if(ensureCoverReady(ctx,city))stop.publicCover(city)?.let{return it.creditedPhoto()}
    if(canUseCache)stop.lookupKey(city)?.let{key->
        PublicData.media(ctx,key).firstOrNull()?.let{return Photo(it.uri(ctx),
            "© ${it.artist} · ${it.license}",true,it.page,it.terms,it.width,it.height)}
    }
    return null
}

internal fun PublicCover.creditedPhoto()=Photo("asset://$path",
    "$title · © $author · $license · Wikimedia Commons · 原样缩略图，显示时缩放或裁切，沿用原许可",
    true,source,terms)

@Composable internal fun ShelfPicture(vm:MainViewModel,trip:TripEntity) {
    val ctx=LocalContext.current.applicationContext
    val custom=trip.cover()
    val photo by key(trip.id,custom){
        produceState<Photo?>(custom?.let{Photo(it,trip.name+"封面")}) {
            if(custom==null){
                combine(vm.repo.highlights(trip.id).distinctUntilChanged(),PublicData.revision){places,_->places}
                    .collectLatest{places->
                        value=withContext(Dispatchers.IO){
                            for(subject in places) {
                                ensureActive()
                                subject.pictureForShelf(ctx,trip.id)?.let{return@withContext it}
                            }
                            null
                        }
                    }
            }
        }
    }
    var viewer by remember(trip.id){mutableStateOf<Photo?>(null)}
    Box(Modifier.size(80.dp,72.dp).clip(Curve).background(C.primaryContainer),contentAlignment=Alignment.Center) {
        if(photo==null)TravelRibbon(Modifier.size(63.dp,57.dp))
        else photo?.let{p->
            // Keep the parent row's open action. The source is also available
            // on the matching station and via this independent image target.
            RealImage(p.uri,p.label,Modifier.matchParentSize().clickable(onClickLabel="查看封面与来源"){viewer=p})
        }
    }
    viewer?.let{p->PhotoViewer(listOf(p),0){viewer=null}}
}
