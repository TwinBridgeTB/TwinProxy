# sign.ps1 - 用 FramePerfect 代码签名证书给 产物\ 下 EXE/DLL 签名（v1.0.9.1 起）
# 用法: powershell -ExecutionPolicy Bypass -File .\sign.ps1 [-Only both|exe|dll]
# 证书: FramePerfect_signing_v2.pfx（10 年有效期，已导入当前用户受信任根/发布者）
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
$proj   = Split-Path $root -Parent                  # TwinProxy
$pfx    = Join-Path $proj "FramePerfect_signing_v2.pfx"
$artif  = Join-Path $proj "产物"
$signtool = "D:\Windows Kits\10\bin\10.0.26100.0\x64\signtool.exe"
$certPwd = "FramePerfect@2026"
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
if (-not (Test-Path -LiteralPath $pfx))      { throw "pfx not found: $pfx" }

foreach ($t in $targets) {
    if (-not (Test-Path -LiteralPath $t)) { Write-Host "跳过（不存在）: $(Split-Path $t -Leaf)"; continue }
    & $signtool sign /f $pfx /p $certPwd /fd SHA256 /d "TwinProxy" /tr $tsUrl /td SHA256 $t
    if ($LASTEXITCODE -ne 0) {
        Write-Host "时间戳签名失败（$tsUrl 不可达？），退化为不带时间戳签名: $(Split-Path $t -Leaf)"
        & $signtool sign /f $pfx /p $certPwd /fd SHA256 /d "TwinProxy" $t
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
