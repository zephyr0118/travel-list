# 沿途 Android 离线使用与数据维护

## 构建

使用 JDK 17 和 Android SDK 35。应用模块使用 Room 10 号数据库结构。仓库随附 1–10 版数据库结构和逐版迁移代码。新版记录建议乘车窗口、站点资料与来源等信息。升级保留原包名与生产签名。将本地 SDK、Gradle 用户目录和临时目录设到空间足够的数据盘，按本机环境设置 ANDROID_HOME 和 GRADLE_USER_HOME。运行 `gradlew.bat assembleDebug testDebugUnitTest assembleDebugAndroidTest` 构建调试版。正式包运行 `gradlew.bat assembleRelease bundleRelease`，使用本人原签名目录和 tools/Sign-Release.ps1 单独签名。源码不包含密钥、用户原件、私人照片、测试输入或生产密钥库。

## 9.0 旅行离线包

在清单里打开旅行离线包，可选一天或整趟。离线包引用本机行程、已保存的游览步骤、核对资料和可复用的公开图片。时间、费用和打卡继续由本机记录管理。更新日程后再打开时，以最新本机记录为准。暂停图片下载不会移除已保存的票务和文字。移除某一天的离线保留标记也不会删除行程。

出发前先检查当天是否有图片或路线未能取回。断网时，下一站和返程优先展示已保存的方向、时长、进站预留、核对时间及未确定项。仅有临街点时，进出门和内部步行另计。原来查过的班次如果已过期，或改动了出发时段、车站、入口和前序地点，不能沿用旧倒计时。导入的旧路线只供参考。在线底图、外部导航、实时路况、临时公告和余票仍取决于相应服务。

本机行前待办可以手动核对。已订、已付和有预约限制的地点都受到改程保护，提示确认、办理条件和否定语句不能证明已办理。改期后需按新时段重新确认。服务器行前复核只用于已授权的云计划，在关机时保存新结果，手机重新联网后才能同步。手动设置的行程提醒与系统倒推的最晚出发时间含义不同。

## 数据与导入

在计划页选「新建」和「导入文件」，通过系统选择器提供 UTF-8 HTML。导入只解析静态标记和受支持的数组，不执行页面脚本，不取远程资源。支持结构化分日档案和普通标题、段落、时间的提取。确认前可以取消。再次选择同一文件将打开已保存的副本。日期分组与前夜偏移分别存储。完整备份请选择 ZIP，单趟 JSON 只包含记录和引用。私人附件由应用目录持久保存。导出备份时请保护文件。

## 离线地图与图片

- 内置的实景封面来自 Wikimedia Commons。作者、文件页、原图与缩略图摘要、拍摄年份和逐项许可见 [CREDITS.tsv](app/src/main/assets/covers61/CREDITS.tsv)。原始缩略图未经修改，界面可能缩放或裁切。目录图不代替经核实的入口或用户落点。地点、轮廓、别名和授权核查方法见 [公开地点数据](tools/POI_DATA.md)。

