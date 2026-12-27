package com.example.tripexecutor.ui

import android.content.Context
import android.graphics.*
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.util.Base64
import com.example.tripexecutor.provider.*
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Counts and coarse failure types only. No line text, bounding boxes,
 * source locations or exception messages reach diagnostics. */
internal data class ScanStats(
    val lines:Int=0,val han:Int=0,val confident:Int=0,val absent:Int=0,
    val fromElements:Int=0,val failure:String?=null,val agreed:Int=0
)

internal data class PreparedImages(
    val slices:List<String> = emptyList(),val text:String="",val proof:String?=null,
    val read:Int=0,val hidden:Int=0,val duplicates:Int=0,val scans:List<ScanStats> = emptyList(),
    val matched:Boolean=false,val originalPixels:Long=0L,val visualPixels:Long=0L
)

private fun Bitmap.jpeg():ByteArray=ByteArrayOutputStream().use{out->
    check(compress(Bitmap.CompressFormat.JPEG,82,out))
    out.toByteArray()
}

private fun Throwable.ocrCategory():String{
    val cause=if(this is java.util.concurrent.ExecutionException)this.cause ?: this else this
    return when(cause){
        is MlKitException->"model-${cause.errorCode}"
        is LinkageError->"link"
        is IllegalStateException->"configuration"
        is IllegalArgumentException->"input"
        is SecurityException->"permission"
        else->"recognizer"
    }
}

private fun TextRecognizer.lines(tile:Bitmap):Pair<List<ScanLine>,Int> {
    val page=Tasks.await(process(InputImage.fromBitmap(tile,0)))
    var fromElements=0
    val lines=page.textBlocks.flatMap{b->b.lines.mapNotNull{line->
        val rect=line.boundingBox ?: return@mapNotNull null
        // A missing line score is zero on some runtimes. Only use element
        // scores when the entire line is covered by high-confidence words.
        val confidence=if(line.confidence!=0f || line.elements.isEmpty())line.confidence else {
            val parts=line.elements.joinToString(""){it.text}.filterNot(Char::isWhitespace)
            val minimum=line.elements.minOf{it.confidence}
            if(minimum>=.83f && parts==line.text.filterNot(Char::isWhitespace)){
                fromElements++
                minimum
            }else 0f
        }
        ScanLine(line.text,confidence,rect.top,rect.bottom,rect.left,rect.right)
    }}
    return lines to fromElements
}

private suspend fun TextRecognizer.recognize(tile:Bitmap,stats:MutableList<ScanStats>):ScanDecision{
    val (first,fromElements)=lines(tile)
    val width=tile.width
    val height=tile.height
    var decision=reviewScan(width,height,first)
    var failed:String?=null
    if(decision.text.isBlank() && canCrossCheck(width,height,first)){
        currentCoroutineContext().ensureActive()
        val factor=if(width<=1250)1.18 else .86
        val scaled=Bitmap.createScaledBitmap(tile,(width*factor).toInt(),(height*factor).toInt(),true)
        try{
            // Map the independent pass back into the source pixel coordinates
            // before testing exact text and reciprocal geometric agreement.
            val second=lines(scaled).first.map{line->
                line.copy(top=line.top*height/scaled.height,bottom=line.bottom*height/scaled.height,
                    left=line.left*width/scaled.width,right=line.right*width/scaled.width)
            }
            decision=reviewScan(width,height,first,second)
        }catch(e:InterruptedException){throw e}
        catch(e:CancellationException){throw e}
        catch(e:LinkageError){failed=e.ocrCategory()}
        catch(e:Exception){failed=e.ocrCategory()}
        finally{if(scaled!==tile)scaled.recycle()}
    }
    stats.add(ScanStats(first.size,first.sumOf{it.text.count{ch->ch in '\u3400'..'\u9fff'}},
        first.count{it.certain()},first.count{it.confidence==0f},fromElements,failed,decision.agreed))
    return decision
}

/** Crop only the reviewed rows, preserving order and native glyph resolution.
 * Joining strips from one source tile prevents a request per line. */
