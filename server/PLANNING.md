# 沿途 9.0 规划调用路径

新规划和修订在同一任务中按缺口获取证据。模型可以决定何时按城市和日期比较铁路、航班、天气和时效信息。当前的地点与站间查询通过 `travel/discovery.py` 编排，由 `travel/quota.py` 在派发前做缓存、并发、用量和冷却判定。用户主动编辑时的公开地点查询由 `travel/places.py` 处理，单段更新由 `travel/segment.py` 处理。两者共享供应商额度，不会另外创建模型任务。

地点、坐标与出入口的核对独立于路线选择。缺少关键条件、没有可用路线或供应商中断时继续原有成稿流程，保留未核实项。单段建议要经过用户确认，再检查当前版本、端点与时间，避免迟到回包覆盖后续编辑。

Android 路径从 `app/src/main/java/com/example/tripexecutor/` 起算，服务端路径从 `server/` 起算。请求与回包字段见 [API.md](API.md)，运行与恢复见 [README.md](README.md)。

| 路径 | 谁推进下一轮 | 断开后的行为 |
| --- | --- | --- |
| 离线整理、即时对话与旧版多轮规划 | 本机视图模型、会话及工具 | 已写入的对话和草案可恢复。未完成的本机调用可能中断 |
| 旧版 `/v1/tasks` | 通用队列执行一次已提交的模型请求 | 按原任务取回。没有独立的旅行工具循环 |
| 7.0 `/along-travel/v1/plans` | 独立旅行服务的规划与执行进程 | **被服务端接收后**，取回页面、手机和桌面均可离线。回执未确认前仍要联网核对 |

## 9.0 规划与核实

普通偏好可以采用可修改的假设，不用为了口味、早起时间等问题让任务长期等待。必要出发地或不可替代的日期缺失时只补缺口。历史偏好不作为这次已购或必须保留的事实。证据记录区分逾期、已查、缺失和候选。确切入口和出发时段缺失时保留待核条件，不将两站的时间差写成路程。

`travel/context90.py` 整理历史工具结果，`travel/reading.py` 保留来源与地点的关系。网页和地图同时启用时，鼓励在同一轮收集互不依赖的关键接驳、班次与预报，再按资料缺口补查网页。依赖出入口、临时公告和转乘条件的查询仍可分批。请求体缩小不代表模型费用等量下降。核对账单时分别统计有回执的输入、缓存输入、未缓存输入、输出、搜索和工具调用次数，保留未知成本。

`research.paused_groups` 按查询类别记录连续无新增资料的情况。达到两轮时暂时关闭相关工具，用已有证据继续成稿。其他类别有新线索时仍可补查。若下一轮只要求已经关闭的工具，`Step.begin_tools` 保存检查点与已有可读内容并暂停，避免后台反复计费。用户选择继续后仍保留关闭范围，新的模型调用可能产生费用。

旧任务在 `input.scope_preferences` 中分开历史参考和本次要求。`executor.queued_compose` 仅在派发前调整旧请求的首条用户输入和失效的来源工具声明，不改写原提交签名。之前的授权与本次明确要求须同时满足，恢复任务无法新增读笔记或查询航班的权限。

`travel/preflight.py` 在原结果之外记录授权与复核。`service.py` 的规划进程分别运行 `Planner`、`AlbumWorker` 和 `PreflightWorker`。停止规划、取消图集和停止复核各有独立操作。复核派发前记录已尝试，恢复后不重复发送结果不明的项目。Android 的 `DepartureMonitor` 和 `DepartureProtocol` 按授权、行程修订、当地日期与资料时效决定是否提醒。各能力的控制命令见 [HTTP 协议](API.md)。

## 8.5 的关键路径

