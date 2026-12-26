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


private val gallery=android.util.LruCache<String,ImageBitmap>(16)
@Composable fun LandmarkImage(id:String,modifier:Modifier) {
    val ctx=LocalContext.current
    val image by produceState(gallery[id],id){
        value=withContext(Dispatchers.IO){
            gallery[id] ?: ctx.assets.open("landmarks/$id.jpg").use{android.graphics.BitmapFactory.decodeStream(it)}.asImageBitmap().also{gallery.put(id,it)}
        }
    }
    Box(modifier.background(Tint)){image?.let{Image(it,credits[id]?.name,Modifier.matchParentSize(),contentScale=ContentScale.Crop)}}
}
@Composable fun Stamp(type:ItemType,name:String,photo:String?=null,size:Int=54,city:String?=null){
    val id=landmarks.singleOrNull{it.name==name && it.city==city?.removeSuffix("市")}?.source
    if(photo==null && id!=null && id in credits){key(id){LandmarkImage(id,Modifier.size(size.dp).clip(Curve))};return}
    val frame=Modifier.size(size.dp).clip(RoundedCornerShape((size*.23f).dp))
    if(photo==null){
        val icon=when(type){
            ItemType.HOTEL->Icons.Rounded.Hotel
            ItemType.FOOD->Icons.Rounded.Restaurant
            ItemType.TRANSPORT,ItemType.TRANSIT->Icons.Rounded.DirectionsTransit
            ItemType.FREE_TIME,ItemType.BUFFER->Icons.Rounded.Schedule
            ItemType.SHOPPING->Icons.Rounded.ShoppingBag
            else->Icons.Rounded.Place
        }
        Box(frame.background(Blue.copy(alpha=.08f)),contentAlignment=Alignment.Center){
            Icon(icon,types[type],Modifier.size((size*.46f).dp),Blue)
        }
        return
    }
    Picture(scene(name,type,city.orEmpty()),frame,photo,mark=true)
}
data class Spot(val city:String,val name:String,val minutes:Int,val why:String,val slow:String,val type:ItemType=ItemType.SIGHTSEEING)
val atlas=listOf(
    Spot("苏州","网师园",70,"顺着彩霞池看建筑和倒影，先找水边的廊窗，再看小桥如何缩短两岸的距离。","45 分钟围绕池岸走一圈，选两处窗景对比。90 分钟再往住宅区看厅堂和庭院。雨后石面湿，优先走有廊的平路。"),
    Spot("苏州","拙政园",100,"把水面当作线索，在远香堂附近看水、岛和廊怎样连在一起。","45 分钟以中部水景为主，西部留待下次。90 分钟可再看西部廊桥，带长辈在平路上分段休息。"),
    Spot("苏州","苏州丝绸博物馆",90,"先从蚕、丝线到织物串起工序，再找织物纹样中重复的单元。","45 分钟聚焦织造工具和一件面料，90 分钟增加服饰纹样对比。现场演示和开放展厅请先咨询馆方。"),
    Spot("绍兴","八字桥",35,"沿河看桥脚怎样把三条街接起来，适合与仓桥直街比较两种水巷。","先在平地看桥洞和石阶，再沿河找另一侧的视角。雨天不踩湿台阶。"),
    Spot("绍兴","中国黄酒博物馆",80,"想了解酒味从哪里来，先看原料和发酵工序。","短游选酿造工具，慢游再对照不同酒器；是否有讲解、品鉴需问馆方。"),
    Spot("绍兴","仓桥直街",60,"石板路沿河展开，适合看民居与水埠的关系。","只走一段就折返，体力充足再穿支巷看临河窗格。避开正餐人流。"),
    Spot("扬州","个园",90,"把四季假山当作一条线索，比较石材颜色和叠法。","短游看竹影和两组假山；慢游再进住宅区。腿脚不便优先平路，不攀石径。"),
    Spot("扬州","何园",85,"从复道回廊看庭院怎样一层套一层。","先看水心亭和廊窗，慢游再看片石山房。行动不便先问一层通行路线。"),
    Spot("南京","南京博物院",150,"看文物怎样讲述长江下游的生活，适合半天室内走读。","赶时间只看历史馆一个时期，慢游选一件器物再找同类比较。预约以院方为准。"),
    Spot("南京","玄武湖公园",75,"从湖边观察明城墙与城市天际线，安排在傍晚更轻松。","短游只沿岸走一段，深游再过桥上洲；下雨或风大就原路折返。"),
    Spot("杭州","中国茶叶博物馆（双峰馆区）",100,"茶园与展陈可以对着看，先弄懂一片叶子怎样制成茶。","先看茶具和制茶，再逛室外茶园；雨天只留馆内。需核对具体馆区。"),
    Spot("杭州","九溪烟树",90,"沿溪看水面、树林和茶坡，适合把节奏留给步行。","短游在水边折返，慢游再延伸到茶村；雨后先确认步道开放情况。"),
    Spot("成都","成都博物馆",120,"从城市历史展看成都的街市、手艺与日常。","先找一件有生活场景的展品，时间够再看皮影。出发前核对当天展厅。"),
    Spot("成都","人民公园",60,"观察茶铺和露天休闲方式，适合作为市中心的休息站。","先在湖边短走，再挑有空位的茶铺坐坐；消费问清按人还是按壶。"),
    Spot("青岛","小鱼山公园",55,"登高看红瓦、山坡和海湾怎样相接，适合晴朗的上午。","只到第一个开阔视角也能看海；慢游再看山下街巷。腿脚不便先核对台阶。"),
    Spot("青岛","青岛邮电博物馆",45,"把老建筑与通信器物串起来看，适合栈桥附近短暂停留。","先看外立面细节，能入馆再看邮政用品；闭馆就沿街欣赏建筑。")
)
@Composable fun Guide(vm:MainViewModel,b:Book,inline:Boolean=false) {
    val s=b.stop(vm.focus) ?:return
    val d=b.day(s.dayId)
    val stops=b.on(s.dayId)
    val index=stops.indexOf(s)
    val next=stops.getOrNull(index+1)
    val city=s.city ?: d?.primaryCity?.takeIf{s.sourceVisit==null}
    val saved=b.places.any{it.name==s.title && it.city==city}
    val local=atlas.find{it.name==s.title && it.city==(s.city ?: d?.primaryCity)}
    val read by produceState<List<Exchange>>(emptyList(),s.id,s.title) {
        value=vm.db.dao().notebooks(b.trip.id).flatMap{it.decode().turns}.filter{it.target==s.id && it.focusName==s.title && it.category=="攻略" && it.answer.isNotBlank()}.sortedByDescending{it.at}
    }
    val detail=when(s.type){
        ItemType.TRANSIT->b.connectionTo(s,Instant.now())?.let{"按路上 ${s.approach} 分和提前 ${s.gate} 分、缓冲 ${s.extraMinutes ?: 0} 分倒推，最晚 ${it.leave.toLocalTime()} 出发。"} ?: "出发前确认站区、进站用时和路程。缺少其中一项就不能断言赶得上。"
        ItemType.HOTEL->"计划住 ${s.nights?.toString() ?: "待定"} 晚。向前台确认入住、退房和行李寄存时间，再安排前后两站。"
        ItemType.FOOD->"核对分店地址和最后点单时间。先问清份量和人均，等位超过下一段余量就改选附近门店。"
        ItemType.FREE_TIME,ItemType.BUFFER->"留作休息和途中机动，出发前再确认下一段交通。"
        else->"入场前先核对当日公告和最晚入场时间。入口、无障碍路线和休息点请向服务台确认。"
    }
    LazyColumn(contentPadding=PaddingValues(horizontal=19.dp,vertical=10.dp)){
        item {

            Row(verticalAlignment=Alignment.CenterVertically){

                Column(Modifier.weight(1f)){
                    Caption(listOfNotNull(s.city ?: d?.primaryCity?.takeIf{s.sourceVisit==null},types[s.type],d?.let{"第 ${it.dayIndex} 天"}).joinToString(" · "),Blue)
                    if(!inline)Head(s.title,23)
                }
                IconButton(enabled=!saved,onClick={vm.runAction{vm.repo.newPlace(s.title,null,city,address=s.address,suggestedDuration=s.durationMinutes);vm.report("已收藏")}}){
                    Icon(if(saved)Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,"加入收藏",tint=Blue)
                }
            }
            Folio(vm,b,s)
            if(s.sourceVisit==null)Row(Modifier.fillMaxWidth().background(Tint,Curve).clickable{vm.edit("stop",s.id)}.padding(15.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Caption("本次安排 · "+s.progress())
                    Head(listOfNotNull(s.startLocalTime ?: "待定",s.durationMinutes?.let{"停留 $it 分"}).joinToString("    "),18)
                }
                Icon(Icons.Rounded.Schedule,"调整时间",tint=Blue)
            }
            Gap(20)
            if(s.sourceVisit==null)Head(when(s.type){ItemType.HOTEL->"入住与行李";ItemType.TRANSIT->"出发倒推";ItemType.FOOD->"就餐安排";else->"怎么逛"},19)
            Gap(9)
            local?.let{Text(it.why+"\n"+it.slow,lineHeight=25.sp);Gap()}
            s.notes?.takeIf{it.isNotBlank()}?.let{Caption(if(s.sourceType in ParserType.entries.map{it.name} && s.sourceType!="LOCAL")"AI 规划建议" else "行程备注");Text(it,lineHeight=25.sp);Gap()}
            if(s.sourceVisit==null)Text(detail,lineHeight=24.sp,color=Sub);Gap()
            s.lastEntry?.let{Caption("最晚入场 $it")}
            s.closingTime?.let{Caption("闭馆 $it")}
            s.openingHoursRaw?.let{Caption("已记录的开放时间 · $it")}
            Caption("当日开放、预约与价格待核实",C.error)
            Gap(10)
        }
        items(read){t->Head("AI 游览建议",17,Blue);Gap();Text(t.answer,lineHeight=25.sp);Gap()}
        item {
            Menu(if(read.isEmpty())"定制深度玩法" else "继续细化玩法","短游与慢游、休息、同行适配",Icons.Rounded.AutoAwesome){
                vm.studio.open(b.trip.id,s.id,"结合同行人和下一站，给这站一份具体的微攻略。比较45分钟与90分钟的走法、错过什么、休息点和雨备，不确定的入口和开放信息写清核实途径。","攻略")
            }
            Menu("比较替代地点",icon=Icons.Rounded.SwapHoriz){vm.studio.open(b.trip.id,s.id,"如果不去这里，比较两处顺路替代，先别修改。")}
            if(next!=null){
                Line();Gap(15);Head("下一站",18)
                Menu(next.title,listOfNotNull(next.startLocalTime,b.gapTo(s,next)?.let{"间隔 $it 分"},next.approach?.let{"路上约 $it 分"} ?: "路程待核").joinToString(" · ")){vm.select(next.dayId,next.id)}
            }
            Menu("查看当天路线",icon=Icons.Rounded.Map){vm.openMap=true;vm.anchor++;vm.toDay()}
            Menu("添加笔记与照片",icon=Icons.Rounded.Edit){vm.edit("stop",s.id)}
            Menu("到达和打卡",icon=Icons.Rounded.Flag){vm.locate(s,"跟走")}
        }
    }
}
