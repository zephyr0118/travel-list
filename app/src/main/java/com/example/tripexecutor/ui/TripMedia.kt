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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*

@Composable internal fun RealImage(uri:String,label:String,modifier:Modifier,large:Boolean=false,
    scale:ContentScale=ContentScale.Crop,onRatio:((Float)->Unit)?=null,markArt:Boolean=true) {
    val ctx=LocalContext.current.applicationContext
    var attempt by remember(uri){ mutableIntStateOf(0) }
    val access=photoAccessEpoch(uri)
    var failed by remember(uri,attempt,access){ mutableStateOf(false) }
    val image by key(uri,attempt,large,access) {
        // Use already decoded bundled images during the first frame. User
        // and downloaded content still goes through the storage checks.
        val preview=remember { if(uri.startsWith("asset://"))
            (Album.peek("$uri-$large") ?: Album.peek("$uri-false"))?.asImageBitmap() else null }
        produceState(preview) {
            if(access!=null){
                value=Album.load(ctx,Scene.BAY,large,uri)?.asImageBitmap()
                failed=value==null
            }
        }
    }
    val ratioReceiver by rememberUpdatedState(onRatio)
    if(onRatio!=null)LaunchedEffect(uri,image) {
        image?.takeIf { it.height>0 }?.let { ratioReceiver?.invoke(it.width.toFloat()/it.height) }
    }
    Box(modifier,contentAlignment=Alignment.Center) {
        image?.let {
            Image(it,if(uri.isIllustration())"AI 示意 · "+label else label,Modifier.matchParentSize(),
                contentScale=scale,alignment=PhotoFraming.alignment(uri))
            if(markArt && uri.isIllustration())IllustrationMark(large)
        }
            ?: if(failed) IconButton(onClick={attempt++},modifier=Modifier.background(Tint,CircleShape)) {
                Icon(Icons.Outlined.Refresh,"重新加载图片",tint=Sub)
            } else CircularProgressIndicator(Modifier.size(14.dp),strokeWidth=1.5.dp,color=muted)
    }
}

/** Check the previews on a worker. An unreadable file never reserves a
 * banner. Compare actual pixels when two different URLs carry the same art. */
internal suspend fun readablePhotos(context: android.content.Context, input: List<Photo>): List<Photo> =
    withContext(Dispatchers.Default) {
        val result = mutableListOf<Photo>()
        val candidates = mutableMapOf<Pair<Int, Int>, MutableList<String>>()
        for (photo in input.distinctBy { it.uri }) {
            ensureActive()
            val preview = Album.load(context, Scene.BAY, false, photo.uri) ?: continue
            val dimensions = preview.width to preview.height
            val sameSize = candidates.getOrPut(dimensions) { mutableListOf() }
            if (sameSize.any { alias ->
                val earlier = Album.peek("$alias-false") ?: return@any false
                earlier.sameAs(preview)
            }) continue
            sameSize += photo.uri
            result += if (photo.width > 0 && photo.height > 0) photo
                else photo.copy(width = preview.width, height = preview.height)
        }
        result
    }

internal enum class PhotoGrid { NONE, SINGLE, PAIR, PORTRAITS, TRIO, STRIP }

internal fun List<Photo>.grid() = when (size) {
    0 -> PhotoGrid.NONE
    1 -> PhotoGrid.SINGLE
    2 -> PhotoGrid.PAIR
    3 -> if (all { it.width < it.height }) PhotoGrid.PORTRAITS else PhotoGrid.TRIO
    else -> PhotoGrid.STRIP
}

