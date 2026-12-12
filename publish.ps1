param(
    [Parameter(Mandatory)][long]$RunId,
    [Parameter(Mandatory)][string]$PanelTools,
    [Parameter(Mandatory)][string]$Notes,
    [string]$KeyStore = "$HOME\.android\aiwen-assistant.p12",
    [string]$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Set-Location $PSScriptRoot
$repo = 'jokerXYH/aiwenyun-android'
$version = python -c "from config import APP_VERSION; print(APP_VERSION)"
$tag = "v$version"
$apk = "aiwenyun-$version.apk"
$base = 'https://jokerx.top/downloads/aiwenyun/android'
$remote = '/www/wwwroot/jokerx.top/downloads/aiwenyun/android'
$work = (New-Item -ItemType Directory -Force -Path "build\publish\$tag").FullName
$tools = Join-Path $Sdk 'build-tools\34.0.0'
$run = gh api "repos/$repo/actions/runs/$RunId" | ConvertFrom-Json
if ($run.conclusion -ne 'success' -or $run.event -ne 'push' -or $run.head_branch -ne $tag -or
    $run.path -ne '.github/workflows/build-release.yml' -or $run.head_sha -ne (git rev-parse HEAD) -or
    $run.head_sha -ne (git rev-list -n 1 $tag)) { throw "需要当前提交 $tag 对应的成功构建" }
gh run download $RunId -R $repo -n android-release -D $work
$unsigned = Join-Path $work 'AiwenAssistant-release-unsigned.apk'
$expected = (Get-Content (Join-Path $work 'SHA256SUMS') -First 1).Split(' ')[0]
if ((Get-FileHash $unsigned).Hash -ne $expected) { throw '构建产物哈希不符' }
$signed = Join-Path $work $apk
try {
    $env:AWY_APK_PASS = [Net.NetworkCredential]::new('',(Get-Content -LiteralPath "$KeyStore.dpapi" | ConvertTo-SecureString)).Password
    & "$tools\apksigner.bat" sign --ks $KeyStore --ks-pass env:AWY_APK_PASS --v4-signing-enabled false --out $signed $unsigned
    if ($LASTEXITCODE -ne 0) { throw '签名失败' }
} finally { Remove-Item Env:AWY_APK_PASS -ErrorAction SilentlyContinue }
$cert = & "$tools\apksigner.bat" verify --print-certs $signed
if ($LASTEXITCODE -ne 0 -or ($cert -join ' ') -notmatch '211a502f04a1f5d57135aa27423879dd79ef714b72bd97e10409ea64583820c2') {
    throw '发布证书不匹配'
}
$parts = $version.Split('.')
$code = [int]$parts[0]*10000 + [int]$parts[1]*100 + [int]$parts[2]
$hash = (Get-FileHash $signed).Hash.ToLowerInvariant()
$manifest = Join-Path $work 'version.js'
$data = [ordered]@{versionName=$version;versionCode=$code;apk=$apk;size=(Get-Item $signed).Length;sha256=$hash;notes=$Notes}
[IO.File]::WriteAllText($manifest,('window.AiwenAndroid='+($data | ConvertTo-Json -Compress)+';'))
function Publish-VerifiedFile([string]$File) {
    $name = Split-Path $File -Leaf
    $null = node (Join-Path $PanelTools 'bt-deploy.cjs') upload $File $remote $name
    if ($LASTEXITCODE -ne 0) { throw "上传失败 $name" }
    $copy = Join-Path $work "remote-$name"
    curl.exe --fail --silent --show-error --max-time 90 --retry 3 "$base/$($name)?check=$([guid]::NewGuid())" -o $copy
    if ($LASTEXITCODE -ne 0 -or (Get-FileHash $copy).Hash -ne (Get-FileHash $File).Hash) { throw "服务器校验失败 $name" }
    Write-Output "Verified $name"
}
$null = node (Join-Path $PanelTools 'bt-login.cjs')
if ($LASTEXITCODE -ne 0) { throw '服务器登录失败' }
$latest = gh release list -R $repo --limit 100 --json tagName | ConvertFrom-Json
if ($tag -notin $latest.tagName) {
    gh release create $tag $signed $manifest -R $repo --draft --verify-tag --title "爱问云助手 $tag" --notes "$Notes`n`nSHA256 $hash"
} else {
    $asset = gh release view $tag -R $repo --json assets --jq '.assets[] | select(.name|endswith(".apk")) | .digest'
    if ($asset -ne "sha256:$hash") { throw "已存在不同的发布包，请递增版本号" }
}
Publish-VerifiedFile $signed
Publish-VerifiedFile $manifest
gh release edit $tag -R $repo --draft=false --latest
Write-Output "$base/$apk"
