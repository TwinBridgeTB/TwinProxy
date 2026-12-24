param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$ClientDir = "",
    [switch]$SkipAgent
)
# v1.1.2.0: 把最新构建产物自动部署进 B 端客户端实例。
#   · Mod jar  -> <实例>\mods\TwinProxyPatch-<ver>.jar （旧版 TwinProxyPatch-* 移入备份，不硬删）
#   · Agent jar-> <实例>\twinproxy\TwinProxyAgent-<ver>.jar
#   · 版本 JSON 的 -javaagent 指向实例内那份 agent（不再依赖项目目录路径）
# 由 build_all.ps1 末尾自动调用；也可单独运行: -Version 1.1.2.0
$ErrorActionPreference = 'Stop'

$main    = Split-Path $PSScriptRoot -Parent          # TwinProxyMain
$proj    = Split-Path $main -Parent                  # TwinProxy
$modRoot = Join-Path $proj "TwinProxyMod"
$modJar  = Join-Path $modRoot "TwinProxyPatch-$Version.jar"
$agentJar= Join-Path $modRoot "TwinProxyAgent-$Version.jar"

if (-not (Test-Path -LiteralPath $modJar))  { throw "缺少 Mod jar: $modJar" }
if (-not $SkipAgent -and -not (Test-Path -LiteralPath $agentJar)) { throw "缺少 Agent jar: $agentJar" }
# v1.1.5.1: 实例目录已从 versions\DLL 改名为 versions\DLL&JAR大项目测试。
# 默认值不再写死：显式传 -ClientDir 时以参数为准，否则按候选列表自动发现。
# 旧版写死 DLL 时，目录一改名 Test-Path 就 throw，而 build_all 用 try/catch
# 把它吞成一句"警告"，表现为构建全过、jar 实际没部署。
if (-not $ClientDir) {
    $cands = @(
        'D:\BHL\.minecraft\versions\1.21.8NeoForge&1.21.11Fabric@Jar@DLL',
        'D:\BHL\.minecraft\versions\DLL&JAR大项目测试',
        'D:\BHL\.minecraft\versions\DLL'
    )
    foreach ($c in $cands) {
        if (Test-Path -LiteralPath $c) { $ClientDir = $c; break }
    }
}
if (-not $ClientDir) { throw "客户端实例目录未找到：候选目录全部不存在" }
if (-not (Test-Path -LiteralPath $ClientDir)) { throw "客户端实例不存在: $ClientDir" }

