# TwinProxyPatch Fabric 版构建脚本（离线手编，不依赖 Gradle/Loom）
# 与 Forge 版共存于同一 mod 目录：
#   - Fabric 版: src\com\twinproxypatch\... + out-fabric\（本脚本产物）
# 依赖本机资源：
#   - 1.21.11 Fabric 实例的 intermediary 客户端 jar（.fabric\remappedJars\...\client-intermediary.jar）
#   - sponge-mixin jar、fabric-loader jar（实例 libraries）
#   - 任意 JDK（默认 D:\Java文件\Java25，可用 -Javac 覆盖）
param(
    [string]$Javac = "D:\Java文件\Java25\bin\javac.exe",
    [string]$Jar = "D:\Java文件\Java25\bin\jar.exe",
    [string]$Version = ""
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot

# 版本号只有一处：TwinProxyMod\version.txt。命令行传了则以命令行为准
if (-not $Version) {
    $vf = Join-Path $root 'version.txt'
    if (Test-Path -LiteralPath $vf) { $Version = (Get-Content -LiteralPath $vf -Raw).Trim() }
    if (-not $Version) { throw '未传 -Version，且 TwinProxyMod\version.txt 不存在' }
}

# 编译日志统一落盘到 TwinProxy\Bulidlogs
$__logDir = 'D:\Administrator\mc\1.21.8injector\TwinProxy\Bulidlogs'
if (-not (Test-Path -LiteralPath $__logDir)) { New-Item -ItemType Directory -Force -Path $__logDir | Out-Null }
$__title = [System.IO.Path]::GetFileNameWithoutExtension($PSCommandPath)
$__stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$__logFile = Join-Path $__logDir ('{0}-{1}-{2}.log' -f $__title, $Version, $__stamp)
try { Start-Transcript -LiteralPath $__logFile -Force | Out-Null } catch { Write-Host "日志记录未启用: $($_.Exception.Message)" }
# v1.1.5.1: 实例目录已改名为 DLL&JAR大项目测试（含中文与 &，路径一律用单引号）。
# 写死 versions\DLL 时 Test-Path 会 throw "缺少构建依赖"，表面像依赖缺失，实际是目录改名。
$mcInst = ''
foreach ($c in @('D:\BHL\.minecraft\versions\1.21.11Fabric&DLL@Jar',
                 'D:\BHL\.minecraft\versions\1.21.8NeoForge&1.21.11Fabric@Jar@DLL',
                 'D:\BHL\.minecraft\versions\DLL&JAR大项目测试',
                 'D:\BHL\.minecraft\versions\DLL')) {
    if (Test-Path -LiteralPath $c) { $mcInst = $c; break }
}
if (-not $mcInst) { throw '找不到 1.21.11 Fabric 客户端实例（候选目录均不存在）' }
# v1.2.3.1: remappedJars 版本目录随 loader 升级变化（0.20.0→0.20.1），改为动态发现
$ciDir = Get-ChildItem -LiteralPath "$mcInst\.fabric\remappedJars" -Directory -Filter 'minecraft-1.21.11-*' -ErrorAction SilentlyContinue |
         Sort-Object Name -Descending | Select-Object -First 1
if (-not $ciDir) { throw "缺少 client-intermediary.jar: $mcInst\.fabric\remappedJars\minecraft-1.21.11-*" }
$clientJar = Join-Path $ciDir.FullName 'client-intermediary.jar'
$mixinJar  = "D:\BHL\.minecraft\libraries\net\fabricmc\sponge-mixin\0.17.5+mixin.0.8.7\sponge-mixin-0.17.5+mixin.0.8.7.jar"
$loaderJar = "D:\BHL\.minecraft\libraries\net\fabricmc\fabric-loader\0.20.1\fabric-loader-0.20.1.jar"
$gsonJar   = "D:\BHL\.minecraft\libraries\com\google\code\gson\gson\2.13.2\gson-2.13.2.jar"
$brigadierJar = "D:\BHL\.minecraft\libraries\com\mojang\brigadier\1.3.10\brigadier-1.3.10.jar"
$nettyBufferJar = "D:\BHL\.minecraft\libraries\io\netty\netty-buffer\4.2.7.Final\netty-buffer-4.2.7.Final.jar"
$nettyCommonJar = "D:\BHL\.minecraft\libraries\io\netty\netty-common\4.2.7.Final\netty-common-4.2.7.Final.jar"
$nettyCodecJar  = "D:\BHL\.minecraft\libraries\io\netty\netty-codec\4.1.118.Final\netty-codec-4.1.118.Final.jar"
$nettyTransportJar = "D:\BHL\.minecraft\libraries\io\netty\netty-transport\4.2.7.Final\netty-transport-4.2.7.Final.jar"
$jspecifyJar = "D:\BHL\.minecraft\libraries\org\jspecify\jspecify\1.0.0\jspecify-1.0.0.jar"
$jomlJar = "D:\BHL\.minecraft\libraries\org\joml\joml\1.10.9\joml-1.10.9.jar"
$fastutilJar = "D:\BHL\.minecraft\libraries\it\unimi\dsi\fastutil\8.5.15\fastutil-8.5.15.jar"
# 1.21.11 的 Block 子类需要 com.mojang.serialization.MapCodec（datafixerupper）
$dfuJar = "D:\BHL\.minecraft\libraries\com\mojang\datafixerupper\10.0.21\datafixerupper-10.0.21.jar"

foreach ($p in @($Javac, $Jar, $clientJar, $mixinJar, $loaderJar, $gsonJar, $brigadierJar, $nettyBufferJar, $nettyCommonJar, $nettyCodecJar, $nettyTransportJar, $jspecifyJar, $jomlJar, $fastutilJar, $dfuJar)) {
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少构建依赖: $p" }
}

$out  = Join-Path $root "out\Patch"
$stage = Join-Path $root ".build\stage"
$outJar = Join-Path $root "TwinProxyPatch-$Version.jar"

if (Test-Path $out)   { Remove-Item $out -Recurse -Force }
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $out, $stage | Out-Null

Write-Host "==> javac 编译 (--release 21)"
# v1.0.7.2: 构建前把 TwinProxyPatch.java 的兜底 VERSION 常量同步为实际版本，
# 与 jar 名 / fabric.mod.json / 运行时日志四处对齐（用户要求硬编码对齐版本号）
$javaSrc = Join-Path $root "Src\Common\com\twinproxypatch\TwinProxyPatch.java"
$javaText = [System.IO.File]::ReadAllText($javaSrc, [System.Text.Encoding]::UTF8)
$javaText = [System.Text.RegularExpressions.Regex]::Replace(
    $javaText, 'VERSION\s*=\s*"[^"]*"', "VERSION = `"$Version`"")
[System.IO.File]::WriteAllText($javaSrc, $javaText, (New-Object System.Text.UTF8Encoding $false))
# -XDstringConcat=inline: 强制字符串拼接走 StringBuilder+LDC（默认 invokedynamic 会把字符串藏进
#   BootstrapMethods，导致 StringEncryptor 的 visitLdcInsn 收集不到，无法加密）
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' --release 21 -encoding UTF-8 -XDstringConcat=inline `
    -cp "$clientJar;$mixinJar;$loaderJar;$gsonJar;$brigadierJar;$nettyBufferJar;$nettyCommonJar;$nettyCodecJar;$nettyTransportJar;$jspecifyJar;$jomlJar;$fastutilJar;$dfuJar" `
    -d $out `
    "$root\Src\Common\com\twinproxypatch\PatchLog.java" `
    "$root\Src\Common\com\twinproxypatch\GeoEntityMap.java" `
    "$root\Src\Common\com\twinproxypatch\patch\AEntityTypes.java" `
    "$root\Src\Common\com\twinproxypatch\RayProbe.java" `
    "$root\Src\Common\com\twinproxypatch\LogTexts.java" `
    "$root\Src\Common\com\twinproxypatch\PatchConfig.java" `
    "$root\Src\Common\com\twinproxypatch\PatchCore.java" `
    "$root\Src\Common\com\twinproxypatch\ExitPacketTracker.java" `
    "$root\Src\Common\com\twinproxypatch\NoopBridge.java" `
    "$root\Src\Common\com\twinproxypatch\PatchGui.java" `
    "$root\Src\Common\com\twinproxypatch\PatchDiag.java" `
    "$root\Src\Common\com\twinproxypatch\Translation.java" `
    "$root\Src\Common\com\twinproxypatch\TranslationC.java" `
    "$root\Src\Common\com\twinproxypatch\EncLoader.java" `
    "$root\Src\Common\com\twinproxypatch\ViaErrorTolerance.java" `
    "$root\Src\Common\com\twinproxypatch\TwinProxyPatch.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\ClientConfigurationPacketListenerImplMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\IdMapFallbackMixin.java" `
    "$root\Src\Common\com\twinproxypatch\handler\IdRewriteHandler.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\DisconnectedScreenMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\MinecraftMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\PacketDecoderMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\PacketDecoderOuterMixin.java" `
    "$root\Src\Common\com\twinproxypatch\policy\PacketFilterAction.java" `
    "$root\Src\Common\com\twinproxypatch\policy\PacketFilterRule.java" `
    "$root\Src\Common\com\twinproxypatch\policy\PacketFilterRuleSet.java" `
    "$root\Src\Common\com\twinproxypatch\policy\McMapper.java" `
    "$root\Src\Common\com\twinproxypatch\policy\McMapperC.java" `
    "$root\Src\Common\com\twinproxypatch\hotreload\PatchStrategy.java" `
    "$root\Src\Common\com\twinproxypatch\hotreload\StrategyGateway.java" `
    "$root\Src\Patch\com\twinproxypatch\patch\BlockStateFallback.java" `
    "$root\Src\Common\com\twinproxypatch\patch\BlockRegistrar.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\BlockStateIdRemapMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\ViaBlockStateMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\McHeadlessMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\ViaEntityMappingMixin.java" `
    "$root\Src\Patch\com\twinproxypatch\mixin\ViaItemMappingMixin.java" `
    "$root\Src\Common\com\twinproxypatch\patch\ChunkIdRemap.java" `
    "$root\Src\Common\com\twinproxypatch\patch\DataTranslator.java" `
    "$root\Src\Common\com\twinproxypatch\patch\GeoBridge.java" `
    "$root\Src\Common\com\twinproxypatch\patch\EcMapSink.java" `
    "$root\Src\Common\com\twinproxypatch\patch\PacketSink.java" `
    "$root\Src\Agent\com\twinproxypatch\agent\Hook.java"
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败" }

# ── 字符串加密（ASM 字节码级：LDC string → StringDecrypt.decrypt(idx)） ──
$asmJar  = Join-Path $root "tools\asm-9.7.jar"
$asmTreeJar = Join-Path $root "tools\asm-tree-9.7.jar"
$encSrc  = Join-Path $root "tools\StringEncryptor.java"
$encCls  = Join-Path $root ".build\stringenc"
$decJava = Join-Path $root ".build\StringDecrypt.java"
if (-not (Test-Path $asmJar))  { throw "缺少 ASM: $asmJar" }
if (-not (Test-Path $encSrc))  { throw "缺少 StringEncryptor: $encSrc" }
if (Test-Path $encCls) { Remove-Item $encCls -Recurse -Force }
New-Item -ItemType Directory -Force -Path $encCls | Out-Null
Write-Host "==> 字符串加密..."
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' -cp $asmJar -d $encCls $encSrc
if ($LASTEXITCODE -ne 0) { throw "StringEncryptor 编译失败" }
$javaExe2 = Join-Path (Split-Path $Javac -Parent) "java.exe"
& $javaExe2 -cp "$encCls;$asmJar" StringEncryptor $out $decJava 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "字符串加密失败" }
# 编译 StringDecrypt 进 out
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' --release 21 -d $out $decJava
if ($LASTEXITCODE -ne 0) { throw "StringDecrypt 编译失败" }

Write-Host "==> 打包 $outJar"
New-Item -ItemType Directory -Force -Path "$stage\META-INF" | Out-Null
@"
Manifest-Version: 1.0
Created-By: TwinProxy build

"@ | Set-Content -LiteralPath "$stage\META-INF\MANIFEST.MF" -Encoding ascii
Copy-Item "$root\Src\Patch\fabric.mod.json" "$stage\fabric.mod.json"
# 替换版本号：fabric.mod.json 里的版本号硬编码，改成实际传入的版本号
# v1.0.7.2: 无 BOM UTF-8 写入——PowerShell 5.1 的 -Encoding UTF8 会带 BOM，
# Fabric 加载器解析 JSON 有失败风险
$cfgText = [System.IO.File]::ReadAllText("$stage\fabric.mod.json", [System.Text.Encoding]::UTF8)
$cfgText = $cfgText -replace '"version":\s*"[^"]*"', "`"version`": `"$Version`""
[System.IO.File]::WriteAllText("$stage\fabric.mod.json", $cfgText, (New-Object System.Text.UTF8Encoding $false))
Copy-Item "$root\Src\Patch\mixins.twinproxypatch.json" "$stage\mixins.twinproxypatch.json"
Copy-Item "$root\Src\Patch\pack.mcmeta" "$stage\pack.mcmeta"
Copy-Item -Recurse -Force "$out\*" $stage

if (Test-Path $outJar) { Remove-Item $outJar -Force }
& $Jar cfm $outJar "$stage\META-INF\MANIFEST.MF" -C $stage .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败" }

# ── ProGuard 混淆（仅改名，不收缩/不优化） ──
$proguardJar = Join-Path $root "tools\proguard-7.4.2\lib\proguard.jar"
$proguardCfg  = Join-Path $root "proguard-fabric.pro"
$pgTmpCfg     = Join-Path $root ".build\proguard-$Version.pro"
if (-not (Test-Path $proguardJar)) { throw "缺少 ProGuard: $proguardJar" }
if (-not (Test-Path $proguardCfg))  { throw "缺少混淆配置: $proguardCfg" }

# 动态生成含 libraryjars 的完整配置
# 注意：ProGuard 7.4.2 最大支持 class 65（Java 21），Java 25 的 jmod 读不了，
#       用 Java 17 的 java.base.jmod 作 library（class 61，足够解析 java.lang.*）
$jdkBase = "D:\Java文件\Java 17\jmods\java.base.jmod"
if (-not (Test-Path $jdkBase)) { throw "缺少 Java 17 jmod: $jdkBase" }
$libs = @($jdkBase, $clientJar, $mixinJar, $loaderJar, $gsonJar, $brigadierJar, $nettyBufferJar, $nettyCommonJar, $nettyCodecJar, $nettyTransportJar, $jomlJar, $fastutilJar, $dfuJar) |
    ForEach-Object { "-libraryjars `"$_`"" }
$cfgBody = @"
-injars  `"$outJar`"
-outjars `"$outJar.obf.jar`"
$($libs -join "`n")
-dontwarn
-dontnote
"@ + "`n" + [System.IO.File]::ReadAllText($proguardCfg, [System.Text.Encoding]::UTF8)
# 无 BOM UTF-8 写入（ProGuard 不认 BOM）
# v1.0.8.6: 必须 UTF-8 读取 proguard-fabric.pro——PS5.1 Get-Content 默认 ANSI，
# 会把 UTF-8 中文注释末尾换行吞进 GBK 双字节，导致下一行 -keep 被并进注释
#（Transformed 的 keep 规则消失 → 该类被 ProGuard 改名 → MC 注入点 NoClassDefFoundError）
[System.IO.File]::WriteAllText($pgTmpCfg, $cfgBody, (New-Object System.Text.UTF8Encoding $false))

Write-Host "==> ProGuard 混淆..."
$javaExe = Join-Path (Split-Path $Javac -Parent) "java.exe"
& $javaExe -jar $proguardJar "@$pgTmpCfg" 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "ProGuard 混淆失败" }

Move-Item -Force "$outJar.obf.jar" $outJar

# ── BytecodeHardener 字节码加固（控制流混淆 + 垃圾代码） ──
$hardSrc = Join-Path $root "tools\BytecodeHardener.java"
$hardClsDir = Join-Path $root ".build\hardener"
if (Test-Path $hardClsDir) { Remove-Item $hardClsDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $hardClsDir | Out-Null
Write-Host "==> 编译 BytecodeHardener..."
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' -cp "$asmJar;$asmTreeJar" -d $hardClsDir $hardSrc 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "BytecodeHardener 编译失败" }

Write-Host "==> BytecodeHardener 字节码加固..."
$hardOutJar = "$outJar.hard.jar"
& $javaExe '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp "$hardClsDir;$asmJar;$asmTreeJar" BytecodeHardener $outJar $hardOutJar "com/twinproxypatch/TwinProxyPatch" 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "BytecodeHardener 加固失败" }
Move-Item -Force $hardOutJar $outJar

# ── 实体几何与贴图资源（放在加固之后追加，避免被 ProGuard 过滤） ──
$geoSrc = "D:\Administrator\mc\1.21.8injector\TwinProxy\Temp\GeoEntity_20261213"
$rendererAssets = Join-Path $root 'Src\Renderer\assets\twinproxypatch'
# Temp 可能被清理，兜底直接用渲染器那份资产（同一个 63 实体源）
if (Test-Path -LiteralPath (Join-Path $geoSrc 'geo')) {
    $geoDir = Join-Path $geoSrc 'geo'; $animDir = Join-Path $geoSrc 'anim'; $texDir = Join-Path $geoSrc 'tex'
} elseif (Test-Path -LiteralPath (Join-Path $rendererAssets 'geo')) {
    $geoDir = Join-Path $rendererAssets 'geo'; $animDir = Join-Path $rendererAssets 'anim'; $texDir = Join-Path $rendererAssets 'textures\entity'
    Write-Host "==> 实体资源源缺失，改用渲染器资产: $rendererAssets"
} else {
    $geoDir = $null
}
if ($geoDir) {
    $assetStage = Join-Path $root ".build\assets"
    if (Test-Path $assetStage) { Remove-Item $assetStage -Recurse -Force }
    New-Item -ItemType Directory -Force -Path "$assetStage\assets\twinproxypatch\geo", "$assetStage\assets\twinproxypatch\textures\entity", "$assetStage\assets\twinproxypatch\anim" | Out-Null
    Get-ChildItem -LiteralPath $geoDir -Filter '*.json' | Copy-Item -Destination "$assetStage\assets\twinproxypatch\geo"
    if (Test-Path -LiteralPath $animDir) {
        Get-ChildItem -LiteralPath $animDir -Filter '*.json' | Copy-Item -Destination "$assetStage\assets\twinproxypatch\anim"
    }
    if (Test-Path -LiteralPath $texDir) {
        Get-ChildItem -LiteralPath $texDir -Filter '*.png' | Copy-Item -Destination "$assetStage\assets\twinproxypatch\textures\entity"
    }
    $geoCount = (Get-ChildItem -LiteralPath "$assetStage\assets\twinproxypatch\geo" -Filter '*.json').Count
    Write-Host "==> 追加实体资源: geo=$geoCount"
    & $Jar uf $outJar -C $assetStage .
    if ($LASTEXITCODE -ne 0) { throw "jar 追加实体资源失败" }
} else {
    Write-Host "==> 跳过实体资源: 缺少 $geoSrc"
}

# ── 内嵌 EC 资源包（只挑自定义命名空间，原版纹理覆盖仍走外部包） ──
$resSrc = "D:\Administrator\mc\1.21.8injector\TwinProxy\Res\assets"
if (Test-Path -LiteralPath $resSrc) {
    $nsList = @('ec', 'easecation', 'garden_pot', 'park_plus', 'plants', 'crafting_stations',
        'pixelmon_storages', 'workshop_six', 'gachamachine', 'elitecreatures',
        'nogs_menagerie', 'christmas_pack_fur', 'bedrockloader')
    $resStage = Join-Path $root ".build\assets_res"
    if (Test-Path $resStage) { Remove-Item $resStage -Recurse -Force }
    $resFiles = 0
    $resMissing = @()
    foreach ($ns in $nsList) {
        $srcNs = Join-Path $resSrc $ns
        if (-not (Test-Path -LiteralPath $srcNs)) { $resMissing += $ns; continue }
        $dstNs = Join-Path $resStage "assets\$ns"
        New-Item -ItemType Directory -Force -Path $dstNs | Out-Null
        Copy-Item -Path "$srcNs\*" -Destination $dstNs -Recurse -Force
        $resFiles += (Get-ChildItem -LiteralPath $dstNs -Recurse -File).Count
    }
    Write-Host "==> 内嵌资源包: $resFiles 个文件, $($nsList.Count - $resMissing.Count) 个命名空间"
    if ($resMissing.Count -gt 0) { Write-Host "    缺命名空间: $($resMissing -join ', ')" }
    if ($resFiles -gt 0) {
        & $Jar uf $outJar -C $resStage .
        if ($LASTEXITCODE -ne 0) { throw "jar 追加资源包失败" }
    }
} else {
    Write-Host "==> 跳过内嵌资源包: 缺少 $resSrc"
}

# ── 核心类加密（空壳 + 运行期解密） ──
# v1.2.9.3: TranslationC / McMapperC 的 class 从 jar 里换成 tpx/*.bin 密文，
# 运行时由 EncLoader 用 SEED 派生的密钥流解开再 defineClass。
# 必须放在所有资源追加之后，避免后续 jar uf 把删掉的 class 又带回来。
$pyEnc = Get-Command python -ErrorAction SilentlyContinue
if (-not $pyEnc) { throw "缺少 python，无法加密核心类" }
$pyExe = if ($pyEnc.Source) { $pyEnc.Source } else { $pyEnc.Definition }
Write-Host "==> 核心类加密..."
& $pyExe (Join-Path $root "tools\enc_classes.py") $outJar "com.twinproxypatch.TranslationC" "com.twinproxypatch.policy.McMapperC"
if ($LASTEXITCODE -ne 0) { throw "核心类加密失败" }

# ── 旧产物归档到 Bak\Mod\Patch ──
# 只备份不删除旧版的场景没有意义，改为出包即归档：目录留当前版，历史进 Bak
$bakDir = 'D:\Administrator\mc\1.21.8injector\TwinProxy\Bak\Mod\Patch'
if (-not (Test-Path -LiteralPath $bakDir)) { New-Item -ItemType Directory -Force -Path $bakDir | Out-Null }
$staleJars = @(Get-ChildItem -LiteralPath $root -Filter 'TwinProxyPatch-*.jar' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -ne $outJar -and $_.Name -notlike '*agent*' })
foreach ($s in $staleJars) {
    Copy-Item -LiteralPath $s.FullName -Destination $bakDir -Force
    Remove-Item -LiteralPath $s.FullName -Force
    Write-Host "==> 旧版本归档: $($s.Name) -> Bak\Mod\Patch"
}
if ($staleJars.Count -eq 0) { Write-Host "==> 无旧版本需归档" }

Write-Host "完成: $outJar (已混淆)"
try { Stop-Transcript | Out-Null } catch { }



