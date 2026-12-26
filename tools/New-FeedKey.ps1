# PowerShell 7. Independent signing key for release metadata only.
param([Parameter(Mandatory)][string]$Directory)
$ErrorActionPreference='Stop'
if(!$IsWindows){throw 'Windows DPAPI required'}
$dir=New-Item -ItemType Directory -Path $Directory
if($dir.FullName.StartsWith((Resolve-Path "$PSScriptRoot/..").Path,[StringComparison]::OrdinalIgnoreCase)){throw 'Use an external location'}
$key=[Security.Cryptography.RSA]::Create(3072)
try{
 $plain=$key.ExportPkcs8PrivateKey()
 $sealed=[Security.Cryptography.ProtectedData]::Protect($plain,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
 [IO.File]::WriteAllBytes("$dir/feed.dpapi",$sealed)
 $public=[Convert]::ToBase64String($key.ExportSubjectPublicKeyInfo())
 [IO.File]::WriteAllText("$dir/feed.pub",$public)
} finally {
 if($plain){[array]::Clear($plain,0,$plain.Length)}
 $key.Dispose()
}
