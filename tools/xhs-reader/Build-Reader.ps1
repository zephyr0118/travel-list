# Requires PowerShell 7, Git, Go as specified by upstream go.mod and Python 3 with Tk.
param([Parameter(Mandatory)][string]$Upstream,
      [Parameter(Mandatory)][string]$OutputDirectory)
$ErrorActionPreference='Stop'
$commit='7f0fe84a319b66d4226d9a71373406b663ffe67c'
$repo=(Resolve-Path -LiteralPath $Upstream).Path
if((git -C $repo rev-parse HEAD) -ne $commit){throw 'Checkout mismatch'}
if((git -C $repo status --porcelain --untracked-files=all)){throw 'Use a clean checkout'}
$out=[IO.Path]::GetFullPath($OutputDirectory)
$licenses=Join-Path $out "licenses"
[IO.Directory]::CreateDirectory($licenses) | Out-Null
$source=@("$PSScriptRoot/reader.go","$PSScriptRoot/share.go")
Push-Location -LiteralPath $repo
try {
    go test -mod=readonly @source "$PSScriptRoot/share_test.go"
    if($LASTEXITCODE){throw 'Link validation test failed'}
    go build -mod=readonly -trimpath -o "$out/reader.exe" @source
    if($LASTEXITCODE){throw 'Build failed'}
    $deps=go list -mod=readonly -deps -f '{{with .Module}}{{.Path}}|{{.Dir}}|{{.Version}}{{end}}' @source
    if($LASTEXITCODE){throw 'Dependency inventory failed'}
    $modules=$deps | Where-Object { $_ -match '\|' } | Sort-Object -Unique
    $inventory=foreach($dep in $modules){
        $name,$folder,$version=$dep -split '\|'
        if(!$version){$version=$commit}
        $label=$name -replace '[^A-Za-z0-9.-]','-'
        $found=Get-ChildItem -LiteralPath $folder -File | Where-Object { $_.Name -match '^(?:LICENSE|LICENCE|COPYING|NOTICE)(?:[.-].*)?$' }
        if(!$found){throw "Missing licensing information for $name"}
        foreach($file in $found){Copy-Item -LiteralPath $file.FullName -Destination "$licenses/$label-$($file.Name)"}
        "$name $version"
    }
    $inventory | Set-Content -LiteralPath "$licenses/modules.txt" -Encoding utf8
    Copy-Item -LiteralPath "$(go env GOROOT)/LICENSE" -Destination "$licenses/Go-LICENSE"
} finally {Pop-Location}
foreach($name in 'along_notes.pyw','selected_notes.py','README.md'){
    Copy-Item -LiteralPath "$PSScriptRoot/$name" -Destination "$out/$name"
}
Get-FileHash -LiteralPath "$out/reader.exe" -Algorithm SHA256

