# 通用异步模型任务 API v1

基址沿用现有网关，例如 https://140.83.39.23/along-ai 。已有 /v1/chat/completions、/v1/responses、/v1/images/generations 和 /v1/models 继续直接使用。异步调用是可选能力。服务只执行一次上游模型请求，无业务提示词、自动代理或任意 URL 转发。

## 请求与身份

每次都传 Authorization: Bearer <现有网关密钥> 和 X-Client-Token: <客户端私密随机串>。后者用安全随机数生成 32 字节后编码为 64 个 hex 字符，每用户每安装独立生成并安全持久化。网关密钥与此随机串共同确定作用域。共享密钥本身不构成多用户身份系统。禁止将密钥硬编码到公开安装包、传入 URL、日志或公开仓库。网关密钥更换或丢失随机串后不能用新身份找回旧任务。对第三方分发前应接入独立用户鉴权和配额。

创建时增加 Idempotency-Key（8–128 个 ASCII 字母、数字或 . _ : ~ -，推荐随机 UUID）。同一逻辑请求在首次发送前将键与请求快照保存到本地。响应丢失时使用同一键、相同 body 和 session-id 重试。重复返回原任务 200，内容冲突 409。新请求返回 202，收到 id 后可离线。可选 session-id 透传给原网关，用于会话亲和，不用于身份校验。

POST /v1/tasks，Content-Type: application/json，整个包装请求最多 24 MiB。
```json
{
  "endpoint": "/v1/responses",
  "body": {
    "model": "gpt-6.3-astra",
    "input": "根据我的要求拟定方案",
    "reasoning": {"effort": "medium"},
    "tools": [{"type": "web_search"}]
  }
}
```
也支持 endpoint 为 /v1/chat/completions，body 使用 messages。两种均省略 stream、background 和 prompt_cache_retention。外层可选 paused: true 先挂起。Responses 由服务内部接收流，可按事件读取文本片段及真实搜索状态。Chat 仅返回任务状态和最终非流式响应。图片生成不在队列内。请求费用、网关审计、上游限流和超时遵循原网关。

## 查询与控制

- GET /v1/tasks 返回本作用域最新 100 条元数据，按创建时间倒序。GET /v1/tasks/{id} 获取单条。字段 id、status、created_at、updated_at、error，时间为 Unix 秒。
- GET /v1/tasks/{id}/events?after=0 每页至多 100 个事件，使用返回的 next 作下一次 after。按 seq 幂等入库，序号可以跳跃。事件含 seq、ts、type、data。text_delta 的 data.text 仅是阶段预览。以 result 为最终依据。前台每 2–5 秒轮询，积压满页时立即补拉。离开界面仅停止订阅，禁止自动发取消或暂停。恢复前台先读本地快照，再同步任务及事件。
- GET /v1/tasks/{id}/result 仅 completed 返回原始 Responses 对象或 Chat completion，未完成返回 409。usage 随结果读取。
- POST /v1/tasks/{id}/pause 和 /resume（空请求体）适用于 queued 与 paused。running 已分发给模型，控制返回 409 already_dispatched。多轮工作流在两次请求间实现暂停。POST /v1/tasks/{id}/cancel 放弃结果并尝试断开在途请求，无法保证上游立即停止或费用撤销。
- completed、failed、unknown、cancelled 均为终态。unknown 表示在途请求断线、超时或执行进程重启后无法确定上游结果，禁止自动另建收费请求。仅丢失手机连接不改变服务端状态。跨服务重启保留 queued 和 paused。
- 401 鉴权失败，404 无任务或无访问权，409 冲突，413 体积超限，429 排队已满，503 暂时不可用，507 存储保护。单执行进程串行，最多 32 个未结束任务。最后更新约 7 天后自动清理非运行任务、去重记录及事件，客户端及时保存结果。

## 客户端接入边界

在本地保存 taskId、原始会话和业务对象版本、幂等键、事件游标、已同步结果。不同会话不得互相取消。仅在用户明确停止时调用 cancel。合并结果前检查版本变化。终态结果与已落库的阶段预览按 ID 替换，不重复插入。断线或 5xx 不等于任务失败。服务端确认前显示“正在提交”，确认后才能提示“可以离开”。

要在手机关机期间完成整次生成，可用 Responses 搭配上游原生 web_search，一次请求给足必要上下文。自定义 function_call/tool_calls 仍需调用方处理。若需要连续调用自定义工具，应由独立的业务编排服务托管循环，使用本 API 执行各轮，无需修改共享网关。不要把客户端本地工具误当成可在云端自动执行。不要发送非必要的私人信息。
