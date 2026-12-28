# 旅行编排 HTTP 协议 v1

生产入口为现有 HTTPS 站点的 `/along-travel/v1`。本文的路径都相对于这个前缀，服务进程内部的同一路径以 `/v1` 开头。单次模型任务继续使用 [原任务协议](../TASKS_API.md)。实现与可运行示例见 [API](travel/api.py)、[事务](travel/store.py) 和 [集成测试](tests/)。

## 身份与提交

1. 首次在设备端生成 32 个随机字节，以 64 位小写十六进制保存为 `X-Client-Token`。它是机密，不能使用设备序列号、手机号、会话号或旅行名称。每次请求携带已有服务的 `Authorization` Bearer。仅健康检查无需认证。
2. 以这两项凭据向 `POST /enroll` 发送 `{}`，得到 `accountId`、`accessToken`、`retentionDays`。后续请求还须以 `X-Travel-Authorization` 携带原样的 accessToken。同一绑定重复登记返回同一身份。不同设备即使使用同一网关密钥，也不能互读。切换密钥时先隔离本地缓存。不要记录这些请求头。
3. 提交前持久化用户许可、完整请求和独立随机 `Idempotency-Key`，并以 `session-id` 传入与正文相同的 `sessionId`。键长 8 至 128 个字符，允许 ASCII 字母、数字和 `_.:~-`。每次用户新操作分配新键。创建或控制命令断线重试用原键、原内容。单段补查遵循下文的短期复用规则。同一创建键或同一任务下同一命令键换内容会返回 409。
4. 所有 POST 使用 UTF-8 JSON 对象，设置 `Content-Type: application/json` 和准确的 `Content-Length`。不接收重复字段、分块或压缩请求体。用户未授权时不要为其添加附件、外部搜索或路线查询。创建任务最多 24 MiB，控制命令最多 24576 字节，登记、撤销身份及单段补查最多 1024 字节。服务器回复带 `Cache-Control: no-store`。

一个不含附件的 `POST /plans` 请求示例

```json
{
  "sessionId": "sample_0001",
  "question": "南京一日，带行李，傍晚从南京南站出发。下雨时优先安排室内。",
  "date": "2027-03-26",
  "intent": "plan",
  "model": "auto",
  "search": true,
  "routes": true
}
```

只在收到 202 或找回同内容对应的 200 和任务 ID 后显示可关机。附件、工作流和首条事件均已提交。若上传超时，状态仍不确定，重试原提交或查询列表。上传中的请求不能作为服务器已接收的依据。

| 字段 | 约定 |
| --- | --- |
| `sessionId`、`tripId`、`baseVersion` | 第一个必传，其余可选。1 至 96 个 ASCII 字母、数字、下划线或连字符 |
| `question`、`date` | 必传。去首尾空格后 1 至 125000 字符，日期格式 YYYY-MM-DD |
| `intent`、`model` | 默认 `plan` 和 `auto`。支持 `revise`、`preview`，也可显式指定 `gpt-6.3-astra`、`gpt-6.2-sol` 或 `gpt-6.1-sol` |
| `search`、`routes`、`refresh` | 默认均关闭。仅 `search=true` 和 `routes=true` 同时成立时开启路线与增强工具。`refresh` 只影响本次资料核验，不会重复提交任务 |
| `base` | 改程所需日程快照。1 至 366 天，每天有唯一的整数 `dayIndex`（1 至 366）和最多 256 项 `items`。各项需非空 `title`、全行程唯一的 `id`（格式同 `sessionId`），可带布尔 `locked` 标记，编码长度小于 1100000 字节 |
| `notes` | 最多 32 篇，标题最多 240 字符，正文合计最多 360000 字符。支持 `title`、`text`、`url`。至少有正文或链接。仅保留受支持的小红书来源、路径，剥离查询串和片段。读原文的条件见下文 |
| `images` | 最多 48 张 JPEG data URI，每张 Base64 解码后的文件为 100 字节至 8 MiB，边长 16 至 8192 像素，单张最多 1200 万像素，按原始文件去重后合计最多 7500 万像素。全请求 24 MiB，归一化后还需预留 128 KiB。详见 [输入处理](travel/input.py) |

