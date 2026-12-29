package com.example.tripexecutor.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import com.example.tripexecutor.domain.*
import com.example.tripexecutor.data.ItemType
import com.example.tripexecutor.provider.stationAlbumKey
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.*

/** Keep the cover within the selected public visits. The exported text
 * hides accommodation details, so a hotel picture is never a candidate. */
internal fun Book.sharePictureKeys(job:CloudJob,omit:List<Int>):Set<String> =
    shareRows(null,true).mapIndexedNotNull{i,(row,_)->
        if(i in omit || row.type !in setOf(ItemType.SIGHTSEEING,ItemType.ACTIVITY,ItemType.SHOPPING,ItemType.FOOD) ||
            row.datum!="WGS84" || row.personalGalleryOnly() || row.photoUri!=null || row.boarding!=null ||
            "集合" in row.title)return@mapIndexedNotNull null
        stationAlbumKey("draft/"+job.resultKey,row.title,row.type,row.city ?: day(row.dayId)?.primaryCity,
            row.latitude,row.longitude)
    }.toSet()

/** Only the public journey album or this job's labelled creative work may
 * accompany a guide. Personal and imported covers are deliberately absent. */
@Composable internal fun ShareGuide(vm:MainViewModel,job:CloudJob,result:CloudResult){
    val draft=result.draft ?: return
    var open by rememberSaveable(job.resultKey){mutableStateOf(false)}
    Action("分享路书",Icons.Outlined.Share){open=true}
    if(!open)return
    val book=remember(draft){draft.cloudMap("ALONG")}
    val all=remember(book){book.companion(null,true)}
    var omit by rememberSaveable(job.resultKey){mutableStateOf(emptyList<Int>())}
    val lines=all.filterIndexed{i,_->i !in omit}
    val resources=vm.cloud.resources
    val epoch by JourneyArt.changes.collectAsState()
    val keys=remember(book,omit,job.resultKey){book.sharePictureKeys(job,omit)}
    val real=resources.sharingPhotos(job,keys)
    val works=resources.supplements[job.key]?.art
    val art=remember(epoch,works,keys){works?.firstOrNull{
        it.previews.any{key->key in keys} && JourneyArt.visible(it.photo.uri)
    }?.photo}
    // A late image cannot silently replace the cover the reader just reviewed.
    var coverUri by rememberSaveable(job.resultKey){mutableStateOf((real.firstOrNull() ?: art)?.uri)}
    val chosen=(real+listOfNotNull(art)).firstOrNull{it.uri==coverUri}
    val scene=coverScene(book.trip.name)
    val enabled=lines.isNotEmpty()
    AiSheet(onDismissRequest={open=false},title={Head("分享路书",21)},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("guide:share")){
            Caption("仅分享选中站点的名称和时间。请再检查私人地点，备注、花费和个人照片不会导出。")
            if(real.isNotEmpty() || art!=null){
                Strip{
                    if(real.isNotEmpty())AiTab("实景",chosen in real){coverUri=real.first().uri}
                    if(real.size>1 && chosen in real)AiTab("换一张",false){
                        coverUri=real[(real.indexOf(chosen)+1)%real.size].uri
                    }
                    if(art!=null)AiTab("AI 示意",chosen==art){coverUri=art.uri}
                    AiTab("无图",chosen==null){coverUri=null}
                }
                if(chosen!=null){
                    RealImage(chosen.uri,chosen.label,Modifier.fillMaxWidth().aspectRatio(2.5f)
                        .clip(RoundedCornerShape(14.dp)),large=true)
                    Gap(6)
                    Caption(if(chosen.uri.isIllustration())"AI 示意 · 图中保留创作标识" else chosen.label)
                }
            }
            if(lines.size>70)Caption("超过 70 站可导出网页，精简后可选长图。",Blue)
            var day=0
            all.forEachIndexed{i,line->
                if(day!=line.day){
                    day=line.day
                    Gap(12)
                    Head("第 "+day+" 天",17)
                }
                val included=i !in omit
                val toggle={omit=if(included)omit+i else omit-i}
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(role=Role.Checkbox){toggle()},
                    verticalAlignment=Alignment.CenterVertically){
                    Checkbox(included,onCheckedChange=null)
                    Space(10)
                    Text(line.time+"   "+line.label,fontSize=14.sp,color=if(included)coal else muted)
                }
            }
            Gap(8)
        }
    },dismissButton={
        TripCapsule("导出网页",null,outline=true,enabled=enabled){
            open=false
            vm.export(lines,scene,chosen)
        }
    },confirmButton={
        TripCapsule("分享长图",null,Modifier.fillMaxWidth(),black=true,enabled=enabled && lines.size<=70){
            open=false
            vm.poster(lines,scene,chosen)
        }
    })
}

private const val ART_CREDIT="AI 示意 · 旅行插画，仅供欣赏"
private val exportPaint get()=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

private fun Canvas.illustrationLabel(){
    val pen=exportPaint
    pen.textSize=(width/30f).coerceAtMost(height/11f)
    val gap=pen.textSize*.54f
    val text="AI 示意"
    pen.color=0xd3182528.toInt()
    drawRoundRect(RectF(gap,gap,gap*3+pen.measureText(text),gap*3+pen.textSize),gap*.5f,gap*.5f,pen)
    pen.color=-1
    drawText(text,gap*2,gap*1.82f+pen.textSize,pen)
}

