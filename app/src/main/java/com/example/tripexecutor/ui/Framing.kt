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
import androidx.compose.ui.semantics.*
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

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectDragGestures

@Composable fun DateChoice(value:String,changed:(String)->Unit){
    var open by rememberSaveable {mutableStateOf(false)}
    IconButton({open=true}){Icon(Icons.Outlined.CalendarToday,"选择日期",Modifier.size(20.dp),coal)}
    if(open){
        val today=remember{LocalDate.now()}
        var chosen by rememberSaveable {mutableStateOf(runCatching {LocalDate.parse(value)}.getOrDefault(today))}
        var month by rememberSaveable {mutableStateOf(YearMonth.from(chosen))}
        TravelChoice(onDismissRequest={open=false},
            title={Text("选择日期",fontSize=19.sp,lineHeight=26.sp,color=coal,fontWeight=FontWeight.SemiBold)},
            text={Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    IconButton({month=month.minusMonths(1)}){Icon(Icons.Rounded.ChevronLeft,"上一月",tint=Ink)}
                    Head("${month.year} 年 ${month.monthValue} 月",18)
                    IconButton({month=month.plusMonths(1)}){Icon(Icons.Rounded.ChevronRight,"下一月",tint=Ink)}
                }
                Row{for(name in "一二三四五六日") Box(Modifier.weight(1f).height(35.dp),contentAlignment=Alignment.Center){Caption(name.toString())}}
                val offset=month.atDay(1).dayOfWeek.value-1
                repeat((offset+month.lengthOfMonth()+6)/7){week->
                    Row{repeat(7){i->
                        val n=week*7+i-offset+1
                        Box(Modifier.weight(1f).heightIn(min=48.dp),contentAlignment=Alignment.Center){
                            if(n in 1..month.lengthOfMonth()){
                                val d=month.atDay(n)
                                Box(Modifier.fillMaxWidth().heightIn(min=48.dp)
                                    .semantics{selected=d==chosen;contentDescription=d.toString()}
                                    .clip(CircleShape).background(if(d==chosen)coal else if(d==today)C.primaryContainer else Color.Transparent)
                                    .clickable(role=Role.Button){chosen=d},contentAlignment=Alignment.Center){
                                    Text("$n",fontSize=15.sp,color=if(d==chosen)paper else if(d==today)Blue else coal)
                                }
                            }
                        }
                    }}
                }
                Gap()
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.weight(1f)){Caption("已选  $chosen")}
                    Action("今天"){chosen=today;month=YearMonth.from(today)}
                }
            }},
            confirmButton={Action("确定",filled=true){changed(chosen.toString());open=false}},
            dismissButton={Action("取消"){open=false}})
    }
}
@Composable fun Frame(vm:MainViewModel,art:Scene,uri:String?,pick:()->Unit,save:(String)->Unit){
    var crop by remember(uri){mutableStateOf(false)}
    var zoom by remember {mutableFloatStateOf(1f)}
    var x by remember {mutableFloatStateOf(.5f)}
    var y by remember {mutableFloatStateOf(.5f)}
    var busy by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val access=photoAccessEpoch(uri.takeIf{crop})
    val image by key(uri,crop,access) {
        produceState<android.graphics.Bitmap?>(null){
            if(uri!=null && crop && access!=null)value=Album.load(vm.context,art,true,uri)
        }
    }
    val bmp=image
    if(!crop || bmp==null){
        if(uri!=null)RealImage(uri,"选中的照片",Modifier.fillMaxWidth().aspectRatio(1.58f).clip(Curve),large=true)
        else Row(Modifier.fillMaxWidth().heightIn(min=62.dp).clip(Curve).background(chalk)
            .clickable(role=Role.Button,onClick=pick).padding(14.dp),verticalAlignment=Alignment.CenterVertically){
            Icon(Icons.Outlined.AddPhotoAlternate,null,Modifier.size(23.dp),coal)
            Space(10)
            Box(Modifier.weight(1f)){Caption("自动选用已匹配的地点照片，也可以自己选择。")}
        }
        Strip {
            Action(if(uri==null)"选照片" else "换照片",Icons.Rounded.Photo){pick()}
            if(uri!=null){
                Action(if(crop)"取消" else "裁剪",Icons.Rounded.Crop){crop=!crop}
                Action("恢复默认"){save("")}
            }
        }
        if(crop && bmp==null)Caption("正在读取照片，若无法显示请重新选择。")
    } else {
        val w=(minOf(bmp.width.toFloat(),bmp.height*1.5f)/zoom).toInt().coerceIn(1,bmp.width)
        val h=(w/1.5f).toInt().coerceIn(1,bmp.height)
        val left=((bmp.width-w)*x).toInt()
        val top=((bmp.height-h)*y).toInt()
        val img=remember(bmp){bmp.asImageBitmap()}
        Canvas(Modifier.fillMaxWidth().aspectRatio(1.5f).clip(Curve).pointerInput(bmp,zoom) {
            detectDragGestures {change,delta->
                change.consume()
                x=(x-delta.x*w/size.width/(bmp.width-w).coerceAtLeast(1)).coerceIn(0f,1f)
                y=(y-delta.y*h/size.height/(bmp.height-h).coerceAtLeast(1)).coerceIn(0f,1f)
            }
        }) {
            drawImage(img,IntOffset(left,top),IntSize(w,h),IntOffset.Zero,IntSize(size.width.toInt(),size.height.toInt()))
            for(i in 1..2){
                drawLine(Color.White.copy(.55f),Offset(size.width*i/3,0f),Offset(size.width*i/3,size.height))
                drawLine(Color.White.copy(.55f),Offset(0f,size.height*i/3),Offset(size.width,size.height*i/3))
            }
        }
        Caption("拖动取景 · 保存为应用内副本")
        Slider(zoom,{zoom=it},valueRange=1f..3f)
        Strip{
            Action("取消"){crop=false}
            Action("使用裁剪",filled=true,enabled=!busy){
                busy=true
                scope.launch {
                    runCatching {withContext(Dispatchers.IO){
                        val ctx=vm.context
                        if(uri==null || Album.load(ctx,art,true,uri)==null)throw SecurityException()
                        val f=File(File(ctx.filesDir,"attachments").apply {mkdirs()},"crop-${java.util.UUID.randomUUID()}.jpg")
                        f.outputStream().use { check(android.graphics.Bitmap.createBitmap(bmp,left,top,w,h).compress(android.graphics.Bitmap.CompressFormat.JPEG,92,it)) }
                        FileProvider.getUriForFile(ctx,ctx.packageName+".files",f).toString()
                    }}.onSuccess {save(it);crop=false}.onFailure {
                        vm.report(if(it is SecurityException)"照片已失效，请重新选择" else "无法保存裁剪，请检查存储空间")
                    }
                    busy=false
                }
            }
        }
    }
}