# 2026-12-03: 临时/备份目录统一到 <TwinProxy>\Temp（原来落到父级 1.21.8injector\Temp）。
$bakRoot = Join-Path $proj ("Temp\DeployBak\" + (Get-Date -Format "yyyyMMdd_HHmmss"))
$modsDir = Join-Path $ClientDir "mods"
$agentDir= Join-Path $ClientDir "twinproxy"
New-Item -ItemType Directory -Force -Path $modsDir | Out-Null

function Move-ToBak([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return }
    New-Item -ItemType Directory -Force -Path $bakRoot | Out-Null
    try {
        Move-Item -LiteralPath $path -Destination (Join-Path $bakRoot (Split-Path $path -Leaf)) -Force
        Write-Host ("  旧文件移入备份: " + (Split-Path $path -Leaf))
    } catch {
        Write-Warning ("旧文件被占用，未能移走: " + (Split-Path $path -Leaf) + "（游戏是否在运行？）")
    }
}

# ---------- 1) mods：清掉同前缀旧 jar / 旧 bak，放新 jar ----------
$targetMod = Join-Path $modsDir (Split-Path $modJar -Leaf)
Get-ChildItem -LiteralPath $modsDir -File | Where-Object { $_.Name -like "TwinProxyPatch-*.jar*" } | ForEach-Object {
    if ($_.FullName -ne $targetMod) { Move-ToBak $_.FullName }
}
Copy-Item -LiteralPath $modJar -Destination $targetMod -Force
Write-Host ("Mod  -> " + $targetMod)

# ---------- 1b) mods：独立渲染器 jar（v1.2.9.0 新增，此前漏部署） ----------
$rendererJar = Join-Path $modRoot "TwinProxyPatchRenderer-$Version.jar"
if (Test-Path -LiteralPath $rendererJar) {
    $targetRenderer = Join-Path $modsDir (Split-Path $rendererJar -Leaf)
    Get-ChildItem -LiteralPath $modsDir -File | Where-Object { $_.Name -like "TwinProxyPatchRenderer-*.jar*" } | ForEach-Object {
        if ($_.FullName -ne $targetRenderer) { Move-ToBak $_.FullName }
    }
    Copy-Item -LiteralPath $rendererJar -Destination $targetRenderer -Force
    Write-Host ("Renderer -> " + $targetRenderer)
} else {
    Write-Warning ("缺少渲染器 jar（跳过）: " + $rendererJar)
}

# ---------- 2) agent：清旧 agent jar，放新 jar，改 JSON ----------
if (-not $SkipAgent) {
    New-Item -ItemType Directory -Force -Path $agentDir | Out-Null
    $targetAgent = Join-Path $agentDir (Split-Path $agentJar -Leaf)
    Copy-Item -LiteralPath $agentJar -Destination $targetAgent -Force
    Write-Host ("Agent-> " + $targetAgent)
    # v1.1.2.6: PCL 启动器会缓存上一次的 JVM 参数，-javaagent 可能仍指向旧版本文件名。
    # 所以历史 agent jar 不移动、不删除，缓存路径才不会落空。
    # v1.1.5.10 修复: 原实现把新 jar 覆盖到所有历史文件名上，导致 twinproxy\ 里
    # "TwinProxyAgent-1.1.5.3.jar" 装的却是 1.1.5.9 的内容（版本号与内容不符），
    # 且每次构建多一份、目录无限膨胀。现在历史文件保持原样不再覆盖，
    # 只留最近 2 个历史版本，更旧的移入备份（仍不硬删）。
    $oldAgents = @(Get-ChildItem -LiteralPath $agentDir -File -Filter "TwinProxyAgent-*.jar" |
        Where-Object { $_.FullName -ne $targetAgent } |
        Sort-Object LastWriteTime -Descending)
    if ($oldAgents.Count -gt 2) {
        $oldAgents | Select-Object -Skip 2 | ForEach-Object { Move-ToBak $_.FullName }
    }
    if ($oldAgents.Count -gt 0) {
        $keep = @($oldAgents | Select-Object -First 2 -ExpandProperty Name)
        Write-Host ("  保留历史 agent: " + ($keep -join ', '))
    }

    $vjson = Join-Path $ClientDir ((Split-Path $ClientDir -Leaf) + ".json")
    if (-not (Test-Path -LiteralPath $vjson)) {
        $c = Get-ChildItem -LiteralPath $ClientDir -Filter *.json -File | Select-Object -First 1
        if ($c) { $vjson = $c.FullName } else { $vjson = $null }
    }
    if (-not $vjson) {
        Write-Warning "未找到实例版本 JSON，-javaagent 需手动指向: $targetAgent"
    } else {
        # v1.2.8.1: 改成整行重写。旧实现按 "-javaagent:[^\s,]*" 局部替换，
        # 会把行尾那个闭合引号一起吃掉，产出 "-javaagent:\"D:\\...jar\", —— 缺引号的坏 JSON，
        # 启动器直接解析失败，表现为"改完 jar 部署后游戏起不来"。
        $escaped = $targetAgent.Replace('\', '\\')
        $newLine = '      "-javaagent:' + $escaped + '",'
        $lines = [System.IO.File]::ReadAllLines($vjson)
        $hit = 0
        for ($i = 0; $i -lt $lines.Count; $i++) {
            if ($lines[$i] -match '-javaagent:') { $lines[$i] = $newLine; $hit++ }
        }
        if ($hit -gt 0) {
            [System.IO.File]::WriteAllLines($vjson, $lines, (New-Object System.Text.UTF8Encoding $false))
            Write-Host ("JSON : -javaagent 已指向实例内 agent（重写 $hit 行）")
        } else {
            $text = [System.IO.File]::ReadAllText($vjson, [System.Text.Encoding]::UTF8)
            $text = $text -replace '("jvm"\s*:\s*\[)', ("`$1`n" + $newLine)
            [System.IO.File]::WriteAllText($vjson, $text, (New-Object System.Text.UTF8Encoding $false))
            Write-Host "JSON : 首次注入 -javaagent"
        }
        # 严格 JSON 校验（python 的 json 模块比 ConvertFrom-Json 严格）
        $env:TP_VJSON = $vjson
        $chk = & python -c "import json,os;json.loads(open(os.environ['TP_VJSON'],encoding='utf-8').read());print('OK')" 2>&1
        if ($LASTEXITCODE -ne 0) { Write-Warning ("JSON 校验失败: $chk") } else { Write-Host "JSON : 校验 OK" }
        Remove-Item Env:TP_VJSON -ErrorAction SilentlyContinue
    }
}

# ---------- 3) 部署清单 ----------
Write-Host "==> 客户端部署完成，当前 mods:"
Get-ChildItem -LiteralPath $modsDir -File | Select-Object Name, Length, LastWriteTime | Format-Table -AutoSize | Out-String | Write-Host
if (Test-Path -LiteralPath $bakRoot) { Write-Host ("==> 旧文件备份在: " + $bakRoot) }
