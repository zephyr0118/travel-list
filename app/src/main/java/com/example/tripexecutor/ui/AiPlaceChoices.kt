package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.curatedPlaces
import com.example.tripexecutor.domain.safeText
import com.example.tripexecutor.provider.Site
import com.example.tripexecutor.provider.landmarks
import com.example.tripexecutor.provider.publicCovers
import kotlinx.coroutines.*

/** The names in the bundle, followed by the nearby offline index. Keep
 * proximity order within each group and do not invent popularity counts. */
internal fun aiRecommendedPlaces(town:String,featured:List<String>,nearby:List<Site>):List<AiPlace>{
    if(town.isBlank())return emptyList()
    val city=town.removeSuffix("市")
    val names=linkedSetOf<String>()
    if(city=="北京")handbookImages.mapTo(names){it.subject}
    names.addAll(featured)
    curatedPlaces(city).mapTo(names){it.first}
    landmarks.filter{it.city==city && !it.name.endsWith("站")}.mapTo(names){it.name}
    val covers=publicCovers
    nearby.sortedWith(compareBy<Site>(
        {it.parentId.isNotBlank()},{it.id !in covers},
        {it.files.isEmpty() && it.commons.isBlank()},{it.entity.isBlank()},{it.rank!=1}
    )).mapTo(names){it.name}
    return names.asSequence().filter{it.isNotBlank() && safeText(it)}
        .map{AiPlace(it,town)}.take(18).toList()
}

internal fun aiTogglePlaces(selected:List<AiPlace>,shown:List<AiPlace>):List<AiPlace>{
    val visible=shown.toSet()
    return if(selected.containsAll(visible))selected.filterNot{it in visible}
    else (selected+shown).distinct()
}

/** The same public photo and its source as on the trip shelf. This reads
 * packaged images and the approved cache only. No personal album, network
 * fallback, coordinates or sharing of manually entered places. */
@Composable internal fun AiPlaceTile(spot:AiPlace,checked:Boolean?=null,toggle:(()->Unit)?=null){
    val context=LocalContext.current.applicationContext
    val city=spot.city
    val local=remember(spot){
        atlas.firstOrNull{it.city==city.removeSuffix("市") && it.name==spot.name}
    }
    val detail=remember(spot){
        val item=ItemEntity("choice","new",poolState=PoolState.TRIP_POOL,type=ItemType.SIGHTSEEING,
            title=spot.name,city=city,sortOrder=0,createdAt="",updatedAt="")
        item.readingSource(city)?.why ?: local?.why
    }
    val image by key(spot){
        produceState<Photo?>(null){
            if(city.isNotBlank())value=withContext(Dispatchers.IO){
                try{
                    TripHighlight("choice",spot.name,city,ItemType.SIGHTSEEING,null,true)
                        .pictureForShelf(context,"new")
                }catch(stopped:CancellationException){throw stopped}
                catch(_:Exception){null}
            }
        }
    }
    var viewer by remember(spot){mutableStateOf<Photo?>(null)}
    val operation=when{
        toggle==null->Modifier
        checked!=null->Modifier.toggleable(checked,role=Role.Checkbox){toggle()}
        else->Modifier.clickable(role=Role.Button,onClick=toggle)
    }
    val photo=image
    val tight=LocalConfiguration.current.screenWidthDp<360 || LocalDensity.current.fontScale>1.3f
    Row(Modifier.fillMaxWidth().clip(Curve).then(operation).heightIn(min=54.dp).padding(vertical=9.dp),
        verticalAlignment=if(detail==null)Alignment.CenterVertically else Alignment.Top){
        val size=if(tight)64.dp else 81.dp
        if(photo!=null){
            val label="查看"+spot.name+"图片与来源"
            Box(Modifier.size(size).clip(RoundedCornerShape(13.dp)).background(chalk)
                .clickable(role=Role.Button,onClickLabel=label){viewer=photo}){
                RealImage(photo.uri,label,Modifier.matchParentSize())
            }
            Space(12)
        }else{
            Box(Modifier.size(if(detail==null)42.dp else size).clip(Curve).background(chalk),
                contentAlignment=Alignment.Center){
                Icon(Icons.Outlined.Place,null,Modifier.size(21.dp),tint=muted)
            }
            Space(12)
        }
        Column(Modifier.weight(1f)){
            Text(spot.name,fontSize=16.sp,lineHeight=21.sp,color=coal,fontWeight=FontWeight.SemiBold,
                maxLines=if(tight)3 else 2,overflow=TextOverflow.Ellipsis)
            if(city.isNotEmpty()){
                Gap(5)
                // The label carries the real city and optional local guide
                // context. There is no public count of saves or popularity.
                val fact=when{
                    tight || city.length>5->null
                    local!=null && local.minutes>0->"建议 "+humanMinutes(local.minutes.toLong())
                    !detail.isNullOrBlank()->"游览建议"
                    else->null
                }
                val night=paper!=Color.White
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(city,Modifier.weight(1f,fill=false)
                        .background(if(night)Color(0xff4d3820)else Color(0xfffff1d8),RoundedCornerShape(5.dp))
                        .padding(horizontal=6.dp,vertical=1.dp),
                        fontSize=11.sp,lineHeight=15.sp,color=if(night)Color(0xffffcb7e)else Color(0xff985809),
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(fact!=null){
                        Space(6)
                        Text(fact,Modifier.background(chalk,RoundedCornerShape(5.dp))
                            .padding(horizontal=5.dp,vertical=1.dp),fontSize=11.sp,lineHeight=15.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis,color=muted)
                    }
                }
            }
            if(!detail.isNullOrBlank()){
                Gap(5)
                Text(detail,fontSize=13.sp,lineHeight=17.sp,color=if(paper==Color.White)Color(0xff515154)else Ink,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
            }
        }
        if(checked!=null){Space(10);AiCheck(checked,Modifier.padding(top=2.dp))}
    }
    viewer?.let{PhotoViewer(listOf(it),0){viewer=null}}
}
