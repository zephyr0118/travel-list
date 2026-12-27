package com.example.tripexecutor.domain

import com.example.tripexecutor.data.*
import java.time.LocalTime

data class VisitSource(val name:String,val link:String,val why:String,val first:String,val main:String,val extra:String,val leave:String) {
    fun steps(start:String?,minutes:Int):List<Beat>{
        val time=start?.let{runCatching{LocalTime.parse(it)}.getOrNull()} ?: return emptyList()
        if(minutes !in 12..240)return emptyList()
        val out=minutes-(minutes/6).coerceIn(4,12)
        val order=buildList {
            add(0 to first)
            add((minutes/8).coerceIn(2,10) to main)
            if(minutes>=55)add(out*3/5 to extra)
            add(out to leave)
        }
        return order.mapIndexed{i,(offset,action)->Beat("guide.$i",time.plusMinutes(offset.toLong()).toString(),action,"沿途建议 · $name")}
    }
}
private val mainHall=VisitSource("苏州博物馆 · 基本陈列","https://www.szmuseum.com/Exhibition/Index",
    "想看苏州历史与园林审美如何相遇，先看出土器物，再看建筑怎样框住庭院。",
    "在大厅取导览图，核对吴地遗珍和吴塔国宝是否开放，记下寄存处。",
    "按标识到吴地遗珍，选一组出土器物，从用途和制作痕迹读苏州早期生活。",
    "转往吴塔国宝，比对塔藏器物的材质与纹饰。累了可改在庭院旁坐看水面。",
    "顺出口指引取包。拍庭院倒影时避开通道，来不及就略过书画展。")
private val westHall=VisitSource("苏州博物馆西馆 · 基本陈列","https://dx.szmuseum.com/views/NewsDetails.aspx?guid=7543ca69-e4db-47b6-a418-f3a1b4776b08",
    "沿城市、历史和人物三条线了解苏州，短游可以只走一层。",
    "先看一层通史陈列馆的导览，确认「纯粹江南」开放区和最近的休息处。",
    "走进「纯粹江南」，顺年代从三山岛史前遗存看到城市形成，挑一组生活器具比较。",
    "按馆内标识转苏作工艺陈列，看材料怎样影响工艺。带长辈可留在一层休息。",
    "沿通史馆出口往服务台方向，取回物品，跳过二层国际合作展。")
private val seaHall=VisitSource("中国（海南）南海博物馆 · 展览报道","https://www.nanhaimuseum.org/n1/2025/1106/c418250-40598163.html",
    "把沉船当作一份货运清单，从船板和瓷器理解海上贸易。",
    "先向服务台核对航海及沉船展区，特展可能已撤展。",
    "在开放的海贸展区找航线与瓷器，对照产地和可能的目的港，留意器物如何装载。",
    "若华光礁Ⅰ号相关展览仍开放，按导览看船板与货物的位置关系，否则在原展区休息。",
    "放弃其他专题，按指示返回寄存处，确认司机接人位置。")

private val sourceNames by lazy {
    buildMap {
        putAll(walks)
        listOf("苏州博物馆","苏州博物馆本馆","苏州博物馆（本馆）").forEach{put("苏州|"+it,mainHall)}
        listOf("苏州博物馆西馆","苏州博物馆（西馆）").forEach{put("苏州|"+it,westHall)}
        listOf("中国（海南）南海博物馆","中国海南南海博物馆","南海博物馆").forEach{put("琼海|"+it,seaHall)}
        for((alt,key) in mapOf("太原|晋祠" to "太原|晋祠博物馆","太原|山西考古博物馆" to "太原|文庙",
            "泉州|开元寺古船陈列馆" to "泉州|开元寺古船馆"))walks[key]?.let{put(alt,it)}
    }
}
internal fun curatedPlaces(town:String):List<Pair<String,VisitSource>> =
    sourceNames.filterKeys{it.startsWith("$town|")}.map{it.key.substringAfter('|') to it.value}.distinctBy{it.second}

fun ItemEntity.visitSource(hint:String?):VisitSource? {
    val town=(city?.ifBlank{null} ?: hint)?.trim()?.removeSuffix("市")
    val names=listOfNotNull(title.trim(),visit()?.dest?.trim()?.takeIf{it.isNotEmpty()}).distinct()
    if(!town.isNullOrBlank()) for(name in names){
        sourceNames["$town|$name"]?.let{return it}
        sourceNames[town+"|"+name.removePrefix(town)]?.let{return it}
    }
    // Require the full city-qualified title when a city was not supplied.
    return if(town.isNullOrBlank())sourceNames.entries.firstOrNull{(key,_)->
        val cityName=key.substringBefore("|")
        val place=key.substringAfter("|")
        val full=if(place.startsWith(cityName))place else cityName+place
        full==title
    }?.value else null
}