### 检索授权与按需查询

启用增强工具后，规划器可按行程需要查地点、入口、路线、逐日天气和运营公告。远途可以直接按出发地、目的地和旅行日期比较铁路、航班与公开票价，不要求旅客先报车次或航班号。单班动态核验使用旅客或所选票据提供的航班号。票价、余票和首末班仅在相应来源、日期、区间有依据时展示。工具可用性随服务配置、供应商覆盖和额度而变，任务不依赖单一新增接口成功。

`notes` 中的文字可直接用作用户选材。仅在用户要求读取、未明确禁止、云端只读服务可用且已选链接没有正文时，服务才可按选材序号尝试读取支持的笔记。客户端不传第三方账号、登录会话、短信口令或供应商密钥。铁路、笔记、地图等调用留在服务端，没有开放任意转发或直接向客户端暴露 MCP 的端点。

## 同步和成稿

| 请求 | 响应与客户端行为 |
| --- | --- |
| `GET /health` | API 与两个工作进程心跳正常时 200，否则 503。地图和媒体另做部署巡检 |
| `GET /plans` | 当前身份的 `plans`，按插入顺序倒序，每页 25 条。继续请求 `?before=<next>` 到 `next` 为 null。不要用秒级时间作游标 |
| `GET /plans/{id}` | 最新状态、阶段、版本、进度、时间、许可、结果存在性及摘要 |
| `GET /plans/{id}/events?after=0` | 同时返回当前状态、最多 100 条事件、`next`。按 `seq` 升序去重，序号跨任务共享，允许有间隔。落盘后推进游标。空页保持游标，满页立即补拉 |
| `GET /plans/{id}/result` | 返回已落盘的结果。没有可读稿时为 409。读取、刷新和重连不触发模型生成 |

任务 ID 是 `pln_` 加 32 位小写十六进制。`created_at`、`updated_at` 和事件 `ts` 为 Unix 秒，`progress` 为阶段说明。事件字段有 `seq`、`ts`、`type`、`version`、`message`。控制和进度都以服务器为准。`hasResult` 表示已有可读内容，可能是中间稿或停止前的文字。最终采纳前核对 `status=completed`、`complete=true`、相同 `version`、`digest=resultDigest`、天数和项目有效性。晚到的旧版本必须丢弃。同版本可能从阶段稿变为终稿，仍须核对摘要和完整标志。摘要是 `plan` 的有序紧凑 UTF-8 JSON 的 SHA-256，序列化方式见 `store.fingerprint`。来源、攻略正文和用量另存，摘要仅覆盖行程。新版本需保留用户的本地改动，冲突交给用户选择。

### 结果中的资料与用量

