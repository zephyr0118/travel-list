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

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import android.util.LruCache
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clipToBounds
import kotlin.math.*

enum class Scene(val wash:Long) {
    BAY(0xff76cbd9),DAWN(0xffde9261),ARCADE(0xffe8c092),RIDE(0xff72b8d2),
    GATE(0xffdfa55d),TOWER(0xffd6bca4),RIVER(0xff8babc2),CANAL(0xff8baf91),
    NOODLES(0xffd7aa75),LUNCH(0xffcf8255),CAFE(0xffca9e72),GRILL(0xffaa6644),
    ROOM(0xffdcc4ab),MUSEUM(0xffc0b5a5),CRAFT(0xffb2a18e),LOBBY(0xffcba884),
    HILLS(0xff7eaba6),LAKE(0xff528897),FOREST(0xff86a978),TEA(0xffa6b46c),
    RAIL(0xff68969b),FERRY(0xff4c9dbd),NIGHT(0xff965348),WALK(0xff62a8ab)
}
private fun String.anyOf(s:String)=s.split(' ').any { it in this }
fun coverScene(label:String):Scene=when {
    label.anyOf("海南 海口 万宁 厦门 博鳌 海边 海岛 看海 三亚 沿海 沙滩 海湾 冲浪 海岸 海鲜 东港 珠海 青岛 平潭 日照 北海 威海 舟山") -> Scene.BAY
    label.anyOf("太原 山西 大同 平遥 宝塔") -> Scene.TOWER
    label.anyOf("古都 河南 登封 洛阳 郑州 开封 西安 北京 南门 故宫 晋祠") -> Scene.GATE
    label.anyOf("古镇 苏州 水乡 杭州 江南 乌镇 绍兴") -> Scene.CANAL
    label.anyOf("雪山 西藏 川西 新疆 高原 湖 青海") -> Scene.LAKE
    label.anyOf("山 桂林 云南 贵州 徒步 张家界 阳朔") -> Scene.HILLS
    label.anyOf("老街 骑楼 汕头 泉州") -> Scene.ARCADE
    label.anyOf("茶园 福建 武夷 龙井") -> Scene.TEA
    label.anyOf("夜市 巷子 古城") -> Scene.NIGHT
    label.anyOf("火车 列车 铁路 高铁") -> Scene.RAIL
    label.anyOf("咖啡 慢生活") -> Scene.CAFE
    label.anyOf("市区 成都 上海 武汉 广州 长沙 重庆 深圳 城市 香港") -> Scene.RIVER
    else -> listOf(Scene.RAIL,Scene.CAFE,Scene.MUSEUM,Scene.NIGHT)[Math.floorMod(label.hashCode(),4)]
}
fun TripEntity.art():Scene {
    val label="$name $cities ${theme.orEmpty()}"
    if("福建" in name && !name.anyOf("海岛 看海 沙滩"))return if(label.anyOf("泉州 福州 老城"))Scene.ARCADE else Scene.TEA
    val pick=coverScene(label)
    return when {
        pick!=Scene.BAY -> pick
        label.anyOf("骑行 单车 万宁") -> Scene.RIDE
        label.anyOf("日出 日落 黄昏 周末") -> Scene.DAWN
        label.anyOf("步行 漫步 栈道 沙滩") -> Scene.WALK
        else -> pick
    }
}
fun TripEntity.mine()=coverValue?.takeIf { coverType==CoverType.PHOTO }
fun scene(title:String,type:ItemType?=null,region:String=""):Scene {
    val island=coverScene(region)==Scene.BAY
    return when {
        title.anyOf("寄存 行李 前台 集合") -> Scene.LOBBY
        type==ItemType.HOTEL || title.anyOf("酒店 入住 民宿 旅店 住宿") -> Scene.ROOM
        title.anyOf("石窟 峡谷") -> Scene.HILLS
        title.anyOf("上河园") -> Scene.CANAL
        // A venue can contain the district's name (e.g. 海湾剧场). Keep the indoor subject.
        title.anyOf("剧场 剧院 音乐厅 演艺中心 演出厅 戏院 戏台 电影院 木偶戏 皮影戏") -> Scene.MUSEUM
        title.anyOf("码头 渡船 轮渡 港口 船") -> Scene.FERRY
        type in listOf(ItemType.TRANSIT,ItemType.TRANSPORT) || title.anyOf("机场 车站 地铁 火车 高铁") -> Scene.RAIL
        title.anyOf("咖啡 奶茶 茶馆 下午茶 甜品 茶楼 书屋 书店") -> Scene.CAFE
        title.anyOf("早餐 早市 早茶 面馆 面线 面店 汤粉 早点 刀削面 汤饭") -> Scene.NOODLES
        title.anyOf("夜宵 宵夜 小吃 烧烤 烤肉 夜市") -> Scene.GRILL
        title.anyOf("海鲜 蟹 虾 贝类") -> Scene.LUNCH
        type==ItemType.FOOD || title.anyOf("餐厅 吃饭 饭店 餐 美食") -> when {
            title.anyOf("面 粉 汤 饺 馄饨 粥") || region.anyOf("太原 山西") -> Scene.NOODLES
            title.anyOf("咖啡 茶 西餐 蛋糕") -> Scene.CAFE
            island && title.anyOf("海 渔 鲜 港") -> Scene.LUNCH
            else -> if(Math.floorMod(title.hashCode(),2)==0) Scene.GRILL else Scene.NOODLES
        }
        title.anyOf("展 博物馆") && !title.anyOf("陶艺") -> Scene.MUSEUM
        title.anyOf("手作 陶 陶艺 手工 椰雕") -> Scene.CRAFT
        title.anyOf("展 博物 馆 室内 艺术") -> Scene.MUSEUM
        title.anyOf("日落 日出 夕阳 黄昏 晚霞") -> if(island) Scene.DAWN else Scene.RIVER
        title.anyOf("骑楼 西街 老街 老城 古街 街巷") -> if(island || title.anyOf("骑楼 西街")) Scene.ARCADE else Scene.NIGHT
        title.anyOf("开元寺 天后宫") -> Scene.GATE
        title.anyOf("街区 巷子 小巷 金鱼巷") -> Scene.NIGHT
        title.anyOf("晋祠") -> Scene.TOWER
        title.anyOf("古县城") -> Scene.GATE
        title.anyOf("骑行 单车 自行车") -> if(island) Scene.RIDE else Scene.TEA
        title.anyOf("栈道 步道 散步 徒步 公园 竹林 绿道 滨海 海滩 海湾") -> if(island) Scene.WALK else Scene.FOREST
        title.anyOf("寺 庙 楼 塔 祠") -> Scene.TOWER
        title.anyOf("古 城门 宫 门楼") -> Scene.GATE
        type in listOf(ItemType.FREE_TIME,ItemType.BUFFER) -> Scene.CAFE
        title.anyOf("夜游 灯会 逛街") -> Scene.NIGHT
        title.anyOf("山 峰 湖 岛 海 滩") -> coverScene(title)
        island -> listOf(Scene.BAY,Scene.ARCADE,Scene.RIDE,Scene.WALK)[Math.floorMod(title.hashCode(),4)]
        else -> coverScene("$title $region")
    }
}
fun ItemEntity.art(t:TripEntity)=scene(title,type,"${city.orEmpty()} ${t.name} ${t.cities}")
fun dayArt(t:TripEntity,d:DayEntity,stops:List<ItemEntity>):Scene {
    val text=d.title.orEmpty()
    val destination=d.primaryCity?.takeUnless {it.isBlank()}
    if(d.primaryCity?.anyOf("老城 骑楼")==true)return scene(d.primaryCity,region=t.name+t.cities)
    if(text.anyOf("日出 日落 夕阳 街巷 老街 骑楼 古镇")) return scene(text,region=t.name+t.cities)
    if(d.primaryCity?.anyOf("老城 古镇 骑楼")==true)return scene(d.primaryCity,region=t.name+t.cities)
    if(text.anyOf("渡海 轮渡")) return Scene.FERRY
    val picks=stops.filter { it.type in listOf(ItemType.ACTIVITY,ItemType.SIGHTSEEING,ItemType.FOOD) }.sortedBy {it.type==ItemType.FOOD}.map { it.art(t) }.distinct()
    return picks.getOrNull((d.dayIndex-1).coerceAtLeast(0)%picks.size.coerceAtLeast(1)) ?: when(val main=if(destination==null) t.art() else coverScene(destination)){
        Scene.BAY->listOf(Scene.BAY,Scene.RIDE,Scene.DAWN,Scene.WALK)[(d.dayIndex-1).coerceAtLeast(0)%4]
        Scene.TOWER,Scene.GATE,Scene.CANAL->listOf(main,Scene.NIGHT,Scene.CAFE)[(d.dayIndex-1).coerceAtLeast(0)%3]
        Scene.LAKE,Scene.HILLS->listOf(main,Scene.FOREST,Scene.TEA)[(d.dayIndex-1).coerceAtLeast(0)%3]
        else->if(d.dayIndex%3==2)Scene.CAFE else if(d.dayIndex%3==0)Scene.NIGHT else main
    }
}

