package com.example.tripexecutor.ui

import android.graphics.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.example.tripexecutor.provider.*
import kotlinx.coroutines.*
import kotlin.math.*

private data class Frame(val x:Double,val y:Double,val scale:Double,val bmp:Bitmap)
private fun render(sheet:CitySheet,w:Int,h:Int,density:Float,cx:Double,cy:Double,scale:Double,dark:Boolean):Frame {
    val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val canvas=android.graphics.Canvas(bitmap)
    val (x,y)=sheet.center.project()
    val f=(scale/1e6).toFloat()
    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin=Paint.Join.ROUND; strokeCap=Paint.Cap.ROUND }
    canvas.save()
    canvas.translate(w/2f+((x-cx)*scale).toFloat(),h/2f+((y-cy)*scale).toFloat())
    canvas.scale(f,f)
    fun layer(i:Int,color:Long,width:Float=0f) {
        paint.color=(if(!dark)color else when(i){
            1,3 -> 0xff245378
            2 -> 0xff234941
            4 -> 0xff314356
            5 -> 0xff43576b
            6 -> if(width>4)0xff796e58 else 0xff574f43
            else -> 0xff60758c
        }).toInt()
        paint.style=if(width==0f)Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth=width*density/f
        canvas.drawPath(sheet.paths[i],paint)
    }
    layer(2,0xffcee6d7)
    layer(1,0xffa6d8f1)
    layer(3,0xff9cd4ee,1.4f)
    if(scale/density>1.6e6)layer(4,0xfffcfdfc,1.55f)
    layer(5,0xfffcfcfb,2.7f)
    layer(6,0xffdfd8c6,4.4f)
    layer(6,0xfffff9e9,3.2f)
    layer(7,0xffb9c4d0,1f)
    canvas.restore()
    paint.textSize=density*11.8f
    paint.textAlign=Paint.Align.CENTER
    val placed=mutableListOf<RectF>()
    for(site in sheet.labels) {
        if(placed.size>=42)break
        val (u,v)=site.point.project()
        val px=w/2f+((u-cx)*scale).toFloat()
        val py=h/2f+((v-cy)*scale).toFloat()
        if(px<0 || py<0 || px>w || py>h)continue
        val span=paint.measureText(site.name)/2+12*density
        val r=RectF(px-span,py-18*density,px+span,py+10*density)
        if(placed.any{RectF.intersects(it,r)})continue
        placed.add(r)
        paint.style=Paint.Style.STROKE
        paint.strokeWidth=3*density
        paint.color=if(dark)0xff16283a.toInt() else Color.WHITE
        canvas.drawText(site.name,px,py,paint)
        paint.style=Paint.Style.FILL
        paint.color=if(dark)0xffc1d2e1.toInt() else if(site.kind=="park")0xff518568.toInt() else 0xff718295.toInt()
        canvas.drawText(site.name,px,py,paint)
    }
    return Frame(cx,cy,scale,bitmap)
}

@Composable internal fun CityLayer(sheet:CitySheet,w:Float,h:Float,density:Float,x:Double,y:Double,scale:Double) {
    // While moving, reuse the last rendered viewport with its actual projection.
    val dark=C.surface.luminance()<.45f
    key(sheet,dark){
        var frame by remember{mutableStateOf<Frame?>(null)}
        LaunchedEffect(x,y,w,h,scale){
            delay(if(frame==null)50 else 110)
            frame=withContext(Dispatchers.Default){
                render(sheet,(w*1.2f).toInt().coerceIn(1,2304),(h*1.2f).toInt().coerceIn(1,2304),density,x,y,scale,dark)
            }
        }
        val base=if(dark)null else remember(sheet){val (cx,cy)=sheet.center.project();Frame(cx,cy,560000.0,sheet.overview)}
        val showing=frame?.takeIf{scale/it.scale in .6..1.65 && kotlin.math.abs(it.x-x)*scale<w/2 && kotlin.math.abs(it.y-y)*scale<h/2} ?: base
        showing?.let{v->
            val img=remember(v){v.bmp.asImageBitmap()}
            Canvas(Modifier.fillMaxSize()){
                val dw=(img.width*scale/v.scale).roundToInt().coerceAtLeast(1)
                val dh=(img.height*scale/v.scale).roundToInt().coerceAtLeast(1)
                drawImage(img,dstOffset=IntOffset(((w-dw)/2+(v.x-x)*scale).roundToInt(),((h-dh)/2+(v.y-y)*scale).roundToInt()),dstSize=IntSize(dw,dh))
            }
        }
    }
}

// Regional paths can have hundreds of thousands of vertices. Rasterise an
// overscan margin off the UI thread. The live camera still projects every pin.
@Composable
internal fun ProvinceLayer(paths:List<Path>, w:Float, h:Float, density:Float, x:Double, y:Double, scale:Double) {
    val dark=C.surface.luminance()<.45f
    var frame by remember(paths,dark,density){mutableStateOf<Frame?>(null)}
    val old=frame
    val covered=old!=null && abs(scale/old.scale-1)<.08 &&
        (abs(x-old.x)*scale+w/2)<old.bmp.width*scale/old.scale/2 &&
        (abs(y-old.y)*scale+h/2)<old.bmp.height*scale/old.scale/2
    if(!covered && w>0 && h>0){
        LaunchedEffect(paths,dark,x,y,scale,w,h){
            if(old!=null)delay(85)
            frame=withContext(Dispatchers.Default){
                val width=(w*1.68f).roundToInt().coerceIn(1,2304)
                val height=(h*1.68f).roundToInt().coerceIn(1,2304)
                val bmp=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                val canvas=Canvas(bmp)
                val factor=(scale/100000).toFloat()
                canvas.translate(width/2f+((.805f.toDouble()-x)*scale).toFloat(),height/2f+((.445f.toDouble()-y)*scale).toFloat())
                canvas.scale(factor,factor)
                val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE}
                val colors=if(dark)longArrayOf(0xff306586,0xff415675,0xff736953) else longArrayOf(0xff7fb9d2,0xffa8b4ca,0xffd3cbb5)
                paths.forEachIndexed{i,path->
                    ensureActive()
                    paint.color=colors[i].toInt()
                    paint.strokeWidth=(if(i==0)1.5f else .68f)*density/factor
                    canvas.drawPath(path,paint)
                }
                Frame(x,y,scale,bmp)
            }
        }
    }
    Canvas(Modifier.fillMaxSize()){
        frame?.let{v->
            val dw=(v.bmp.width*scale/v.scale).roundToInt().coerceAtLeast(1)
            val dh=(v.bmp.height*scale/v.scale).roundToInt().coerceAtLeast(1)
            drawImage(v.bmp.asImageBitmap(),dstOffset=IntOffset(((w-dw)/2+(v.x-x)*scale).roundToInt(),((h-dh)/2+(v.y-y)*scale).roundToInt()),dstSize=IntSize(dw,dh))
        }
    }
}