private fun Context.exportFile(prefix:String,ext:String):File {
    val dir=File(cacheDir,"exports")
    check(dir.isDirectory || dir.mkdirs())
    return File.createTempFile(prefix,"."+ext,dir)
}

internal fun MainViewModel.shareIllustration(uri:String)=runAction{
    val f=withContext(Dispatchers.Default){
        val source=checkNotNull(Album.load(context,Scene.CANAL,true,uri)){"请重新打开图片"}
        val copy=source.copy(Bitmap.Config.ARGB_8888,true)
        try{
            Canvas(copy).illustrationLabel()
            context.exportFile("沿途-AI示意-","png").also{file->
                file.outputStream().use{check(copy.compress(Bitmap.CompressFormat.PNG,100,it))}
            }
        }finally{copy.recycle()}
    }
    files.emit(f)
}

internal suspend fun guideFile(context:Context,lines:List<ShareLine>,scene:Scene,photo:Photo?,
                               web:Boolean,journal:Boolean=false):File=withContext(Dispatchers.Default){
    require(lines.isNotEmpty() && (web || lines.size<=70))
    val art=photo?.uri?.startsWith("illustration://")==true
    val credit=when{
        art->ART_CREDIT
        photo==null->""
        else->requireNotNull(photo.shareCredit?.takeIf{it.isNotBlank() && it.length<=4096})
    }
    val cover=photo?.let{requireNotNull(Album.load(context,scene,true,it.uri)){"配图已失效，请重新选择"}}
    val file=context.exportFile(if(journal)"沿途游记-" else "私人路书-",if(web)"html" else "png")
    try{
        if(web){
            val encoded=cover?.let{image->
                // Re-encode decoded pixels only. The output cannot retain
                // camera metadata, URIs, tokens or an unlabelled original.
                val w=minOf(1024,image.width)
                val h=(image.height.toLong()*w/image.width).toInt().coerceAtLeast(1)
                val copy=createBitmap(w,h)
                try{
                    val canvas=Canvas(copy)
                    canvas.drawBitmap(image,null,Rect(0,0,w,h),exportPaint)
                    if(art)canvas.illustrationLabel()
                    ByteArrayOutputStream().use{buffer->
                        for(level in listOf(83,69,50)){
                            buffer.reset()
                            check(copy.compress(Bitmap.CompressFormat.JPEG,level,buffer))
                            if(buffer.size()<=375_000)break
                        }
                        require(buffer.size()<=375_000){"图片过大，请改用无图路书"}
                        android.util.Base64.encodeToString(buffer.toByteArray(),android.util.Base64.NO_WRAP)
                    }
                }finally{copy.recycle()}
            }.orEmpty()
            file.writeText(html(lines,encoded,credit,journal))
        }else writePoster(file,lines,cover,credit,art)
        file
    }catch(e:Throwable){
        file.delete()
        throw e
    }
}

private fun writePoster(file:File,lines:List<ShareLine>,image:Bitmap?,credit:String,art:Boolean) {
    val text=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{color=0xff5a6472.toInt();textSize=20f}
    val info=StaticLayout.Builder.obtain(credit,0,credit.length,text,808).setIncludePad(false).build()
    val head=if(image==null)130 else 360
    val details=if(credit.isBlank() || art)0 else info.height+22
    val bmp=createBitmap(900,head+160+lines.size*106+details)
    try{
        val canvas=Canvas(bmp)
        val pen=exportPaint
        canvas.drawColor(-1)
        if(image!=null){
            val w=minOf(image.width,(image.height*2.5).toInt())
            val h=(w*2/5).coerceAtLeast(1)
            val left=(image.width-w)/2
            val top=(image.height-h)/2
            canvas.drawBitmap(image,Rect(left,top,left+w,top+h),Rect(0,0,900,head),pen)
            pen.shader=android.graphics.LinearGradient(0f,60f,0f,360f,0x00000000,0x99000000.toInt(),
                android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,900f,head.toFloat(),pen)
            pen.shader=null
            if(art)canvas.illustrationLabel()
        }
        pen.color=if(image==null)0xff202020.toInt() else -1
        pen.textSize=54f
        pen.isFakeBoldText=true
        canvas.drawText("私人路书",46f,head-43f,pen)
        pen.isFakeBoldText=false
        lines.forEachIndexed{i,line->
            val y=head+78f+i*106
            pen.textSize=32f
            pen.color=0xff007eae.toInt()
            canvas.drawText("D"+line.day,44f,y,pen)
            canvas.drawText(line.time,140f,y,pen)
            pen.color=0xff162234.toInt()
            val n=pen.breakText(line.label,true,540f,null)
            canvas.drawText(line.label.take(n)+if(n<line.label.length)"…" else "",274f,y,pen)
            pen.color=0xffe6e9ec.toInt()
            canvas.drawLine(44f,y+35,855f,y+35,pen)
        }
        pen.color=0xff5a6472.toInt()
        pen.textSize=24f
        canvas.drawText("沿途  ·  时间以当地为准，出发前请核对。",44f,bmp.height-details-42f,pen)
        if(details>0){
            canvas.translate(46f,bmp.height-details.toFloat())
            info.draw(canvas)
        }
        file.outputStream().use{check(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
    }finally{bmp.recycle()}
}
