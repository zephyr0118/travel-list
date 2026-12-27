package com.example.tripexecutor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tripexecutor.BuildConfig
import com.example.tripexecutor.platform.Updater
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun UpdatePanel(updates:Updater) {
    val offer=updates.offer?.takeIf{updates.showHint && !BuildConfig.DEBUG}
    val active=updates.busy
    val progress=updates.progress.coerceIn(0f,1f)
    val canCheck=!BuildConfig.DEBUG && !active
    val version=BuildConfig.VERSION_NAME
    Column(Modifier.fillMaxWidth().padding(vertical=5.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .clickable(canCheck,role=Role.Button,onClickLabel="检查更新"){ updates.checkNow() }
            .padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).background(C.primaryContainer,CircleShape),contentAlignment=Alignment.Center){
                if(active && !updates.receiving) CircularProgressIndicator(Modifier.size(21.dp),strokeWidth=2.dp)
                else Icon(Icons.Outlined.SystemUpdate,null,tint=Blue)
            }
            Space(13)
            Column(Modifier.weight(1f)){
                Head(if(offer==null) "沿途 $version" else "发现新版本 "+offer.versionName,17)
                if(updates.status!="当前版本 "+version)Caption(updates.status)
            }
            if(canCheck && offer==null){
                Space(8)
                Text("检查更新",color=Blue,fontSize=14.sp,fontWeight=FontWeight.Medium)
            }
        }
        if(offer!=null){
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Tint)
                .padding(start=16.dp,end=16.dp,top=15.dp,bottom=9.dp)){
                val size=offer.sizeBytes/1048576.0
                fun mb(amount:Double)=String.format(Locale.ROOT,"%.1f MB",amount)
                Caption("从 "+version+" 更新到 "+offer.versionName+"  ·  "+mb(size),Blue)
                Gap(8)
                Text(offer.changelog,fontSize=15.sp,lineHeight=23.sp,color=Ink)
                Gap(12)
                if(progress>0f || updates.receiving){
                    LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth()
                        .height(6.dp).clip(CircleShape),color=Blue,trackColor=C.primaryContainer)
                    Gap(7)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Caption(mb(size*progress)+" / "+mb(size))
                        Caption((progress*100).toInt().toString()+"%",Blue)
                    }
                }
                if(updates.ready) {
                    Caption("安装前会再次校验签名，最后一步由你在系统窗口确认。")
                }else {
                    Caption(updates.network+" · 可以暂停，沿途会保留已下载的部分。")
                }
                Gap(7)
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    when{
                        updates.receiving->Action("暂停",Icons.Outlined.Pause,filled=true){updates.pause()}
                        active->Unit
                        updates.ready->Action("安装",Icons.Outlined.GetApp,filled=true){updates.install()}
                        else->Action(if(progress>0f)"继续下载" else "下载",Icons.Outlined.Download,filled=true){updates.download()}
                    }
                    if(updates.receiving || !active && progress>0f){
                        Action(if(updates.ready)"删除安装包" else "取消下载"){updates.pause(true)}
                    }
                    if(!active){
                        Action("稍后"){updates.later(false)}
                        if(progress==0f)Action("忽略此版本"){updates.later(true)}
                    }
                }
            }
        }
    }
}
