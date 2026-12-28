# 沿途 6.1 地点索引与图片来源

8.5.2 新增的[景区游览图与坐标](VISIT_ATLAS.md)单独记录来源和生成方法。

## 数据分层

地点检索先查本地。出入口、售票处、服务中心、站房、商户分店及景区主体保留各自的地理角色。行政区中心仅用于确定地图视野与同名候选的地区范围。图中坐标为 WGS84。用户确认的站点选择按行程与站点单独保存在本机，不写入这些公开索引。

| 资产 | 数据与许可 | 生成方法 |
| --- | --- | --- |
| poi61.tsv、poi61.bin、areas61.gz、rail61.tsv、ranges61.pack、county61.bin、authority61.tsv | © [OpenStreetMap 贡献者](https://www.openstreetmap.org/copyright)，[ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/)，全国公开提取来自 [Geofabrik](https://download.geofabrik.de/asia/china.html) | tools/national_atlas.py、tools/city_privacy.py、tools/poi_national.py、tools/poi_access.py、tools/poi_services.py、tools/poi_ranges.py、tools/poi_authorities.py |
| geo61.tsv、geo61.bin、world61.gz | © [GeoNames](https://www.geonames.org/)，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)，筛选、规范名称与行政区并压缩 | tools/poi_extra.py |
| covers61/*.jpg、covers61/CREDITS.tsv | 来自 [Wikimedia Commons](https://commons.wikimedia.org/) 的 57 张 CC BY 或 CC BY-SA 实景缩略图。作者、原页、版本、授权链接及文件指纹逐张列在 CREDITS.tsv | 人工复核实体对应关系、照片内容和许可。原样保存 Commons 缩略图，显示时可缩放或裁切 |
| cities/photo61.tsv | 公开素材的人工审查记录，不包含图片本身 | 仅保存主体 ID、Commons 媒体 ID、公开文件与缩略图指纹、原因码和复核日期 |
| wiki61.tsv、wiki61.bin | [Wikidata 结构化数据](https://www.wikidata.org/wiki/Wikidata:Data_access)，[CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)，按文保和文化场所类别筛选 | tools/poi_extra.py、tools/poi_public_names.py |

三个地物库保持独立文件，在匹配时核对主体与距离。Wikidata 中的 P18 文件名、P373 分类只用于检索，文件本身的许可和作者须另行查询。输入摘要和来源见 app/src/main/assets/cities/poi61-source.txt、sources61.txt。旧版省级底图单列省级 JSON。在线源可以更新或撤回记录，重新下载后需重新核验输出差异。

## 重新生成

工具需要 Python 3.11 或更高版本。OSM 生成器另需 numpy、osmium 与 shapely，已验证 osmium 4.4 与 shapely 2.1。请在工程根目录运行，使用仓库外的缓存和临时目录。Android 构建直接使用已生成资产。

1. 准备 poi61-source.txt 对应的 Geofabrik 全国快照，核对 SHA-256。首次运行前分别把 OSM_PBF、OSM_WORK、POI_OUTPUT 设置为输入 PBF、仓库外工作目录和暂存目录。若已对同一份快照运行全国底图节点提取，可直接复用 china.nodes。每条节点记录为小端有符号 64 位 ID、32 位经度 E7 与 32 位纬度 E7，按 ID 升序。文件长约 4 GB，生成器只读映射。更换快照或调整提取逻辑时使用新的工作目录，避免旧中间库影响结果。

    ~~~powershell
    $inputHash = '4e8717ff78b8676f526e86797587ec25397da69e45c45bfabce41e1c3d878da6'
    if ((Get-FileHash -LiteralPath $env:OSM_PBF -Algorithm SHA256).Hash -ne $inputHash) { throw 'PBF mismatch' }
    $env:OSMIUM_POOL_THREADS = '1'
    $env:SQLITE_TMPDIR = $env:OSM_WORK
    python tools/national_atlas.py nodes $env:OSM_PBF --work $env:OSM_WORK
    $refs = Join-Path $env:OSM_WORK 'restricted.txt'
    python tools/city_privacy.py scan $refs --pbf $env:OSM_PBF --sha256 $inputHash
    python tools/poi_national.py $env:OSM_PBF (Join-Path $env:OSM_WORK 'china.nodes') --scratch $env:OSM_WORK --refs $refs --sha256 $inputHash --out $env:POI_OUTPUT
    python tools/poi_authorities.py $env:OSM_PBF --refs $refs --sha256 $inputHash --out $env:POI_OUTPUT
    $boundaries = Join-Path $env:OSM_WORK ($inputHash.Substring(0,16)+'.sqlite')
    python tools/verify_poi.py $env:POI_OUTPUT --refs $refs --boundaries $boundaries
    ~~~

    --boundaries 以只读方式重新解析同一快照的闭合轮廓，检查每个已标记格及外接范围。未指定时仅检查结构、来源引用和摘要。几何复核需要安装生成器所用的 numpy、shapely。

    重建旧版城市与区县地图后，在暂存目录检查访问权限、住宅用途、联系方式、私人标记和隐藏控制符，并同步压缩块偏移及省级资产摘要。以下命令中 CITY_STAGING 是包含全部旧版城市资产的独立暂存目录。请勿打包原始输入、受限 ID 清单或中间数据库。

    ~~~powershell
    python tools/city_privacy.py clean $refs --root $env:CITY_STAGING --sha256 $inputHash
    python tools/city_privacy.py check $refs --root $env:CITY_STAGING --sha256 $inputHash
    ~~~

    复核输出时逐块解压并检查行数、偏移、经纬度范围、来源 ID、门点父级引用、可疑联系方式和文件摘要。省级旧数据检验工具 tools/poi_index.py 仅供既有底图对照和复用类别、公开标签提取函数。

2. 设置公开快照缓存目录，首次运行命令如下。已存在的输入会保留。移除 --fetch 可完全离线重建。GeoNames 输入包括 cities15000、CN、HK、MO、TW 的官方 ZIP。Wikidata 输入包括 poi_extra.py 中的文保与文化场馆两组数据，以及 poi_public_names.py 中的简繁主标签和备选名称两组查询结果。原始文件名和输入指纹见 sources61.txt。按照 [WDQS 使用限制](https://www.mediawiki.org/wiki/Wikidata_Query_Service/User_Manual)串行请求。遇到服务端限流应等待 Retry-After 指定的时间，切勿用脚本重复请求。

    ~~~powershell
    python tools/poi_extra.py $env:POI_INPUT --fetch --out $env:POI_OUTPUT
    python tools/verify_poi.py $env:POI_OUTPUT --refs $refs
    ~~~

3. 两个生成器都可用 --out 选项指定本机比对目录。复核结果后再替换正式资产。不要纳入原始公开快照、调试响应、下载的图片、缓存或任何用户文件。

## 读取格式

所有 TSV 使用 UTF-8。压缩块索引各列依次为行政区、上级城市、字节偏移、字节长度、行数。poi61.tsv 另有本块地物的精确南、西、北、东界，便于按当前位置过滤。对应二进制文件中的每段是独立 gzip 成员。解压后的每行含名称、纬度、经度、来源 ID、类别、Wikidata ID、Commons 分类或文件、竖线分隔的别名。wiki61 另含一列竖线分隔的 P18 文件名。OSM 对象前缀 n、w、r 分别代表节点、路径、关系，g 为 GeoNames 条目，Q 为 Wikidata 项目。world61.gz 是城市名称、纬度、经度、时区、GeoNames ID 构成的压缩 TSV。打包时 AAPT 可能解压 world61.gz 与 areas61.gz 并去掉扩展名，应用同时兼容两种存储方式。

poi61 含出入口隶属关系时另有一个空列、上级地物原始名及上级地物 ID。工具按原始节点与外轮廓共享的 ID 建立关系。未标明入口的门栏还需有公开步行路径经同一节点实际穿越轮廓。站场出入口可用 stop_area 中唯一具名车站的成员关系。多重归属有冲突时放弃匹配。站房、站点与景区主体、内部服务点保持各自的坐标，附近公交、商户和住宅不提供出入口证据。实际通行、开放和票务状态仍需核实。行政区划使用完整闭合轮廓及 subarea 从属关系。裁切造成的开口不做直线封闭，缺少完整轮廓时只采纳明确行政中心与已知子区的范围供地图选区。areas61.gz 每行依次为关系 ID、层级、省市区名称、城市、省级名称、中心纬经度、南西北东界、中心来源。中心优先使用公开标注的行政中心或标签点，其次使用有效轮廓内点。范围和中心仅用于地图定位和同名候选判断。

### 地点名称与服务日期

Wikidata 主库拒绝坐标、行政隶属或主名称有冲突的记录。额外名称查询仅返回编号和公开地物标签，排除人物、住宅和居住建筑。处理前先核对现有地物的唯一编号与完整中文名。仅收录已公开的简繁对照、保留原有范围并增加正确行政前缀的写法、与类别相符且已由原条目列出的场馆名，以及专有词一致的英文语序变体。简繁字符对用于比对同一公开条目的两份标签。程序不按规则凭空创造地名。拒绝联系方式、住宅、分馆、旧址、出入口和同城多主体共享的候选名。该步骤在 7,503 个主库地点中为 299 个实体补充 323 个名称，坐标、类别、所属行政区和配图文件名保持不变。

行程和天气使用同一地点时区。完整且只对应一个行政区的名称可单独确定当地服务日。同名区县必须给出足以区分的上级地区。港澳区县按当地时区和地区代码处理。时区判断不创建地点、入口或交通坐标。

### 景区范围核对

tools/poi_ranges.py 在主库编码后读取同一份 SQLite 中的关系边界。只对主库已发布、关联 Wikidata、轮廓对角约 1 公里或更长的公园、保护区、景区等大型对象处理。内外环须能完整闭合，遇到裁切、缺边、悬线或无效拓扑即跳过。保留包含主体点的单一连通部分，扣除内孔。将外接矩形分为 64 × 64 格，四边向外扩 0.0000001 度后仍严格位于面内才记 1。此版 278 个关系共 484,061 个正格，逐格比对原始多边形。未标记的格可能跨边缘或落于孔洞，不能据以断言面外。

ranges61.pack 是 gzip 包。解压后为大端序，头部依次为 ASCII OS61、无符号 16 位边长和条数。每条依次为 64 位 OSM 关系号、64 位 Wikidata 编号，西、南、东、北四个 32 位有符号整数，经纬度以千万分之一度表示，最后是 512 字节位图。自南向北、自西向东逐行存储，每字节低位在前。tools/verify_poi.py 检查关联 ID、坐标、格数及文件完整性。

只有 OSM 关系号、Wikidata 编号与地点名称一致时，明确的面内格可补足不同取点位置之间的距离证据。照片另需文件名及主体配图、主体描绘或对应分类的支持。同名地点、分馆、互相矛盾的在线坐标和偏离主体的外部锚点仍按原规则处理。该数据只用于匹配，不更改主体坐标，不生成出入口、轮廓或步行路线。

### 区县归属与范围地点

county61.bin 与 ranges61.pack 由同一公开 OSM 快照、同一套完整轮廓算法生成。输入只取已发布 areas61.gz 中层级为 6 的行政关系，保留行政标签或中心点所在的闭合部分并扣除孔洞。2,874 个区县中 2,858 个存在可用的内格，共 5,555,898 个正格。缺少完整几何、有效内格或可信归属的 16 个区县不补画。沿外边界、孔洞、离散地块出现空格时不能据此排除地点。生成文件为 591,221 字节，包含关系号、外接矩形和内格，不含住址及地名。

文件使用大端序。头部为 ASCII CT61、无符号 16 位边长 64 和无符号 16 位区县数。目录按 OSM 关系号升序，每项 26 字节，依次为 64 位关系号、四个 32 位有符号西南东北坐标（千万分之一度）和无符号 16 位压缩长度。数据区逐项存放独立 gzip 压缩的 512 字节位图，位序与景区相同。应用首次需要区县证据时再读取目录，按需取格，最近访问的位图最多保留 16 份。

缺少本地主体、候选与可靠锚点时，一条 [Wikidata 结构化记录](https://www.wikidata.org/wiki/Wikidata:Licensing) 可用自己的唯一地球坐标 P625 和完整地名核对区县内格。要求所属行政区可唯一确认、国家 P17 只有 Q148、类别 P31 和名称一致。可据此核对的类别为河流或水道（Q4022、Q355304）、山峰（Q8502）以及公园或国家公园（Q22698、Q46169）。同名区县需上级限定，区县级市简称只能取被去掉“市”后仍唯一且无同名冲突的正式名称。另一篇文章的坐标、搜索摘要、相邻景点和同城地铁站不能代替主体的经纬度。多条可行记录保留给用户选择。河流、山体、公园、街道等范围型记录即便匹配成功，也只标注范围，不能据此生成出入口或精确交通端点。

短地名可以先按城市限定查询。变音符号的省略只用于发现同城候选，实体核对保留精确名称。具名分馆要求正式场馆名称匹配，百科重定向、母馆别名和同城照片不能单独证明具体分馆。公开来源查询仍按服务端限额和地点退避执行。

authority61.tsv 每行依次为 OSM 行政关系 ID、该关系自身的行政中心或标签节点 ID、两处完全相同的 Wikidata 行政实体编号。无表头，三列用制表符分隔。全国公开快照有 2,736 行，含 2,472 个区县、261 个地级范围和 3 个直辖市级范围，文件共 79,539 字节。只提取两个对象各自的名称、行政层级与源表一致且中心坐标经六位小数舍入后仍相符的条目。缺失、冲突、共用中心与重复 ID 全部排除。表中不保存地点名称、坐标、联系方式或图片地址。

当公开来源缺少主体自身坐标时，已有 OSM 候选可以用唯一、现行、无时间限定的 P131 直接所属行政区和 P17、P31、正式名称联合核实资料。核实过程要求原有区县、上级地市、省份、地点类别、行政范围和查询地区一致。查询具体区县时，仅有地市证明不足。商户、车站、同名分馆、行政区变更后缺少新证明的对象不适用。多段同名街道还需 walk61 证明全部候选属于同一组连通街段，每段有连续几何，连接处共享 OSM 节点号。资料核查只提供图片检索线索，沿用原始 OSM 的来源、位置和角色，不给缺坐标的实体创建地图点。

## 覆盖与局限

rail61.tsv 只记录不可作为公开客运目的地的 OSM 对象 ID，每行一个。全国提取与早期城市包都使用该列表过滤废弃、仅货运、在建、停用、未开放及受限站点。旧站改作博物馆、遗迹或景点的，可按该新用途检索。城市边界不完整时，工具还核查对象自己的 addr:city 标签。只有父级行政名称唯一、已有省区标签与父级一致、坐标处于合理范围才收录。这个步骤不保存街道地址、邮编和联系方式，不在海岸线缺失处补画边界。区县同名时，保留父级限定，裸区名不自动选点。行政区中心与行政视野的外接矩形只能用于地图显示和排除不相符的候选。

该次快照含 2,933 个分块、852,856 条公开地物，其中 244,232 条另有别名，16,070 个门点带有可回查的父级引用。13,396 个引用来自站场关系，2,297 个来自明确出入口及外轮廓，377 个是步行通道穿越边界的门点。名称和类型按开放数据原始标签记录，一个地点可含独立的主体、车站、入口等多个对象。地物数不表示单独景点数量或正确率。行政视野包含 33 处省级及特别行政区中心、339 处地市同层中心、2,874 处区县同层中心。全国 PBF 在沿海及边缘地区仍可能存在缺失，港澳台及全球城市另用独立 GeoNames 数据辅助定位。在线搜索与人工确认可补充分店、馆区、地址和路线信息。旧版 43 个城市名称包保留 428,360 条记录，区县名称包保留 180,986 条记录。标签过滤会保守剔除部分名称含连续数字或住宅用词的公共对象，不能据此推断场所停业。

world61 共 25,349 个跨语言城市拼写。名称中含 City 的多词短称只在同一 GeoNames 记录中有明确别名、候选唯一且不覆盖其他既有名称时加入。简繁转换得到的中文城市名也要求对应该表中唯一的 GeoNames ID。自动规划从城市对应的 IANA 时区和国家代码判断服务时间，未确认的地区不靠模糊地名推断。

## 图像与核查

应用在允许查询公开资料时使用 [MediaWiki Action API](https://www.mediawiki.org/wiki/API:Etiquette)、[Commons 文件信息](https://www.mediawiki.org/wiki/API:Imageinfo) 与 [Openverse](https://api.openverse.org/v1/) 发现候选。仅从 Commons 文件页对应的原始元资料确认作者、可用许可与使用限制。聚合搜索、同一分类、单一 P18 声明或相近拍摄点都不足以单独证明主体。原图、缩略图和文件页保留关联，缩略图保存原始响应字节，界面会按显示区域缩放或裁切。图片署名与许可链接可从相册访问。公开图片缓存与用户原始附件分库存放。

缓存状态分别记录主体、出入口和图片的上次核查结果。启用公开资料后，暂时性故障按来源和地点退避，遵守服务器指定的最早重试时间。搜索服务繁忙时，其他开放且可用的许可和类别查询仍可单独处理。无新增图片的地点按四倍延长下次尝试间隔，达到一天后离开自动补图队列。来源冲突、待用户选择、许可不明等问题不触发周期性重试。图片另按文件 ID、来源指纹、内容哈希和缩略图明暗结构去重。画面疑似文字占主导时使用应用已有的本地文字识别，仅保存按公开文件指纹索引的判断结果，不记录识别出的文字。短时间内复用识别器，空闲后关闭。后台命中图片时复核文件指纹，清空公开缓存会使在途下载、旧识别结果和旧检索结果失效。

百科页面命中同名著作、论文、画作、人物或历史行政区时，排除同一 ID 下的图文资料。已核实的主体仍缺图时，可用原条目 ID 读取[内嵌媒体名单](https://www.mediawiki.org/wiki/API:Images)，再次核对[页面属性](https://www.mediawiki.org/wiki/API:Pageprops)中的主体编号及消歧状态。候选只取文件命名空间中的相关实景标题，另行核查 Commons 原始许可证和主体关联。条目收录本身不增加候选权重。

在主文件和关联分类都无法补齐相册时，应用还会读取已核实实体返回的[夜景](https://www.wikidata.org/wiki/Property:P3451)、[航拍](https://www.wikidata.org/wiki/Property:P8592)、[冬景](https://www.wikidata.org/wiki/Property:P5252)、[全景](https://www.wikidata.org/wiki/Property:P4291)及[室内照片](https://www.wikidata.org/wiki/Property:P5775)。这些文件名只用来检索 Commons 元资料，不算直接关联证据。跳过已弃用属性值、带时间或局部限定的照片、仅有相关性的配图、从该地向外拍摄的视野、横幅和球面投影图。

[Wikidata 实体批次](https://www.wikidata.org/w/api.php?action=help&modules=wbgetentities)按语言、字段和站点分开缓存。韩文、日文等本地名称检索保留原文字，百科未返回主条目时仍需实体正式名称、坐标和归属证据。对同一公开主体，按 [分类成员 API](https://www.mediawiki.org/wiki/API:Categorymembers) 返回的分页令牌读取文件。连续两页均无新增图且至少 12 个不同文件中八成以上重复同一拍摄点时，若服务端仍有下一页，可再按时间倒序查看一页。时间排序使用文件命名空间 6，仍要求现行许可与独立主体证据。查询失败时遵守来源退避。

公开元资料索引按主机、请求字段及公开实体编号或精确文件名记录摘要、原始包摘要和时间。文件名仅统一空格和下划线，保留大小写。各来源批次必须字段相容、全部存在、时间有效且可重新解码，才允许跨批次组装。文件信息有效期 1 天，实体资料 7 天。复用不更改原始时间，仍重新验证主体、图片许可和限制条件。此索引最多 589,824 字节，计入元资料缓存总额，清理时一起删除。它不包含用户附件、地址、原始查询或额外的响应正文。

### 离线实景与人工复核

covers61 只收录署名完整、许可可回查、画面可直接对应主体的公共缩略图，共 57 张、12,696,355 字节。每张缩略图按原始字节收录，运行时直接从 CREDITS.tsv 读取授权信息。照片及其展示版本遵守各行列明的 CC BY 或 CC BY-SA 许可，显示时可能等比缩放或裁切。位置由独立的地点库确定。图库要求主体在对应行政区内。50 张同时核对地点 ID 和 Wikidata ID。若冷启动时只查到 Wikidata 目录记录，须以该记录的主键和实体号同时确认同一主体，文件列表还要明确包含唯一对应的授权原图名。候选不唯一、子地点或原地点发生冲突时禁用这条回退。另有 7 张只绑定经过人工复核的 OpenStreetMap 对象，entity 与 place_id 相同，须在无 Wikidata ID、唯一候选且评分至少 95 时才展示。这些封面不给地点添加属性或坐标。拍摄年份不明时留空。手动落点、个人附件和攻略内私有照片不会成为这里的来源。重建时逐行核查 CREDITS.tsv 中 source 所指文件页、作者及许可，确认仍允许使用后获取 source_thumbnail_url 并核对 thumbnail_sha256、bytes 与画面。任何变更都需要重新审阅，不自动覆盖归档。应用署名保留作者、标题、许可、文件页、许可链接和展示方式。

photo61.tsv 记录从公开图库检索、人工逐图复核后排除的 72 个内容版本。共有 83 条适用范围记录，其中 11 张另有经过核实的 OSM 主体记录，防止同一对象在不同数据来源切换时重新出现被拒图片。公开记录来自 Commons API 文件页，source_id 为媒体编号 M 加页号，原图 SHA-1 取自该页，SHA-256 由对应缩略图原始字节计算。可从 https://commons.wikimedia.org/wiki/Special:EntityData/ 加媒体编号和 .json 回查。文件名、上传者及目的地均不参与黑名单匹配。只有前景人物照片 PORTRAIT 对所有自动图库排除。其他原因须同时命中具体主体和公开内容指纹，文件被更换后按新证据处理。这些判断对已缓存图片同样生效。它们不适用于用户私有图库。

| 原因 | 画面核查依据 |
| --- | --- |
| PORTRAIT | 前景人物或人像拍摄，无法代表目的地，避免人物被自动用作地点封面 |
| OFFSITE、DISTANT、ROAD | 附属机构、其他站点、商户、远处天际线或普通公路占据主体 |
| ARTWORK、DETAIL、OBJECT | 画作、馆藏、浮雕细节、动植物或设备特写 |
| FACILITY、MONUMENT、SIGN | 站台、轨道、游乐设备、孤立碑刻、展牌或显示屏 |
| HISTORIC | 早期站房视角与后续站房形态有明显差异，不能代表当前抵达画面 |

文字元数据不足以识别全部取景问题。客流、季节与施工状态也可能改变。复核新来源时按原始曝光数量、同源复用、人工排除、更换后有效图及暖启动留存分开记录。只有实际加载、解码及核对授权的文件计入已显示图。候选数量、已有图片的再次审核、同页内置副本均不计为新下载。

可运行 python -m unittest discover -s tools -p "test_poi*.py" 离线检查范围计算、交通状态筛选、图库授权字段与原始缩略图字节。地点设备测试可按独立批次运行 cold、online、warm，或对已跑的隔离批次运行 due、reviewed、warm。due 只处理已到期的暂时性失败，reviewed 只处理原为 READY 且人工复核使展示出现缺口的地点。保留最早恢复时间与实际请求次数。rows 参数可指定公开基准集的零基行号，多个行号以英文逗号分隔。

离线匹配与测试入口见 PlaceEvidenceTest 及 PlaceEvidenceDeviceTest。测试输入只有公开地名和类别，无用户行程。设备基准须在隔离调试模拟器上显式启用。统计时区分候选、主体、片区、可导航入口、可解码实景和人工复核，不将图片数量或地址字段非空直接解释为准确率。
