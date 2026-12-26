# PowerShell 7. Synthetic input only. Never write the response body, headers or credentials.
param([Parameter(Mandatory)][string]$CredentialFile,[switch]$Research,[switch]$SearchOnly,[switch]$Stream,[switch]$CacheCheck)
$ErrorActionPreference='Stop'
$secret=ConvertTo-SecureString (Get-Content -LiteralPath $CredentialFile -Raw)
$session=[guid]::NewGuid().ToString()
$headers=@{'session-id'=$session;Authorization='Bearer '+[Net.NetworkCredential]::new('',$secret).Password}
function Invoke-PublicProbe($path,$payload){
 $bytes=[Text.Encoding]::UTF8.GetBytes(($payload | ConvertTo-Json -Depth 15 -Compress))
 $timer=[Diagnostics.Stopwatch]::StartNew()
 try {
  $r=Invoke-WebRequest -Uri ("https://140.83.39.23/along-ai/v1/"+$path) -Method Post -Headers $headers -MaximumRedirection 0 -TimeoutSec 140 -ContentType 'application/json' -Body $bytes -SkipHttpErrorCheck
 } catch {throw "Gateway transport failed: $($_.Exception.GetType().Name)"}
 if($r.StatusCode -ne 200){throw "HTTP $($r.StatusCode)"}
 if($payload.stream){
  $wire=if($r.Content -is [byte[]]){[Text.Encoding]::UTF8.GetString($r.Content)}else{$r.Content}
  Write-Host "mime=$($r.Headers['Content-Type']) length=$($wire.Length)"
  $events=@($wire -split "`n" | Where-Object { $_ -match '^data: *\{' } | ForEach-Object {($_ -replace '^data: *','') | ConvertFrom-Json})
  Write-Host "event counts: $(($events | Group-Object type | ForEach-Object {"$($_.Name)=$($_.Count)"}) -join ' ')"
  Write-Host "citation events: $(@($events | Where-Object {$_.annotation.type -eq 'url_citation'}).Count)"
  $obj=$events[-1].response
 }else{$obj=$r.Content | ConvertFrom-Json}
 if($obj.model -ne 'gpt-6.3-astra'){throw 'unexpected model'}
 $u=$obj.usage
 Write-Host (@{endpoint=$path;ms=$timer.ElapsedMilliseconds;bytes=$bytes.Length;cache=($r.Headers['X-Along-Cache'] -join '');input=($u.prompt_tokens ?? $u.input_tokens);output=($u.completion_tokens ?? $u.output_tokens);cached=($u.prompt_tokens_details.cached_tokens ?? $u.input_tokens_details.cached_tokens);reasoning=($u.completion_tokens_details.reasoning_tokens ?? $u.output_tokens_details.reasoning_tokens)} | ConvertTo-Json -Compress)
 return $obj
}
try {
 if(!$SearchOnly){
 $body=[ordered]@{model='gpt-6.3-astra';reasoning_effort='low';max_completion_tokens=600;tools=@(@{type='function';function=@{name='read_schedule';description='Read schedule for a given day';parameters=@{type='object';properties=@{day=@{type='integer'}};required=@('day')}}});messages=@(@{role='user';content='Use read_schedule for day 2, then answer only the remaining minutes from its result.'})}
 $first=Invoke-PublicProbe 'chat/completions' $body
 $one=$first.choices[0]
 $call=$one.message.tool_calls[0]
 if($one.finish_reason -ne 'tool_calls' -or !$call.id -or $call.function.name -ne 'read_schedule' -or ($call.function.arguments|ConvertFrom-Json).day -ne 2){throw 'missing function'}
 $body.messages+=@(@{role='assistant';tool_calls=$one.message.tool_calls;content=$null},@{role='tool';tool_call_id=$call.id;content='{"remaining_minutes":37}'})
 $second=Invoke-PublicProbe 'chat/completions' $body
 if($second.choices[0].finish_reason -ne 'stop' -or $second.choices[0].message.content -notmatch '37'){throw 'result not consumed'}
 Write-Host 'tool roundtrip OK'
 if($CacheCheck){$null=Invoke-PublicProbe 'chat/completions' $body}
 }
 if($Research -or $SearchOnly){
  $result=Invoke-PublicProbe 'responses' @{stream=[bool]$Stream;model='gpt-6.3-astra';reasoning=@{effort='high'};tools=@(@{type='web_search'});input='必须执行 web_search 并提供 url_citation。搜索故宫博物院官网最新官方参观路线，从哪座门进出？只给一句话加官网引用。';max_output_tokens=1600}
  Write-Host "fields: $($result.psobject.properties.name -join ',') items: $(@($result.output).Count)"
  foreach($item in $result.output){Write-Host "item fields: $($item.psobject.properties.name -join ',')"}
  Write-Host "types: $($result.output.type -join ',') content: $($result.output.content.type -join ',') annotations: $($result.output.content.annotations.type -join ',') inline-links: $([regex]::Matches(($result.output.content.text -join ''),'https://').Count)"
  $links=@($result.output.content.annotations | Where-Object {$_.type -eq 'url_citation' -and $_.url -like 'https://*'})
  Write-Host "Responses status=$($result.status) citations=$($links.Count) search=$(@($result.output | Where-Object type -eq 'web_search_call').Count)"
 }
}finally{$headers.Clear();$secret.Dispose()}
