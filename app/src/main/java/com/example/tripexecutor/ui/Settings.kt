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
import androidx.compose.material.icons.outlined.*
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
import com.example.tripexecutor.platform.DepartureChecks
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
    DisposableEffect(window,secret) {
        // Capture ownership before entering the editor. On close the mutable
        // state is already false when Compose disposes the previous effect.
        val flag=WindowManager.LayoutParams.FLAG_SECURE
        val acquired=secret && window!=null && window.attributes.flags and flag==0
        if(acquired)window?.addFlags(flag)
        onDispose { if(acquired)window?.clearFlags(flag) }
    }
    val c by vm.config.collectAsState()
    val tripId by vm.chosen.collectAsState()
    val provider="ALONG"
    var token by remember(provider) { mutableStateOf("") }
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
        GroupHeading("服务与隐私")
        PaperGroup{
            PaperRow("AI 和地图服务",Icons.Outlined.Lock,"只在确认后发送内容",expanded=service){
                service=!service;secret=false;token=""
            }
        }
        if(service){
        Caption("默认在本地操作。只有同意发送，才会把所选信息交给服务商。")
        Head("沿途 AI",17)
        Caption("个人 AI 服务 · "+ALONG)
        Caption("保留现有密钥。云端规划另行授权，按当前账号与安装隔离。")
        CloudSettings(vm)
        Caption("长截图可先在设备上用 ML Kit 识别。SDK 可能上报使用和性能指标。发送前请核对选中的文字和图片范围，避免包含私人票号或证件。")
        Action(if(secret)"收起密钥输入" else "管理个人密钥",Icons.Outlined.Key){secret=!secret;token=""}
        if(secret) {
            Caption("密钥通过 Android Keystore 加密，仅用于上方网关。")
            Caption("删除密钥会隐藏此账号的云端记录，重新输入同一密钥可找回。要清除未采纳的云端资料，请先撤销云端授权。已保存的旅行和本机对话会保留。")
            Field(token,"助手 API Key",key=true){token=it}
            fun save(value:String) { vm.runAction {
                vm.studio.accountChanging()
                vm.keys.put(provider,value)
                vm.cloud.credentialsChanged()
                token="";vm.report(if(value.isBlank())"已删除" else "已加密保存")
            } }
            var remove by remember{mutableStateOf(false)}
            Strip {
                Action("保存密钥",filled=true,enabled=token.isNotBlank()){save(token.trim())}
                Action("删除密钥"){remove=true}
            }
            if(remove)ConfirmRemoval("确定删除个人密钥吗？","本机将隐藏这个账号的云端规划。以后输入同一密钥可重新查看。已保存的旅行和本机对话会保留。",
                "删除密钥",{remove=false}){remove=false;save("")}
        }
        }
        PublicInfoPreferences(vm)
        GroupHeading("本机数据")
        PaperGroup{
            PaperRow("备份与恢复",Icons.Outlined.Inventory2,"导出旅行、导入或恢复本地副本",expanded=recover){recover=!recover}
        }
        if(recover){
        Caption("完整备份含私人内容，请妥善保管。")
        if(tripId!=null)Menu("导出当前旅行","JSON · 不含图片文件",Icons.Rounded.UploadFile) {vm.runAction {vm.chosen.value?.let {vm.files.emit(withContext(Dispatchers.IO){vm.backups.exportTrip(it)})}}}
        Menu("全量备份","ZIP · 含可读取的附件，不含密钥、私聊和撤销历史",Icons.Rounded.Inventory2){vm.runAction {vm.files.emit(withContext(Dispatchers.IO){vm.backups.exportAll()})}}
        Menu("导入 JSON","创建副本",Icons.Rounded.Download){json.launch(arrayOf("application/json","text/plain"))}
        Options(mapOf("merge" to "合并","replace" to "覆盖"),if(merge)"merge" else "replace"){merge=it=="merge"}
        Menu(if(merge)"恢复 ZIP" else "确认替换本地数据，选择 ZIP",if(merge)"保留现有旅行" else "替换会清除现有旅行的私聊和撤销历史，安全副本无法恢复它们"){restore.launch(arrayOf("application/zip","application/octet-stream"))}
        }
        GroupHeading("关于沿途")
        PaperGroup{
            UpdatePanel(vm.updates)
            Line()
            PaperRow("地点照片与数据来源",Icons.Outlined.Copyright,
                "Wikimedia Commons · Wikidata · OpenStreetMap",expanded=showCredits){showCredits=!showCredits}
        }
        if(showCredits){
            Caption("沿途插画由 AI 创作。城市离线矢量数据由 Geofabrik 提供，衍生数据采用 ODbL 1.0。HTML 解析使用 jsoup（MIT）。地标坐标 · Wikidata CC0。地图与路线 © OpenStreetMap contributors · openstreetmap.org/copyright。下列照片为 Wikimedia Commons 原缩略图，仅界面裁切显示。各自遵循原授权。")
            Caption("城市与地物索引 © GeoNames · CC BY 4.0。世界轮廓来自 Natural Earth 公有领域数据。离线步道和地点的开放数据均由本地索引读取。在线实景图按每张原图单独标注作者、来源和许可。")
            Strip {
                Action("GeoNames"){ctx.openSource("https://www.geonames.org/")}
                Action("CC BY 4.0"){ctx.openSource("https://creativecommons.org/licenses/by/4.0/")}
                Action("OpenStreetMap"){ctx.openSource("https://www.openstreetmap.org/copyright")}
                Action("Wikidata CC0"){ctx.openSource("https://www.wikidata.org/wiki/Wikidata:Licensing")}
            }
            (credits.values+wayPhotos.values).forEach{entry->
                androidx.compose.foundation.text.selection.SelectionContainer{Column {
                    Head(entry.name,16)
                    Caption(listOf(entry.author,entry.license,entry.terms,entry.source).joinToString("\n"))
                }}
            }
        }

    }
}