private fun Bitmap.visualJpeg(rows:List<IntRange>,original:ByteArray?):ByteArray{
    val extent=rows.sumOf{it.last-it.first+1}
    if(extent==height)return original ?: jpeg()
    val strip=Bitmap.createBitmap(width,extent,Bitmap.Config.ARGB_8888)
    return try{
        val canvas=Canvas(strip)
        var top=0
        for(row in rows){
            val height=row.last-row.first+1
            canvas.drawBitmap(this,Rect(0,row.first,width,row.last+1),Rect(0,top,width,top+height),null)
            top+=height
        }
        strip.jpeg()
    }finally{strip.recycle()}
}

/** Decode tall screenshots by region. Scaling the entire page to a thumbnail
 * would make text unreadable. EXIF-rotated content takes the orientation-aware
 * path. Nothing here writes source images or raw OCR to the notebook. */
@Suppress("DEPRECATION")
private suspend fun Context.tiles(uri:Uri,consume:suspend(Bitmap,Int,Int,Boolean)->Unit) {
    require(uri.scheme=="content")
    val resolver=contentResolver
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    requireNotNull(resolver.openInputStream(uri)).use{BitmapFactory.decodeStream(it,null,bounds)}
    require(bounds.outWidth>0 && bounds.outHeight>0)
    val orientation=runCatching{
        requireNotNull(resolver.openInputStream(uri)).use{ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)}
    }.getOrDefault(1)
    val long=bounds.outHeight>=1500 && bounds.outHeight>bounds.outWidth*1.55
    if(long && orientation==1){
        val input=requireNotNull(resolver.openInputStream(uri))
        input.use{
            val decoder=runCatching{BitmapRegionDecoder.newInstance(it,false)}.getOrNull()
            if(decoder!=null)try{
                var sample=1
                while(bounds.outWidth/sample>1800)sample*=2
                val decode=BitmapFactory.Options().apply{
                    inSampleSize=sample
                    inPreferredConfig=Bitmap.Config.ARGB_8888
                    inMutable=true
                }
                var y=0
                val tileHeight=1500*sample
                while(y<decoder.height){
                    currentCoroutineContext().ensureActive()
                    val bottom=minOf(y+tileHeight,decoder.height)
                    val decoded=decoder.decodeRegion(Rect(0,y,decoder.width,bottom),decode)
                        ?: throw GatewayFailure("无法读取图片片段，请换用清晰的截图")
                    val tile=if(decoded.isMutable)decoded else try{
                        requireNotNull(decoded.copy(Bitmap.Config.ARGB_8888,true))
                    }finally{decoded.recycle()}
                    try{consume(tile,y/sample,decoder.height/sample,true)}finally{tile.recycle()}
                    if(bottom==decoder.height)break
                    y=bottom-40*sample
                }
                return
            }finally{decoder.recycle()}
        }
    }
    val bmp=Album.personal(this,uri,3200)
    try{
        var y=0
        while(y<bmp.height){
            currentCoroutineContext().ensureActive()
            val height=minOf(1500,bmp.height-y)
            val tile=Bitmap.createBitmap(bmp.width,height,Bitmap.Config.ARGB_8888)
            try{
                Canvas(tile).drawBitmap(bmp,0f,-y.toFloat(),null)
                consume(tile,y,bmp.height,long)
            }finally{tile.recycle()}
            y+=height
        }
    }finally{bmp.recycle()}
}

private fun Bitmap.maskedJpeg(mask:Boolean,top:Int,height:Int,paint:Paint):ByteArray {
    if(mask)Canvas(this).drawRect(0f,height*.4f-top,width.toFloat(),height*.6f-top,paint)
    return jpeg()
}

private fun ByteArray.tileDigest()=MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString(""){"%02x".format(it)}

