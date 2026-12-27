package com.example.tripexecutor.ui

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.LocalContext
import com.example.tripexecutor.data.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

/** Only reads the local gazetteer, packaged credits and the validated public
 * media cache. Private attachments can appear here only by an explicit cover
 * choice, handled before this lookup. Never triggers a search. */
internal suspend fun TripHighlight.pictureForShelf(ctx:Context,tripId:String):Photo? {
    if(type!=ItemType.SIGHTSEEING && type!=ItemType.ACTIVITY)return null
    if(latitude!=null || longitude!=null){
        val key=stationAlbumKey(tripId,routeTitle(title,renamedEvidence),type,city,latitude,longitude) ?: return null
        val real=PublicData.locationMedia(ctx,key).firstOrNull()
        if(real!=null)return Photo(real.uri(ctx),"© "+real.artist+" · "+real.license,true,
            real.page,real.terms,real.width,real.height)
        return null
    }
    val subject=routeTitle(title,renamedEvidence)
    val stop=ItemEntity(id,tripId,poolState=PoolState.TRIP_POOL,type=type,title=subject,city=city,
        sourceType=sourceType,sortOrder=0,createdAt="",updatedAt="")
    fun credit(id:String,folder:String,c:Credit)=Photo("asset://$folder/$id.jpg",
        "${c.name} · © ${c.author} · ${c.license}",true,c.source,c.terms)
    stop.landmark(city)?.source?.let{code->credits[code]?.let{return credit(code,"landmarks",it)}}
    waySubject(subject,city)?.let{code->wayPhotos[code]?.let{return credit(code,"ways",it)}}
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

@Composable internal fun ShelfPicture(vm:MainViewModel,trip:TripEntity,postcard:Boolean=false) {
    val ctx=LocalContext.current.applicationContext
    val custom=trip.cover()
    val receipts=vm.cloud.history.filter{it.resourceTrip==trip.id && (it.albumSaved>0 || (it.brief?.pictures ?: 0)>0)}
    LaunchedEffect(trip.id,custom,receipts.map{it.resultKey}) {
        if(custom==null && receipts.isNotEmpty())vm.cloud.resources.resume(trip.id)
    }
    val photo by key(trip.id,custom){
        produceState<Photo?>(custom?.let{Photo(it,trip.name+"封面")}) {
            if(custom==null){
                combine(vm.repo.highlights(trip.id).distinctUntilChanged(),PublicData.revision,JourneyArt.changes){places,_,_->places}
                    .collectLatest{places->
                        value=withContext(Dispatchers.IO){
                            for(subject in places) {
                                ensureActive()
                                subject.pictureForShelf(ctx,trip.id)?.let{return@withContext it}
                            }
                            places.firstNotNullOfOrNull{subject->
                                stationAlbumKey(trip.id,routeTitle(subject.title,subject.renamedEvidence),subject.type,subject.city,
                                    subject.latitude,subject.longitude)?.let{JourneyArt.at(it,cover=true)}
                            }
                        }
                    }
            }
        }
    }
    var viewer by remember(trip.id){mutableStateOf<Photo?>(null)}
    val cover=photo
    if(!postcard)ShelfFrame(cover,"查看封面与来源，"+trip.name){viewer=it}
    else {
        val shape=RoundedCornerShape(6.dp)
        Box(Modifier.size(68.dp,62.dp).shadow(3.dp,shape,spotColor=Color.Black.copy(.15f))
            .background(paper,shape).padding(3.dp).clip(RoundedCornerShape(4.dp))
            .background(chalk),contentAlignment=Alignment.Center){
            if(cover!=null)RealImage(cover.uri,"查看封面与来源，"+trip.name,
                Modifier.matchParentSize().clickable(role=Role.Button){viewer=cover})
            else Icon(Icons.Outlined.Map,null,Modifier.size(26.dp),Sub)
        }
    }
    viewer?.let{p->PhotoViewer(listOf(p),0){viewer=null}}
}
