package com.example.tripexecutor.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*

@Composable internal fun RealImage(uri:String,label:String,modifier:Modifier,large:Boolean=false,
    scale:ContentScale=ContentScale.Crop,onRatio:((Float)->Unit)?=null) {
    val ctx=LocalContext.current.applicationContext
    var attempt by remember(uri){ mutableIntStateOf(0) }
    var failed by remember(uri,attempt){ mutableStateOf(false) }
    val image by key(uri,attempt,large) {
        // Use already decoded bundled images during the first frame. User
        // and downloaded content still goes through the storage checks.
        val preview=remember { if(uri.startsWith("asset://"))
            (Album.peek("$uri-$large") ?: Album.peek("$uri-false"))?.asImageBitmap() else null }
        produceState(preview) {
            value=Album.load(ctx,Scene.BAY,large,uri)?.asImageBitmap()
            failed=value==null
        }
    }
    val ratioReceiver by rememberUpdatedState(onRatio)
    if(onRatio!=null)LaunchedEffect(uri,image) {
        image?.takeIf { it.height>0 }?.let { ratioReceiver?.invoke(it.width.toFloat()/it.height) }
    }
    Box(modifier,contentAlignment=Alignment.Center) {
        image?.let { Image(it,label,Modifier.matchParentSize(),contentScale=scale) }
            ?: if(failed) IconButton(onClick={attempt++},modifier=Modifier.background(Tint,CircleShape)) {
                Icon(Icons.Outlined.Refresh,"重新加载图片",tint=Sub)
            } else CircularProgressIndicator(Modifier.size(14.dp),strokeWidth=1.5.dp,color=muted)
    }
}

@Composable internal fun GalleryRail(photos:List<Photo>,open:(Photo)->Unit) {
    if(photos.isEmpty())return
    val multiple=photos.size>1
    // The surrounding page has 20dp side insets. Keep the first photo
    // aligned with the text, let the next photo peek through to the edge.
    val edge=if(!multiple)Modifier else Modifier.layout { measurable,c ->
        val extra=20.dp.roundToPx()
        val width=c.maxWidth+extra
        val child=measurable.measure(c.copy(minWidth=width,maxWidth=width))
        layout(c.maxWidth,child.height){child.placeRelative(0,0)}
    }
    LazyRow(Modifier.fillMaxWidth().then(edge).testTag("guide-photos"),
        contentPadding=PaddingValues(end=if(multiple)20.dp else 0.dp),
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        items(photos,key={it.uri}) { photo ->
            var ratio by remember(photo.uri,photo.width,photo.height) {
                mutableFloatStateOf(photo.ratioOrNull() ?: 1.30f)
            }
            val width=if(multiple)Modifier.width((144*ratio).coerceIn(96f,240f).dp)
                else Modifier.fillParentMaxWidth()
            RealImage(photo.uri,photo.label,width.height(144.dp).clip(RoundedCornerShape(18.dp))
                .clickable(onClickLabel="全屏查看"){open(photo)},large=true,
                onRatio=if(multiple && photo.ratioOrNull()==null) { actual->ratio=actual } else null)
        }
    }
}

private fun Photo.ratioOrNull():Float?=if(width>0 && height>0)width.toFloat()/height else null

/** Clamp to the visible, fitted bitmap. The surrounding black letterbox
 * never creates extra content that can be dragged over the viewport. */
internal fun boundedPhotoPan(pan:Offset,width:Float,height:Float,aspect:Float,zoom:Float):Offset {
    if(width<=0 || height<=0 || !aspect.isFinite() || aspect<=0f || zoom<=1f)return Offset.Zero
    val x=((minOf(width,height*aspect)*zoom-width)/2).coerceAtLeast(0f)
    val y=((minOf(height,width/aspect)*zoom-height)/2).coerceAtLeast(0f)
    return Offset(pan.x.coerceIn(-x,x),pan.y.coerceIn(-y,y))
}

