# 沿途 Android 6.0.0

## 构建

使用 JDK 17 和 Android SDK 35。应用模块使用 Room 5 号数据库结构，升级路径保留到 2.0 的 4 号数据库。将本地 SDK、Gradle 用户目录和临时目录设到空间足够的数据盘，按本机环境设置 ANDROID_HOME 和 GRADLE_USER_HOME。运行 `gradlew.bat assembleDebug testDebugUnitTest assembleDebugAndroidTest` 构建调试版。正式包运行 `gradlew.bat assembleRelease bundleRelease`，使用本人原签名目录和 tools/Sign-Release.ps1 单独签名。源码不包含密钥、用户原件、私人照片、测试输入或生产密钥库。

## 数据与导入

在计划页选「新建」和「导入文件」，通过系统选择器提供 UTF-8 HTML。导入只解析静态标记和受支持的数组，不执行页面脚本，不取远程资源。支持结构化分日档案和普通标题、段落、时间的提取。确认前可以取消。再次选择同一文件将打开已保存的副本。日期分组与前夜偏移分别存储。完整备份请选择 ZIP，单趟 JSON 只包含记录和引用。私人附件由应用目录持久保存。导出备份时请保护文件。

## 离线地图与图片

- 地图数据 © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，海南提取由 [Geofabrik](https://download.geofabrik.de/asia/china/hainan.html) 提供。assets/hainan.bin 和 provider/IslandNames.kt 中的海南数据采用 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 并随源码以可读取形式提供。二进制顺序存放线段，每段 1 字节类型（0 海岸、1 铁路、2 主要道路）、大端 32 位点数，随后为大端单精度归一化 Web Mercator 坐标 x、y。广州白云站采用 Wikidata Q112862260 的 CC0 数据。地图显示代表点，不能据此认定某个具体入口。虚线表达站序，实线表示已查询且仍有效的道路路径。
- Wikimedia Commons 公开照片保持下载缩略图字节，界面按显示框裁切。每项作者、文件页及许可在 provider/WayPhotos.kt 和 PhotoSources.kt，应用内可在设置中查看。ways 中名称为数字的文件对应 WayPhotos 中同编号条目。其余命名插画为历史版本生成的通用或地方氛围创作，服务端未回传型号。旧主题素材见 ALBUM.md。
- jsoup 1.21.2 以 MIT 许可随 app/libs 分发，保留 JAR 内的许可声明。
- 用户提供的攻略图仅存于用户设备和本机私有验收目录。依据内容选择展示用途，离线资料可以查原图与参考链接。导入资料不授予对外分发权。

## 测试边界

GuideReaderTest 的原件对照在本地 lab 文件齐备时执行，源文件不随代码分发。GuideDeviceTest 和 RealJourneyTest 是有条件运行的 Android 测试，专用于隔离调试包。在线测试需要显式选择测试集与临时授权，普通构建不访问 AI 网关。

## 新增公开地图数据

- assets/cities 中 27 城的街道、地物和名称由 [Geofabrik 中国区域下载](https://download.geofabrik.de/asia/china.html) 中的 OpenStreetMap 数据提取，© OpenStreetMap contributors，数据库依 ODbL 1.0 共享。生成方法见 tools/city_atlas.py。每个 pack 都是独立的 gzip 数据，地物按类型字节、二字节点数、大端有符号整数经纬度对（纬度在前，单位十万分之一度）排列。名称文件为 UTF-8 TSV。覆盖市区选框，非全省导航包。
- towns.tsv 是 [GeoNames cities15000](https://download.geonames.org/export/dump/) 城市名称、编号、中心坐标、国家和时区的筛选结果，© GeoNames，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)。转换脚本 tools/town_index.py，仅供选择视野，不能代替具体地点坐标。
- 在线街道使用 [MapLibre Native](https://maplibre.org/) 与 [OpenFreeMap](https://openfreemap.org/)，© OpenMapTiles、OpenStreetMap contributors。街道无响应时保留可用的本地层。城市预报仅供个人非商业用途，来自 [Open-Meteo](https://open-meteo.com/)，按北京时间显示。实体坐标来自 Wikidata 或中文维基百科的页面坐标，图片按文件独立核对 Commons 授权。图片及资料缓存不能替代个人备份。

## 行政区索引和岛内路线

数据 © OpenStreetMap contributors，依据 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 分发。对应 Geofabrik 来源、版本、SHA-256 见 `app/src/main/assets/cities` 的省级 JSON。使用具有相同校验值的山西、江西、河南、福建、江苏、浙江省 PBF 和 Python osmium、shapely 运行 tools/districts.py。districts.tsv 记录行政区代表点和对应 districts.bin 的偏移及字节长度，每个块为独立的 gzip TSV，包含名称、纬度、经度、OSM 对象、类型。代表点仅供视野定位。边界、别名、行政区编码可能缺失，不能把未匹配视作地点不存在。

用 tools/island_walk.py 和福建 PBF 重建 island-walk.json。线段保存源 way ID、经纬点、米数、目标名称、源对象和终点吸附距离。仅按提取时允许步行的道路计算，三丘田码头为往返锚点，不表示实际检票口。没有现场开放与无障碍保证。