- 简单的“晚了 10 分钟”“多逛半小时”由 `QuickChange.clockRequest` 识别，复杂条件仍进入助手。两个改程入口共用 `Book.adjustDay`，在本机扣除接驳、进站与额外预留。先用空档，再保留最短停留，未采纳不写入。已经开始的站点保留事实，相关接驳的离开时间可另记。改动以 `Delta` 组提交。涉及票务、后续实付、同字段编辑和过期路段时由 `ChangeSafety`、`UndoConnections` 与 `PlanHistory` 核对。历史为本机的计划快照，恢复时合并实时记录。
- 云端将相邻路线批次拆成独立的计费项，按已确认的实体、时窗和方向复用。见 `research.expand_routes`、`gap_key`、`progress`、`discovery.TravelTools` 和 `quota.Broker`。同一缺口连续两轮无新增事实便停止尝试。新的目的地或时窗可继续。里程与几何保留给客户端，模型使用短摘要。成稿核对可用 `timing.propose` 做确定性小范围修正。
- `Step.save` 将可选补图队列与成稿一同持久化。`AlbumWorker` 独立领取，先查实景，然后按权限、质量、缓存与额度决定是否请求网关绘制。回执与成稿分开同步。Android 的 `CloudSync`、`CloudVault`、`CloudAlbum` 和 `CloudResources` 核对版本、地点、图片和来源。手动绘图仍走原有入口。
- 站间行以 `SegmentLink.display` 的当前路段为准。旧稿有有效回执时直接读取，未定位或时窗失效时显示待核或明确说明参考时间。分段决定公交、地铁和混合换乘的文案，查询仍使用统一的公共交通类别。列表与详情的余量、地图估时和计划预留分开计算。

## 普通输入与资料入口

- `ui/HomeSurface.kt` 的 `planWish`、`ui/Launch.kt` 的 `Create`、`Assistant` 进入 `ui/Studio.kt` 的 `open → ask`。全程、当天与单站从 `MainViewModel.openAssistant` 传入范围。`JourneyPanels.kt`、`JourneyConnections.kt`、`JourneyGuide.kt` 和 `Editor.kt` 的地点、交通、停留与收藏快捷操作也调用 `studio.open`。
- `MainActivity.handleShare` 接收文字、图片与文档。`ui/NoteImport.kt` 的 `noteParcel`、`NoteImportButton`、`ReviewNotes` 核对多篇资料和追加目标。`CloudComposer.kt` 的 `noteLinks` 处理输入框链接。`CloudUI.kt` 的 `CloudNotes`、`CloudImages`、`CloudPermission` 和 `PlannerPermissions.kt` 控制提交范围。授权后 `ui/ImageSlices.kt` 的 `prepareImages` 处理已选择的图片。仅有链接而无正文时，服务端会说明缺失。
- `CloudComposer.kt` 的 `CloudPlan.route` 与 `CloudIntent.kt` 的 `cloudIntent` 区分新规划、改程、预览、补充和问答。普通长规划进入 `CloudPlan.send`。明确仅咨询资料走 `consultMaterials` 和 `MaterialQuestion.kt` 的 `materialBody → Chat.consult → answerOnly`，不带工具，不保存为行程。`CloudPlan.local` 和 `MainViewModel.request` 在本机调用 `parser.arrange` 或 `Book.local → propose`，进入导入或改程预览。已有本地选项由 `provider/LocalChoices.kt` 的 `Conversation.localVisit` 处理。

## 本机多轮与旧单次任务

