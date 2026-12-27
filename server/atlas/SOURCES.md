# 来源、部署和复核说明

核对日期为 2026-12-27。下列链接供维护者复查。数据覆盖会受具体地区、开放时间、施工、数据版本和网络条件影响。客户端应在地图、网络路径、图片详情中保留相应署名与可访问链接。地图使用产生的法域合规义务需在目标地区发布前另行确认。

## 来源边界

| 来源和当前用途 | 许可与额度 | 缓存、删除和降级 |
|---|---|---|
| [OpenStreetMap](https://www.openstreetmap.org/copyright) 和 [Geofabrik 中国公开提取](https://download.geofabrik.de/asia/china.html)，地名、WGS84、步道、设施和定向道路 | © OpenStreetMap contributors，数据库依 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 提供。固定版本下载不需密钥。此模块仅查询本地库，无第三方道路请求配额。 | 版本化只读，支持替换整个快照。公开使用衍生数据库时提供来源和本页指向的机器可读重建步骤与变更。无路网时只标顺序或保留文字。 |
| [GeoNames 数据下载](https://www.geonames.org/export/)，地名、时区和排序中心 | © GeoNames，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。本模块复用随项目分发的城市表。在线接口需用户名，官方免费额度为每应用每天 10,000、每小时 1,000 credits，本模块未调用。 | 随公共版本更新。地理中心仅帮助消歧，严禁填成景点坐标。 |
| [Wikidata](https://www.wikidata.org/wiki/Wikidata:Data_access)，公开 ID、P625 坐标、别名和 P18 实景候选 | 结构化数据适用 [CC0](https://creativecommons.org/publicdomain/zero/1.0/)；图片另查各自授权。只发送已经匹配的 Q 编号。 | 审核后的静态公共事实随包更新。失效时保留本地目录，不把未核实的 Q 编号作为图像证明。 |
| [Wikimedia Commons](https://commons.wikimedia.org/wiki/Commons:Reusing_content_outside_Wikimedia)，实景 | 使用文件页中明确的 CC BY 或 CC BY-SA 2.0、2.5、3.0、4.0。既有图库中另有明确公有领域项。逐图显示作者、标题、许可、链接、原文件页和缩放或裁切说明。 | 只保存核验通过的 JPEG 缩略图。服务未重编码图像，修改或另行分发时继续履行该图具体许可，含相同方式共享要求。保留署名元数据 30 天后再复查；无授权或身份冲突时使用无图布局。 |
| [Wikimedia API 规则](https://foundation.wikimedia.org/wiki/Policy:Wikimedia_Foundation_API_Usage_Guidelines)、[机器人规则](https://wikitech.wikimedia.org/wiki/Robot_policy)、[限流说明](https://www.mediawiki.org/wiki/Wikimedia_APIs/Rate_limits)、[图片信息接口](https://www.mediawiki.org/wiki/API:Imageinfo) | 启用补图需要 `online=True`、缓存和 HTTPS 媒体地址。无需访问令牌。当前对可识别 User-Agent 公开档位说明为每分钟 200 次，可变。本服务使用项目联系地址，每部署共享一条串行访问通道，请求起点至少相隔 1.15 秒。Action API 请求超过 1 秒后等待至少 5 秒，尊重更长的 Retry-After。 | 仅允许指定的 Wikimedia HTTPS 主机，禁止重定向、Cookie、账号和任意外部链接。临时错误退避并独立重试图片；已筛过的公开候选在最多三小时内允许断点复查。无相符图片的负结果默认缓存六小时。 |
| [高德 Web 服务](https://lbs.amap.com/api/webservice/guide/create-project/get-key) | Android SDK Key 与服务端 Web Key 分开。此服务未配置独立 Web Key，未启用高德网络、未代开付费。若日后接入，按实际账号的配额与可用授权核查。 | 不持久化高德坐标、瓦片或查询内容。保留来源坐标系，避免重复转换。 |
| [Nominatim 公共服务规则](https://operations.osmfoundation.org/policies/nominatim/)、[FOSSGIS 路由演示说明](https://routing.openstreetmap.de/about.html) | 公共接口各有严格访问、用途和流量要求。公共 Nominatim 对自动化、通用 LLM 地理编码、批量查询有限制。演示接口有请求和使用限制，服务可记录请求。 | 未接入公共演示服务器，未把用户地址、旅行需求、坐标或模型提示发给它们。仅在本地公开快照上检索和计算。 |
| 景区、博物馆、运输运营方和地方文旅部门 | `guides.py` 中列明直接链接与核对日期。只提供入口、必要事实和范围，不复制网页正文、未授权图片或自行售票。未实现运营方账号登录或无授权抓取。 | 外部检索由独立旅行服务负责。仅核对精确到访日期、所属运营方和主题。没有当天证据时维持待核实状态。 |

数据与编译工具可从 [公开版本](https://github.com/zephyr0118/travel-list/tree/2d97b641d35197b822206fe3afb140ac1483d66d) 和 [服务端重建脚本](https://github.com/zephyr0118/travel-list/tree/main/server/atlas) 获取。公共地理数据衍生部分继续依 ODbL 1.0 提供。GeoNames、Wikidata 及每张照片有独立来源和许可。原始 Geofabrik 快照时间为 2026-12-25 21:21:35 UTC。区域脚本为 `tools/national_atlas.py`、`poi_national.py`、`poi_access.py`、`poi_services.py`、`poi_ranges.py`、`poi_extra.py`、`walk_atlas.py`、`national_walks.py` 和 `island_walk.py`。本目录的编译脚本生成公共地点、行政区和步行图索引，增加公开别名、照片署名匹配、开放字段白名单和定向道路筛选。见 [编译与部署](README.md)。

## 逐项代码审计

| Android 实现与原依赖 | 服务器对应实现 | 主要失效模式和处理 |
|---|---|---|
| `MapProvider.kt` 的地理编码依赖平台、密钥或系统提供者，多个结果直接取唯一值会把歧义、空结果和权限问题混在一起 | `places.lookup` 先识别城市、区县、站别、分店、门点，再比较稳定 ID、同名实体、别名和前后两站 | 显式区县冲突、分馆或航站楼冲突不会自动落点。同名多个分店保留候选。索引离线、查无结果、区域冲突和相似名称分别有错误码。 |
| `OpenAtlas.kt` 的自动地图和手动查询使用 Android 上下文、授权与网络 | `Atlas.place`、`Atlas.route` 与 `Atlas.matrix` 查询独立只读目录 | WGS84 明确标记。未声明坐标系和 GCJ-02 输入不会被当作 WGS84。仅使用计划中的公开地点，不读取设备实时位置。 |
| `RoadNetwork.kt` 校验路段端点偏移、方向和几何，缓存来自设备存储 | `walk.Graph` 和 `roads.RoadGraph` 以 OSM 节点编号连通，投影到边并沿方向搜路，按需读相邻网格 | 道路方向、台阶和坡度可用时保留。受限制转向保守断开，存在绕行和漏路。偏移过大、断路、离谱绕行、超时均不报告已测路长。班次和路况需额外核对。 |
| `StreetIndex.kt` 读取 Android 的 SI61/SW61/SK61 文件 | `streets.py` 校验同名街道的公开编号、行政区、几何和连续分量，选择靠近邻站的真实道路节点 | 同名街分属多个区域或道路中断时保留候选。明确接驳假设，不把逛街停留计成交通。 |
| `WalkTiles.kt` 读取 WA61，站内设施按父区域和真实步行边组织 | `walk.py` 解码，`inside.py` 按可用分钟数、出入口方向和园内看点串联，设施另列 | 同坐标天桥不会被合并。没有父级证据的附近设施不冒充园内。全程未连通时不填总路长或总时间。 |
| `TravelTools.kt` 的工具分发、城市和个人数据约束 | 独立服务在受限工具层调用 `Atlas`。模块只接受公开实体验证后产生的 QID 来请求外部媒体 | 任务层处理身份、暂停、幂等和恢复。严禁把接口绑定为可访问任意 URL 的代理。离线地理查询结果可以单独落盘。 |
| `PlaceMatch.kt` 的名称、分馆、车站和候选判断 | `common.key` 与 `places.py` 折叠常用繁简体、统一编号、保留方向与站别，入口关系与主体独立 | 同名门店和相互冲突的地标不自动合并。曾有旧别名把漳州站引向漳州北站，已加入方向校验和独立的 [漳州站 Q8070491](https://www.wikidata.org/wiki/Q8070491) 记录。 |
| `PhotoSources.kt`、`PublicCovers.kt` 和 `MediaProof.kt` 的本机相册、授权与质量检查 | `build.compile_photos`、`media.py`、`commons.py` 读取许可、哈希、精确主体和阻断清单，并可补查官方图片 API | 不把母景区图替给分店、入口或子点。校验 HTTPS、限长、MIME、JPEG 解码、长宽比、清晰度及来源。遇权限冲突、退避、坏图或修图限制时保留其他资料。 |
| `PublicResearch.kt` 的设备端日期与资料新鲜度判断 | `survey.py` 保留可解析的常规字段，`freshness.py` 按当地时区、到访日期、精确主机和可信查证时间判定主题 | 节假日、临时闭馆、班次与实时余票不从常规时间外推。两天内和班次等敏感主题要求带实际秒级查证时间，超过两小时重新核对。 |

## 已人工复查的关键来源

[故宫博物院导览](https://www.dpm.org.cn/Visit.html) 说明午门入、神武门或东华门出的方向，[故宫订票页](https://ticket.dpm.org.cn/) 提供预约入口。鼓浪屿先核对 [厦门轮渡公司](https://m.xmferry.com/wx/hbjgd/index.htm) 的游客航线，步行示例从三丘田码头往返。泉州开元寺的同名歧义通过 [泉州市政府的寺院说明](https://quanzhou.gov.cn/lyb/lytj/rmjdtj/202202/t20220224_2699974.htm) 和 [泉州开元寺 Q1721819](https://www.wikidata.org/wiki/Q1721819) 复核。站点方向和跨城检查另见 [泉州市交通信息](https://www.quanzhou.gov.cn/zfb/xxgk/zfxxgkzl/qzdt/qzyw/202309/t20230927_2943611.htm)、[泉州南站](https://www.wikidata.org/wiki/Q122927393)、[首都机场三号航站楼](https://www.wikidata.org/wiki/Q55753751) 与 [杭州西湖](https://www.wikidata.org/wiki/Q502371)。

[大阪城天守阁的年末公告](https://www.osakacastle.net/news/detail.html?id=338) 只覆盖两馆和明确的日期区间，不得套用到整座公园或每周例休。[苏州博物馆预约](https://www.szmuseum.com/Account/VenuesReservation)、[上海博物馆参观公告](https://reservation.shanghaimuseum.net/)、[成都大熊猫繁育研究基地游客须知](https://www.panda.org.cn/yd/service/notice/) 与 [清水寺拝観时间](https://www.kiyomizudera.or.jp/news/open-hour.php) 供对应场馆核验。

## 街口、机场、码头和步道

* [厦门轮渡邮轮中心厦鼓码头](https://xmferry.com/mtjjt/ylzhxmt/mtjj/index.htm) 与 [地铁站更名](https://dzb.sunnews.cn/page/2024-10/29/A02/hxcb20241029A02.pdf) 说明不同交通设施的名称。厦门鼓新路与三明路交叉口采用 [公开位置说明](https://xm.bendibao.com/tour/2023429/84859.shtm) 和 [鼓浪屿遗产资料](https://whc.unesco.org/en/documents/158206) 配合公开道路核对。街口用于外观步行接驳，不标作医院入口。[泉州西街游客服务中心](https://www.qzwb.com/spec/content/2021-03/04/content_7078854.htm) 有门牌依据但仍缺少可靠入口。泉州 [钟楼](https://www.quanzhou.gov.cn/lyb/lytj/lyrxtj/201810/t20181031_785570.htm)、[承天寺](https://www.quanzhou.gov.cn/lyb/lysy/zjsm/200808/t20080811_3512.htm) 与同名公交站分开。
* [正定隆兴寺](https://wglj.sjz.gov.cn/columns/fe0104ee-ad62-4770-b099-5afbc2481b52/202005/19/a53a04ab-4751-4b63-830b-005b05679b24.html) 和 [王家烧麦](https://www.sjz.gov.cn/columns/3e5658bc-2f1f-47e3-95ac-3674e0c6ee74/202312/01/1e6f22b7-05a3-4b0b-8524-ffc9f7976108.html) 以可核验的附近临街段辅助步行。具体站点见 [waypoints.py](waypoints.py)。柳辛庄的地铁与普通铁路站相隔约 1.46 公里，不凭站名互换。
* [三亚机场交通调整公告](https://gaj.sanya.gov.cn/gajsite/tpxw/202612/35ec8319fbd24fd8a18fb9885ffbe3b8.shtml) 与 [三亚市政府出行说明](https://english.sanya.gov.cn/syen/transportation/202612/982e8227e7124a019c57607e9984be64.shtml) 提醒核对航站楼。仅依据 [西侧 T1 附近](https://www.openstreetmap.org/node/12246404902) 和 [T3 附近](https://www.openstreetmap.org/node/13987586393) 标明出租车候车的两个点估算离开机场的车程。不得外推到送机、网约车、特定航班或实时交通。
* [肖旗港游客接待中心](https://hbj.sanya.gov.cn/sthjsite/tzgg/202007/f05497d7088343c19f86d3c7ad75e76b.shtml)、[西岛航线](https://lwj.sanya.gov.cn/wljsite/gqdt/202610/c99803930b3b4f3a8e98a8af6f6bdf43.shtml)、[游客与村落](https://tydj.sanya.gov.cn/tydjsite/djgz/202512/073605f09bc94c489bf40ce590284da0.shtml) 配合 [渡轮路径](https://www.openstreetmap.org/way/596628069) 和 [岛侧栈桥](https://www.openstreetmap.org/way/492872817) 确定两端。岛上码头存在 [分时、分流运营先例](https://news.hainan.net/zixun/2026/02/10/4801939.shtml)。该报道仅用于提示核对，不证明某日班次。通用“西岛游客码头”不给自动坐标。冬季码头步道另接牛王岭，不含 [渔村导览](https://zhuanti.mct.gov.cn/csxz2022/hainan/detail/1527.html) 与航渡。
* [三亚市政府步行建议](https://english.sanya.gov.cn/syen/routes/202308/0d88df641cbb439d9ba7e06f2b2013d9.shtml)、[旅游部门绿道介绍](https://www.visitsanya.com/zh/26999.html?language=chinese_traditional) 和 [三亚湾绿道](https://www.openstreetmap.org/way/302424120) 共同支持海侧短段。按 [OSM 分方式通行约定](https://wiki.openstreetmap.org/wiki/Key:access)，在这条共享道上，特定步行许可优先于一般限制。全局路网仍保守排除一般禁止通行的边。仅 [corridor.py](corridor.py) 复核单条道路的全部标签、连续 50 个节点的序号与坐标摘要、节点附加限制和关系限制。任一变化即拒绝自动复用。该路线始终不穿过酒店与海滩之间的主路。
* [香港旅游发展局的福荣街](https://www.discoverhongkong.com/tc/place-to-go/travel.guide-fuk-wing-street.html)、[汝州街](https://www.discoverhongkong.com/tc/place-to-go/travel.guide-yu-chau-street.html) 与 [大澳宝珠潭桥启用公告](https://www.info.gov.hk/gia/general/202605/03/P2026050300302.htm) 用于复核街区和桥名，不用于推断店铺或桥面现时可用。[澳门恋爱巷](https://www.macaotourism.gov.mo/zh-hans/sightseeing/other-attractions/travessa-da-paixao) 采用实际步行巷段，[龙环葡韵](https://www.macaotourism.gov.mo/zh-hans/step-out-macao/taipa/taipa-houses) 区分博物馆与临时花展场地。
* [关西机场概况](https://www.kansai-airports.co.jp/business/airports-kix/) 和 [OSM 关系 9436735](https://www.openstreetmap.org/relation/9436735) 同时以 KIX、RJBB 识别机场。范围跨多个自治体。车站、T1、T2 国内线及国际线各自保留独立标识。[兴福寺维修公告](https://www.kohfukuji.com/news/2065/) 只适用于公告明确的设施。[四姑娘山防火公告](https://www.sgns.cn/info/notice/6891-2026-11-16-03-40-33) 与 [冬季入园时间](https://www.sgns.cn/info/notice/6897-2026-11-20-06-02-16) 各自保留适用日期和范围。

### 8.5 步行接驳核验

* 顺德[华盖路步行段](https://www.openstreetmap.org/way/520336814)取华盖路二巷路口的道路节点，范围不延伸至相邻生活街道。街区名称另见[顺德图书馆](https://www.sdlib.com.cn/home/article/detail/id/144416.html)。仅供步行，不对应具体门店。
* [成都双流 T2](https://www.openstreetmap.org/way/854222293)与[天府 T2](https://www.openstreetmap.org/relation/18562218)按机场、区县和楼号区分。成都[人民公园北大门](https://www.openstreetmap.org/node/1192818263)的临街侧参考[地图中的正门名称](https://ditu.amap.com/place/B001C7YKYG)，只能计算街侧步行。出入方向和临时管制需要现场确认。
* [青城山前山区域](https://www.openstreetmap.org/way/410202467)、[游客中心](https://www.openstreetmap.org/way/1171914288)和[后山](https://www.openstreetmap.org/way/471760326)分别定位。按[景区运营资料](https://static.cninfo.com.cn/finalpage/2023-03-21/1216467287.PDF#page=101)区分外部道路与景区内接驳，门票、观光车和开放时间需临行核实。
* [台东区步道介绍](https://t-navi.city.taito.lg.jp/spot/1050)与[東京ミズマチ交通指引](https://www.tokyo-mizumachi.jp/access/)配合 [OSM 步道](https://www.openstreetmap.org/way/852229507)及两岸连接段确定行人接驳点。沿桥游览时间由停留安排承担。京都站寄存仅定位站楼，柜台位置以[佐川急便说明](https://www.sagawa-exp.co.jp/hands-freetravel/servicecenter/kyoto_station.html)和现场为准。

### 8.5 实景核验

新增图像均经 Commons API 复核署名、许可、原始摘要和缩略图像素。`curated.py` 限定地点与原图，图库单独部署。东京[隅田川步道与晴空塔](https://commons.wikimedia.org/wiki/File:すみだリバーウォークと東京スカイツリー20240407-IMG_0575.jpg)展示步道景观。[上清宫](https://commons.wikimedia.org/wiki/File:青城山上清宫-山门_01.jpg)用于青城山景区，不能用作景区入口、接驳或导航依据。天津[古文化街南段](https://www.openstreetmap.org/way/299981954)和[相接的步行段](https://www.openstreetmap.org/way/1252064980)共享节点 3040919381，只共享整条街的实景来源，各自的坐标和路线保持独立。焦点与特定原图绑定。应用保留原始来源、作者、许可链接和裁切说明。

## 撤回和维护

停用媒体查证可关闭 `online`。如有来源失效、许可变更或撤回请求，应停止发布对应内容，检查原文件页和版本，以内容哈希隔离公开媒体并清理相应缓存记录，补充阻断清单后再启用。清理缓存不会删除用户私有旅行内容。维护时不要将用户任务、个人收藏或登录资料放入公共数据目录。

2026-12-28 补充核对了两组城市限定的异名。南京市地方志工作办公室的[老门西园林介绍](https://dfz.nanjing.gov.cn/gzdt/202412/t20241211_5030483.html)将愚园与胡家花园对应到同一园区。[OSM w91997119](https://www.openstreetmap.org/way/91997119) 仅用于范围定位，单独输入“胡家花园”仍需区分同名建筑。[伏见稻荷大社的参道介绍](https://inari.jp/trip/map02/)确认了“裏参道”与“神幸道”的名称关系。沿用关西快照的 [w105449676](https://www.openstreetmap.org/way/105449676)、[w297888106](https://www.openstreetmap.org/way/297888106) 和 [w1057050892](https://www.openstreetmap.org/way/1057050892) 步行路段，在中段节点 [n2656062972](https://www.openstreetmap.org/node/2656062972) 核算步行接驳。商店、门牌和神社入口需要各自的定位证据。© OpenStreetMap contributors, ODbL 1.0。

南京愚园的园内风景采用 [Allervous 拍摄的泛舟画面](https://commons.wikimedia.org/wiki/File:漢服を着る大学生たちは小舟に乗る.jpg)，[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)，媒体编号 M107621156。已检查主体在窄卡片和宽幅裁切中的位置。该图只作园内风光参考，游船运营情况和实际入口请另行核对。
