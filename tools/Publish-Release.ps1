# GitHub only. OCI must independently verify its immutable files before Publish.
[CmdletBinding()]
param([ValidateSet('DryRun','Draft','Publish')][string]$Mode='DryRun',
      [Parameter(Mandatory)][string]$Directory,
      [Parameter(Mandatory)][string]$Commit,
      [long]$ReleaseId,[switch]$GatesPassed)
$ErrorActionPreference='Stop'
$repo='zephyr0118/travel-list'
$api="https://api.github.com/repos/$repo"
if((git remote get-url origin) -ne "https://github.com/$repo.git" -or (git rev-parse HEAD) -ne $Commit -or (git status --porcelain)){throw 'Unexpected repository, commit or dirty checkout'}
$dir=(Resolve-Path -LiteralPath $Directory).Path
$envelope=Get-Content "$dir/stable.json" -Raw | ConvertFrom-Json
$bytes=[Convert]::FromBase64String($envelope.payload)
$key=[Security.Cryptography.RSA]::Create()
try{
 $n=0
 $key.ImportSubjectPublicKeyInfo([Convert]::FromBase64String((Get-Content 'app/src/main/assets/along-feed.pub' -Raw)),[ref]$n)
 if(!$key.VerifyData($bytes,[Convert]::FromBase64String($envelope.signature),[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)){throw 'Bad manifest signature'}
}finally{$key.Dispose()}
$manifest=[Text.Encoding]::UTF8.GetString($bytes)|ConvertFrom-Json
if($manifest.channel -ne 'stable' -or $manifest.applicationId -ne 'com.example.tripexecutor' -or $manifest.commit -ne $Commit -or $manifest.versionName -notmatch '^\d+\.\d+\.\d+$'){throw 'Wrong channel or commit'}
$tag='v'+$manifest.versionName
$apk='Along-'+$manifest.versionName+'.apk'
if((Get-FileHash "$dir/$apk").Hash -ne $manifest.sha256 -or (Get-Item "$dir/$apk").Length -ne $manifest.sizeBytes){throw 'Wrong APK'}
$files=@($apk,'stable.json','SHA256SUMS.txt')
foreach($file in $files){Get-FileHash "$dir/$file" | Select-Object Hash,Path}
if($Mode -eq 'DryRun'){return}
if(!$GatesPassed){throw 'Acceptance evidence required'}
$env:GIT_TERMINAL_PROMPT='0'
$auth=@{}
try {
 'protocol=https','host=github.com','' | git -c credential.interactive=false credential fill | ForEach-Object {$k,$v=$_ -split '=',2;$auth[$k]=$v}
 if(!$auth.password){throw 'GitHub authentication unavailable'}
 $h=@{Authorization='Bearer '+$auth.password;Accept='application/vnd.github+json'}
 $main=Invoke-RestMethod "$api/commits/main" -Headers $h -MaximumRedirection 0
 if($main.sha -ne $Commit){throw 'main moved'}
 if($Mode -eq 'Draft'){
  if(git ls-remote --tags origin "refs/tags/$tag"){throw 'Already tagged'}
  $body=@{tag_name=$tag;target_commitish=$Commit;name="沿途 $tag";draft=$true;body=$manifest.changelog+"`n`n在沿途「设置」中检查更新，或下载本页 APK 覆盖安装。请保留原应用和数据，勿卸载后重装。"}|ConvertTo-Json
  $r=Invoke-RestMethod "$api/releases" -Headers $h -Method Post -ContentType 'application/json; charset=utf-8' -Body $body -MaximumRedirection 0
  if(!$r.draft){throw 'Unexpected release state'}
  Write-Host "Draft id $($r.id)"
  foreach($file in $files){
   $url="https://uploads.github.com/repos/$repo/releases/$($r.id)/assets?name=$file"
   $asset=Invoke-RestMethod $url -Method Post -Headers $h -ContentType 'application/octet-stream' -InFile "$dir/$file" -MaximumRedirection 0
   if($asset.state -ne 'uploaded' -or $asset.size -ne (Get-Item "$dir/$file").Length){throw 'Incomplete draft'}
   Write-Host "$file id=$($asset.id)"
  }
 }else{
  $r=Invoke-RestMethod "$api/releases/$ReleaseId" -Headers $h -MaximumRedirection 0
  if(!$r.draft -or $r.tag_name -ne $tag -or $r.target_commitish -ne $Commit -or $r.assets.Count -ne 3){throw 'Wrong draft'}
  foreach($file in $files){
   $asset=$r.assets | Where-Object name -eq $file
   $hash=(Get-FileHash "$dir/$file").Hash
   if($asset.digest -ne "sha256:$hash"){throw 'Draft mismatch'}
   $temp=Join-Path $env:TEMP ([guid]::NewGuid().ToString())
   try{
    Invoke-WebRequest "https://140.83.39.23/along-releases/stable/$tag/$file" -OutFile $temp -MaximumRedirection 0
    if((Get-FileHash $temp).Hash -ne $hash){throw 'OCI mismatch'}
   }finally{if(Test-Path -LiteralPath $temp){Remove-Item -LiteralPath $temp}}
  }
  $live=Invoke-RestMethod "$api/releases/$ReleaseId" -Headers $h -Method Patch -Body (@{draft=$false;tag_name=$tag;target_commitish=$Commit;name=$r.name;body=$r.body}|ConvertTo-Json) -ContentType 'application/json; charset=utf-8' -MaximumRedirection 0
  $live.html_url
 }
}finally{$auth.Clear();if($h){$h.Clear()}}
