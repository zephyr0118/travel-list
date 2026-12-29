package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

internal enum class ArtMode(val label:String){
    REAL("只用实景"), PRIORITY("优先重点"), ALL("全部补齐")
}

internal data class ArtChoice(val mode:ArtMode,val amount:String=""){
    val draws get()=mode!=ArtMode.REAL
    val valid get()=!draws || amount.isEmpty() || amount.matches(Regex("[1-9][0-9]{0,2}"))
    val cap get()=amount.toIntOrNull()?.takeIf{valid && draws}
    val summary get()=mode.label+when{
        cap!=null->" · 每份规划最多新绘 "+cap+" 张"
        mode==ArtMode.ALL->" · 新绘不限张数"
        mode==ArtMode.PRIORITY->" · 最多 3 处"
        else->""
    }
    fun save(previous:CloudOptions):CloudOptions{
        require(valid)
        return previous.copy(fillSights=draws,autoArt=draws,priorityArt=mode==ArtMode.PRIORITY,
            artLimit=if(draws)cap else previous.artLimit)
    }
}

internal fun CloudOptions.artChoice()=ArtChoice(when{
    fillSights==false->ArtMode.REAL
    fillSights==true->if(priorityArt)ArtMode.PRIORITY else ArtMode.ALL
    autoArt->ArtMode.PRIORITY // The old, smaller inline grant cannot become unlimited.
    else->ArtMode.REAL
},artLimit?.toString().orEmpty())

@Composable internal fun ArtSelection(value:ArtChoice,change:(ArtChoice)->Unit){
    Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical=7.dp),
        horizontalArrangement=Arrangement.spacedBy(5.dp)){
        ArtMode.entries.forEach{mode->
            val on=mode==value.mode
            Box(Modifier.weight(1f).clip(Curve).background(if(on)coal else Tint)
                .selectable(on,role=Role.RadioButton){change(value.copy(mode=mode))}
                .heightIn(min=48.dp).padding(horizontal=4.dp,vertical=7.dp),contentAlignment=Alignment.Center){
                Text(mode.label,fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium,
                    color=if(on)paper else Ink)
            }
        }
    }
    Caption(when(value.mode){
        ArtMode.REAL->"只查找实景。缺图时留白，不会新绘。"
        ArtMode.PRIORITY->"先找实景。有实景封面时选 2 处，否则连封面选 3 处。优先考虑固定安排和停留较久的景点。"
        ArtMode.ALL->"先找实景，仍缺图时逐站补齐。未设上限时不限张数。"
    })
    if(value.draws){
        Gap(8)
        Field(value.amount,"每份规划新绘上限（可留空）",numeric=true){change(value.copy(amount=it))}
        if(!value.valid)Caption("请填 1 至 999 的整数，或留空。",C.error)
        Caption("AI 示意只使用公开地名和季节。复用已有图片不占上限，新绘可能按张计费，结果未确认也占用名额。")
    }
}

@Composable internal fun ArtPreferences(cloud:CloudPlan,settings:CloudOptions){
    var editing by remember{mutableStateOf(false)}
    val saved=settings.artChoice()
    Menu("旅行配图",saved.summary){editing=true}
    if(editing){
        var pending by remember{mutableStateOf(saved)}
        AiSheet(onDismissRequest={editing=false},title={Head("旅行配图")},scrollBody=true,text={
            Column{
                ArtSelection(pending){pending=it}
                Gap(9)
                Caption("设置对新规划生效。已开始的补图可在对应攻略中暂停或停止。")
            }
        },confirmButton={
            Action(if(pending.draws)"允许计费并保存" else "保存",filled=true,enabled=pending.valid){
                val choice=pending
                cloud.launchWork{cloud.saveOptions{choice.save(it)}}
                editing=false
            }
        },dismissButton={Action("取消"){editing=false}})
    }
}
