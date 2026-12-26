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

import android.view.WindowManager

@Composable fun Settings(vm:MainViewModel) {
    val ctx=LocalContext.current
    val window=(ctx as? android.app.Activity)?.window
    var secret by remember { mutableStateOf(false) }
    DisposableEffect(secret) {
        if(secret) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if(secret) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val c by vm.config.collectAsState()
    val tripId by vm.chosen.collectAsState()
    val provider="ALONG"
    var token by remember(provider) { mutableStateOf("") }
    var map by remember {mutableStateOf("")}
    var merge by remember { mutableStateOf(true) }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) vm.runAction {
            withContext(Dispatchers.IO) {
                val temp=File.createTempFile("restore",".zip",ctx.cacheDir)
                try {
                    ctx.contentResolver.openInputStream(uri)!!.use { input -> temp.outputStream().use { input.copyTo(it) } }
                    val before=vm.db.dao().reminders()
                    vm.backups.restoreAll(temp,merge)
                    before.forEach { vm.alarms.cancel(it.id) }
                    vm.alarms.restore(vm.db.dao())
                } finally { temp.delete() }
            }
            vm.report("已恢复本地备份")
        }
    }
    val json=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) vm.runAction {
            val id=withContext(Dispatchers.IO) { vm.backups.importTrip(ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }) }
            vm.choose(id);vm.go("日程")
        }
    }
    Sheet {
        var showCredits by rememberSaveable{mutableStateOf(false)}
        var service by rememberSaveable {mutableStateOf(false)}
        var recover by rememberSaveable {mutableStateOf(false)}
        Menu("AI 和地图服务","只在确认后发送内容",Icons.Rounded.Lock){service=!service;secret=false;token="";map=""}
        if(service){
        Caption("默认在本地操作。只有点同意发送，才会把所选信息交给服务商。")
        Head("沿途 AI   ·   Astra",17)
        Caption("$ALONG  ·  $ASTRA")
        Caption("此网关需独立授权。旧服务密钥、发送许可都不会转移。")
        Action(if(secret)"收起密钥输入" else "管理个人密钥",Icons.Rounded.Lock){secret=!secret;token="";map=""}
        if(secret) {
            Caption("密钥通过 Android Keystore 加密，仅用于上方网关。")
            Field(token,"助手 API Key",key=true){token=it}
            fun save(value:String) { vm.runAction {
                vm.keys.put(provider,value)
                token="";vm.report(if(value.isBlank())"已删除" else "已加密保存")
            } }
            Strip { Action("保存密钥",enabled=token.isNotBlank()){save(token.trim())}; Action("删除密钥"){save("")} }
        }
        }
        Menu("备份与恢复","导出旅行、导入或恢复本地副本",Icons.Rounded.Inventory2){recover=!recover}
        if(recover){
        Caption("完整备份含私人内容，请妥善保管。")
        if(tripId!=null)Menu("导出当前旅行","JSON · 不含图片文件",Icons.Rounded.UploadFile) {vm.runAction {vm.chosen.value?.let {vm.files.emit(withContext(Dispatchers.IO){vm.backups.exportTrip(it)})}}}
        Menu("全量备份","ZIP · 含可读取的附件，不含密钥、私聊和撤销历史",Icons.Rounded.Inventory2){vm.runAction {vm.files.emit(withContext(Dispatchers.IO){vm.backups.exportAll()})}}
        Menu("导入 JSON","创建副本",Icons.Rounded.Download){json.launch(arrayOf("application/json","text/plain"))}
        Options(mapOf("merge" to "合并","replace" to "覆盖"),if(merge)"merge" else "replace"){merge=it=="merge"}
        Menu(if(merge)"恢复 ZIP" else "确认替换本地数据，选择 ZIP",if(merge)"保留现有旅行" else "替换会清除现有旅行的私聊和撤销历史，安全副本无法恢复它们"){restore.launch(arrayOf("application/zip","application/octet-stream"))}
        }
        Gap(16)
        Caption("沿途   "+com.example.tripexecutor.BuildConfig.VERSION_NAME+"    ·    本地优先")
        UpdatePanel(vm.updates)
        Menu("地点照片与数据来源","Wikimedia Commons · Wikidata · OpenStreetMap"){showCredits=!showCredits}
        if(showCredits){
            Caption("沿途插画由 AI 创作。城市离线矢量数据由 Geofabrik 提供，衍生数据采用 ODbL 1.0。HTML 解析使用 jsoup（MIT）。地标坐标 · Wikidata CC0。地图与路线 © OpenStreetMap contributors · openstreetmap.org/copyright。下列照片为 Wikimedia Commons 原缩略图，仅界面裁切显示。各自遵循原授权。")
            (credits.values+wayPhotos.values).forEach{entry->
                androidx.compose.foundation.text.selection.SelectionContainer{Column {
                    Head(entry.name,16)
                    Caption(listOf(entry.author,entry.license,entry.terms,entry.source).joinToString("\n"))
                }}
            }
        }

    }
}
