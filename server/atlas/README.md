# 沿途 7.0 云端地点、步道和实景

从 `server` 工作目录导入。核心只读目录和可写的公共图片缓存应分别部署。运行期使用 Python 3.11+、SQLite、Pillow 和系统时区数据。无需手机服务、模拟器、Android Key、云端模型或用户定位。路网是旅行规划参考，现场开放、无障碍通行、交通法规和实时车况请另行核实。

## 首次部署

准备 [6.1 公开源快照](https://github.com/zephyr0118/travel-list/tree/2d97b641d35197b822206fe3afb140ac1483d66d) 中的 `app/src/main/assets` 和 `app/src/main/java/com/example/tripexecutor/provider`。编译器仅读这些公开数据与署名文件。以下命令在旅行服务的 `server` 目录执行。替换示例根目录并使用全新的输出位置。

```sh
SRC=/srv/along/public-source
DATA=/srv/along/atlas-1
CACHE=/var/cache/along-public
python3 -m atlas.build "$DATA" --root "$SRC"
python3 -c 'from atlas import Atlas; import sys; print(Atlas(sys.argv[1]).health())' "$DATA"
```

编译时验证原始目录、公开快照日期、阻断清单、JPEG、署名、哈希和 SQLite 完整性。保留目录中的 `manifest.json`、`poi61-source.txt`、`sources61.txt`、`photo61.tsv` 等。请勿把生成物、地图导出、测试轨迹、缓存、工作目录或第三方图片提交到源码库。更换索引时，在不同绝对路径生成完整目录，验证后切换服务配置并重启进程。长期读者会在进程内短时缓存公开图片阻断表和步道块。

## 完整部署或选择区域

九区包采用同一时刻的 [中国](https://download.geofabrik.de/asia/china.html)、[日本分区](https://download.geofabrik.de/asia/japan.html)、[台湾](https://download.geofabrik.de/asia/taiwan.html)、[韩国](https://download.geofabrik.de/asia/south-korea.html) 和 [马来西亚、新加坡及文莱联合提取](https://download.geofabrik.de/asia/malaysia-singapore-brunei.html)。来源为 © OpenStreetMap contributors，采用 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/)。[regions.py](regions.py) 固定了 2026-12-25 的 URL 和 SHA-256。上游轮换归档后须从合规保存的相同文件复建。缺包时可只装基础索引，不会自动改用另一版本。

| 构建参数 | 地点原始行数 | 服务记录 | 道路边记录 |
|---|---:|---:|---:|
| china | 基础 873,807 | 14,210 | 96,170,743 |
| kansai | 102,851 | 7,421 | 8,364,803 |
| kanto | 132,171 | 16,343 | 11,703,267 |
| kyushu | 29,996 | 2,095 | 11,085,538 |
| chugoku | 24,830 | 1,568 | 6,847,184 |
| hokkaido | 19,050 | 2,223 | 3,682,367 |
| taiwan | 91,563 | 14,508 | 5,225,426 |
| south-korea | 161,512 | 7,851 | 13,891,762 |
| malaysia-singapore-brunei | 12,658 | 3,790 | 11,782,209 |

统计来自同快照的增量部署。各区地点按 ID 合并，最终总数不等于各行之和。道路边记录包括不同通行方向及区域边界重叠，不代表独立街道数。联合提取仅对新加坡市域开放地点索引，原始道路提取包含周边地区，不代表支持跨境行车。日本未覆盖全境。韩国有少量缺少可信行政边界或译名的地点未纳入。

可选的小规模部署实测如下，适用于先行评估磁盘用量。

| 区域 | 原始 PBF 字节 | 初版额外地点 | 初版服务记录 | 路网 SQLite 字节 |
|---|---:|---:|---:|---:|
| 中国 | 1,676,181,285 | 基础 873,807 | 14,210 | 1,396,087,808 |
| 关西 | 358,825,779 | 89,853 | 7,421 | 90,518,528 |
| 关东 | 533,520,497 | 117,069 | 16,343 | 124,900,352 |
| 台湾 | 340,228,451 | 91,523 | 14,503 | 57,892,864 |

在旅行服务的 `server` 目录执行。这里另建数据目录，避免覆盖正在运行的数据库。编译时需要 [pyosmium 4.4.0](https://pypi.org/project/osmium/4.4.0/) 和 [Shapely 2.1.2](https://pypi.org/project/shapely/2.1.2/)，服务运行时无需安装。建议构建临时空间留 25 GB 以上，路网压缩前的中间文件会大于最终结果。下方的下载脚本读取固定的公开地址并在写入后核对哈希。不向外部发送账号、行程或服务器配置。

```sh
set -eu
SRC=/srv/along/public-source
DATA=/srv/along/atlas-full-v6
STAGE=/srv/along/atlas-build-v6
CACHE=/var/cache/along-public
mkdir -p "$STAGE"
python3 -m venv "$STAGE/venv"
PY="$STAGE/venv/bin/python"
"$PY" -m pip install --only-binary=:all: osmium==4.4.0 shapely==2.1.2 Pillow
export OSMIUM_POOL_THREADS=1
"$PY" - "$STAGE" <<'PYTHON'
import hashlib, pathlib, subprocess, sys
from atlas.regions import REGIONS
for region, (url, digest) in REGIONS.items():
    out = pathlib.Path(sys.argv[1]) / (region + ".pbf")
    if not out.exists():
        subprocess.run(["curl", "--fail", "--location", "--proto", "=https",
                        "--proto-redir", "=https", "--retry", "2", url,
                        "--output", str(out)], check=True)
    with out.open("rb") as fp:
        if hashlib.file_digest(fp, "sha256").hexdigest() != digest:
            raise SystemExit(f"Unverified source file {out}")
PYTHON
regions="kansai taiwan kanto kyushu chugoku hokkaido south-korea malaysia-singapore-brunei"
set --
for r in $regions
do
    "$PY" -m atlas.regional "$r" "$STAGE/poi-$r" "$STAGE/$r.pbf"
    set -- "$@" --regional "$STAGE/poi-$r"
done
"$PY" -m atlas.build "$DATA" --root "$SRC" "$@"
for r in china $regions
do
    "$PY" -m atlas.survey "$DATA" "$STAGE/map-$r" "$STAGE/$r.pbf" --region "$r"
    "$PY" -m atlas.build_roads "$DATA" "$STAGE/map-$r" "$STAGE/$r.pbf" --region "$r"
done
"$PY" -m atlas.entries "$DATA" "$STAGE/china.pbf"
"$PY" -m atlas.verify "$DATA"
ATLAS_TEST_DATA="$DATA" "$PY" -W error::ResourceWarning -m unittest discover -s atlas/tests -q
"$PY" -m atlas.benchmark "$DATA" "$CACHE" "$STAGE/offline-report"
```

* 仅安装部分区域时，保留相应下载、`regional`、`--regional` 和地图任务。中国地点已在基础包中，无需调用 `regional china`。合并地点后按稳定 ID 去重，因此区域记录数相加略大于合并后的唯一条目数。
* 每区使用独立的地图工作目录。`survey` 必须在合并后的地点索引上运行。过早执行会遗漏服务记录。重建时换新的工作目录和新的输出目录。服务记录只保留可解析的公开字段，结果为 `services.sqlite` 和 `services.json`。
* `build_roads` 需要同区同版本的道路阻断表。完整路网与地名索引可独立重用，须保持来源、编译器协议与道路阻断规则一致。保留 `edges.json` 与 `edges.sqlite` 后可使用 `--stage pack` 重新打包。仅需局部道路时可加一个或多个 `--bbox 南纬度 西经度 北纬度 东经度`，例如 `--bbox 24.2 117.9 25.3 119.1`。按道路首点裁剪，区域边缘路径可能不完整。
* 只部署生成的 `DATA` 目录。中国增量位于其根目录，其他区域位于同名子目录。每区增量文件是两对同名 SQLite 和 JSON。缺失道路增量仍可在基础包支持的地区使用 `WA61` 步行图块和 `SI61` 同名街道索引。区域边界间不拼接路网。省略服务包时仍保留运营方链接和待核实状态。
* 验证需在切换前离线运行。四区地理包实测约 1.95 GB，九区约 2.56 GB，均不含可写图片缓存。回归样本、结果与覆盖边界见 [覆盖记录](COVERAGE.md)。

## 仅更新已有区域或添加区域

日文行政区除市外还匹配独立的町和村，不收录同名街区为独立市镇。韩国将边界和已复核市郡名配对，遇到与中国城市同名的情况保留国家前缀。下例将旧关西的地点增量写入新目录，保留已有 ID、坐标、旧名称和其他区路网。复用索引须有同一版本的节点索引及校验文件。没有旧索引时省略最后的复用参数。

```sh
"$PY" -m atlas.boundaries kansai "$STAGE/kansai.pbf" > "$STAGE/kansai-admin.json"
"$PY" -m atlas.regional kansai "$STAGE/poi-kansai-next" "$STAGE/kansai.pbf" \
    --reuse-index "$STAGE/poi-kansai"
"$PY" -m atlas.extend "$DATA" "$DATA-next" --augment --regional "$STAGE/poi-kansai-next"
"$PY" -m atlas.verify "$DATA-next"
```

* `--augment` 只接受与原区来源和时间完全一致、覆盖行数不减的第二版编译结果。已存在的记录仅在名称、城市、区县、坐标和类别全部一致时增补搜索词。给新区域追加多个 `--regional` 即可，无需增量参数。需要替换过期源数据、删除错误记录或同步全量营业字段时，使用首次部署流程创建独立完整副本。
* 增量复制原路网和原服务字段，新地点可能缺少营业字段。新区域按前面的顺序在新目录构建 `survey` 及 `build_roads`。`--link-readonly` 只适合永不原地修改的同一文件系统资产。默认复制文件，地点库始终独立复制。
* `entries` 对照中国区原始 PBF、地点目录和地图摘要，只接受同一个 OSM 节点同时属于景区边界与双向步行路网的有方向标记门点。已有官方门点优先。`entries.sqlite` 及 `entries.json` 共约 21 KB。数据库还可选收录独立核验的三亚湾绿道片段。旧版没有绿道表时正常降级。

## 调用

```python
from atlas import Atlas

atlas = Atlas(data_dir, cache_dir, online=False, media_url=public_https_media_url)
where = atlas.place("开元寺", "泉州", district="鲤城")
poi = where["point"]
outline = atlas.inside(poi, minutes=90)
pictures = atlas.photos(poi, limit=2)
hours = atlas.facts(poi, visit_date="2027-01-03")
nearby = atlas.place("西街", "泉州", near=poi)
leg = atlas.route(nearby["point"], poi, "walk")
costs = atlas.matrix([poi, nearby["point"]], mode="walk")
```

所有输出可直接 JSON 序列化。时间戳 `checkedAt` 是本次调用的 Unix 秒。地图数据日期见 `snapshotAt`，实景授权核验时间见 `sourceCheckedAt`，时间不同。原始 WGS84 经纬度单独保留，`geometry` 顺序为 `[纬度, 经度]`。不接收 GCJ-02、BD-09 或未声明坐标系的线路端点。部署者应对每次路网、图片和日期查询分别持久化回执。

| 操作 | 成功和降级 |
|---|---|
| `place(name, city, near=..., kind=..., district=...)` | 仅 `matched` 有高置信 `point`。同名跨城、分店、馆区、站别、近似名称分别返回 `ambiguous`、`suggested`、`missing` 及原因。候选最多五个。前后两站可作为 `near=[p1,p2]`。大区域、街道、服务点和出入口分别保留角色。 |
| `route(p, q, mode, avoid_steps=False)` | `routed` 含实际图上的测算距离、投影误差、方向、路况标记和估算分钟数。更换端点时带 `fromPoint` 或 `toPoint`。无路网时 `schematic` 仅有两点顺序和直线距离，路长和时长均为空。`missing` 无可绘制几何。 |
| `matrix(points, mode)` | 2 至 8 个地点的有向矩阵，默认 6 秒软时限。对角线为空，未连通项不折算为零分钟。 |
| `inside(p, minutes, avoid_steps=False)` | 只用有父级证明的园内节点、逐条引用的官方导览或同名街道连续路段。成功时所有相邻节点之间都有真实步道。`suggested` 仅提供局部节点。厕所、补给、休息点在 `facilities`。无证据返回 `missing`。 |
| `photos(p, limit=3)` | 最多五张。每张包含 `url`、`thumbnail`、`sourceUrl`、`title`、`author`、`license`、`licenseUrl` 和 `modifications`。缺失或临时失败使用无图布局，图片重试可独立执行。 |
| `facts(p, visit_date, evidence=...)` | 保留常规信息、适用日期、时区、查证主题、来源和过期时间。常规资料 `provisional`，未知 `unverified`，均应重新查询。仅受信服务端搜索查到的特定运营方和特定日期证据才有资格标记 `verifiedTopics`。 |
| `enrich(plan, checkpoint=..., deadline=...)` | 不改原文的便捷批量接口。支持按项回调、60 天、300 项和默认 45 秒软时限。回调异常向外传播，便于任务暂停。生产端也可以逐步调用上述方法自行设置检查点。 |

`deadline` 为本进程 `time.monotonic()` 的绝对时间。单次线路默认 2.1 秒，园内 2.25 秒。图上限 115,000 条边。步行按每分钟 60 米、骑行 200 米、驾车 350 米透明估算。公交、轮渡、列车班次必须另外核对。用户实际到场时应按运营方、现场指引和有资质的导航服务执行。

### 位置精度和路线范围

| 字段 | 客户端处理 |
|---|---|
| `precision=building` | 仅楼宇。保留原请求的 `anchorFor` 标题、楼宇实名、`anchorSourceUrl` 和原因。禁止将楼宇照片或营业时间显示成店内信息。酒店名用于用餐时不推定具体餐厅。 |
| `precision=street_corner` | 有依据的街口步行参考位置。外观、楼内位置和过街方法另核。 |
| `precision=street_frontage` | 只量算沿街或绿道节点之间的步道。正定寺院门外和三亚湾绿道示例均排除没有道路证明的过街及入楼路线。 |
| `precision=road_connection` | 精确共用节点的车行道路，不保证路口可以停车或接送。肖旗港未计入车程的人行步道另列 `footDistanceM` 和 `footDurationMinutes`。 |
| `precision=pickup_reference` | 只用于离开机场的出租车估算。`distanceRangeM` 和 `durationRangeMinutes` 来自实际候车点路径，主路线说明写入 `assumption`。`alternatives` 为其他起点及其里程与时间。 |

当端点经过调整，地图只画 `geometry`，优先标记 `fromPoint`、`toPoint`，同时显示 `assumption`。绝不连接名义中心、封闭水面、天桥上下两层或没有可用道路的两端。投影偏移 `startOffsetM/endOffsetM` 未计入路程。路线与区域内导览保留受限时间和条件，西岛往返牛王岭只适用于确认两程均使用冬季码头且预留时间足够的情况。文字导览 `guideSteps` 与整段可核算几何分开。只返回建议时，不能将渔村、景点、购物或接驳组合计作连续步道。

## 私密性与媒体

默认 `online=False`，地点、道路、时效和园内均仅用本地公开资料。若已设置 `cache_dir` 和 `media_url`，图片采用 `<media_url>/<sha256>.jpg`。反向代理只允许读取 `cache_dir/media` 内 64 位小写十六进制文件名加 `.jpg` 的单个文件。禁用目录列出、脚本和重定向。客户端展示图片时应可访问原图来源、作者、授权链接、标题和缩放裁切说明。缓存只接收原始获准公开缩略图。

`online=True` 只查询可信公共 QID 或 [人工审核表](curated.py) 中已经核对城市、地点名、地理 ID、文件名、Commons 文件 ID 和原图摘要的公开文件。多个实例使用同一缓存目录，跨进程共享 SQLite 访问节流。Wikimedia 请求使用带项目联系地址的 User-Agent、maxlag、站点退避和负缓存。单次查图软时限 6.4 秒。绝不直接提交原始地点查询、行程、用户图片、备注、令牌或精确坐标。禁止在生产端把模型生成或用户输入的任意链接作为 `evidence`。来源必须来自服务端已确认的真实检索结果。详见 [来源、许可与边界](SOURCES.md)。

预热和回归测试使用公开地标，不读取用户任务。先指定本部署的公共图片域名，确保 HTTPS 代理仅服务上述内容寻址路径。可先离线运行查看缺项。

```sh
MEDIA=https://media.example.org/along-travel/media
"$PY" -m atlas.prewarm "$DATA" "$CACHE" --media-url "$MEDIA"
"$PY" -m atlas.prewarm "$DATA" "$CACHE" --media-url "$MEDIA" --online --pause 5
"$PY" -m atlas.prewarm "$DATA" "$CACHE" --media-url "$MEDIA" --samples
"$PY" -m atlas.prewarm "$DATA" "$CACHE" --media-url "$MEDIA" --samples --online --pause 5
"$PY" -m atlas.benchmark "$DATA" "$CACHE" "$STAGE/public-report" --media-url "$MEDIA" --probe
```

默认预热只使用核对过的图库清单。`--samples` 改用基准集的 217 个公开名称，按相同逻辑优先读取内置图片和已有正负缓存。遇到同一地点别名，每轮最多发起一次补充查询。`requested` 和 `readable` 都按样本计数，`attempts` 是本次新查询的地点数，`offline` 是尚未尝试的可查项。请串行执行两个预热命令，完成后再独立离线复核。

预热器跳过已确认且可读的记录。遇站点限流时返回 `yieldSeconds`。等待上游允许的时间后可重跑同一命令，禁止增加实例绕过退避。可以用 `--limit 5` 做小批量首测。基准报告的 `unreadable` 表示本地损坏或署名不完整，`uniqueUrlFailure` 仅在实际启用 `--probe` 时有意义。基础场景默认离线，追加 `--online` 才会查询外部媒体。