- 地图数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，海南提取由 [Geofabrik](https://download.geofabrik.de/asia/china/hainan.html) 提供。assets/hainan.bin 和 provider/IslandNames.kt 中的海南数据采用 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 并随源码以可读取形式提供。二进制顺序存放线段，每段 1 字节类型（0 海岸、1 铁路、2 主要道路）、大端 32 位点数，随后为大端单精度归一化 Web Mercator 坐标 x、y。广州白云站采用 Wikidata Q112862260 的 CC0 数据。地图显示代表点，不能据此认定某个具体入口。虚线表达站序，实线表示已查询且仍有效的道路路径。
- Wikimedia Commons 公开照片保持下载缩略图字节，界面按显示框裁切。每项作者、文件页及许可在 provider/WayPhotos.kt 和 PhotoSources.kt，应用内可在设置中查看。ways 中名称为数字的文件对应 WayPhotos 中同编号条目。其余命名插画为历史版本生成的通用或地方氛围创作，服务端未回传型号。旧主题素材见 ALBUM.md。
- jsoup 1.21.2 以 MIT 许可随 app/libs 分发，保留 JAR 内的许可声明。
- 用户提供的攻略图仅存于用户设备和本机私有验收目录。依据内容选择展示用途，离线资料可以查原图与参考链接。导入资料不授予对外分发权。

## 测试边界

GuideReaderTest 的原件对照在本地 lab 文件齐备时执行，源文件不随代码分发。GuideDeviceTest 和 RealJourneyTest 是有条件运行的 Android 测试，专用于隔离调试包。在线测试需要显式选择测试集与临时授权，普通构建不访问 AI 网关。

## 新增公开地图数据

- assets/cities 中 43 城的街道、地物和名称由 [Geofabrik 中国区域下载](https://download.geofabrik.de/asia/china.html) 中的 OpenStreetMap 数据提取，© OpenStreetMap contributors，数据库依 ODbL 1.0 共享。生成方法见 tools/city_atlas.py。每个 pack 都是独立的 gzip 数据，地物按类型字节、二字节点数、大端有符号整数经纬度对（纬度在前，单位十万分之一度）排列。名称文件为 UTF-8 TSV。覆盖市区选框，非全省导航包。
- towns.tsv 是 [GeoNames cities15000](https://download.geonames.org/export/dump/) 城市名称、编号、中心坐标、国家和时区的筛选结果，© GeoNames，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。转换脚本 tools/town_index.py，仅供选择视野，不能代替具体地点坐标。
- 在线街道使用 [MapLibre Native](https://maplibre.org/) 与 [OpenFreeMap](https://openfreemap.org/)，© OpenMapTiles、OpenStreetMap contributors。街道无响应时保留可用的本地层。城市预报仅供个人非商业用途，来自 [Open-Meteo](https://open-meteo.com/)，按北京时间显示。实体坐标来自 Wikidata 或中文维基百科的页面坐标，图片按文件独立核对 Commons 授权。图片及资料缓存不能替代个人备份。

## 行政区索引和岛内路线

数据 © OpenStreetMap contributors，依据 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 分发。对应 Geofabrik 来源、版本、SHA-256 见 `app/src/main/assets/cities` 的省级 JSON。使用具有相同校验值的山西、江西、河南、福建、江苏、浙江省 PBF 和 Python osmium、shapely 运行 tools/districts.py。districts.tsv 记录行政区代表点和对应 districts.bin 的偏移及字节长度，每个块为独立的 gzip TSV，包含名称、纬度、经度、OSM 对象、类型。代表点仅供视野定位。边界、别名、行政区编码可能缺失，不能把未匹配视作地点不存在。

用 tools/island_walk.py 和福建 PBF 重建 island-walk.json。线段保存源 way ID、经纬点、米数、目标名称、源对象和终点吸附距离。仅按提取时允许步行的道路计算，三丘田码头为往返锚点，不表示实际检票口。没有现场开放与无障碍保证。

## 6.1 离线步道与内部地点

[离线步道数据库](app/src/main/assets/walk61) 以可机读形式随源码完整提供，可免费取得。数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，按 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 共享。源文件使用 [Geofabrik 下载区](https://download.geofabrik.de/asia/china.html) 中 2026-12-25 21:21:35 UTC 的福建、广东、海南、河南、江苏、江西、上海、山西和浙江九个分区。各省级 PBF 的来源、时间和 SHA-256 见 [cities 省级清单](app/src/main/assets/cities)。发布数据库经过类型筛选、地物包含关系判定、节点去重、方向和通行条件筛选、分块、差分压缩。

- 数据覆盖已选景点周边的局部步道，九省市部分共 35,125 块，1,952,856 条分段边和 74,105 条地点记录，其中 15,708 条带有经过几何包含检查的父级引用。数据可能在省界重叠。地标、面代表点、入口和路网吸附点分别处理。仅在匹配同名主体且有区域包含关系时标记范围内的点。
- 每个地区的二进制文件由独立 gzip 数据块组成。索引文件 index.tsv 按顺序保存纬度格、经度格、分区名、字节偏移和长度，格距 0.01°。解压后以 WA61 开头。其后数组均以无符号变长整数计数，有符号数使用 ZigZag。节点按 OSM ID 递增，保存 ID、纬度、经度的差值，坐标单位为 WGS84 百万分之一度。边保存起点索引增量与低四位标志，再保存终点相对起点的索引差。四位标志从低到高依次表示正向、逆向、台阶和坡段。地点保存对象引用、父级引用、纬度、经度、类型、UTF-8 名称字节数和名称。对象引用正数为节点，负数为道路或面，父级 0 表示未知。
- 重建需要 Python 3.11 以上、osmium 和 Shapely 2。将源文件命名为省份拼音加 .pbf，在项目根目录运行下列命令。工作目录用于保存临时数据，首次重建时使用空目录。脚本先核对每个源文件的 SHA-256，不同版本的提取物不能用于复现原包。

~~~text
python tools/walk_atlas.py --work <目录> <分区1.pbf> <分区2.pbf> ...
python tools/walk_atlas.py --work <目录> --compact 2 --assemble
~~~

上述命令仅重建原九省市部分。若还需补充区域，请在此后继续执行下文的补充步道构建。步行图按 OSM 节点编号连通，遵守步行单向和已知限制，可选择避开已标注的台阶。起终点与路网距离过大或子图不连通时不提供路线。内部路径按每分钟 60 米估算，不计接近步道、游览或返程，独立于站间交通。离线快照不覆盖临时关闭、实时客流和无障碍条件，出行请核对现场提示。

## 6.1 地图概览与在线路线

[世界概览数据](app/src/main/assets/earth61.pack) 来自 Natural Earth 1:50m [陆地](https://www.naturalearthdata.com/downloads/50m-physical-vectors/50m-land/)、[湖泊](https://www.naturalearthdata.com/downloads/50m-physical-vectors/50m-lakes-reservoirs/) 和 [河流](https://www.naturalearthdata.com/downloads/50m-physical-vectors/50m-rivers-lake-centerlines/)，遵循其[公有领域声明](https://www.naturalearthdata.com/about/terms-of-use/)。用 Python 运行 tools/physical_atlas.py 并传入包含三个原始 ZIP 的目录即可重建。该图层只在低缩放等级提供地形背景，没有国界或导航精度。跨日期变更线的行程按最短经度范围适配视野。

[世界城市标签](app/src/main/assets/town61.pack) 使用 [GeoNames cities15000](https://download.geonames.org/export/dump/)，© GeoNames，依 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 共享。使用 SHA-256 为 `1fc54d0179faf83f29f344ff4ec863e2285c899ea65e7ff4525a84faaeccd070` 的原始压缩包和现有 towns.tsv，运行 `python tools/world_labels.py path/to/cities15000.zip` 重建。该转换按城市级别与人口排序、按网格抽稀、优先采用可识别中文名并压缩。未覆盖街道的单城行程可在地理概览中辨认周围城镇。图层不参与行程地点匹配或路程计算。

自动查路在「地图与资料」中单独授权，默认关闭。应用优先读取本地有效路线和离线步道。获得授权后，查看站间交通时可以向 [FOSSGIS OSRM](https://routing.openstreetmap.de/about.html) 发送两端公开景点的 WGS84 坐标与交通方式。AI 规划请求还需要公开旅行资料授权。应用不会自动发送用户落点、私人地址、票据、备注或导入行程去查路。手动查询由用户主动触发。服务端可能记录请求。每个主机串行限速，处理 HTTP 429 和重试时间，按端点、方向和方式缓存有效结果 24 小时。返回的线路必须通过坐标系、端点偏移和距离检查。虚线仅标明行程顺序，实际路网以实线显示。地图信息有误可[反馈给 OpenStreetMap](https://www.openstreetmap.org/fixthemap)。

## 6.1 离线区域地图

[区域地图数据库](app/src/main/assets/national61) 以可机读形式随本仓库提供，数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，按 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 共享。数据取自 [Geofabrik 中国区快照](https://download.geofabrik.de/asia/china/china-261225.osm.pbf)，OSM 复制时间为 2026 年 12 月 25 日 21:21:35 UTC。原始快照的 MD5 与[发布方校验文件](https://download.geofabrik.de/asia/china/china-261225.osm.pbf.md5) 一致，完整 SHA-256、各分块文件校验值及数据时间见 [source.json](app/src/main/assets/national61/source.json)。构建时也从原有省级地图的所有顶点计算规范化 Web Mercator 边界，并保存至清单的 legacyBounds 字段。地图打开时仅按当前视窗从本地读取，街道在线图层和自动查路需要分别授权。

本次提取按原始地物类型、附近城镇等级和地图级别筛选道路、轨道、水系、公园和文字，进行线段拼接、裁切、几何简化、量化和分块。区域层每格 1°，街道层每格 0.25°。地图不绘制行政边界，位置和道路细节受采集时间、地图比例及原始覆盖影响。部分乡村和山地可能没有可显示的街道。区域图的线条仅用于阅读地形，不参与路线搜索、里程或耗时计算。

- tiles.idx 是大端 RI61 索引，含 32 位块数和按键升序排列的 32 位三元组，依次为键、字节偏移及长度。键为层级乘 2²⁴ 加纬度格号乘 4096 加经度格号。层级 0 使用 overview.atlas，层级 1 使用 tiles.atlas。格号为坐标除以格距后向下取整，两文件的偏移独立计算。
- 每块是独立的 gzip 压缩流。解压后以 RA61 开头，随后是该格的量化级数，区域层为 2500，街道层为 6250。依次存放高速、干道、主路、次路、支路、本地街道、城市轨道、铁路、河道、海岸、水面和公园。各类先存路径数，再存每条路径的点数与相对上一个点的坐标差值。坐标为 WGS84，原点在格子西南角，先经度后纬度。所有路径共用同一差值基准，首点从零累加。最后存地名数和每个地名的单字节显示等级、格内经纬度、UTF-8 字节数和文本。除等级外，数值为无符号变长整数，坐标差值使用 ZigZag。
- 重建使用 Python 3.11 以上、osmium、NumPy 和 Shapely 2。下列命令在仓库根目录执行，工作目录须有足够空间容纳 PBF、稀疏节点数组和中间 SQLite 库。构建工具按公开源快照验证字节数和摘要。原始下载、临时索引和本地审计报告均留在工作目录，应用只分发重建后的分块数据库。

~~~text
python tools/national_atlas.py nodes <工作目录>/china.pbf --work <工作目录>
python tools/national_atlas.py extract <工作目录>/china.pbf --work <工作目录>
python tools/national_atlas.py pack <工作目录>/china.pbf --work <工作目录> --preset balanced
python tools/verify_national_atlas.py --work <工作目录> --result <工作目录>/coverage.json
~~~

可在最后一行追加 `--places app/src/main/assets/cities`，核对地图区域选择器的行政中心，并从各公共地点分块抽取景点，比较 250 米、1 公里和 3 公里内有无实际道路几何。此检查仅量化底图收录情况。道路是否允许通行、附近是否有可用入口以及实际交通方式仍需独立查询。

### 本段出发点和到达点

交通明细可从原地点周围 2.5 公里内收录的城门、出入口、游客中心、车站或停车场中另选查路位置。候选来自公开 OSM 数据，页面给出与原地点的直线距离。附近的门、车站和停车场可能服务于其他地点，实际开放和上下车情况需现场确认。选择只影响当前路段的查路和地图跳转，原有景点位置保持不变。显式预览并确认调整后才写入本段交通偏好。路网起终点偏移超出核对范围时会说明原因，不会以偏移后的路线冒充到达景点。

## 6.1 景区步道补充数据

[补充包及来源清单](app/src/main/assets/walk61/mainland.json) 取自与区域图相同的 2026 年 12 月 25 日 [Geofabrik 中国区快照](https://download.geofabrik.de/asia/china/china-261225.osm.pbf)。原始数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，按 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 共享。完整的可机读数据库、分区清单和重建脚本可以从本仓库免费获取。

补充包跳过原分区已有的方格，只提取景点附近符合条件的步道、入口、景点和公共设施。补充包含 57,608 个块、1,660,239 条带通行方向标记的分段边和 85,422 条地点记录，含 17,140 条带父级的地点。合并原有省级包后共有 92,733 块，其中 61,900 块有步道线段。合计 3,613,095 条分段边和 159,527 条地点记录，含 32,848 条带父级的记录。名称仅取自公开地物标签，使用 tools/map_labels.py 筛除疑似联系方式、账号和私人住宅标记，并清理隐藏控制字符。分区之间可能存在重复记录。父级基于已命名的闭合道路面做几何包含检查，未覆盖所有多面关系、园区入口和嵌套景区。

离线步道提供景区内和周边的局部步行参考。图层中的区域道路、跨城线路和景点代表点均不等同于可通行的步道。两个标记必须在已收录的道路上找到足够接近的投影，并且之间存在遵守通行方向的真实路径。若原起终点无法连接，应用可能展示另一对有真实路线的周边点位，需点选后才对该段进行预览。选择周边路线不会更改原行程，也不证明原起终点连通。

园内地图先读取与中心经、纬度各 ±0.009° 的范围相交的图块，展开后增至各 ±0.016°。只对符合景区父级关系的地点放宽距离，其他周边候选仍在 700 米内。能查到地点不等于能找到步行路线。

使用构建区域地图时的工作目录，保留 china.pbf、china.nodes 和 source.json，先按上文重建九省市步道，再执行以下命令。首次提取使用没有 walks.sqlite 的工作目录。

~~~text
python tools/national_walks.py points --work <工作目录>
python tools/national_walks.py areas --work <工作目录>
python tools/national_walks.py ways --work <工作目录>
python tools/national_walks.py pack --work <工作目录>
python tools/verify_walk_atlas.py --supplement <工作目录>/walk61 --result <工作目录>/walk-survey.json
~~~

校验通过后，将工作目录下 walk61 中的 mainland.bin、mainland.json 和合并后的 index.tsv 复制到 app/src/main/assets/walk61。保留其中已有的九个省级数据文件。用以下命令复核完整包。审计程序逐块检查数据并按每个存在符合条件样本的 1° 网格抽取一对相距 20 至 700 米的父子地物检验连通性。`distantSampled` 对展开图块中超过 700 米的不同名父子地物另行按同一网格规则抽样。`childrenInView` 仅统计按距离、父级和图块决定的候选可见性，不参与连通计数。结果仅描述这一抽样，不代表任意地点或道路的可导航比例。报告中的 `alternatives` 单列原目标未连通时需要改变起点、终点或两者才能走通的备选，以及无合适备选的数量。它们不计入原起终点连通数。

~~~text
python tools/verify_walk_atlas.py --result <工作目录>/walk-survey.json
~~~
## 6.1 街巷走向与步行证据

[命名街段和来源清单](app/src/main/assets/walk61/streets.json) 与区域地图使用同一份 [Geofabrik 中国区快照](https://download.geofabrik.de/asia/china/china-261225.osm.pbf)。完整[街道几何](app/src/main/assets/walk61/streets.bin)及[名称索引](app/src/main/assets/walk61/streetkeys.bin)以可机读形式随本仓库免费提供，数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，按 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 共享。

- 从已收录的 POI 和城市街道中提取 254,981 个唯一 OSM way ID，另补充 23,700 个有公开名称的步行街、人行道、台阶或生活街区道路 ID。按步行通行标记筛选后，保留 148,132 个 way、148,192 段连续节点序列和 1,136,180 条边。缺失或受阻的节点会切断序列。OSM 坐标重合或街巷同名，均不构成拓扑连通的证据。通过方向检查的道路仍可能临时关闭，现场安全及过街条件不在数据的验证范围内。
- 街道走向按当天相邻且已定位的地点判断，下一站为车票时参考上车点。界面提供真实街道节点间的一段步行距离，另行说明邻站或沿线看点到街段的直线距离。相邻站到街上的接驳没有并入步行时间。片区坐标和推荐起止点始终与已核实入口分开，查看此图不修改原行程。缺乏接驳依据、坐标冲突、手动指定地点、不同名分段及道路断开时不拼接线路。
- 执行上文的区域地图节点索引、全国步道 points 和公开 POI 构建后，在仓库根下运行 `python tools/street_walks.py --work <工作目录> --out <工作目录>/streets`。脚本比对输入摘要、逐块回读和检验阻断节点。将输出的 streets.bin、streetkeys.bin 及 streets.json 放到 app/src/main/assets/walk61。
- SK61 名称索引表头存大端 32 位记录数，随后为排序的 41,663 条名称与道路编号对应记录。每条包括 12 字节名称摘要和 4 字节大端无符号 way ID。提取时过滤 `name:zh-Hans`、`name:zh` 和 `name` 的公开名称，按 NFKC 规范化，转小写，取 UTF-8 文本的 SHA-256 前 12 字节，并检查重复摘要。名称仅用于查找候选道路，需再结合本地匹配主体或相邻地点和城市范围筛选，不能仅凭名称提供走法。
- SI61 文件头后为大端 32 位页数。每条索引依次存放 64 位页内首个 way 编号、32 位文件偏移和 32 位长度。每页为独立的 gzip 压缩流，解压后以 SW61 开头，随后为记录数及每条记录。记录依次为 way 编号相对前一条的正增量、连续序列数左移四位与步道标志合并的数值、每个序列的点数和点。标志沿用 WA61。每个序列中的节点编号、WGS84 纬度和经度按原始点序做有符号差分，起始值均为 0，纬度和经度单位是百万分之一度。页内整数使用变长编码，有符号整数使用 ZigZag。
