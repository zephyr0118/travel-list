# PowerShell 7 on Windows. Build first, then sign the local release artifacts.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string] $SigningDirectory,
    [string] $BuildTools = '36.0.0',
    [string] $OutDir = 'voyage/production'
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if (!$IsWindows) {throw 'This signer uses Windows DPAPI.'}
$pin = 'A20CD905212B8FDC82A1136D287EDD3F9454712D2F525D440DFABAC55AD6D9FC'
$java = Join-Path $env:JAVA_HOME 'bin'
$android = Join-Path $env:ANDROID_HOME "build-tools/$BuildTools"
$SigningDirectory=(Resolve-Path -LiteralPath $SigningDirectory).Path
$store = Join-Path $SigningDirectory 'along.p12'
if ((Get-FileHash -LiteralPath "$SigningDirectory/release.cer").Hash -ne $pin) {throw 'Unexpected certificate'}
function Invoke-ReleaseTool([string]$ToolPath,[string[]]$ToolArgs) {
    & $ToolPath @ToolArgs
    if ($LASTEXITCODE -ne 0) {throw "Tool failed: $ToolPath"}
}
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $inputs = 'app/build/outputs'
    $meta = Get-Content "$inputs/apk/release/output-metadata.json" -Raw | ConvertFrom-Json
    if ($meta.applicationId -ne 'com.example.tripexecutor' -or $meta.variantName -ne 'release' -or $meta.elements.Count -ne 1) {throw 'Invalid release metadata'}
    $element=$meta.elements[0]
    if ($element.outputFile -ne 'app-release-unsigned.apk' -or $element.versionName -notmatch '^\d+\.\d+\.\d+$') {throw 'Expected an unsigned release APK'}
    $apk = (Resolve-Path "$inputs/apk/release/app-release-unsigned.apk").Path
    $bundle = (Resolve-Path "$inputs/bundle/release/app-release.aab").Path
    $manifest=Invoke-ReleaseTool "$android/aapt.exe" @('dump','badging',$apk)
    if ($manifest -match '^application-debuggable' -or !($manifest -match "^package: name='com\.example\.tripexecutor' ")) {throw 'Not a production APK'}
    Invoke-ReleaseTool "$android/zipalign.exe" @('-c','-P','16','4',$apk)
    $out = New-Item -ItemType Directory -Force -Path $OutDir
    $prefix = Join-Path $out.FullName "Along-$($element.versionName)"
    if ((Test-Path "$prefix.apk") -or (Test-Path "$prefix.aab")) {throw 'Use a new output directory to preserve previously signed releases.'}
    $stage = New-Item -ItemType Directory -Path (Join-Path $out.FullName ([guid]::NewGuid().ToString()))
    $pass = Get-Content "$SigningDirectory/password.dpapi" -Raw
    $secret = ConvertTo-SecureString ($pass.Trim())
    $var = 'ALONG_' + [guid]::NewGuid().ToString('N')
    try {
        [Environment]::SetEnvironmentVariable($var,([System.Net.NetworkCredential]::new('', $secret)).Password,'Process')
        Invoke-ReleaseTool "$java/keytool.exe" @('-exportcert','-keystore',$store,'-alias','along-production','-storepass:env',$var,'-file',"$stage/key.cer")
        if ((Get-FileHash -LiteralPath "$stage/key.cer").Hash -ne $pin) {throw 'The key has changed.'}
        Invoke-ReleaseTool "$android/apksigner.bat" @('sign','--ks',$store,'--ks-key-alias','along-production','--ks-pass',"env:$var",'--key-pass',"env:$var",'--out',"$stage/Along.apk",$apk)
        Invoke-ReleaseTool "$java/jarsigner.exe" @('-keystore',$store,'-storepass:env',$var,'-keypass:env',$var,'-sigalg','SHA256withRSA','-digestalg','SHA-256','-signedjar',"$stage/Along.aab",$bundle,'along-production')
    } finally {
        [Environment]::SetEnvironmentVariable($var,$null,'Process')
        $secret.Dispose()
    }
    $verify=Invoke-ReleaseTool "$android/apksigner.bat" @('verify','--verbose','--print-certs',"$stage/Along.apk")
    if (!($verify -match "certificate SHA-256 digest: $pin")) {throw 'Unexpected APK signer'}
    $verify | Set-Content "$prefix-signature.txt" -Encoding utf8
    Invoke-ReleaseTool "$java/jarsigner.exe" @('-verify',"$stage/Along.aab")
    Copy-Item -LiteralPath "$stage/Along.apk" -Destination "$prefix.apk"
    Copy-Item -LiteralPath "$stage/Along.aab" -Destination "$prefix.aab"
    Copy-Item -LiteralPath "$stage/key.cer" -Destination "$prefix.cer"
    foreach ($file in 'Along.apk','Along.aab','key.cer','Along.apk.idsig') {
        $tempFile = Join-Path $stage.FullName $file
        if (Test-Path -LiteralPath $tempFile) {Remove-Item -LiteralPath $tempFile}
    }
    [IO.Directory]::Delete($stage.FullName,$false)
    Get-FileHash "$prefix.apk","$prefix.aab" | Format-List
} finally {
    Pop-Location
}
