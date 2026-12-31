# TwinProxyPatchRenderer 构建脚本（独立渲染模组，只编 Renderer\src）
# 产物: Renderer\TwinProxyPatchRenderer-<Version>.jar
# 与 build-fabric.ps1 / build-agent.ps1 平级，互不影响
param(
    [string]$Javac = "D:\Java文件\Java25\bin\javac.exe",
    [string]$Jar = "D:\Java文件\Java25\bin\jar.exe",
    [string]$Version = ""
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$rroot = Join-Path $root 'Src\Renderer'

# 版本号只有一处：TwinProxyMod\version.txt。命令行传了则以命令行为准
if (-not $Version) {
    $vf = Join-Path $root 'version.txt'
    if (Test-Path -LiteralPath $vf) { $Version = (Get-Content -LiteralPath $vf -Raw).Trim() }
    if (-not $Version) { throw '未传 -Version，且 TwinProxyMod\version.txt 不存在' }
}

$__logDir = 'D:\Administrator\mc\1.21.8injector\TwinProxy\Bulidlogs'
if (-not (Test-Path -LiteralPath $__logDir)) { New-Item -ItemType Directory -Force -Path $__logDir | Out-Null }
$__stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$__logFile = Join-Path $__logDir ('build-renderer-{0}-{1}.log' -f $Version, $__stamp)
try { Start-Transcript -LiteralPath $__logFile -Force | Out-Null } catch { Write-Host "日志记录未启用: $($_.Exception.Message)" }

$mcInst = ''
foreach ($c in @('D:\BHL\.minecraft\versions\1.21.11Fabric&DLL@Jar',
                 'D:\BHL\.minecraft\versions\1.21.8NeoForge&1.21.11Fabric@Jar@DLL',
                 'D:\BHL\.minecraft\versions\DLL&JAR大项目测试',
                 'D:\BHL\.minecraft\versions\DLL')) {
    if (Test-Path -LiteralPath $c) { $mcInst = $c; break }
}
if (-not $mcInst) { throw '找不到 1.21.11 Fabric 客户端实例' }

$ciDir = Get-ChildItem -LiteralPath "$mcInst\.fabric\remappedJars" -Directory -Filter 'minecraft-1.21.11-*' -ErrorAction SilentlyContinue |
         Sort-Object Name -Descending | Select-Object -First 1
if (-not $ciDir) { throw "缺少 client-intermediary.jar" }
$clientJar = Join-Path $ciDir.FullName 'client-intermediary.jar'

$mixinJar     = "D:\BHL\.minecraft\libraries\net\fabricmc\sponge-mixin\0.17.5+mixin.0.8.7\sponge-mixin-0.17.5+mixin.0.8.7.jar"
$loaderJar    = "D:\BHL\.minecraft\libraries\net\fabricmc\fabric-loader\0.20.1\fabric-loader-0.20.1.jar"
$gsonJar      = "D:\BHL\.minecraft\libraries\com\google\code\gson\gson\2.13.2\gson-2.13.2.jar"
$jspecifyJar  = "D:\BHL\.minecraft\libraries\org\jspecify\jspecify\1.0.0\jspecify-1.0.0.jar"
$jomlJar      = "D:\BHL\.minecraft\libraries\org\joml\joml\1.10.9\joml-1.10.9.jar"
$fastutilJar  = "D:\BHL\.minecraft\libraries\it\unimi\dsi\fastutil\8.5.15\fastutil-8.5.15.jar"
$dfuJar       = "D:\BHL\.minecraft\libraries\com\mojang\datafixerupper\10.0.21\datafixerupper-10.0.21.jar"
# class_2561 是 brigadier 的 Message 实现类，Screen 构造器一碰 Text 就要求它
$brigadierJar = (Get-ChildItem -LiteralPath 'D:\BHL\.minecraft\libraries\com\mojang\brigadier' -Recurse -Filter 'brigadier-*.jar' |
                 Sort-Object Name -Descending | Select-Object -First 1).FullName
# 包计数 mixin 要 ByteBuf
$nettyBuf     = "D:\BHL\.minecraft\libraries\io\netty\netty-buffer\4.1.118.Final\netty-buffer-4.1.118.Final.jar"
$nettyCommon  = "D:\BHL\.minecraft\libraries\io\netty\netty-common\4.1.118.Final\netty-common-4.1.118.Final.jar"
# ModUI 点击上行要 class_2535/class_634 的 netty 血缘（SimpleChannelInboundHandler 在 netty-transport），
# 逐个补模块是个无底洞，直接把 libraries 下 io\netty 全带上
$nettyAll = (Get-ChildItem -LiteralPath 'D:\BHL\.minecraft\libraries\io\netty' -Recurse -Filter '*.jar' |
             ForEach-Object { $_.FullName }) -join ';'
# 调参与快照直接轮询 GLFW 键位
$lwjglJar     = "D:\BHL\.minecraft\libraries\org\lwjgl\lwjgl\3.4.1\lwjgl-3.4.1.jar"
$glfwJar      = "D:\BHL\.minecraft\libraries\org\lwjgl\lwjgl-glfw\3.4.1\lwjgl-glfw-3.4.1.jar"

foreach ($p in @($Javac, $Jar, $clientJar, $mixinJar, $loaderJar, $gsonJar, $jspecifyJar, $jomlJar, $fastutilJar, $dfuJar, $nettyBuf, $nettyCommon, $lwjglJar, $glfwJar)) {
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少构建依赖: $p" }
}

$out   = Join-Path $root 'out\Renderer'
$stage = Join-Path $root '.build\renderer-stage'
$outJar = Join-Path $root "TwinProxyPatchRenderer-$Version.jar"

if (Test-Path $out)   { Remove-Item $out -Recurse -Force }
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out, $stage | Out-Null

# 版本号四处对齐：常量 / fabric.mod.json / jar 名 / 运行时日志
$constSrc = Join-Path $rroot 'com\twinproxypatchrenderer\TwinProxyPatchRenderer.java'
$t = [System.IO.File]::ReadAllText($constSrc, [System.Text.Encoding]::UTF8)
$t = [System.Text.RegularExpressions.Regex]::Replace($t, 'VER\s*=\s*"[^"]*"', "VER = `"$Version`"")
[System.IO.File]::WriteAllText($constSrc, $t, (New-Object System.Text.UTF8Encoding $false))
$fmj = Join-Path $rroot 'fabric.mod.json'
$j = [System.IO.File]::ReadAllText($fmj, [System.Text.Encoding]::UTF8)
$j = [System.Text.RegularExpressions.Regex]::Replace($j, '"version"\s*:\s*"[^"]*"', "`"version`": `"$Version`"")
[System.IO.File]::WriteAllText($fmj, $j, (New-Object System.Text.UTF8Encoding $false))

$srcs = Get-ChildItem -LiteralPath $rroot -Recurse -Filter '*.java' | ForEach-Object { $_.FullName }
Write-Host "==> javac 编译 $($srcs.Count) 个源文件 (--release 21)"
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' --release 21 -proc:none -nowarn -encoding UTF-8 `
    -cp "$clientJar;$mixinJar;$loaderJar;$gsonJar;$jspecifyJar;$jomlJar;$fastutilJar;$dfuJar;$brigadierJar;$lwjglJar;$glfwJar;$nettyAll" `
    -d $out $srcs
if ($LASTEXITCODE -ne 0) { throw "javac 失败，退出码 $LASTEXITCODE" }

Write-Host '==> 组装 jar'
robocopy $out $stage /E /NFL /NDL /NJH /NJS | Out-Null
Copy-Item (Join-Path $rroot 'fabric.mod.json') $stage
Copy-Item (Join-Path $rroot 'mixins.twinproxypatchrenderer.json') $stage
# 1.3.6.6: 之前这里只打 Src\Renderer\assets（127 个），把整套 EC 资源包漏了，
# 而 1.3.5.7 里是 5669 个 —— 换了渲染器反而丢贴图，方块只能紫黑。
# 顺序：先铺 Res\assets（排除 minecraft，那是原版覆盖，进渲染 mod 会盖掉全游戏资源），
# 再用 Src\Renderer\assets 覆盖同名项，保证 geo/entity 贴图以源码为准。
$resAssets = 'D:\Administrator\mc\1.21.8injector\TwinProxy\Res\assets'
if (Test-Path -LiteralPath $resAssets) {
    Write-Host '==> 合入 EC 资源包'
    robocopy $resAssets (Join-Path $stage 'assets') /E /NFL /NDL /NJH /NJS /XD (Join-Path $resAssets 'minecraft') | Out-Null
}
robocopy (Join-Path $rroot 'assets') (Join-Path $stage 'assets') /E /NFL /NDL /NJH /NJS | Out-Null
if (Test-Path $outJar) { Remove-Item $outJar -Force }
& $Jar --create --file $outJar -C $stage .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败，退出码 $LASTEXITCODE" }

$n = & $Jar tf $outJar | Measure-Object -Line
Write-Host "==> 完成: $outJar ($((Get-Item $outJar).Length) 字节 / $($n.Lines) 条目)"
Write-Host '==> 未自动部署；测试时装进 mods 即可'
try { Stop-Transcript | Out-Null } catch {}
