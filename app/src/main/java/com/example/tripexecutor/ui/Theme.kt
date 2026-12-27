package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.content.FileProvider
import com.example.tripexecutor.data.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.*
import java.time.*
import java.io.File

val C @Composable get()=MaterialTheme.colorScheme
val Blue @Composable get()=C.primary
val Ink @Composable get()=C.onSurface
val Sub @Composable get()=C.onSurfaceVariant
val Tint @Composable get()=C.surfaceVariant
val Curve=RoundedCornerShape(14.dp)

@Composable fun TripExecutorTheme(darkTheme:Boolean=isSystemInDarkTheme(),content:@Composable ()->Unit) {
    val light=lightColorScheme(primary=Color(0xff006c92),onPrimary=Color.White,primaryContainer=Color(0xffe6f5fc),
        onPrimaryContainer=Color(0xff003f58),secondary=Color(0xff086762),secondaryContainer=Color(0xffe2f6f2),
        onSecondaryContainer=Color(0xff074f4d),surfaceContainerHigh=Color.White,surfaceContainer=Color(0xfff4f7f9),
        surface=Color.White,background=Color.White,onBackground=Color(0xff132632),onSurface=Color(0xff132632),
        onSurfaceVariant=Color(0xff536471),surfaceVariant=Color(0xfff4f7f9),outlineVariant=Color(0xffe3ebef),error=Color(0xffac391a))
    val dark=darkColorScheme(primary=Color(0xff8dc4ff),onPrimary=Color(0xff072344),primaryContainer=Color(0xff153660),
        surfaceContainerHigh=Color(0xff192b41),surfaceContainer=Color(0xff192b41),secondaryContainer=Color(0xff153660),surface=Color(0xff101b29),background=Color(0xff101b29),onBackground=Color(0xffecf4ff),onSurface=Color(0xffecf4ff),onSurfaceVariant=Color(0xffa8bed6),
        surfaceVariant=Color(0xff1b2b40),outlineVariant=Color(0xff30445c),error=Color(0xffffae89))
    MaterialTheme(colorScheme=if(darkTheme) dark else light,shapes=Shapes(small=RoundedCornerShape(10.dp),medium=Curve,large=RoundedCornerShape(24.dp)),
        typography=Typography(bodyLarge=androidx.compose.ui.text.TextStyle(fontSize=16.sp,lineHeight=24.sp,letterSpacing=0.sp,fontFeatureSettings="tnum"),
            bodyMedium=androidx.compose.ui.text.TextStyle(fontSize=14.sp,lineHeight=21.sp,letterSpacing=0.sp,fontFeatureSettings="tnum")),content=content)
}
@Composable fun Head(s:String,size:Int=21,color:Color=Ink) = Text(s,style=LocalTextStyle.current.copy(lineBreak=LineBreak.Heading),fontSize=size.sp,lineHeight=(size+7).sp,fontWeight=if(size>=21)FontWeight.Bold else FontWeight.Medium,color=color,letterSpacing=0.sp)
@Composable fun Caption(s:String,color:Color=Sub) = Text(s,style=LocalTextStyle.current.copy(lineBreak=LineBreak.Heading),fontSize=13.sp,lineHeight=19.sp,color=color,letterSpacing=0.sp)
@Composable fun Gap(h:Int=10)=Spacer(Modifier.height(h.dp))
@Composable fun Line()=HorizontalDivider(color=C.outlineVariant)
@Composable fun Action(title:String,icon:ImageVector?=null,filled:Boolean=false,enabled:Boolean=true,click:()->Unit) {
    val color=if(!enabled) Sub else if(filled) C.onPrimary else Ink
    Surface(onClick=click,enabled=enabled,color=if(filled && enabled) Blue else if(filled) Tint else Color.Transparent,shape=RoundedCornerShape(12.dp)) {
        Row(Modifier.heightIn(min=48.dp).padding(horizontal=if(filled) 13.dp else 8.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
            if(icon!=null){ Icon(icon,null,Modifier.size(18.dp),tint=color); Spacer(Modifier.width(5.dp)) }
            Text(title,fontWeight=FontWeight.Medium,fontSize=14.sp,lineHeight=20.sp,color=color,
                style=LocalTextStyle.current.copy(lineBreak=LineBreak.Heading))
        }
    }
}
@Composable fun Strip(content:@Composable RowScope.()->Unit)=Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically,content=content)
@Composable fun Menu(title:String,detail:String="",icon:ImageVector?=null,click:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick=click).padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically) {
        icon?.let { Icon(it,null,Modifier.size(23.dp),tint=Sub); Spacer(Modifier.width(13.dp)) }
        Column(Modifier.weight(1f)) { Head(title,16); if(detail.isNotBlank()) Caption(detail) }
        Icon(Icons.Rounded.ChevronRight,null,tint=Sub)
    }
}
@Composable fun Field(value:String,label:String,lines:Int=1,key:Boolean=false,numeric:Boolean=false,change:(String)->Unit) {
    TextField(value,change,Modifier.fillMaxWidth(),singleLine=lines==1,minLines=lines,label={ Text(label,fontSize=14.sp) },shape=Curve,colors=TextFieldDefaults.colors(unfocusedContainerColor=Tint,focusedContainerColor=C.primaryContainer,unfocusedIndicatorColor=Color.Transparent,focusedIndicatorColor=Color.Transparent),
        keyboardOptions=KeyboardOptions(keyboardType=if(key) KeyboardType.Password else if(numeric) KeyboardType.Decimal else KeyboardType.Text),
        visualTransformation=if(key) PasswordVisualTransformation() else VisualTransformation.None)
}
@Composable fun Sheet(content:@Composable ColumnScope.()->Unit)=Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