@Composable private fun PublicInfoPreferences(vm:MainViewModel) {
    val ctx=vm.context
    val prefs=remember(ctx){ctx.getSharedPreferences("layers04",0)}
    var open by rememberSaveable { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    val consentVersion by DepartureChecks.changes.collectAsState()
    val research=remember(consentVersion){ctx.publicInfoEnabled()}
    val weather=remember(consentVersion){DepartureChecks.enabled(ctx)}
    var network by remember { mutableStateOf(ctx.autoRoutesEnabled()) }
    var tiles by remember { mutableStateOf(prefs.getBoolean("tiles",prefs.getBoolean("online",false))) }
    PaperGroup{
        PaperRow("地图和公开资料",Icons.Outlined.Map,listOfNotNull("地点检索".takeIf{research},"路网".takeIf{network},
            "在线街道".takeIf{tiles}).joinToString(" · ").ifBlank{"使用本地资料"},expanded=open){open=!open}
    }
    if(open) {
        @Composable fun option(title:String,summary:String,active:Boolean,on:(Boolean)->Unit) {
            PaperGroup{
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){Head(title,16)}
                    TravelSwitch(active,on,title)
                }
                Caption(summary)
                Gap(11)
            }
        }
        option("查找公开地点和实景图","使用城市和公开景点名查询 Wikimedia、Openverse 等公开来源。城市天气使用城市中心坐标。关闭后仍可查看已保存的资料。",research){
            prefs.edit().putBoolean("research",it).apply()
            if(!it)vm.researchQueue(emptyList())
        }
        if(research){
            option("出发前核查天气","仅在网络可用、电量充足时，每约 6 小时用城市中心坐标向 Open-Meteo 查询今明后三天的出行天气。仅检查已安排的非导入行程，结果在首页和跟走中提示，不调用 AI 或修改行程。",weather){
                DepartureChecks.set(ctx,it)
            }
            if(weather)DepartureDetails(vm)
            PublicSourceStatus()
        }
        option("自动核对公开路网","规划时按需提交公开地点坐标、出行方式和出发时间。查看行程只读已有结果和本地路网，缺少的路段可单独查询。",network){
            prefs.edit().putBoolean("routes61",it).apply()
            network=it
        }
        option("在线街道","OpenFreeMap 将收到当前显示区域的地图请求。",tiles){
            prefs.edit().putBoolean("tiles",it).apply()
            tiles=it
        }
        Action("清理公开图片缓存",Icons.Rounded.DeleteOutline){reset=true}
        if(reset)ConfirmRemoval(
            "清理已下载的公开图片？",
            "保留个人照片、旅行资料、已选位置和应用自带图片。允许公开检索时，打开地点可重新加载公开图片。旧攻略的配图可以在攻略内手动取回。",
            "清理",cancel={reset=false}
        ){
            reset=false
            vm.runAction{
            val bytes=PublicData.clearMedia(ctx)
            vm.cloud.resources.forgetPictures()
            vm.report("已清理 "+String.format(java.util.Locale.ROOT,"%.1f",bytes/1048576.0)+" MB")
            }
        }
    }
}