@Composable internal fun GalleryRail(
    photos: List<Photo>, focus: String? = null, compact: Boolean = false, open: (Photo) -> Unit,
) {
    if (photos.isEmpty()) return
    val style = photos.grid()
    val gap = 5.dp
    val radius = if (photos.size == 1) 16.dp else 12.dp
    val ratios = remember(photos) { photos.map { (it.ratioOrNull() ?: 1.35f).coerceIn(.30f, 4f) } }
    val group = if (compact) "note" else "guide"
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("$group-photos"), contentAlignment = if (compact) Alignment.CenterStart else Alignment.Center) {
        val room = maxWidth.value
        val maxHeight = if (compact) 120f else if (room > 480f) 288f else 258f
        @Composable fun frame(index: Int, modifier: Modifier) {
            val photo = photos[index]
            Box(modifier.testTag("$group-photo-$index")
                .clip(RoundedCornerShape(radius))
                .clickable(role = androidx.compose.ui.semantics.Role.Button,
                    onClickLabel = "全屏查看第 " + (index + 1) + " 张，共 " + photos.size + " 张") { open(photo) },
                contentAlignment = Alignment.Center) {
                RealImage(photo.uri, photo.label, Modifier.matchParentSize(), large = !compact, scale = ContentScale.Fit)
            }
        }
        when (style) {
            PhotoGrid.NONE -> Unit
            PhotoGrid.SINGLE -> {
                val ratio = ratios.first()
                val lowRes = maxOf(photos.first().width, photos.first().height) < 180
                val height = (room / ratio).coerceAtMost(if (lowRes) minOf(maxHeight, 112f) else maxHeight)
                frame(0, Modifier.size((height * ratio).dp, height.dp))
            }
            PhotoGrid.PAIR, PhotoGrid.PORTRAITS -> {
                val usable = room - gap.value * (photos.size - 1)
                val height = (usable / ratios.sum()).coerceAtMost(maxHeight)
                Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                    photos.indices.forEach { i -> frame(i, Modifier.size((ratios[i] * height).dp, height.dp)) }
                }
            }
            PhotoGrid.TRIO -> {
                // Solve for a shared height with uncut, correctly proportioned side images.
                val side = 1f / (1f / ratios[1] + 1f / ratios[2])
                val height = ((room - gap.value + gap.value * side) / (ratios[0] + side)).coerceAtMost(maxHeight)
                val right = (height - gap.value) * side
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    frame(0, Modifier.size((height * ratios[0]).dp, height.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                        frame(1, Modifier.size(right.dp, (right / ratios[1]).dp))
                        frame(2, Modifier.size(right.dp, (right / ratios[2]).dp))
                    }
                }
            }
            PhotoGrid.STRIP -> {
                val strip = rememberLazyListState()
                LaunchedEffect(focus, photos) {
                    val position = photos.indexOfFirst { it.uri == focus }
                    if (position >= 0 && strip.layoutInfo.visibleItemsInfo.none {
                        it.index == position && it.offset >= 0 && it.offset + it.size <= strip.layoutInfo.viewportEndOffset
                    }) strip.scrollToItem(position)
                }
                val height = if (compact) 110f else (room * .56f).coerceIn(150f, 222f)
                LazyRow(Modifier.fillMaxWidth(), state = strip,
                    horizontalArrangement = Arrangement.spacedBy(gap),
                    verticalAlignment = Alignment.CenterVertically) {
                    itemsIndexed(photos, key = { _, image -> image.uri }) { index, _ ->
                        val ratio = ratios[index]
                        val width = (height * ratio).coerceAtMost(room * .84f)
                        frame(index, Modifier.size(width.dp, (width / ratio).dp))
                    }
                }
                // Keep the count with the strip. It remains visible after
                // paging in the viewer and never intercepts a photo tap.
                Row(Modifier.align(Alignment.BottomStart).padding(7.dp)
                    .background(Color.Black.copy(.72f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("共 " + photos.size + " 张", fontSize = 12.sp, lineHeight = 16.sp,
                        color = Color.White)
                    Icon(Icons.Outlined.ChevronRight, "左右滑动", Modifier.size(14.dp), tint = Color.White)
                }
            }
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
    pin:((String?)->Unit)?=null, onPage: ((Photo) -> Unit)? = null, close:()->Unit) {
    if(photos.isEmpty()) { LaunchedEffect(Unit){close()};return }
    val ctx=LocalContext.current
    val pager=rememberPagerState(initial.coerceIn(0,photos.lastIndex)){photos.size}
    val photo=photos[pager.currentPage.coerceIn(0,photos.lastIndex)]
    LaunchedEffect(photo.uri) { onPage?.invoke(photo) }
    var controls by remember{mutableStateOf(true)}
    var expanded by remember(photo.uri){mutableStateOf(false)}
    Dialog(close,DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            val creditHeight = maxHeight * .55f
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
                        .semantics {
                            stateDescription = "第 " + (n + 1) + " 张，共 " + photos.size + " 张" +
                                if (zoom > 1.01f) " · 已放大 " + (zoom * 100).toInt() + "%" else ""
                            customActions = listOf(
                                CustomAccessibilityAction(if (zoom > 1f) "恢复原大小" else "放大照片") {
                                    pan = Offset.Zero
                                    zoom = if (zoom > 1f) 1f else 2.5f
                                    true
                                },
                                CustomAccessibilityAction(if (controls) "隐藏操作" else "显示操作") {
                                    controls = !controls
                                    true
                                }
                            )
                        }
                        .transformable(state=transform,canPan={zoom>1.01f})
                        .pointerInput(item.uri,w,h){detectTapGestures(onTap={controls=!controls},onDoubleTap={
                            if(zoom>1f){pan=Offset.Zero;zoom=1f}
                            else{
                                zoom=2.5f
                                pan=boundedPhotoPan((Offset(w/2,h/2)-it)*(zoom-1),w,h,aspect,zoom)
                            }
                        })}.graphicsLayer {scaleX=zoom;scaleY=zoom;translationX=pan.x;translationY=pan.y},
                        true,ContentScale.Fit,onRatio={aspect=it},markArt=false)
                }
            }
            if(photo.uri.isIllustration())Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start=60.dp,top=10.dp)){
                IllustrationMark(true)
            }
            if(controls){
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    // A portrait may fill the display with pale sky or snow.
                    // Keep the controls legible over every pixel, including a
                    // zoomed photo without black letterboxing.
                    IconButton(onClick=close) {
                        Box(Modifier.size(36.dp).background(Color.Black.copy(.66f),CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.Close, "关闭图片", tint = Color.White)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text("${pager.currentPage+1}/${photos.size}",Modifier.background(Color.Black.copy(.66f),CircleShape)
                        .padding(horizontal=12.dp,vertical=6.dp),color=Color.White,fontSize=12.sp)
                }
                Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(.7f))
                    .clickable(role=Role.Button, onClickLabel=if(expanded) "收起图源" else "展开图源与许可") { expanded=!expanded }
                    .heightIn(min = 48.dp, max = maxOf(48.dp, creditHeight)).verticalScroll(rememberScrollState())
                    .padding(horizontal=14.dp,vertical=9.dp), horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Text(photo.label, color=Color.White,maxLines=if(expanded)Int.MAX_VALUE else 1,
                        fontSize=12.sp,lineHeight=18.sp,overflow=TextOverflow.Ellipsis)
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
