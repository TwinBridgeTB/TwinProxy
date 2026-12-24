# TwinProxyPatch JavaAgent 版构建脚本
# 产物: TwinProxyAgent-<Version>.jar（-javaagent 加载，进 twinproxy，不进 mods）
# 依赖: client-intermediary.jar / netty / gson / fabric-loader / asm-9.7.jar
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
# v1.0.8.2: 统一使用当前 B 端实例（DLL反射注入版本测试，Fabric Loader 0.20.0）——
# 与 build-fabric.ps1 保持一致；MC 1.21.11 的 intermediary 映射同源
# v1.1.5.1: 实例目录已改名为 DLL&JAR大项目测试（含中文与 &，路径一律用单引号）。
# 写死 versions\DLL 时 Test-Path 会 throw "缺少构建依赖: ...client-intermediary.jar"，
# 表面像依赖缺失，实际是目录改名。改为候选自动发现。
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
$loaderJar = "D:\BHL\.minecraft\libraries\net\fabricmc\fabric-loader\0.20.1\fabric-loader-0.20.1.jar"
$gsonJar   = "D:\BHL\.minecraft\libraries\com\google\code\gson\gson\2.13.2\gson-2.13.2.jar"
$brigadierJar = "D:\BHL\.minecraft\libraries\com\mojang\brigadier\1.3.10\brigadier-1.3.10.jar"
$nettyBufferJar = "D:\BHL\.minecraft\libraries\io\netty\netty-buffer\4.2.7.Final\netty-buffer-4.2.7.Final.jar"
$nettyCommonJar = "D:\BHL\.minecraft\libraries\io\netty\netty-common\4.2.7.Final\netty-common-4.2.7.Final.jar"
$nettyCodecJar  = "D:\BHL\.minecraft\libraries\io\netty\netty-codec\4.1.118.Final\netty-codec-4.1.118.Final.jar"
$nettyTransportJar = "D:\BHL\.minecraft\libraries\io\netty\netty-transport\4.2.7.Final\netty-transport-4.2.7.Final.jar"
$asmJar  = Join-Path $root "tools\asm-9.10.1.jar"
$asmTreeJar = Join-Path $root "tools\asm-tree-9.10.1.jar"
$encSrc  = Join-Path $root "tools\StringEncryptor.java"

foreach ($p in @($Javac, $Jar, $clientJar, $loaderJar, $gsonJar, $brigadierJar, $nettyBufferJar, $nettyCommonJar, $nettyCodecJar, $nettyTransportJar, $asmJar, $asmTreeJar, $encSrc)) {
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少构建依赖: $p" }
}

$out  = Join-Path $root "out\Agent"
$stage = Join-Path $root ".build\agent-stage"
$encCls = Join-Path $root ".build\stringenc"
$decJava = Join-Path $root ".build\StringDecrypt.java"
$outJar = Join-Path $root "TwinProxyAgent-$Version.jar"

