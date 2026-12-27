package com.example.tripexecutor.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal val aiBackdrop:Color @Composable get()=
    if(paper==Color.White)Color(0xFFF5F5F8) else C.background

/**
 * The same white drawer serves short choices and long, selectable documents.
 * The body owns its scroll (lazy lists must receive bounded constraints).
 * The action stays reachable with the keyboard or large type.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AiSheet(
    onDismissRequest:()->Unit,
    title:@Composable ()->Unit,
    text:@Composable ()->Unit,
    modifier:Modifier=Modifier,
    dismissButton:(@Composable ()->Unit)?=null,
    confirmButton:(@Composable ()->Unit)?=null,
    busy:Boolean=false,
    scrollBody:Boolean=false,
) {
    val locked by rememberUpdatedState(busy)
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true,
        confirmValueChange={ it!=SheetValue.Hidden || !locked })
    ModalBottomSheet(
        onDismissRequest={ if(!locked)onDismissRequest() },
        sheetState=sheet,containerColor=paper,contentColor=coal,
        scrimColor=Color.Black.copy(.40f),tonalElevation=0.dp,
        shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),
        dragHandle=null
    ){
        val window=LocalWindowInfo.current.containerSize
        val density=LocalDensity.current
        val tight=window.height-WindowInsets.ime.getBottom(density)<320*density.density
        val side=if(window.width<350*density.density)15.dp else 20.dp
        Column(modifier.fillMaxWidth().padding(start=side,end=side,bottom=if(tight)2.dp else 12.dp)){
            if(!tight)Box(Modifier.align(Alignment.CenterHorizontally).padding(top=10.dp,bottom=4.dp)
                .size(34.dp,3.dp).background(quiet.copy(.67f),CircleShape))
            Row(Modifier.fillMaxWidth().heightIn(min=if(tight)48.dp else 52.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.weight(1f).heightIn(max=if(tight)54.dp else 110.dp).verticalScroll(rememberScrollState())
                    .semantics{heading()}){title()}
                Space(6)
                IconButton(onClick=onDismissRequest,enabled=!busy){
                    Icon(Icons.Outlined.Close,"关闭面板",Modifier.size(21.dp),tint=if(busy)quiet else coal)
                }
            }
            if(!tight)Gap(5)
            Box(Modifier.fillMaxWidth().weight(1f,fill=false)
                .then(if(scrollBody)Modifier.verticalScroll(rememberScrollState()) else Modifier)){
                text()
            }
            if(confirmButton!=null || dismissButton!=null){
                if(!tight)Gap(10)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=if(dismissButton==null)Arrangement.End else Arrangement.SpaceBetween){
                    if(dismissButton!=null){
                        Box(Modifier.weight(1f,fill=false)){dismissButton()}
                        Space(8)
                    }
                    if(confirmButton!=null){
                        Box(if(dismissButton==null)Modifier else Modifier.weight(1.65f,fill=false),
                            contentAlignment=Alignment.CenterEnd){confirmButton()}
                    }
                }
            }
        }
    }
}

/** Match the date rail, including its selection semantics and 22 dp underline. */
@Composable internal fun AiTab(
    title:String,active:Boolean,modifier:Modifier=Modifier,compact:Boolean=false,select:()->Unit
){
    val side=if(LocalDensity.current.fontScale>=1.55f)2.dp else 6.dp
    Column(modifier.semantics{selected=active}.clickable(role=Role.Tab,onClick=select)
        .heightIn(min=48.dp).padding(horizontal=side),horizontalAlignment=Alignment.CenterHorizontally){
        Box(Modifier.heightIn(min=40.dp).padding(top=8.dp,bottom=3.dp),contentAlignment=Alignment.Center){
            Text(title,fontSize=if(compact)12.sp else 14.sp,lineHeight=19.sp,letterSpacing=0.sp,
                fontWeight=if(active)FontWeight.Bold else FontWeight.Medium,
                color=if(active)coal else muted)
        }
        Box(Modifier.size(22.dp,3.dp).background(if(active)cyanLine else Color.Transparent,CircleShape))
        Gap(5)
    }
}

@Composable internal fun AiQuestion(value:String,modifier:Modifier=Modifier) {
    val long=value.length>110 || value.count{it=='\n'}>4
    var expanded by rememberSaveable(value){mutableStateOf(false)}
    Row(modifier.fillMaxWidth().padding(start=28.dp),horizontalArrangement=Arrangement.End){
        Column(Modifier.widthIn(max=456.dp).clip(RoundedCornerShape(20.dp,20.dp,6.dp,20.dp))
            .background(chalk).padding(horizontal=15.dp,vertical=12.dp)){
            Text(value,fontSize=16.sp,lineHeight=24.sp,color=coal,
                maxLines=if(expanded || !long) Int.MAX_VALUE else 4,overflow=TextOverflow.Ellipsis)
            if(long)Action(if(expanded)"收起" else "完整要求"){expanded=!expanded}
        }
    }
}