/** Opt-in timing for the synthetic emulator exercise. No URI or trip data
 * leaves the composable. Normal builds have no subscriber and collect nothing. */
internal object JourneyTrace {
    @Volatile var subscriber: ((String, Long) -> Unit)? = null
}

@Composable
@androidx.compose.runtime.NonRestartableComposable
internal fun TraceJourneyPass(section: String) {
    val callback = JourneyTrace.subscriber ?: return
    androidx.compose.runtime.SideEffect { callback(section, 0L) }
}

internal object Album {
    private val pool=object:LruCache<String,Bitmap>(22*1024*1024) {
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val work=Dispatchers.IO.limitedParallelism(2)
    private val bundledImage = Regex("asset://(ways|landmarks|covers61|journey70)/[A-Za-z0-9]+[.]jpg")
    private val names=listOf("coast","city","food","stay","nature","journey")
    fun peek(key:String)=pool.get(key)
    fun evict(uri:String){pool.remove(uri+"-false");pool.remove(uri+"-true")}
    internal fun retainedBytes()=pool.size()
    suspend fun load(ctx:Context,art:Scene,large:Boolean,uri:String?):Bitmap?=withContext(work) {
        val key="${uri?:art.name}-$large"
        val artFile=uri?.startsWith("illustration://")==true
        if(uri!=null && !uri.startsWith("asset://") && !(if(artFile)JourneyArt.visible(uri) else canRead(ctx,uri))) {evict(uri);return@withContext null}
        val report = JourneyTrace.subscriber
        pool.get(key)?.let { cached ->
            report?.invoke("bitmap-hit", 0L)
            return@withContext cached
        }
        val started = if (report != null) System.nanoTime() else 0L
        val result = runCatching {
            if(artFile)JourneyArt.read(requireNotNull(uri),large)
            else if(uri!=null && uri.matches(bundledImage))ctx.assets.open(uri.removePrefix("asset://")).use{input->
                BitmapFactory.decodeStream(input,null,BitmapFactory.Options().apply{inSampleSize=if(large)1 else 2})
            } else if(uri!=null) personal(ctx,Uri.parse(uri),if(large) 1440 else 356)
            else ctx.assets.open("album/${names[art.ordinal/4]}.jpg").use { input ->
                val bytes=input.readBytes()
                @Suppress("DEPRECATION") val decoder=BitmapRegionDecoder.newInstance(bytes,0,bytes.size,false)!!
                try {
                    val w=decoder.width/2; val h=decoder.height/2
                    val x=(art.ordinal%2)*w;val y=(art.ordinal%4/2)*h
                    decoder.decodeRegion(Rect(x+6,y+6,x+w-6,y+h-6),BitmapFactory.Options().apply {inSampleSize=if(large)1 else 2})
                } finally {decoder.recycle()}
            }
        }.getOrNull()?.also {pool.put(key,it)}
        report?.invoke(if (result == null) "bitmap-miss" else if (large) "decode-large" else "decode-small",
            System.nanoTime() - started)
        result
    }
    private fun canRead(ctx:Context,uri:String)=runCatching {
        val u=Uri.parse(uri)
        u.scheme=="content" && ctx.contentResolver.openAssetFileDescriptor(u,"r")?.use {true}==true
    }.getOrDefault(false)
    fun personal(ctx:Context,u:Uri,limit:Int):Bitmap {
        require(u.scheme=="content")
        val cr=ctx.contentResolver
        val opts=BitmapFactory.Options().apply {inJustDecodeBounds=true;inSampleSize=1}
        cr.openInputStream(u)!!.use { BitmapFactory.decodeStream(it,null,opts) }
        require(opts.outWidth>0 && opts.outHeight>0)
        while(max(opts.outWidth,opts.outHeight)/opts.inSampleSize>limit*1.35) opts.inSampleSize*=2
        opts.inJustDecodeBounds=false
        val m=Matrix()
        val ori=runCatching { cr.openInputStream(u)!!.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,1) } }.getOrDefault(1)
        when(ori){2->m.setScale(-1f,1f);3->m.setRotate(180f);4->m.setScale(1f,-1f)
            5->{m.setRotate(90f);m.postScale(-1f,1f)};6->m.setRotate(90f);7->{m.setRotate(-90f);m.postScale(-1f,1f)};8->m.setRotate(-90f)}
        val raw=cr.openInputStream(u)!!.use {BitmapFactory.decodeStream(it,null,opts)!!}
        if(m.isIdentity)return raw
        val rotated=try {
            Bitmap.createBitmap(raw,0,0,raw.width,raw.height,m,true)
        } catch(e:Throwable) {
            raw.recycle()
            throw e
        }
        if(rotated!==raw)raw.recycle()
        return rotated
    }
}
/** An already rendered personal bitmap is not proof of continued access.
 * Drop its presentation on pause and bind again after the next resume.
 * A full pause/resume between two frames must also change the binding. */
