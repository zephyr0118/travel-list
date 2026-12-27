package com.example.tripexecutor.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.example.tripexecutor.provider.CityAtlas
import com.example.tripexecutor.provider.PlaceArea
import com.example.tripexecutor.provider.lookupName

internal data class AiDestinationMatch(
    val label:String, val destination:String, val region:String
)

/**
 * Use the packaged administrative index. A display name is not always a
 * destination: several different cities have a district called 鼓楼区.
 * Keep its parent when selecting and never use a district centre as a POI.
 */
internal fun aiAreaMatches(query:String,areas:List<PlaceArea>):List<AiDestinationMatch>{
    if(query.isBlank() || query.length>32 || query.first() !in '一'..'龥')return emptyList()
    val matches=areas.asSequence().filter{
        it.name.startsWith(query) || (it.level==6 && it.city.isNotEmpty() &&
            query.length>it.city.length && query.startsWith(it.city) && (it.city+it.name).startsWith(query))
    }.sortedWith(compareBy<PlaceArea>({it.name!=query && it.name.removeSuffix("市")!=query},
        {it.level},{it.name.length},{it.name},{it.province},{it.city}))
    return matches.map { area->
        val name=if(area.level==6)area.lookupName() else area.name.removeSuffix("市")
        val path=listOf(area.province,area.city,area.name)
            .filter(String::isNotBlank).distinct().joinToString(" · ")
        AiDestinationMatch(area.name,name,path)
    }.filter{it.destination.isNotBlank()}.distinctBy{it.destination}.take(6).toList()
}

@Composable internal fun AiDestinationMatches(
    query:String, candidate:String?, local:List<AiDestinationMatch>, towns:List<String>, add:(String)->Unit
){
    val options=remember(query,candidate,local,towns){
        val exact=candidate?.takeIf{it==query || it==query.removeSuffix("市")}
        val fallback=exact ?: query
        val zone=CityAtlas.forecastZone(query)
        val custom=AiDestinationMatch(query,fallback,zone?.let{"时区  "+it}
            ?: if(exact!=null)"添加目的地" else "用这个名称作为目的地")
        val matches=when{
            local.isEmpty()->listOf(custom)
            // Keep a free-form region or town possible, e.g. 宁夏 or 大理.
            local.none{it.label==query || it.destination==fallback} && query.length>=2->local.take(4)+custom
            else->local.take(5)
        }
        matches.filterNot{it.destination in towns}
    }
    val highlight=Blue
    options.forEach{option->
        val name=option.label
        val at=name.indexOf(query)
        Row(Modifier.fillMaxWidth().clip(Curve).clickable(role=Role.Button){add(option.destination)}
            .heightIn(min=61.dp).padding(start=21.dp,end=20.dp,top=12.dp,bottom=7.dp),
            verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(buildAnnotatedString {
                    append(name)
                    if(at>=0)addStyle(SpanStyle(color=highlight,fontWeight=FontWeight.Medium),at,at+query.length)
                },color=muted,fontSize=18.sp,lineHeight=24.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(option.region,color=muted,fontSize=12.sp,lineHeight=18.sp,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            Space(8)
            Icon(Icons.Outlined.Add,"添加目的地 "+option.destination,Modifier.size(19.dp),tint=muted)
        }
    }
}