- `plan.days[].items[]` 是行程项目。`guide` 是攻略正文，`notes` 是待核事项，`changes` 是本次调整，`movedToPool` 可记录移入待安排清单的项目。`sources` 与 `checkedSources` 分别表示引用和另行查看的资料。部分稿或早期结果可能只含其中一部分。
- 可选 `weather[]` 按地区给出 `days[]`，含当地 `date`、`lowC`、`highC`，可能另有 `day`、`night`。和风分时段降水 `dayPrecipMm` 为当地 07:00 至 19:00，`nightPrecipMm` 为当地 19:00 至次日 07:00，两者不能相加当成自然日总量。Open-Meteo 的 `precipMm` 使用自然日口径，单位均为毫米。日预报不能推断具体时刻、景区微气候或预警。
- `usage` 的模型统计按任务累计，包含补充和撤回前已经发生的调用。`calls` 记录各轮，`unknown` 统计未确认用量的次数，`uncachedInput`、`charge` 为 `null` 时表示未取得可核对的数值。费用仅采用明确结算且币种一致的账单。不能用未上报的费用推断免费。
- `usage.dispatch` 是发布该稿时本版本的工具统计快照。`attempts[]` 按 `provider`、`endpoint`、`kind`、`outcome` 汇总 `attempts` 和 `units`。`decisions[]` 按供应商、端点与结果汇总次数 `n`，包括缓存和未发出的决策。`externalBalance=null` 表示无法从本服务推断账号余额。手动补查不会改写已发布的统计。
- 可选 `usage.dispatch.edges[]` 以 `legId` 与 `mode` 关联最终站间查询。`tool` 记录是否进入工具，`memoized` 记录是否沿用任务内已有结果。仅在能准确归属时附带该段的 `attempts` 与 `decisions`。缺字段或缺记录表示未知，空数组表示该次观察没有相应记录。`edgesIncomplete=true` 提示明细被截断。尝试次数、资料服务有效返回、行程绑定和 Android 显示应分别判断。

### 8.5.2 规划追问和景区游览

- 等待补充的任务可以携带 `clarification`。其中 `questions` 有 1 至 6 个问题，包含 `title`、`kind`、`hint` 和至多 6 个 `options`。类型有 place、date、time、count、budget、one、many 和 text。可选的 `schedule` 是日期和安排组成的二元数组列表。旧任务仍能以文本补充。
- 通过原补充接口一次提交 `text`，可同时发送整数 `answerTo` 指向所见版本。状态或版本已改变时返回 409 和 `question_changed`。仅在用户提交后继续规划。
- 项目可附带 `visitSteps`，用于记录景区内按顺序游览的点位名称和看点。它们不创建新的日程站点，模型输出不能用作地图坐标、路网或实测耗时。

### 8.5 异步配图

`POST /plans` 在 `search`、`routes` 同时为真时接受可选字段 `media`。省略时沿用旧版流程。`real` 只选实景，`illustrated` 在支持自动插画的部署上允许补充示意图。只有经用户授权、无私人资料的新计划才可申请后者。已有行程、基础版本、附件、笔记、修订与预览请求按 `real` 处理。已在成稿中的实景继续保存在对应条目，后续补图不改动正文、版本或地图摘要。

- `media=complete` 启用逐景点补图和图片分开下载。符合条件的公开景点优先选实景，缺少优质实景时复用或生成示意图，不设张数上限。是否继续外呼仍取决于授权、服务可用性和计费结果。多个计划共用同一绘图请求时只派发一次。
- 若有待处理图片，任务状态附带 `albumState` 和 `albumSerial`。前者取 `queued`、`working`、`paused`、`cancelled`、`done` 或 `failed`。后者是配图回执的序号，不能与规划事件游标混用。没有配图任务时两个字段均可缺省。
- `GET /plans/{id}/album` 使用原有身份，返回 `id`、`version`、`digest`、`serial`、`state` 和 `entries`。接收方匹配计划、版本、成稿摘要与序号，再核对每一条的 `rows`、`pointId` 与 `layout`。已被编辑、撤销、删除或与地点不符的回执不得应用。无对应回执时返回 404，可继续阅读和采纳原稿。
- `kind=photo` 指向有来源的实景，按原协议校验文件及授权。`kind=illustration` 提供 `label`、`purpose`、`model`、`mime`、尺寸、`sha256` 和 Base64 的 JPEG `content`，可包含用量与缓存信息。字节、解码、实体与用途须全部通过校验。放大、离线和分享均保留“AI 示意”，不得用于现场识别、路线或票据。`kind=missing` 携带简短原因码。降级时优先保留已有的可用实景。
- 分开下载的示意图使用 `GET /plans/{id}/album?image=<sha256>&digest=<digest>` 取回 `content`。按计划、版本、摘要与图片哈希校验。下载中断只补取缺少的内容，不能用再次派发绘图代替下载重试。
- `POST /plans/{id}/album` 使用独立的 `Idempotency-Key` 和不超过 1024 字节的 JSON。只传 `version`、`digest`、`action`，操作为 `pause`、`resume`、`cancel` 或 `fill`，返回任务状态。`fill` 用于用户明确同意为旧成稿的公开景点补图，仍需原有检索、路线和当前授权。已有优质图片和绘图扣费结果不明的地点不再派发。版本过期、重复键内容不同或状态不允许时返回 409。已发出的绘图请求仍可能计费。停止补图不撤销已采纳的行程。
- 补充要求会冻结原版本的配图回执。撤回补充时还原匹配的图片，原来未完成的队列恢复为暂停，只有用户继续后才能派发。已发送但无确定回执的请求不自动再次派发。

