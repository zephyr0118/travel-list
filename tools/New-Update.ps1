# PowerShell 7. Emit a signed envelope only after checking the APK itself.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Apk,[Parameter(Mandatory)][string]$Directory,
      [Parameter(Mandatory)][string]$Commit,[string]$KeyDirectory,
      [switch]$Fixture,[switch]$DryRun)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if($Commit -cnotmatch '^[0-9a-f]{40}$'){throw 'Invalid commit'}
$apkPath=(Resolve-Path -LiteralPath $Apk).Path
$android=Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'
$info=& "$android/aapt.exe" dump badging $apkPath
if($LASTEXITCODE -ne 0 -or $info[0] -notmatch "^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'"){throw 'Invalid APK'}
$app=$Matches[1]; $code=[int]$Matches[2]; $name=$Matches[3]
$channel=if($Fixture){'test'}else{'stable'}
$signature=& "$android/apksigner.bat" verify --verbose --print-certs $apkPath
if($LASTEXITCODE -ne 0){throw 'APK signature failure'}
if($Fixture){
 if($app -ne 'com.example.tripexecutor.debug' -or $code -ne 25 -or $name -ne '8.5.3'){throw 'Not isolated fixture'}
}else{
 if($app -ne 'com.example.tripexecutor' -or $code -ne 24 -or $name -ne '8.5.2' -or $info -match '^application-debuggable'){throw 'Not an 8.5.2 production build'}
 if(!($signature -match 'certificate SHA-256 digest: a20cd905212b8fdc82a1136d287edd3f9454712d2f525d440dfabac55ad6d9fc$')){throw 'Wrong production identity'}
 if((Split-Path -Leaf $apkPath) -ne "Along-$name.apk"){throw 'Incorrect artifact name'}
}
if(!($info -match "^sdkVersion:'26'")){throw 'Check SDK'}
$abis=@(($info | Where-Object {$_ -match '^native-code:'}) -split "'" | Where-Object {$_ -match '^(arm64-v8a|armeabi-v7a|x86|x86_64)$'})
if(!$abis.Count){throw 'Missing ABIs'}
$hash=(Get-FileHash -Algorithm SHA256 -LiteralPath $apkPath).Hash.ToLowerInvariant()
$file="Along-$name.apk"
$manifest=[ordered]@{
 schemaVersion=1; applicationId=$app; channel=$channel; versionCode=$code; versionName=$name
 minSdk=26; abi=$abis; publishedAt=[DateTimeOffset]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
 changelog='沿途 AI 追问时可以逐项点选或手填，提交前可回看修改。打开景点就能对照地图看游览顺序，上滑查看照片与每一处怎么玩，点看点能定位。切换攻略、地图和草稿时保留选中的那一天。'
 sizeBytes=(Get-Item -LiteralPath $apkPath).Length; sha256=$hash
 url="https://140.83.39.23/along-releases/$channel/v$name/$file"
 fallback="https://github.com/zephyr0118/travel-list/releases/download/v$name/$file"; commit=$Commit
}
if($DryRun){$manifest | ConvertTo-Json;return}
$dir=New-Item -ItemType Directory -Force -Path $Directory
if(Test-Path "$dir/stable.json"){throw 'Use a new sign directory'}
$rsa=[Security.Cryptography.RSA]::Create()
try {
 $plain=[Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes("$KeyDirectory/feed.dpapi"),$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
 $n=0
 $rsa.ImportPkcs8PrivateKey($plain,[ref]$n)
 if([Convert]::ToBase64String($rsa.ExportSubjectPublicKeyInfo()) -cne (Get-Content "$PSScriptRoot/../app/src/main/assets/along-feed.pub" -Raw).Trim()){throw 'Unexpected manifest signing identity'}
 $payload=[Text.Encoding]::UTF8.GetBytes(($manifest|ConvertTo-Json -Depth 5 -Compress))
 $sig=$rsa.SignData($payload,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
 if(!$rsa.VerifyData($payload,$sig,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)){throw 'Verification failed'}
 $envelope=@{payload=[Convert]::ToBase64String($payload);signature=[Convert]::ToBase64String($sig)} | ConvertTo-Json -Compress
 [IO.File]::WriteAllText("$dir/stable.json",$envelope)
 $feed=(Get-FileHash "$dir/stable.json").Hash.ToLowerInvariant()
 @("$hash  $file","$feed  stable.json") | Set-Content "$dir/SHA256SUMS.txt" -Encoding ascii
 $manifest | ConvertTo-Json
}finally{
 if(Get-Variable -Name plain -ErrorAction SilentlyContinue){[array]::Clear($plain,0,$plain.Length)}
 $rsa.Dispose()
}