| 环节 | 可追踪的实现 |
| --- | --- |
| 会话与提示词 | `ui/Studio.kt` 的 `submit → dispatch` 准备会话、资料和检查点。`provider/Dialogue.kt` 的 `CORE`、`effortFor`、`conversationBody` 组合 `RegionalDraft.kt` 的 `REGIONAL_RULES`、历史、范围与授权。`Agent.kt` 的 `enterReview/finalCheck/plan` 追加核对、补日、修正及不支持工具时的兼容提示。`DayBrief.kt` 的 `localMatches/evidence` 提供匹配到的本地资料。`Studio.dispatch` 单独构造绘图提示，`Chat.agent` 走图片生成接口。`AiProvider.kt` 的 `jsonReply`、`parseItinerary`、`suggest` 保留旧适配器的独立 JSON 提示 |
| 工具与搜索 | `provider/Agent.kt` 的 `registry` 注册 `inspect`、`places`、`routes`、`research`、`publish_partial`、`propose`。`Chat.agent → PlanningEngine.run → plan` 处理循环、局部预览与提案。`TravelTools.kt` 的 `read` 与 `researchBatch` 处理查询，`Research.kt` 的 `ResearchTool` 包含地点、开放资料、时间、天气和授权图。`SEARCH_RULES` 与 `ResearchBatch.kt` 的 `researchPrompt` 组合检索问题，`Protocol.kt` 的 `responsesBody` 支持原生 `web_search`。`PublicResearch.kt`、`SharedResearch.kt`、`ParallelResearch.kt` 管理缓存、复用和并行结果 |
| 网络及中断 | `provider/Gateway.kt` 的 `Chat.send` 处理流事件、取消、限流和连接未建立时的重试。`Agent.kt` 的 `plan` 在初次工具请求被拒绝时支持文本兼容。`Studio.awaitConnection`、`TaskScope.awaitRegions` 可能等待网络、区域库。`Studio.leave` 保存输入，`onTripChanged`、`pauseForEdit`、`stopDetail` 在符合条件时调用 `pause`。`pause/cancel → interrupt` 中断本机协程。`PlanningTask.kt` 的 `advance`、`afterRestart` 与 `Studio.resume` 保留中断原因和可续做内容 |
| 解析与采纳 | `Dialogue.kt` 的 `interpret`、`normalizePlan`、`checkedReply` 与 `AiProvider.kt` 的 `AiImportBoundary.stage` 处理候选结构。`Studio.persist` 保存会话，`preview`、`decision`、`adopted` 关联预览和采纳。最终写入见下节 |
| 旧版历史 | `ui/CloudLegacy.kt` 的 `rules`、`schema`、`cloudRequest` 记录旧单次 Responses 格式和可选搜索，`copyLegacy` 与 `CloudVault.migrate` 迁移原记录。`CloudTransport.kt` 的 `remotePath/sendRequest` 按 `legacy` 选择 `/tasks`。`CloudSync.access/sync` 使用原身份和原正文，`cloudText` 仅读完成的助手消息。旧任务只支持其原有控制范围，运行中不能原地冻结 |

## 独立旅行服务

