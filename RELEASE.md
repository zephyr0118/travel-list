# 沿途 Android 更新

正式包与 .debug 使用不同应用 ID。stable 只接收正式包，test 仅供隔离调试演练。此版本不投放灰度或商店包。5.0 用户先下载同签名 APK 覆盖安装。6.0 起在设置中检查更新，下载、授权和安装均由用户操作。

## 构建和签名

在已审查的干净 main 提交上用 JDK 17、Android SDK 35、Build Tools 36.0.0 和 PowerShell 7 执行。路径变量指向源码外受保护目录。环境变量只放目录名。Windows 当前用户通过 DPAPI 访问原生产身份和独立清单身份。首次配置清单用 New-FeedKey.ps1，日常发布不得重建密钥。

```powershell
./gradlew.bat clean assembleDebug assembleDebugAndroidTest testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleRelease bundleRelease
$sha = git rev-parse HEAD
$out = $env:ALONG_OUTPUT_DIR
./tools/Sign-Release.ps1 -SigningDirectory $env:ALONG_SIGNING_DIR -OutDir $out
$apk = "$out/Along-9.0.0.apk"
./tools/New-Update.ps1 -Apk $apk -Directory $out -Commit $sha -DryRun
./tools/New-Update.ps1 -Apk $apk -Directory $out -Commit $sha -KeyDirectory $env:ALONG_FEED_DIR
./tools/Publish-Release.ps1 -Directory $out -Commit $sha -Mode DryRun
```

[当前稳定清单](https://140.83.39.23/along-releases/stable.json) 只在双端校验成功后切换。外层 JSON 含 payload 与 signature，均为标准 Base64。payload 解码得到原始 UTF-8 JSON 字节，signature 为这些字节的 SHA256withRSA 签名。验签前不重新序列化。客户端内置 SPKI 公钥 along-feed.pub。换钥时先用旧密钥发布兼容新旧公钥的过渡版本，再切换签发，最后移除旧公钥。旧密钥疑似泄露时停推，通过独立核验的同证书 APK 升级信任根。

## 推广与恢复

1. 正式包使用原应用 ID 和原证书，版本 9.0.0，版本码 28。分别保留 8.5.0（20）正式包和 8.5.4（26）已验签的历史构建。版本码 27 已由旧版测试占用。演练变体仅在调试包开启 `-PupgradeFixture=true`，生成 9.0.1（29），使用 `New-Update.ps1 -Fixture` 签发测试清单。调试变体不上传。
   - 保留本次普通调试 APK 和测试 APK。同一调试签名、隔离模拟器、同一版本的测试清单与演练 APK 分别放入应用缓存中的 `fixture.json` 和 `fixture.apk`。以 `-e fixture yes` 运行 `UpgradeRehearsalTest#resumeCancelAndRejectChangedBytes` 和 `UpgradeRehearsalTest#downloadAndPrompt`，验证暂停、续传、取消、损坏、签名异常与系统确认。
   - 对两个旧版正式包分别使用独立用户数据和合成行程。先核原包证书、包名、文件摘要和旧数据。再从设置进入隔离更新通道，检查错签清单、损坏包、暂停后重启、带 Range 续传、系统授权、安装确认和覆盖更新。每个起点都需单独核对原有行程、锁票、照片、费用、提醒、签名、首次安装时间与用户标识，确认安装后不重复提示、拒绝旧清单。真实演练不能由调试包或另一轮记录替代。涉及签名、数据、计费或关键流程的失败阻止推广。
   - 在独立服务器实例完成备份恢复、旧版请求和工作进程检查。切换服务前后检查主库、待续队列和服务健康。按[服务部署说明](server/deploy/README.md)保护活跃任务。应用清单和服务版本分开回退。
2. 推送核验过的 main 并确认同一提交的 CI 通过后，运行 Publish-Release.ps1，保留 Directory 与 Commit 参数，选择 -Mode Draft -GatesPassed。保存返回的草稿编号。如有中断先核查既有草稿和附件。
3. 用受限部署账号将同一 APK、stable.json、SHA256SUMS.txt 放入独立静态根下的新临时目录。在服务器执行 sha256sum -c SHA256SUMS.txt，原子移到不存在的 stable/v9.0.0。只允许 HTTPS 读取分发物。外网回读后核对长度、摘要、包名、版本和 apksigner 证书。
4. 以 -Mode Publish -ReleaseId 编号 -GatesPassed 再次验证附件与 OCI。核对 GitHub Release 的实际重定向和下载内容。保存原 stable 指针，在同文件系统用临时文件原子替换根 stable.json，核对两端清单与设备检查。正式切换还需通过公网重新下载、核对两端 APK 摘要与证书，在隔离设备完成应用内检查、下载、系统安装确认和再次查新。版本目录长缓存，根清单短缓存。
5. 异常立即停止推广，保留现场，恢复上次指针。首次上线没有旧指针时撤下入口，并同步处理 GitHub 最新清单。已安装客户端禁止降级，修复需发布更高版本码。