### 8.0 站间交通回执

目标站的 `route` 描述从同日上一站到本站的接驳。`legId`、`previousId`、`nextId` 绑定有方向的相邻访问，起终点见 `origin`、`destination`，有出入口时核对 `fromPointId`、`toPointId`。有车票的行程进入上车站，离开时从下车站衔接。若 `entryReference` 或 `exitReference` 为真且对应点 `role=VISITOR`，`precision=forecourt` 表示具名广场，`visitor_centre` 表示游客中心。按集合点标示，至实际入口的步行仍需另计。车站内用餐的 `precision=station_meeting` 只定位到已核实的车站集合点，不能代替餐厅位置、店铺照片或内部走法。未确认的入口、同站换乘提示和示意直线不可冒充路网里程。

| 字段 | 读取约定 |
| --- | --- |
| `status`、`mode`、`evidence` | 仅 `routed` 进入路线校验。`schematic` 或其他不可用值保留站点和核对提示。`mode` 可取 `walk`、`bike`、`drive`、`transit`、`taxi`。 |
| `provider`、`source`、`sourceCrs`、`crs` | 区分提供方、来源说明、原坐标系与返回坐标系。路线坐标按 WGS84 的 `[纬度,经度]` 读取，避免二次转换。 |
| `distanceM`、`durationSeconds`、`durationMinutes` | 以米、秒、向上取整的分钟记录。`timeResolution=minute` 表示原始信息仅精确到分钟。`checkedAt`、`validUntil` 用 Unix 秒，过期展示须明确标记。 |
| `timezoneId`、`departureAt`、`arrivalAt` | 按上一站离开地点的时区和带偏移时间核对，跨时区、跨日按绝对时刻计算。请分别核对 `latestDepartureAt`、`reserveMinutes`、`safetyMinutes` 与 `shortByMinutes`，修改出发时刻或票务条件后须重新评估。 |
| `geometry`、`roadGeometry` | Atlas 路网沿用 `geometry`。其他供应商的步行、骑行、驾车及驾车估算的打车轨迹使用 `roadGeometry`，避免被 7.0 当成 OSM。8.0 兼容早期使用 `geometry` 的已绑定回执，同一层同时出现两字段时不绘制。空轨迹不可补画直线冒充实际走向。 |
| `segments[]`、`timeBasis` | 公交按顺序读取 `walk`、`metro`、`bus`，逐段可含 `line`、`direction`、`boarding`、`alighting`、`stops`、`entrance`、`exit` 及独立 `geometry`。`query_time` 是查询时参考，`departure_filter` 已按出发时刻筛选，均需核对当日运营。 |
| `transitFare` | 仅有明确全程报价时附带。`currency=CNY`，`minor` 是 1 至 5000000 的整数，单位为分。支持百度地图 `query_time` 及高德地图 `departure_filter`，时效随主回执。过期金额只作历史参考。不可用单段票价、最低价、通行费或出租车报价推算。 |
| `taxiEstimate` | 可含独立的 `provider`、`checkedAt`、`validUntil`、`distanceM`、`durationSeconds` 和 `fares[]`。`currency=CNY` 时 `minor` 为分，`period` 为可选适用时段。早期同供应商报价可沿用主回执的来源及时间，跨供应商报价独立核验。无有效金额时留空，不能用通行费代替。 |