@Composable internal fun AiFrame(
    modifier:Modifier=Modifier,open:(()->Unit)?=null,
    content:@Composable ColumnScope.()->Unit
) {
    val curve=RoundedCornerShape(24.dp)
    Column(modifier.fillMaxWidth().shadow(5.dp,curve,spotColor=Color.Black.copy(.10f),
        ambientColor=Color.Black.copy(.09f)).clip(curve).background(paper).border(.65.dp,C.outlineVariant,curve)
        .then(if(open!=null)Modifier.clickable(role=Role.Button,onClick=open) else Modifier)
        .padding(horizontal=16.dp,vertical=15.dp),content=content)
}

@Composable internal fun AiSection(label:String,modifier:Modifier=Modifier){
    Text(label,modifier.semantics{heading()},color=coal,fontSize=18.sp,lineHeight=25.sp,
        fontWeight=FontWeight.SemiBold)
}

@Composable internal fun AiPrompt(
    label:String,icon:ImageVector,selected:Boolean=false,
    enabled:Boolean=true,immediate:Boolean=false,action:()->Unit
){
    Row(Modifier.fillMaxWidth().heightIn(min=50.dp).clip(Curve)
        .clickable(enabled=enabled,role=Role.Button,onClick=action)
        .padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically){
        Icon(icon,null,Modifier.size(19.dp),tint=coal)
        Space(11)
        Text(label,Modifier.weight(1f),color=coal,fontSize=15.sp,lineHeight=22.sp)
        Space(6)
        if(selected)Caption("已加入",Blue)
        else Icon(if(immediate)Icons.Outlined.ChevronRight else Icons.Outlined.Add,null,Modifier.size(18.dp),tint=muted)
    }
}

@Composable internal fun AiCheck(checked:Boolean,modifier:Modifier=Modifier){
    val active=if(checked)coal else Color.Transparent
    Box(modifier.size(22.dp).clip(CircleShape).background(active)
        .border(1.dp,if(checked)coal else quiet,CircleShape),contentAlignment=Alignment.Center){
        if(checked)Icon(Icons.Outlined.Check,null,Modifier.size(15.dp),tint=paper)
    }
}

@Composable internal fun AiField(
    value:String, label:String, modifier:Modifier=Modifier,
    lines:Int=1, hint:String?=null, enabled:Boolean=true,
    keyboard:KeyboardType=KeyboardType.Text, update:(String)->Unit
){
    val interaction=remember{MutableInteractionSource()}
    val editing by interaction.collectIsFocusedAsState()
    val radius=RoundedCornerShape(19.dp)
    BasicTextField(value,update,modifier=modifier.fillMaxWidth().padding(vertical=3.dp)
        .semantics{contentDescription=label},enabled=enabled,
        textStyle=LocalTextStyle.current.copy(fontSize=16.sp,lineHeight=23.sp,
            color=if(enabled)coal else quiet,fontWeight=FontWeight.Medium),
        minLines=lines,maxLines=if(lines==1)1 else 7,singleLine=lines==1,
        keyboardOptions=KeyboardOptions(keyboardType=keyboard),interactionSource=interaction,
        cursorBrush=SolidColor(cyanLine),decorationBox={inner->
            Column(Modifier.fillMaxWidth()){
                Text(label,Modifier.clearAndSetSemantics{},color=if(editing)Blue else muted,
                    fontSize=14.sp,lineHeight=20.sp)
                Gap(8)
                Box(Modifier.fillMaxWidth().border(if(editing)1.2.dp else .85.dp,
                    if(editing)cyanLine else if(paper==Color.White)Color(0xffe9e9e9) else hairline,radius)
                    .clip(radius).background(paper).heightIn(min=50.dp)
                    .padding(horizontal=16.dp,vertical=12.dp),
                    contentAlignment=if(lines==1)Alignment.CenterStart else Alignment.TopStart){
                    if(hint!=null && value.isEmpty()){
                        Text(hint,Modifier.clearAndSetSemantics{},color=muted,fontSize=15.sp,lineHeight=22.sp)
                    }
                    inner()
                }
            }
        })
}

/** Copy only on an explicit user gesture. A route may contain travel dates
 * and reservations, so suppress its preview on Android versions supporting it. */
internal fun MainViewModel.copyTravelText(value:String){
    runCatching{
        val clip=android.content.ClipData.newPlainText("沿途旅行",value)
        if(android.os.Build.VERSION.SDK_INT>=33){
            clip.description.extras=android.os.PersistableBundle().apply{
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE,true)
            }
        }
        checkNotNull(context.getSystemService(android.content.ClipboardManager::class.java)).setPrimaryClip(clip)
    }.onFailure{report("未能复制，请选择需要的文字后重试")}
}
