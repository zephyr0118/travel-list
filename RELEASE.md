# 沿途 Android 更新

正式包与 .debug 使用不同应用 ID。stable 只接收正式包，test 仅供隔离调试演练。此版本不投放灰度或商店包。5.0 用户先下载同签名 APK 覆盖安装。6.0 起在设置中检查更新，下载、授权和安装均由用户操作。

## 构建和签名

在已审查的干净 main 提交上用 JDK 17、Android SDK 35、Build Tools 36.0.0 和 PowerShell 7 执行。路径变量指向源码外受保护目录。环境变量只放目录名。Windows 当前用户通过 DPAPI 访问原生产身份和独立清单身份。首次配置清单用 New-FeedKey.ps1，日常发布不得重建密钥。

```powershell
./gradlew.bat clean assembleDebug assembleDebugAndroidTest testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleRelease bundleRelease
$sha = git rev-parse HEAD
$out = $env:ALONG_OUTPUT_DIR
./tools/Sign-Release.ps1 -SigningDirectory $env:ALONG_SIGNING_DIR -OutDir $out
$apk = "$out/Along-6.0.0.apk"
./tools/New-Update.ps1 -Apk $apk -Directory $out -Commit $sha -DryRun
./tools/New-Update.ps1 -Apk $apk -Directory $out -Commit $sha -KeyDirectory $env:ALONG_FEED_DIR
./tools/Publish-Release.ps1 -Directory $out -Commit $sha -Mode DryRun
```

公开清单 [stable.json](https://140.83.39.23/along-releases/stable/v6.0.0/stable.json) 是签名样例。外层 JSON 含 payload 与 signature，均为标准 Base64。payload 解码得到原始 UTF-8 JSON 字节，signature 为这些字节的 SHA256withRSA 签名。验签前不重新序列化。客户端内置 SPKI 公钥 along-feed.pub。换钥时先用旧密钥发布兼容新旧公钥的过渡版本，再切换签发，最后移除旧公钥。旧密钥疑似泄露时停推，通过独立核验的同证书 APK 升级信任根。

## 推广与恢复

1. 在隔离环境核验旧版覆盖和数据、错包拒绝、签名、启动、主要行程和隐私。测试更新用 -PupgradeFixture=true 单独构建调试包并用 New-Update.ps1 -Fixture 签发测试清单，绝不上传。
2. 推送核验过的 main 后，运行 Publish-Release.ps1，保留 Directory 与 Commit 参数，选择 -Mode Draft -GatesPassed。保存返回的草稿编号。如有中断先核查既有草稿和附件。
3. 用受限部署账号将同一 APK、stable.json、SHA256SUMS.txt 放入独立静态根下的新临时目录。在服务器执行 sha256sum -c SHA256SUMS.txt，原子移到不存在的 stable/v6.0.0。只允许 HTTPS 读取分发物。外网回读后核对长度、摘要、包名、版本和 apksigner 证书。
4. 以 -Mode Publish -ReleaseId 编号 -GatesPassed 再次验证附件与 OCI。核对 GitHub Release 的实际重定向和下载内容。保存原 stable 指针，在同文件系统用临时文件原子替换根 stable.json，核对两端清单与设备检查。版本目录长缓存，根清单短缓存。
5. 异常立即停止推广，保留现场，恢复上次指针。首次上线没有旧指针时撤下入口，并同步处理 GitHub 最新清单。已安装客户端禁止降级，修复需发布更高版本码。