@Composable internal fun photoAccessEpoch(uri:String?,watchOther:Boolean=false):Int? {
    if(uri==null || uri.startsWith("asset://"))return 0
    val local=uri.startsWith("content://")
    if(!local && !watchOther)return 0
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    var access by remember(owner,uri){mutableStateOf<Int?>(0)}
    DisposableEffect(owner,uri) {
        var left=false
        var pass=0
        val hook=androidx.lifecycle.LifecycleEventObserver { _,ev ->
            if(ev==androidx.lifecycle.Lifecycle.Event.ON_PAUSE){
                left=true
                if(local)access=null
            }
            if(left && ev==androidx.lifecycle.Lifecycle.Event.ON_RESUME){
                left=false
                pass++
                access=pass
            }
        }
        owner.lifecycle.addObserver(hook)
        onDispose {owner.lifecycle.removeObserver(hook)}
    }
    return access
}

@Composable fun Picture(art:Scene,modifier:Modifier,uri:String?=null,large:Boolean=false,mark:Boolean=false) {
    val ctx=LocalContext.current.applicationContext
    val key="${art.name}-$large"
    key(art,uri,large) {
        val bundled=uri?.startsWith("asset://")==true
        val epoch=photoAccessEpoch(uri,watchOther=true)
        val local=uri?.startsWith("content://")==true
        var custom by remember(if(local)epoch else 0){mutableStateOf(if(bundled) Album.peek("$uri-$large") else null)}
        var fallback by remember {mutableStateOf(if(uri==null)Album.peek(key) ?: Album.peek("${art.name}-false") else null)}
        if(epoch!=null && (!bundled || custom==null))LaunchedEffect(epoch){
            if(uri!=null)custom=Album.load(ctx,art,large,uri)
            if(custom==null && (large || fallback==null)){
                val loaded=Album.load(ctx,art,large,null)
                if(loaded!=null)fallback=loaded else {delay(180);fallback=Album.load(ctx,art,large,null) ?: Album.load(ctx,art,!large,null)}
            }
        }
        Box(modifier.clipToBounds().background(Color(art.wash))) {
            (custom ?: fallback)?.let { bmp -> Image(bmp.asImageBitmap(),if(custom==null)"主题配图" else if(bundled)"离线配图" else "旅行照片",Modifier.matchParentSize(),contentScale=ContentScale.Crop) }
            if(custom!=null && uri?.isIllustration()==true)IllustrationMark(large)
            if(mark && custom==null) Text(if(uri==null)"主题配图" else "照片不可用 · 主题配图",modifier=Modifier.align(Alignment.TopEnd).padding(9.dp).background(Color(0x70081a26),RoundedCornerShape(5.dp)).padding(horizontal=6.dp,vertical=3.dp),color=Color.White,fontSize=10.sp,lineHeight=13.sp)
        }
    }
}