foreach ($d in @($out, $stage, $encCls)) {
    if (Test-Path $d) { Remove-Item $d -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}

# 版本号写入 TwinProxyPatch.java
$javaSrc = Join-Path $root "Src\Common\com\twinproxypatch\TwinProxyPatch.java"
$javaText = [System.IO.File]::ReadAllText($javaSrc, [System.Text.Encoding]::UTF8)
$javaText = [System.Text.RegularExpressions.Regex]::Replace(
    $javaText, 'VERSION\s*=\s*"[^"]*"', "VERSION = `"$Version`"")
[System.IO.File]::WriteAllText($javaSrc, $javaText, (New-Object System.Text.UTF8Encoding $false))

Write-Host "==> javac 编译 (--release 21)"
$dfuJar = "D:\BHL\.minecraft\libraries\com\mojang\datafixerupper\10.0.21\datafixerupper-10.0.21.jar"
$cp = "$clientJar;$loaderJar;$gsonJar;$brigadierJar;$nettyBufferJar;$nettyCommonJar;$nettyCodecJar;$nettyTransportJar;$asmJar;$asmTreeJar;$dfuJar"
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' --release 21 -encoding UTF-8 -XDstringConcat=inline -cp $cp -d $out `
    "$root\Src\Common\com\twinproxypatch\PatchLog.java" `
    "$root\Src\Common\com\twinproxypatch\GeoEntityMap.java" `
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
    "$root\Src\Common\com\twinproxypatch\handler\IdRewriteHandler.java" `
    "$root\Src\Agent\com\twinproxypatch\agent\TwinPatchAgent.java" `
    "$root\Src\Agent\com\twinproxypatch\agent\Transformed.java" `
    "$root\Src\Agent\com\twinproxypatch\agent\Hook.java" `
    "$root\Src\Common\com\twinproxypatch\policy\PacketFilterAction.java" `
    "$root\Src\Common\com\twinproxypatch\policy\PacketFilterRule.java" `
    "$root\Src\Common\com\twinproxypatch\policy\PacketFilterRuleSet.java" `
    "$root\Src\Common\com\twinproxypatch\policy\McMapper.java" `
    "$root\Src\Common\com\twinproxypatch\policy\McMapperC.java" `
    "$root\Src\Common\com\twinproxypatch\hotreload\PatchStrategy.java" `
    "$root\Src\Common\com\twinproxypatch\hotreload\StrategyGateway.java" `
    "$root\Src\Common\com\twinproxypatch\patch\BlockRegistrar.java" `
    "$root\Src\Common\com\twinproxypatch\patch\ChunkIdRemap.java" `
    "$root\Src\Common\com\twinproxypatch\patch\PacketSink.java"
if ($LASTEXITCODE -ne 0) { throw "javac 编译失败" }

# ── 字符串加密（全部 class：patch + agent + handler） ──
Write-Host "==> 字符串加密..."
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' -cp $asmJar -d $encCls $encSrc
if ($LASTEXITCODE -ne 0) { throw "StringEncryptor 编译失败" }
$javaExe2 = Join-Path (Split-Path $Javac -Parent) "java.exe"
& $javaExe2 -cp "$encCls;$asmJar" StringEncryptor $out $decJava 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "字符串加密失败" }
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' --release 21 -encoding UTF-8 -d $out $decJava
if ($LASTEXITCODE -ne 0) { throw "StringDecrypt 编译失败" }
# javac 大数组初始化帧 bug 修复（Java 25 验证器）：重算 StringDecrypt 的 StackMapTable
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' -cp "$asmJar;$asmTreeJar" -d $encCls "$root\tools\FixFrames.java"
& $javaExe2 -cp "$encCls;$asmJar;$asmTreeJar" FixFrames "$out\com\twinproxypatch\StringDecrypt.class"
if ($LASTEXITCODE -ne 0) { throw "StringDecrypt 帧修复失败" }


# ── 打包 agent jar ──
# v1.0.8.5: 不再合并 ASM 库进 jar——B 端是 Fabric 环境，classpath 自带 asm-9.11.jar（loader 依赖），
# agent jar 内嵌 ASM 会导致 Fabric Loader 启动时 verifyClasspath 检测到 duplicate ASM 类 → 游戏直接启动失败
# （java.lang.IllegalStateException: duplicate ASM classes found on classpath）。
# AgentTransformer 运行期从 classpath 加载 ASM（Fabric 环境必有），StringDecrypt 不需要 ASM。
Write-Host "==> 打包 $outJar (不含 ASM，运行期用 classpath 的 asm)"
New-Item -ItemType Directory -Force -Path "$stage\META-INF" | Out-Null
@"
Manifest-Version: 1.0
Premain-Class: com.twinproxypatch.agent.TwinPatchAgent
Agent-Class: com.twinproxypatch.agent.TwinPatchAgent
Can-Retransform-Classes: true
Created-By: TwinProxy build

"@ | Set-Content -LiteralPath "$stage\META-INF\MANIFEST.MF" -Encoding ascii
Copy-Item -Recurse -Force "$out\*" $stage
if (Test-Path $outJar) { Remove-Item $outJar -Force }
& $Jar cfm $outJar "$stage\META-INF\MANIFEST.MF" -C $stage .
if ($LASTEXITCODE -ne 0) { throw "jar 打包失败" }

# ── ProGuard（keep 全部：字节码/反射硬编码引用类名，仅流程保留） ──
$proguardJar = Join-Path $root "tools\proguard-7.4.2\lib\proguard.jar"
$jdkBase = "D:\Java文件\Java 17\jmods\java.base.jmod"
if (-not (Test-Path $proguardJar)) { throw "缺少 ProGuard: $proguardJar" }
if (-not (Test-Path $jdkBase)) { throw "缺少 Java 17 jmod: $jdkBase" }
$libs = @($jdkBase, $clientJar, $loaderJar, $gsonJar, $brigadierJar, $nettyBufferJar, $nettyCommonJar, $nettyCodecJar, $nettyTransportJar) |
    ForEach-Object { "-libraryjars `"$_`"" }
$pgCfg = Join-Path $root ".build\agent-proguard.pro"
$cfgBody = @"
-injars  `"$outJar`"
-outjars `"$outJar.obf.jar`"
$($libs -join "`n")
-dontwarn
-dontnote
-dontshrink
-dontoptimize
# 只 keep 必须的类，其他都混淆
-keep class com.twinproxypatch.agent.TwinPatchAgent { *; }
-keep class com.twinproxypatch.agent.AgentTransformer { *; }
# v1.1.2.5: SafeWriter 是 ClassWriter 子类，必须保留类名与方法名。
# 之前它是匿名内部类 AgentTransformer$1，ProGuard 把 getCommonSuperClass 改名后
# 覆盖关系失效，ASM 走基类实现去 Class.forName 解析 MC 类 →
# transform 抛 TypeNotPresentException（class_2909 / class_148），hook 全部失效。
-keep class com.twinproxypatch.agent.AgentTransformer$** { *; }
-keep class com.twinproxypatch.agent.Transformed { *; }
-keep class com.twinproxypatch.StringDecrypt { *; }
# PatchConfig：Gson 反射读字段 + 代码里有硬编码字符串引用内部类名
-keep class com.twinproxypatch.PatchConfig { *; }
-keep class com.twinproxypatch.PatchConfig$** { *; }
# v1.2.1.6: LogTexts 必须整体保留原名。agent 的类会被游戏 classloader 加载，
#   若 agent 侧把 toEnglish 混淆成 a()、mod 侧 keep 原名，两边签名对不上；
#   若两边都改名，游戏侧在 mod jar 里就找不到 PatchLog 引用的这个类，
#   实测后果是连接线程抛 NoClassDefFoundError: com/twinproxypatch/LogTexts，
#   Netty 直接 close，表现为「无法连接至服务器」且服务端一个包都没收到。
-keep class com.twinproxypatch.LogTexts { *; }
# v1.1.2.9: Hook 是 Agent 里唯一按类名+方法名反射的入口
#   Class.forName("com.twinproxypatch.agent.Hook") + getMethod("onTick"/"decode"/...)
# 被混淆成 com.twinproxypatch.a 后 getResource 与 forName 全部落空，
# 实测每 tick 重试一次、打印 2781 条 "method onTick not cached"，hook 完全空转。
-keep class com.twinproxypatch.agent.Hook { *; }
-keep class com.twinproxypatch.agent.Hook$** { *; }
# v1.1.5.1: IdRewriteHandler 是 ASM 注入按「类名+方法名」字符串定位的调用目标。
#   AgentTransformer.injectCodecEncodeIdMap 里写的是
#       INVOKESTATIC com/twinproxypatch/handler/IdRewriteHandler.mapOutbound (I)I
#   而 -keepnames 只固定类名，方法名仍会被混淆（实测 v1.1.5.0 产物里
#   mapOutbound 已变成 c(int)），注入后运行期必抛 NoSuchMethodError。
#   mapInbound / shouldRewrite 走编译期绑定不受影响，但为了整套 API 一致，整体 keep。
-keep class com.twinproxypatch.handler.IdRewriteHandler { *; }
# v1.1.3.0: 类名不能混淆。Transformed 的 DEFINE_LIST 按原始全限定名把类手动
# define 进 Knot 类加载器（Knot 的 classPathGroups 不含 agent jar），一旦类名被
# 混淆成 a/b/c，define 与 forName 同时落空，Hook 链上的类会从别处加载到旧版本，
# 运行时报 NoSuchMethodError: 'void com.twinproxypatch.e.q()'。
# -keepnames 只固定类名，方法体和成员名照旧混淆。
-keepnames class com.twinproxypatch.**
# v1.1.3.1: 下面这些类和 Fabric Mod jar 里的是"同名同源但分别编译"的两份。
# Mod jar 未混淆，若 agent 侧把方法名混淆掉，运行时先由 Mod jar 提供该 class，
# agent 的字节码按混淆名调用就报 NoSuchMethodError
#   （实测 PacketFilterRuleSet.c() = 未混淆版 defaults()，每 2 秒刷一条热重载异常）。
# 这些类必须两边签名完全一致，因此整体 keep。
-keep class com.twinproxypatch.policy.** { *; }
-keep class com.twinproxypatch.hotreload.** { *; }
-keep class com.twinproxypatch.NoopBridge { *; }
-keep class com.twinproxypatch.NoopBridge$** { *; }
-keep class com.twinproxypatch.TwinProxyPatch { *; }
# v1.2.9.3: 核心类加密。EncLoader 按字符串常量找 tpx/<全限定名>.bin，
#   ProGuard 不改字符串，实现类名必须原样；class 在打包最后一步换密文。
-keep class com.twinproxypatch.EncLoader { *; }
-keep class com.twinproxypatch.TranslationC { public static *; }
-keep class com.twinproxypatch.policy.McMapperC { *; }
# v1.1.3.2: Gson 靠反射读 Field.getGenericType() 和 @SerializedName，需要保留
# Signature 与注解属性。ProGuard 默认会删掉 Signature，让 List<T> 这类泛型字段
# 退化成 raw List，解析成 LinkedTreeMap → ClassCastException。
-keepattributes Signature
-keepattributes *Annotation*
"@
[System.IO.File]::WriteAllText($pgCfg, $cfgBody, (New-Object System.Text.UTF8Encoding $false))
Write-Host "==> ProGuard 混淆..."
$javaExe = Join-Path (Split-Path $Javac -Parent) "java.exe"
& $javaExe -jar $proguardJar "@$pgCfg" 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "ProGuard 混淆失败" }
Move-Item -Force "$outJar.obf.jar" $outJar

# ── BytecodeHardener 字节码加固（控制流混淆 + 垃圾代码） ──
# v1.1.4.3: 灰度③开启。原注释理由"字节码插桩可能导致类加载内存爆炸"，
# 实测根因是插桩代码本身有三处 bug（IMUL→LSTORE 类型不符、槽位重叠、插在入口 label 前），
# 导致 59/61 个类抛 ArrayIndexOutOfBoundsException 被静默回退，插桩从未真正生效。
# 修复后 61/61 全成功，产物膨胀 1.14x。本轮用它实测运行期内存。
Write-Host "==> BytecodeHardener 字节码加固..."
$hardSrc = Join-Path $root "tools\BytecodeHardener.java"
$hardClsDir = Join-Path $root ".build\hardener"
if (Test-Path $hardClsDir) { Remove-Item $hardClsDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path $hardClsDir | Out-Null
Write-Host "==> 编译 BytecodeHardener..."
& $Javac '-J-Dstdout.encoding=UTF-8' '-J-Dstderr.encoding=UTF-8' -cp "$asmJar;$asmTreeJar" -d $hardClsDir $hardSrc 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "BytecodeHardener 编译失败" }

Write-Host "==> BytecodeHardener 字节码加固..."
$hardOutJar = "$outJar.hard.jar"
& $javaExe2 '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp "$hardClsDir;$asmJar;$asmTreeJar" BytecodeHardener $outJar $hardOutJar "com/twinproxypatch/agent/TwinPatchAgent" 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw "BytecodeHardener 加固失败" }
if (-not (Test-Path -LiteralPath $hardOutJar)) { throw "BytecodeHardener 未产出 $hardOutJar" }
Move-Item -Force $hardOutJar $outJar

# ── 核心类加密（空壳 + 运行期解密） ──
# v1.2.9.3: TranslationC / McMapperC 换成 tpx/*.bin 密文，EncLoader 运行时解。
$pyEnc = Get-Command python -ErrorAction SilentlyContinue
if (-not $pyEnc) { throw "缺少 python，无法加密核心类" }
$pyExe = if ($pyEnc.Source) { $pyEnc.Source } else { $pyEnc.Definition }
Write-Host "==> 核心类加密..."
& $pyExe (Join-Path $root "tools\enc_classes.py") $outJar "com.twinproxypatch.TranslationC" "com.twinproxypatch.policy.McMapperC"
if ($LASTEXITCODE -ne 0) { throw "核心类加密失败" }

# 清理误放的 org 目录（若在脚本根目录）
if (Test-Path (Join-Path $root "org")) { Remove-Item (Join-Path $root "org") -Recurse -Force }

# ── 旧产物归档到 Bak\Mod\Agent ──
$bakDir = 'D:\Administrator\mc\1.21.8injector\TwinProxy\Bak\Mod\Agent'
if (-not (Test-Path -LiteralPath $bakDir)) { New-Item -ItemType Directory -Force -Path $bakDir | Out-Null }
$staleJars = @(Get-ChildItem -LiteralPath $root -Filter 'TwinProxy*agent-*.jar' -File -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -ne $outJar })
foreach ($s in $staleJars) {
    Copy-Item -LiteralPath $s.FullName -Destination $bakDir -Force
    Remove-Item -LiteralPath $s.FullName -Force
    Write-Host "==> 旧版本归档: $($s.Name) -> Bak\Mod\Agent"
}
if ($staleJars.Count -eq 0) { Write-Host "==> 无旧版本需归档" }

Write-Host "完成: $outJar (Agent)"
try { Stop-Transcript | Out-Null } catch { }