1. **提交与接收**　`ui/CloudRevision.kt` 的 `cloudBasis` 生成授权范围内的改程基线。`CloudProtocol.kt` 的 `freezeSubmission` 固定请求号、正文和版本。`CloudVault.stage` 在发送前保存加密请求及基线。`CloudSync.access` 经 `Store.enroll/identify` 登记并核对安装身份，`CloudHttps.request` 发送。`travel/api.py` 的 `Service.dispatch`、`input.py` 的 `validate_request/selected_notes/decode_images` 检查身份、资料和附件。`store.py` 的 `Store.new` 在同一事务保存任务及附件，按归属、幂等键和正文指纹返回原任务或拒绝冲突。`CloudSync.sync` 通过 `advanceCloud`、`CloudVault.acknowledge` 持久化回执。回包丢失仍以原键和原文核对。
2. **计划与提示词**　`travel/service.py` 启动工作进程。`workflow.py` 的 `Planner.claim/step → Step.run` 按检查点推进。`start` 准备输入，`turn` 通过 `design.py` 的 `make_request` 组装提示。截图提取用 `READER`，成稿用 `ROLE`，按权限、需求和基线加入 `FIELD`、`RESEARCH`、`FOCUS`、`OVERNIGHT`、无搜索说明、改程约束及 `compact` 压缩的原稿。局部修复用 `FIXER` 和输出格式。`choose` 在自动模式按任务选择 Astra 6.3、Sol 6.2 或 Sol 6.1 和推理强度。截图提取固定使用 Sol 6.1 low。
3. **模型与工具**　`executor.py` 的 `Executor.claim/step` 执行单轮，`gateway.py` 的 `Gateway.invoke`、`events/assemble` 读取 Responses 事件、文字、工具、出处和用量。`ledger.py` 分别核算已确认及可能发生的消耗。原生 `web_search` 遵守搜索授权。`design.FUNCTIONS` 只注册 `place`、`route`、`inside`。`Step.begin_tools/tool/cached` 与 `design.check_call/resolve` 校验、执行、复用并回送工具结果。`Step.enrich` 另行调用 `atlas/__init__.py` 的 `Atlas.place/route/inside/facts/photos` 核对地点、接驳、景区、资料和许可图。旧请求由 `retry_picture` 处理缺图。带 `media` 的请求在交稿后独立补图。
4. **成稿**　`Step.receive` 调用 `travel/plan.py` 的 `parse_reply/project/protect/pool_moves` 处理正文、日程、保护项及待安排，`source_list/bind_sources` 绑定来源。缺条件可进入等待补充，冲突进入修复，重复无改善保留可读进度。`Step.finish` 通过 `inspect`、正文和非空日期检查后，`Step.save` 按版本和租约发布持久结果，`Store.publish` 记录事件。阶段稿和最终完成分别确认。
5. **重试、暂停与停止**　`Executor.step` 只对明确未发送或限流的模型请求自动退避重试，最多三次。已发送而终态不明时保留未知状态，提交存储失败只重试本地写入。`Executor.recover`、`Planner.recover`、`Store.recover_prose` 分别处理未确认调用、规划检查点和已留下的可读内容。`ui/CloudUI.kt` 的 `CloudControls` 和 `CloudDetail.kt` 的 `CloudProgressPane` 汇入 `CloudPlan.command → withAction → CloudSync.sync`，先保存独立操作键，再交 `Store.command`。普通暂停阻止新步骤并等待在途请求，立即中断可能使续做重复计费。停止使迟到写入失效。补充、撤回与恢复按任务版本处理。`CloudPlan.forget` 与 `Store.delete` 负责删除，`Store.cleanup` 处理过期。
6. **重开、通知与退出**　`ui/AppUi.kt` 的 `TripExecutorRoot` 按前台生命周期运行 `CloudPlan.observe`。`load` 先读本机，`discover/refresh/syncNow` 经 `Store.read` 按身份分页发现、按事件游标补拉。`CloudTransport.kt` 的 `disconnected` 退避，恢复联网后再核对。`CloudHistory/CloudDetail` 打开用户记录与成稿。`CloudJob.trace` 和 `CloudProgressPane` 对照进程代号、提交次数、事件序号、操作时间与失败原因。退后台本身不足以判定进程被杀。`CloudReminder.kt` 的 `CloudCompletionWorker.doWork` 只查状态，`MainActivity.handleShare → OpenCloudNotice` 按当前授权和任务版本匹配通知。`credentialsChanged`、`privateMode`、`revoke` 停止本机读取并隔离身份。离开页面不会给独立服务发送取消。
7. **写回与撤销**　`CloudResults.kt` 的 `decodeResult/checkedDraft` 验证版本、摘要并转为可编辑日程。`CloudVault.stageResult` 缓存成稿，`CloudResources.accept` 载入地图和图片。`CloudDelivery.kt` 的 `preview/keepDraft` 进入 `Start.kt` 的 `Draft`。新建或追加走 `MainViewModel.adopt → data/TravelRepository.kt` 的 `importItinerary`。`CloudRevision.kt` 的 `revision` 检查保护项和版本冲突。允许自动执行的普通可撤销变更走 `applyWhenSafe → PlanStore.commit`，其余需要确认的改动走 `previewRevision → MainViewModel.applyReview`。`markAdoption/markRevision` 与业务写入同一事务，`restoredMarker` 防止重启重复采纳。`data/PlanStore.kt` 的 `commit/undo` 与 `CloudPlan.undoChange` 管理本地版本，独立于撤回云端补充要求。

本文记录当前仓库的代码路径。共享网关内部调度、第三方登录和未取得的笔记正文不在此服务内。路由存在不代表已通过关机、通知送达或旧版升级验收，实测结论须结合对应构建的验证记录。
