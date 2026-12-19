# sign.ps1 - 给 产物\ 下的 EXE/DLL 签名
# 证书和口令都不进仓库，从环境变量取：
#   TWINPROXY_PFX      pfx 路径，默认 %APPDATA%\TwinProxy\codesign.pfx
#   TWINPROXY_PFX_PWD  pfx 口令
#   SIGTOOL_EXE        可选，signtool 路径，默认去 Windows Kits 里找
# 没有证书先跑 make_cert.ps1 生成一张自签名的，够自己用。
#
# v1.1.7.2 变更：
#   1) 新增 -Only：build_all.ps1 需要在 dll_data.inc 生成之前只签 DLL、最后只签 EXE，
#      避免最后一步重签 DLL 让已嵌入 EXE 的 inc 变成"旧字节"。
#   2) RFC3161 时间戳服务器不可达时不再直接 throw —— 先试带时间戳，失败退化为不带时间戳签名，
#      否则受限网络下整个构建链会在最后一步失败，产物没签名。
param(
    [ValidateSet('both','exe','dll')]
    [string]$Only = 'both'
)
$ErrorActionPreference = "Stop"

$root   = Split-Path $PSScriptRoot -Parent          # TwinProxyMain
$proj   = Split-Path $root -Parent                  # 仓库根
$subject = "TwinBridgeTB"
$pfx    = if ($env:TWINPROXY_PFX) { $env:TWINPROXY_PFX } else { Join-Path $env:APPDATA "TwinProxy\codesign.pfx" }
$artif  = Join-Path $proj "产物"
$signtool = if ($env:SIGTOOL_EXE) {
    $env:SIGTOOL_EXE
} else {
    $c = Get-ChildItem "${env:ProgramFiles(x86)}\Windows Kits\10\bin" -Recurse -Filter signtool.exe -ErrorAction SilentlyContinue |
         Where-Object { $_.FullName -match '\\x64\\' } | Sort-Object FullName -Descending | Select-Object -First 1
    if ($c) { $c.FullName } else { '' }
}
$certPwd = $env:TWINPROXY_PFX_PWD
if (-not $certPwd) { throw "签名口令未设置：`$env:TWINPROXY_PFX_PWD = '口令'" }
$tsUrl  = "http://timestamp.digicert.com"

$all = @(
    (Join-Path $artif "TwinProxy.exe"),
    (Join-Path $artif "TwinProxy1.21.8.dll")
)
$targets = switch ($Only) {
    'exe'  { @($all[0]) }
    'dll'  { @($all[1]) }
    default { $all }
}

if (-not (Test-Path -LiteralPath $signtool)) { throw "signtool not found: $signtool" }
if (-not (Test-Path -LiteralPath $pfx))      { throw "pfx not found: $pfx（先跑 make_cert.ps1，或设 TWINPROXY_PFX）" }

foreach ($t in $targets) {
    if (-not (Test-Path -LiteralPath $t)) { Write-Host "跳过（不存在）: $(Split-Path $t -Leaf)"; continue }
    & $signtool sign /f $pfx /p $certPwd /fd SHA256 /d $subject /tr $tsUrl /td SHA256 $t
    if ($LASTEXITCODE -ne 0) {
        Write-Host "时间戳签名失败（$tsUrl 不可达？），退化为不带时间戳签名: $(Split-Path $t -Leaf)"
        & $signtool sign /f $pfx /p $certPwd /fd SHA256 /d $subject $t
        if ($LASTEXITCODE -ne 0) { throw "签名失败: $t" }
        Write-Host "已签名（无时间戳）: $(Split-Path $t -Leaf)"
    } else {
        Write-Host "已签名: $(Split-Path $t -Leaf)"
    }
}

Write-Host "==> 验证签名..."
foreach ($t in $targets) {
    if (-not (Test-Path -LiteralPath $t)) { continue }
    & $signtool verify /pa /q $t
    if ($LASTEXITCODE -ne 0) { Write-Host "验证失败: $(Split-Path $t -Leaf)" } else { Write-Host "验证通过: $(Split-Path $t -Leaf)" }
}
Write-Host "==> 签名完成。"