internal fun android.content.Context.openSource(link:String) {
    val uri=Uri.parse(link)
    if(uri.scheme!="https" || uri.host.isNullOrEmpty() || uri.userInfo!=null)return
    runCatching { startActivity(Intent(Intent.ACTION_VIEW,uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { android.widget.Toast.makeText(this,"没有可用的浏览器",android.widget.Toast.LENGTH_SHORT).show() }
}

@Composable internal fun PhotoViewer(photos:List<Photo>,initial:Int,selected:String?=null,
    pin:((String?)->Unit)?=null, close:()->Unit) {
    if(photos.isEmpty()) { LaunchedEffect(Unit){close()};return }
    val ctx=LocalContext.current
    val pager=rememberPagerState(initial.coerceIn(0,photos.lastIndex)){photos.size}
    val photo=photos[pager.currentPage.coerceIn(0,photos.lastIndex)]
    var controls by remember{mutableStateOf(true)}
    var expanded by remember(photo.uri){mutableStateOf(false)}
    Dialog(close,DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager,Modifier.fillMaxSize(),key={photos[it].uri}) { n ->
                val item=photos[n]
                var zoom by remember(item.uri){mutableFloatStateOf(1f)}
                var pan by remember(item.uri){mutableStateOf(Offset.Zero)}
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val w=constraints.maxWidth.toFloat()
                    val h=constraints.maxHeight.toFloat()
                    var aspect by remember(item.uri){mutableFloatStateOf(item.ratioOrNull() ?: 0f)}
                    LaunchedEffect(w,h,aspect){pan=boundedPhotoPan(pan,w,h,aspect,zoom)}
                    val transform=rememberTransformableState { factor,translation,_ ->
                        val next=(zoom*factor).coerceIn(1f,6f)
                        pan=boundedPhotoPan(pan*(next/zoom)+translation,w,h,aspect,next)
                        zoom=next
                    }
                    RealImage(item.uri,item.label,Modifier.fillMaxSize().testTag("viewer-photo-$n")
                        .transformable(state=transform,canPan={zoom>1.01f})
                        .pointerInput(item.uri,w,h){detectTapGestures(onTap={controls=!controls},onDoubleTap={
                            if(zoom>1f){pan=Offset.Zero;zoom=1f}
                            else{
                                zoom=2.5f
                                pan=boundedPhotoPan((Offset(w/2,h/2)-it)*(zoom-1),w,h,aspect,zoom)
                            }
                        })}.graphicsLayer {scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y},
                        true,ContentScale.Fit,onRatio={aspect=it})
                }
            }
            if(controls){
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick=close){Icon(Icons.Outlined.Close,"关闭图片",tint=Color.White)}
                    Spacer(Modifier.weight(1f))
                    Text("${pager.currentPage+1}/${photos.size}",Modifier.background(Color.White.copy(.16f),CircleShape)
                        .padding(horizontal=12.dp,vertical=6.dp),color=Color.White,fontSize=12.sp)
                }
                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(.7f)).clickable{expanded=!expanded}
                    .padding(horizontal=14.dp,vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(photo.label, color=Color.White,maxLines=if(expanded)8 else 1,fontSize=12.sp,overflow=TextOverflow.Ellipsis)
                    if(expanded)Strip {
                        photo.source?.takeIf{it.isNotBlank()}?.let{url-> TextButton({ctx.openSource(url)}){Text("原图来源",color=Color.White)}}
                        photo.licenseUrl?.takeIf{it.isNotBlank()}?.let{url->TextButton({ctx.openSource(url)}){Text("许可说明",color=Color.White)}}
                        if(pin!=null && photos.size>1)TextButton({pin(photo.uri.takeUnless { it==selected });close()}){
                            Text(if(selected==photo.uri)"取消首图锁定" else "锁定为首图",color=Color.White)
                        }
                    }
                }
            }
        }
    }
}