先核对原始摘要，再读取兼容字段。7.0 原稿可继续查看，缺少 `legId` 时不补造查询权限。损坏的局部轨迹不影响打开行程或查看其他已确认的交通段。更换地点或顺序后不得按同名站点复用回执。

### 按需核对一段交通

`POST /plans/{id}/segment` 使用原任务的 `Authorization`、`X-Client-Token`、`X-Travel-Authorization` 及新生成的 `Idempotency-Key`，请求体为不超过 1024 字节的 UTF-8 JSON。只接受本人当前安装授权下、仍在保留期内、已完成且原任务允许检索与路线查询的版本。身份失效、旧版本被后续补充或撤回替代、任务删除后，原回执均不能再查询。

```json
{
  "version": 3,
  "digest": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  "legId": "leg_0123456789abcdef012345",
  "mode": "taxi",
  "refresh": false,
  "departureAt": "2027-05-01T10:00+08:00"
}
```

- `version` 和 `digest` 取当前成稿的版本及 SHA-256 摘要，`legId` 取目标站 `route.legId`。服务器从该版相邻两站提取已确认的公开出入口，下车后从下车点出发。接口不接收地址、经纬度、指令或供应商参数。
- 可选的 `resolveAccess` 只接受 `true`。原段无实测时，服务端可为没有指定门的区域查找同一地点、同方向的公开接入点。仅对替换的一端，在返回的 `route.resolvedAccess` 中用 `origin` 或 `destination` 绑定原景点 ID。客户端复核原始站点、接入点和路线摘要后按段保存，不改成稿。仅供步行的节点不能用于其他方式。
- `mode` 取 `walk`、`bike`、`drive`、`transit` 或 `taxi`。`departureAt` 可省略，默认使用原稿离站时间。改过时间时传1970 至 2100 年的当地 ISO 8601 时间，精确到分钟，带与出发地一致的偏移（UTC 可用 `Z`），无出发时刻传 `null`。离站时刻改变后不沿用原稿的最晚出发提醒。
- 已核实街道的原生步行路网无法连通或没有覆盖时，增强模式可按相邻站方向查询街道步行点。只有查到可用步行路线，才会在对应站的 `entryPoint` 或 `exitPoint` 写入 `role=STREET_POINT`、`precision=street_node`、`pedestrianOnly=true` 和原街道的 `parentId`，并标记对应的 `entryReference` 或 `exitReference`。保留原街道位置。进出接驳点可能不同，街内步行与停留另计，不能据此确认门店或正式出入口。此类回执只能按 `walk` 复查。其他方式返回 422，需另选适合该方式的起终点。
- 切换方式时先复用有效回执，确需查询才传 `refresh=false`。手动刷新传 `true`，同一安装、任务、版本、回执、请求体及可用工具条件下，有效结果在 15 秒内可复用。并发相同请求短暂等待已有查询，未能取得回执时返回 429。预算、并发、冷却和权限检查始终生效。每次新操作使用新的幂等键，同键换参数返回 409。已经登记的同键在可复用回执失效后返回 409 `segment_refresh_required`，不自动重放可能已计费的请求。超时保留原稿，用户可再次点按。
- 成功响应包含 `id`、`version`、`digest`、`route` 和 `routeDigest`。后者按成稿同样的规范化 JSON 对 `route` 求 SHA-256。只有 `route.status=routed` 代表已取得路线，示意或不可用结果保留原稿并提示核对。出租车专属估算优先，`basedOn=drive` 时按驾车估算车上时间并另留等车时间。金额仅使用有效 `taxiEstimate`，报价来源与时效独立校验。
- 请求格式错误返回 400，身份或授权失效返回 401、403，任务或路段不存在返回 404，版本、权限或幂等冲突返回 409，地点或时区需核对返回 422，并发或频率受限返回 429，服务不可用返回 503。此操作不创建新规划任务，不调用生成模型，不改写云端成稿、已采纳旅行或提醒。