private const val maritime="https://www.quanzhou.gov.cn/lyb/lysy/bwgq/201510/t20151025_176955.htm"
private val walks=mapOf(
    "海口|海南省博物馆" to VisitSource("海南省博物馆 · 基本陈列","https://www.hainanmuseum.org/hnbwgcms/node/190",
        "先把海南放回海上交通的背景，再选一条岛内历史线索。",
        "在馆内导览上找南溟泛舸和方外封疆，确认今日开放范围与寄存位置。",
        "优先看南溟泛舸，试着用一件展品讲清楚海上往来给海南带来的变化。",
        "按现场指示转到方外封疆，选一个时期对照岛内生活。时间紧只留前一展。",
        "在公共休息区核算下一站交通，取包离馆，不临时追加排队展览。"),
    "文昌|孔庙" to VisitSource("文昌学宫 · 中国侨网","https://www.chinaqw.com/gqqj/2016/10-19/108351.shtml",
        "把祭祀建筑与书院放在一起看，读懂侨乡的教育传统。",
        "对照现场导览寻找棂星门，若古井旁开放，留意井与门的位置关系。",
        "沿允许通行的路线到大成殿前，从拜台侧面看台基和殿檐的层次。",
        "若开放，选尊经阁或蔚文书院一处，比较院落用途。时间紧省略支线。",
        "沿出口标识回街面，在阴凉处确认下一站方向，不为补拍折返。"),
    "琼海|蔡家宅" to VisitSource("留客村 · 海南省农业农村厅","https://agri.hainan.gov.cn/hnsnyt/ywdt/zwdt/202603/t20260324_4048370.html",
        "从万泉河下游的渡口文化理解侨乡宅院。",
        "抵达留客村后先确认回程接车位置和宅院可参观的边界。",
        "从开放区域观察主要立面的门窗与装饰，留意修复说明，辨认新旧材料。",
        "依导览寻找关于水陆交通和侨乡的介绍，若池塘旁可通行可拍倒影。",
        "按原路回接车处，时间紧舍村内延伸步行，避免影响下一段交通。"),
    "万宁|兴隆热带植物园" to VisitSource("兴隆热带植物园 · 中国热科院","https://www.catas.cn/contents/3247/233705.html",
        "围绕咖啡、可可和香料认识热带作物，少走无目的的回头路。",
        "拿园区导览，确认当日可看的作物与回出口的短线，先补水。",
        "按标牌选咖啡或可可观察叶形和生长环境，若无果实可对照科普图。",
        "沿开放步道看一种香料植物，比较日常食用部位，不采摘。炎热时避晒休息。",
        "提前回接车处，先查到万宁站的路程和取包时间，必要时省略购物。"),
    "太原|文庙" to VisitSource("太原文庙与山西考古博物馆 · 山西大学","https://archaeology.sxu.edu.cn/dtxg/txhd/7db1bee8df2440ef8e606eef9100f729.htm",
        "山西考古博物馆利用文庙空间展陈，适合同一趟完成。",
        "先查入馆和最晚进场时间，对照现场导览区分院落与展厅。",
        "按开放动线从棂星门方向看大成门、大成殿的中轴关系，取一张正面构图。",
        "选一个开放的考古展厅，对照出土地点和年代看一组器物，累了省后院。",
        "沿指示出馆，若行程另排文庙或考古馆，核对是否还需二次前往。"),
    "太原|北齐壁画博物馆" to VisitSource("徐显秀墓与壁画 · 山西省卫健委","https://wjw.shanxi.gov.cn/xwzx/szyw/202409/t20240925_9660430.shtml",
        "从仪仗、人物和马匹读懂北齐墓葬壁画。",
        "先查徐显秀墓相关展示与数字体验是否开放，按现场规则决定能否拍摄。",
        "看壁画全貌，沿人物视线追踪仪仗方向，再选一组马匹比较姿态。",
        "若数字体验可用，比较原有空间和画面的位置，排队久就只看图解。",
        "出馆前确认回程交通，预留取包与进站时间，避免临时追加体验。"),
    "泉州|开元寺古船馆" to VisitSource("后渚港宋船 · 泉州市政府",maritime,
        "开元寺内古船陈列馆与东湖公园东侧海交馆分址。",
        "按开元寺内导览核对古船馆开放状态，若停展可转双塔。",
        "先读后渚港出土说明，再从允许的角度看宋代海船整体轮廓。",
        "找一件伴随出土物，结合说明牌推想船上生活或海贸用途。",
        "回到寺内主路，去海交馆新馆须另留市内转场时间。"),
    "泉州|海外交通史博物馆" to VisitSource("泉州海交馆 · 泉州市政府",maritime,
        "用船模与不同宗教的石刻理解泉州作为港口的生活。",
        "核对东湖公园东侧新馆入口，查海外交通史与宗教石刻展陈是否开放。",
        "先看海外交通史的港口线索，选一件船模对照海上航行需求。",
        "转宗教石刻展陈，比较两个不同来源的图案，已看过就改为休息。",
        "取包离馆，若要看开元寺古船馆，单独核算前往古城的时间。"),
    "福州|三坊七巷" to VisitSource("三坊七巷 · 福建省住建厅","https://zjt.fujian.gov.cn/xxgk/gzdt/bmdt/202602/t20260206_7090592.htm",
        "在南后街两侧看看坊、巷和宅院的关系，适合喜欢民居和街拍的独行者。",
        "先找到南后街，在街区图上选一东一西两条开放小巷，记下回到主街的路口。",
        "从主街走进一条巷子，看白墙、屋脊与门楼如何分开街道和宅院，在巷口拍纵深。",
        "过南后街到另一侧，选一处开放故居看院落组织，不逐馆排队。",
        "回到南后街向下一站一侧出街，时间紧就放弃第二条巷子。"),
    "太原|晋祠博物馆" to VisitSource("晋祠 · 山西省政府网站","https://wjw.shanxi.gov.cn/xwzx/szyw/202603/t20260302_10069867.shtml",
        "看宋代建筑、桥梁和彩塑，重点放在同一组建筑之间的空间关系。",
        "查现场导览，先确定献殿、鱼沼飞梁、圣母殿的位置和开放动线。",
        "从献殿附近观察梁架，在允许停留处侧看鱼沼飞梁，再看圣母殿檐下木构。",
        "若能看到宋代彩塑，比较侍女神态和衣褶。顺路看周柏，避免折返。",
        "从最近的开放出口回到接驳处，时间紧先舍碑刻和外围支线。"),
    "太原|山西博物院" to VisitSource("晋魂 · 基本陈列资料","https://art.idai.ly/m/ime/4dung0f",
        "从晋国青铜器到多民族文化交流，适合把太原古建放回山西历史里理解。",
        "寄存后按现场导览找晋魂历史篇，先确认晋国霸业和民族熔炉的开放情况。",
        "优先看晋国霸业，选一组青铜器，对照器型、铭文说明与墓葬关系。",
        "转民族熔炉，比较不同装束和器用。体力有余再看佛风遗韵。",
        "留出下楼取包时间，短游舍弃临展，出馆前确认汾河一侧的接驳。"),
    "扬州|瘦西湖" to VisitSource("瘦西湖 · 背景资料","https://eco.gov.cn/news_info/40287.html",
        "从水面看扬州园林怎样借桥和塔改变视线。",
        "查导览图到五亭桥的步行距离，长辈同行选最近开放入口。",
        "在岸边找五亭桥倒影，沿湖换个角度，把白塔纳入同一幅画。",
        "体力允许再往二十四桥方向走，途中找阴凉处坐一会。",
        "就近离园，短游只留五亭桥一带，不绕湖。"),
    "扬州|个园" to VisitSource("个园 · 背景资料","https://www.csair.com/h5/cn/guonei/yangzhou/1be50t7trqsi6.shtml",
        "把竹林、花园和住宅看成一条由自然到日常的线。",
        "在导览图上分清北部竹区和南部住宅，按所在门调整顺序。",
        "在中部花园找可框住竹影的窗洞，比较石景和竹子的疏密。",
        "有余力走北部竹区，选两种竹子比竹节和叶形。",
        "向下一站一侧的开放出口走，赶时间略过住宅深处。"),
    "扬州|何园" to VisitSource("何园 · 背景资料","https://www.csair.com/h5/cn/guonei/yangzhou/1be50t7trqsi6.shtml",
        "从复道回廊观察同一庭院的不同高度。",
        "先在导览上找复道回廊与片石山房，确认楼梯是否适合同行人。",
        "沿廊走一小段，透过漏窗看庭院，腿脚不便就留在地面。",
        "转到片石山房看石与水的空间关系，在平路歇脚。",
        "沿开放通道出园，短游舍弃楼上视角。"),
    "扬州|大明寺" to VisitSource("大明寺 · 背景资料","https://www.csair.com/h5/cn/guonei/yangzhou/1be50t7trqsi6.shtml",
        "从鉴真纪念堂与栖灵塔读懂寺院的不同层次。",
        "在入口核对纪念堂开放情况，确认参观礼仪。",
        "优先看鉴真纪念堂的建筑和说明牌，记一条与东渡有关的线索。",
        "走到可远观栖灵塔的位置，体力有限不登塔。",
        "绕开礼佛人流，沿指示回到约定接车点。"),
    "泉州|开元寺" to VisitSource("开元寺 · 背景资料","https://www.quanzhou.gov.cn/zfb/xxgk/ztxxgk/ggwhty/whssml/202305/t20230516_2880608.htm",
        "以寺院中轴为参照，对照东西双塔。",
        "从临西街一侧确认入口与出口，留意殿内拍摄限制。",
        "沿中路观察殿堂和庭院比例，再到能看清一座石塔的开阔处。",
        "绕到另一侧看第二座塔，比较塔身细部，树荫下休息。",
        "按现场指示回西街，短游不绕第二座塔。"),
    "泉州|洛阳桥" to VisitSource("洛阳桥 · 背景资料","https://www.quanzhou.gov.cn/lyb/lytj/rmjdtj/202202/t20220224_2699966.htm",
        "对照古渡口与石桥，理解海上贸易带来的通行需求。",
        "记住到达的是哪一端，先确认当天能否上桥。",
        "从岸上看桥墩，再沿开放桥面走一段，拍桥的纵深。",
        "按导览找万安桥碑刻，读蔡襄如何记录工期和用料。",
        "原岸接车时务必提前折返，时间短不走全桥。"),
    "绍兴|鲁迅故里" to VisitSource("鲁迅故里 · 背景资料","https://www.zjsjw.gov.cn/ljdt/sxp/202610/t20261027_7785588.shtml",
        "把课文里的求学与游戏放回真实尺度。",
        "先在街区导览上核对故居和三味书屋的入口与排队情况。",
        "沿故居开放路线到百草园，找一处和自己读课文时想象不同的细节。",
        "按街区路牌去三味书屋，观察书桌和课堂布局。排队长可改到纪念馆休息。",
        "从街区回集合点，短游只保留故居一线。"),
    "绍兴|沈园" to VisitSource("沈园 · 背景资料","https://sjfw.mct.gov.cn/site/dataservice/culdetails?curId=10&id=34887",
        "围绕水池看传统园林怎样安排台榭与倒影。",
        "看园区导览，确认池边步道是否湿滑。",
        "顺水边走一段，分别从近岸和台边看水面与建筑的比例。",
        "换到对岸找倒影，选能坐下的地方稍歇。",
        "时间紧就原路回，不勉强绕完整个园子。"),
    "厦门|菽庄花园" to VisitSource("菽庄花园 · 背景资料","https://www.xiamenairport.com.cn/lkzn/xmlyzn-jdtj.aspx",
        "一边看临海的花园，一边看钢琴收藏。",
        "确认钢琴博物馆开放和排队情况，雨天把室内排在前面。",
        "沿开放园路找临海视角，回望日光岩方向，观察园景怎样接到海面。",
        "进钢琴博物馆挑两架琴，比较琴体外形和装饰，遵守拍摄提示。",
        "为回码头单独留时间，短游在园林和馆内二选一。"),
    "厦门|鼓浪屿" to VisitSource("鼓浪屿 · 背景资料","https://www.xiamenairport.com.cn/lkzn/xmlyzn-jdtj.aspx",
        "用老建筑与海岸线串起一次慢走。",
        "先记清返程码头，核算走回去的时间，体力有限不排登高。",
        "从抵达码头沿可通行的海边路走，选两处建筑比较窗廊和立面。",
        "若在岛东南侧，可按路标去毓园了解林巧稚，途中树荫下休息。",
        "沿路标返回船票指定码头，时间不足取消跨岛绕行。")
)

data class EntryReference(val url:String,val last:String,val instructions:String){
    val summary get()="通常 09:00–17:00，$last 停止入馆。周一通常闭馆，法定节假日和临时调整另查。$instructions"
    val checked get()="北京时间 · 2026-12-26 核对常规须知，未查到访日临时公告"
}

fun VisitSource.entryReference():EntryReference?=when(this){
    mainHall,westHall->EntryReference("https://www.szmuseum.com/Account/VenuesReservation","16:00",
        "核对预约的馆区、时段与有效证件。")
    seaHall->EntryReference("https://www.nanhaimuseum.org/n1/2025/0328/c411895-40449002.html","16:30",
        "2025 年 3 月须知列明证件核验方式，出发前复查当日公告。")
    else->null
}