internal suspend fun prepareImages(
    ctx:Context,uris:List<Uri>,mask:Boolean,localOcr:Boolean,session:String,question:String,
    knownProofs:Set<String> = emptySet()
):PreparedImages=withContext(Dispatchers.IO){
    if(uris.isEmpty())return@withContext PreparedImages()
    val pages=uris.distinct()
    val paint=Paint().apply{color=Color.BLACK}
    // A URI can change contents and two URIs can represent identical pixels.
    // Hash the actual masked input before instantiating the recognizer. Do
    // this extra pass only when a previous import could plausibly match.
    if(knownProofs.isNotEmpty()){
        val keys=linkedSetOf<String>()
        var repeated=0
        for(uri in pages)ctx.tiles(uri){tile,top,height,_->
            currentCoroutineContext().ensureActive()
            val digest=tile.maskedJpeg(mask,top,height,paint).tileDigest()
            if(!keys.add(digest))repeated++
        }
        val proof=imageProof(session,question,mask,localOcr,keys.toList())
        if(keys.isNotEmpty() && proof in knownProofs)
            return@withContext PreparedImages(proof=proof,duplicates=repeated,matched=true)
    }
    val diagnostics=mutableListOf<ScanStats>()
    var unavailable:String?=null
    val recognizer=lazy {
        try{TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())}
        catch(e:CancellationException){throw e}
        catch(e:LinkageError){unavailable=e.ocrCategory();null}
        catch(e:Exception){unavailable=e.ocrCategory();null}
    }
    val digests=linkedSetOf<String>()
    val pictures=mutableListOf<String>()
    val lines=mutableListOf<String>()
    var chars=0
    var bytes=0
    var read=0
    var hidden=0
    var duplicates=0
    var originalPixels=0L
    var visualPixels=0L
    try{
        for((page,uri) in pages.withIndex()){
            currentCoroutineContext().ensureActive()
            var part=0
            ctx.tiles(uri){tile,top,height,tall->
                part++
                val canvas=Canvas(tile)
                fun black(first:Float,last:Float){
                    canvas.drawRect(0f,first,tile.width.toFloat(),last,paint)
                }
                val original=tile.maskedJpeg(mask,top,height,paint)
                val digest=original.tileDigest()
                if(!digests.add(digest)){
                    duplicates++
                    return@tiles
                }
                val scanned=if(localOcr && tall){
                    try{
                        val reader=recognizer.value
                        if(reader==null || unavailable!=null){
                            diagnostics.add(ScanStats(failure=unavailable ?: "configuration"))
                            null
                        }else reader.recognize(tile,diagnostics)
                    }catch(e:CancellationException){throw e}
                    catch(_:InterruptedException){throw CancellationException("interrupted local OCR")}
                    catch(e:LinkageError){
                        unavailable=e.ocrCategory();diagnostics.add(ScanStats(failure=unavailable));null
                    }catch(e:Exception){
                        val reason=e.ocrCategory()
                        if(reason in setOf("link","configuration","permission"))unavailable=reason
                        diagnostics.add(ScanStats(failure=reason))
                        null
                    }
                }else null
                currentCoroutineContext().ensureActive()
                val decision=scanned ?: ScanDecision("",listOf(0 until tile.height),emptyList())
                for(range in decision.masks)black(range.first.toFloat(),range.last+1f)
                hidden+=decision.masks.size
                originalPixels+=tile.width.toLong()*tile.height
                val rows=visualBands(tile.width,tile.height,decision){y,row->
                    tile.getPixels(row,0,tile.width,0,y,tile.width,1)
                }
                if(decision.text.isNotBlank())read++
                if(scanned!=null){
                    val visual=when{
                        rows.isEmpty()->"仅文字"
                        decision.agreed>0 && decision.text.isNotBlank()->"另附图像片段 ${pictures.size+1}，下方文字只供定位，以图片为准，逐行核对"
                        else->"另附图像片段 ${pictures.size+1}，以图片为准"
                    }
                    val description="第 ${page+1} 张第 $part 段（$visual）\n"+decision.text
                    lines.add(description)
                    chars+=description.length
                }
                if(rows.isNotEmpty()){
                    val encoded=tile.visualJpeg(rows,original.takeIf{decision.masks.isEmpty()})
                    visualPixels+=tile.width.toLong()*rows.sumOf{it.last-it.first+1}
                    val data=Base64.encodeToString(encoded,Base64.NO_WRAP)
                    bytes+=data.length
                    if(bytes>18_000_000)throw GatewayFailure("需要复核的图像较大，请分批选择截图")
                    pictures.add(data)
                }
                if(chars>120_000)throw GatewayFailure("图片里的文字太多，请分批选择截图")
            }
        }
        require(pictures.isNotEmpty() || read>0)
        PreparedImages(pictures,lines.joinToString("\n"),imageProof(session,question,mask,localOcr,digests.toList()),
            read,hidden,duplicates,diagnostics,originalPixels=originalPixels,visualPixels=visualPixels)
    }finally{
        if(recognizer.isInitialized())recognizer.value?.close()
    }
}