## 编辑地点时查找候选

已授权安装可在编辑地点时主动发送 `POST /v1/places`，使用与本机查看云稿相同的三项身份凭据。请求体最多 1024 字节，只允许 `name`、`city`、`kind` 三项。类别是公开站点类型，不明确时给空字符串。不要提交照片、门牌、联系人、备注或其他行程内容。

```json
{"city":"北京","name":"景山公园南门","kind":"SIGHTSEEING"}
```

- `status=choices` 返回一到六个 `candidates`。每项包含 `id/name/city/district/lat/lon/crs/source`。坐标统一为 WGS84。展示名称、地区和来源，只有用户点击后才回填，最终保存仍需确认。修改输入、离开编辑器或授权变化后丢弃旧结果。
- `status=missing` 表示没有可供选择的候选。非法字段、身份未通过、限流与服务暂不可用分别处理为 400、401/403、429、503。页面保留手动填写选项。
- 此接口不创建行程、不调用模型，也不登记命令。服务端复用地图主备、缓存、并发与预占账本，按安装隔离查找记录，同一安装每个 UTC 整点小时最多预占 60 个外部单位。撤销授权时清除查找缓存，已发生的额度记录仍保留。旧客户端无需请求新端点。

## 控制命令与清理

以下任务命令均为 `POST /plans/{id}/{命令}`，带独立幂等键。网络不可用时在本地写明尚未送达。不要因切换会话、离开界面或断线自动发出命令。

| 命令 | 正文 | 服务器行为 |
| --- | --- | --- |
| `pause` | `{}` | 阻止派发新工作。在途步骤可收尾，`pause_requested` 后转 `paused`，若已完成则显示真实结果 |
| `pause` | `{"interrupt":true}` | 中断未确认步骤，保留已完成部分，恢复时未完成调用可能重复计费 |
| `resume` | `{}` | 恢复已暂停任务或具有有效恢复点的部分稿、等待态。无可恢复点时需补充要求 |
| `supplement` | `{"text":"第三天少走路，已订票不变"}` | 单次最多 4096 字符，累计 32000。保存快照、增加版本并使旧在途结果失效。暂停中补充仍保持暂停 |
| `undo` | `{}` | 恢复上一次补充前的快照并增加版本。完整稿直接可读，未完成状态回到暂停。累计用量不倒退 |
| `cancel` | `{}` | 停止后续工作，撤销在途派发的写回资格，保留已有稿，无法撤回上游费用 |

`DELETE /plans/{id}` 删除终态任务，活跃任务需先停止。`POST /revoke` 携带 `{}` 撤销该身份并删除其云端任务，具有破坏性。两者均应由用户明确触发。已删除的提交键会保留七天的防重标记。七天未更新的暂停、等待或结束任务会被清理。请在过期前将需要的行程采纳到本机。

`queued` 与 `running` 表示已排队和执行中，`stopping` 等待停止收尾，`cancelled` 已停止。`waiting` 说明需处理缺少的输入或恢复条件。`partial`、`failed`、`unknown` 应分别提示部分可用、失败、上游结果未知。不能因连接消失或迟迟没有文字而重发一次付费请求。错误响应通常为 `{"error":"错误码"}`。400 检查请求体与头字段，415 检查内容类型。对 401 或 403 停止同步并检查本机身份，跨用户查询返回 404。409 先读回状态，410 表示已删除的提交，413 应减小资料，429 和 503 遵循 `Retry-After` 并退避，507 由管理员排查容量。每身份最多 8 个活跃任务，全局最多 48 个。
