package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*

internal enum class ChoiceButton { NEUTRAL, PRIMARY, REMOVE }
internal val LocalChoiceButton=staticCompositionLocalOf<ChoiceButton?>{null}

/** Reuse the schedule drawer, including its back handling, keyboard insets
 * and scrolling. There is a single vertical scroller above a fixed footer. */
@Composable internal fun TravelChoice(
    onDismissRequest:()->Unit,
    title:@Composable ()->Unit,
    text:@Composable ()->Unit,
    confirmButton:@Composable ()->Unit,
    dismissButton:(@Composable ()->Unit)?=null,
    destructive:Boolean=false,
){
    Panel(close=onDismissRequest,footer={
        Gap(if(destructive)24 else 14)
        Row(Modifier.fillMaxWidth().padding(horizontal=if(destructive)20.dp else 0.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            if(dismissButton!=null){
                Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                    CompositionLocalProvider(LocalChoiceButton provides ChoiceButton.NEUTRAL){dismissButton()}
                }
            }
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                val choice=if(destructive)ChoiceButton.REMOVE else if(dismissButton==null)
                    ChoiceButton.NEUTRAL else ChoiceButton.PRIMARY
                CompositionLocalProvider(LocalChoiceButton provides choice){confirmButton()}
            }
        }
        if(destructive)Gap(12)
    }){
        Box(Modifier.fillMaxWidth().padding(top=if(destructive)13.dp else 5.dp).semantics{heading()},
            contentAlignment=Alignment.Center){
            ProvideTextStyle(LocalTextStyle.current.copy(textAlign=TextAlign.Center)){title()}
        }
        Gap(13)
        text()
    }
}

@Composable internal fun ConfirmRemoval(
    title:String, detail:String, button:String, cancel:()->Unit, enabled:Boolean=true,
    confirm:()->Unit
){
    TravelChoice(cancel,destructive=true,
        title={Text(title,color=coal,fontSize=19.sp,lineHeight=26.sp,fontWeight=FontWeight.SemiBold)},
        text={Text(detail,color=Sub,fontSize=14.sp,lineHeight=21.sp,textAlign=TextAlign.Center,
            modifier=Modifier.fillMaxWidth().padding(horizontal=13.dp,vertical=3.dp))},
        confirmButton={Action(button,enabled=enabled,click=confirm)},
        dismissButton={Action("取消",enabled=enabled,click=cancel)})
}

@Composable internal fun ChoiceAction(label:String,icon:ImageVector?,enabled:Boolean,kind:ChoiceButton,click:()->Unit){
    val bg=when{
        !enabled->Tint
        kind==ChoiceButton.PRIMARY->coal
        kind==ChoiceButton.REMOVE->if(paper==Color.White)Color(0xffcf324c) else Color(0xffff8e9c)
        else->if(paper==Color.White)Color(0xfff4f4f4) else Tint
    }
    val fg=when{
        !enabled->Sub
        kind==ChoiceButton.NEUTRAL->coal
        else->paper
    }
    Surface(onClick=click,shape=CircleShape,color=bg,contentColor=fg,enabled=enabled,
        modifier=Modifier.fillMaxWidth().semantics{role=Role.Button}){
        Row(Modifier.heightIn(min=48.dp).padding(horizontal=10.dp,vertical=8.dp),
            horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically){
            if(icon!=null){Icon(icon,null,Modifier.size(18.dp));Space(5)}
            Text(label,color=fg,fontSize=15.sp,lineHeight=21.sp,fontWeight=FontWeight.Medium,
                textAlign=TextAlign.Center)
        }
    }
}
