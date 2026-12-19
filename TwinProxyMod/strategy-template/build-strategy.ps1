# TwinProxy 策略插件构建脚本（v1.0.8.6 热重载）
# 用法: .\build-strategy.ps1 -Version 1.0
# 产物: strategy-1.0.jar —— 放入 B 端 config\hotload\ 目录
#       （Agent 后台每 2 秒检测：新版本号自动加载；或写 reload.flag 强制重载）
param(
    [string]$Version = "1.0",
    [string]$Javac = "",
    [string]$Jar = ""
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
. (Join-Path $root '..\..\TwinProxyMain\scripts\_env.ps1')
$Javac = Get-JavacPath $Javac
$Jar = Get-JarPath $Jar

foreach ($p in @($Javac, $Jar)) {
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少构建依赖: $p" }
}

# 接口/内置策略来自最新 agent jar（PatchStrategy / DefaultStrategy 均 keep 原名）
# v1.2.8.9: 原来写死 TwinProxyPatch-agent-1.0.8.6.jar，agent 改名后直接 throw。改成取最新
$agentJar = Get-ChildItem -LiteralPath (Join-Path $root "..") -Filter "TwinProxyAgent-*.jar" -File -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($null -eq $agentJar) {
    throw "缺少 agent jar（需先 build-agent.ps1 生成）: $root\..\TwinProxyAgent-*.jar"
}
$agentJar = $agentJar.FullName

$out = Join-Path $root "..\.build\strategy-$Version"
if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out | Out-Null

Write-Host "==> 编译 StrategyImpl ($Version)"
& $Javac --release 21 -encoding UTF-8 -cp $agentJar -d $out (Join-Path $root "StrategyImpl.java")
if ($LASTEXITCODE -ne 0) { throw "编译失败" }

$outJar = Join-Path $root "strategy-$Version.jar"
if (Test-Path $outJar) { Remove-Item $outJar -Force }
& $Jar cf $outJar -C $out .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败" }

Write-Host "完成: $outJar"
Write-Host "部署: 复制到 B 端 config\hotload\ 目录（TwinProxy.json 同级的 hotload 文件夹）"
Write-Host "生效: 2 秒内自动加载；升级时把版本号调高再放进去即可"
