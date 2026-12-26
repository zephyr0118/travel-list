package com.example.tripexecutor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.tripexecutor.BuildConfig
import com.example.tripexecutor.platform.Updater

@Composable internal fun UpdatePanel(updates:Updater){
    Column(Modifier.fillMaxWidth().padding(vertical=6.dp)){
        Menu("检查更新",updates.status,Icons.Rounded.SystemUpdate){if(!updates.busy)updates.checkNow()}
        val v=updates.offer
        if(v!=null && updates.showHint && !BuildConfig.DEBUG){
            Head("沿途 "+v.versionName,20)
            Text(v.changelog)
            Caption("%.1f MB".format(v.sizeBytes/1048576.0)+" · "+updates.network)
            if(updates.progress>0f || updates.busy){
                Gap(8)
                LinearProgressIndicator(progress={updates.progress.coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                Caption((updates.progress*100).toInt().toString()+"%")
            }
            Strip{
                when{
                    updates.busy->Action("暂停"){updates.pause()}
                    updates.ready->Action("安装",filled=true){updates.install()}
                    else->Action(if(updates.progress>0)"继续下载" else "下载",filled=true){updates.download()}
                }
                if(updates.busy || updates.progress>0)Action("取消下载"){updates.pause(true)}
                if(!updates.busy){
                    Action("稍后"){updates.later(false)}
                    Action("忽略此版本"){updates.later(true)}
                }
            }
        }
    }
}
