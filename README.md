# 沿途 · 个人旅行助手（Android）

这是一个以本地数据为核心的 Android 旅行规划与当天执行 App。使用 Kotlin、Jetpack Compose、Room、Hilt、
DataStore、Android Keystore、Coroutines/Flow 与 kotlinx.serialization。

## 6.1.0

从首页输入出发地、目的地、天数和不能错过的安排。规划过程中可以先看已返回的资料和分日草案，再补一句修改要求。中断后从原会话继续，采纳前核对出发日期、车票与预约。已购、已付、锁定或记过进度的安排受保护，变动时先查看差异。

在行程里拖动抽屉切换列表和地图。点地点看详情、分时游览与照片，点时间改备注和日程，点两站之间的连接看走法。选中地图标记后可以横滑卡片，回到对应日期。没有查到出行日班次时，建议出发时段与已定车次分开显示。两站间的可用间隔不代表实际路程。

### 旅行管理与兼容

首页主卡片和全部旅行列表提供删除按钮，归档页和全程页也支持删除。确认框显示旅行名称与出行日期。确认后可在底部提示消失前撤销最近一次删除，退出应用后无法恢复。

应用不再设置 AI 每日次数、发送间隔或单次任务累计 Token 上限。模型输出长度由服务端决定。已保留授权提示、用量记录、重复调用防护、网络超时和服务商限流响应。

Android 包名 `com.example.tripexecutor`，版本码 14。最低 Android 8.0。Room 数据库使用第 9 版结构，保留逐版迁移。
首页可直接描述旅行、使用系统语音输入或选择截图。AI 需要在个人设置中配置沿途授权，启用公开资料后，规划时可查询公开地点、天气和官方信息。搜索引用和地图地标不代表票务库存、实时通行或精确入口。资料不足时，请以现场公告及有效票据为准。

- AI 主路径使用 gpt-6.3-astra、Chat SSE 和受控工具，资料查询使用独立 Responses 搜索。高级会话设置可查看已返回用量和清除统计。缺失用量不能按零计费，网关重放也不能推算为新增费用。
- 时间轴可拖动地图和列表、点站名查看详情、点时间编辑。旅途中可导航、打卡、试算延误，自动顺延仅覆盖符合条件的弹性安排。冲突、未知路程或锁定项会阻止自动顺延。
- 地图离线数据与图片授权见 [说明](OFFLINE.md) 和 [素材记录](ALBUM.md)。鼓浪屿环线按公开路网估算，仍需核对登岛、返程、园区开放和临时封路。
- 5.0 首次升级需安装同签名 APK。之后可在「我的」检查更新，手动下载并通过系统安装确认。调试版独立存储，不能从该渠道安装正式版。构建及发布参见 [发布流程](RELEASE.md)。

本地示例为虚构行程，不可当作真实预订。应用内备份、导入、导出、手动编辑与撤销保留。

使用 JDK 17 及以上、Android SDK 35 和 Build Tools 36.0.0。以下命令在 PowerShell 7 下执行。签名工具只支持 Windows 当前用户的本地签名目录，验证证书指纹后分别签署 APK 与 AAB。签名目录在源码树外。工具不会覆盖已签名的同名产物，重复构建请传入新的输出目录。

```powershell
./gradlew.bat testReleaseUnitTest assembleRelease bundleRelease lintRelease
./tools/Sign-Release.ps1 -SigningDirectory $env:ALONG_SIGNING_DIR -OutDir "journey/rebuild-$(Get-Date -Format yyyyMMdd-HHmmss)"
```

签名证书指纹为 `A20CD905212B8FDC82A1136D287EDD3F9454712D2F525D440DFABAC55AD6D9FC`。原 1.0.0 的同包名历史 APK 使用了 Android Debug 证书，不能被此证书直接覆盖。切勿通过卸载清数据来强行升级。开发包另有 .debug 后缀，两者的数据库与凭据相互独立。

## 数据与隐私

- Trip、Day、Item、Collection、Checklist、导入草稿与汇率 snapshot 存储在 Room。
- 非敏感偏好存储在 DataStore 和应用私有偏好文件中。AI 与高德 API Key 使用 Android Keystore 加密，不写入 Room、日志或备份。
- 单 Trip JSON 与全 App ZIP 均带 schemaVersion。全量 ZIP 包括 Trip、Collection、非敏感设置及可读取的用户图片附件。
- App 默认无账号且可离线完成查看、编辑、排序、执行、清单、本地解析和导出。

## 地图和资料

建行程可以先写城市名或从系统分享多站文本。选「行程」进地图，上拉查看列表，点图层按钮管理联网许可。长按空白处落针，拖动纠偏，选日期和插入位置，确认预览后生效。虚线只表示站序。具备离线路网时优先用本地数据。公开地点资料、自动核对公开路网、天气核查和在线图层分别管理。允许自动核对时，符合条件的公共地标可用坐标查路。个人纠偏位置不会因此自动提交。路线估算不含现场排队、安检和等车。

「设置」中的 AI 使用单独的 ALONG 密钥槽，仅访问指定网关和 gpt-6.3-astra。历史配置不能自动授权新服务。导入图片前请去除票号、证件与个人信息。开启地图联网与授权 AI 互相独立。未接入商业地图付费自动补全。离线范围、数据许可和资料构建见 [离线资料](OFFLINE.md) 与 [公开地点数据](tools/POI_DATA.md)。每张内置实景封面附独立的[署名与许可记录](app/src/main/assets/covers61/CREDITS.tsv)。

## 验证

使用 JDK 17 和 Android SDK 35，配置 ANDROID_HOME。运行 `gradlew.bat testDebugUnitTest assembleDebug assembleDebugAndroidTest`。正式构建运行 `gradlew.bat assembleRelease bundleRelease testReleaseUnitTest lintRelease`，原签名存放在项目外。真实调用测试只在专用模拟器调试包中单独启用，不向用户设备注入授权。
