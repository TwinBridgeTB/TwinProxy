# TwinProxy 完整加固构建脚本（每次编译必须走这里，防遗漏）
# 用法:  powershell -ExecutionPolicy Bypass -File .\build_all.ps1 [-SkipJar] [-DllVersion 1.0.7.2] [-ModVersion 1.0.7.2]
# 默认行为:
#   - 版本号自动 +1（读 gui.cpp 现有 v1.0.x.y → 末位 +1），写入 EXE/DLL/Web 四处
#   - Mod jar 版本默认跟随主程序版本（附属项目随主版本同步更新，不再独立停在旧号）
#   - 编译 DLL → 密钥流加密生成 dll_data.inc（只嵌 16 字节种子，不落密钥表）→ 编译 EXE
#   - 备份未加壳原件到 Temp\<同名>.bak（v1.1.6.4 起不再写进 产物\，避免误分发）+ UPX 加壳 + PE 时间戳随机化
#   - 构建 Mod jar（ProGuard + ASM 字符串加密，build-fabric.ps1 内建）
param(
    [string]$DllVersion = "",
    [string]$ModVersion = "",
    [switch]$SkipJar,
    [string]$VersionJson = ""   # v1.0.8.2: B 端实例 version json（缺省自动发现）
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent        # TwinProxyMain

# 编译日志统一落盘到 TwinProxy\Bulidlogs
$__logDir = 'D:\Administrator\mc\1.21.8injector\TwinProxy\Bulidlogs'
if (-not (Test-Path -LiteralPath $__logDir)) { New-Item -ItemType Directory -Force -Path $__logDir | Out-Null }
$__title = [System.IO.Path]::GetFileNameWithoutExtension($PSCommandPath)
$__stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$__ver = if ($ModVersion) { $ModVersion } elseif ($DllVersion) { $DllVersion } else { 'auto' }
$__logFile = Join-Path $__logDir ('{0}-{1}-{2}.log' -f $__title, $__ver, $__stamp)
try { Start-Transcript -LiteralPath $__logFile -Force | Out-Null } catch { Write-Host "日志记录未启用: $($_.Exception.Message)" }
$proj = Split-Path $root -Parent                # TwinProxy
$artifacts = Join-Path $proj "产物"
$ninja = "D:\Microsoft Visual Studio\18\Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja\ninja.exe"
$vcvars = "D:\Microsoft Visual Studio\18\VC\Auxiliary\Build\vcvars64.bat"
$upx = Join-Path $proj "TwinProxyMod\tools\upx-4.2.4-win64\upx.exe"
$cmake = "D:\CMake\bin\cmake.exe"

if (-not (Test-Path $vcvars)) { throw "vcvars64.bat not found: $vcvars" }
if (-not (Test-Path $ninja))  { throw "ninja not found: $ninja" }

# ---------- 0. 源码乱码检测（v1.0.7.2：发现乱码阻止编译，强制先修） ----------
# v1.1.6.6: python 可能是 Alias（Source 为空，取 Definition），否则会误判“未找到 python”而跳过检测
$pyCmd = Get-Command python -ErrorAction SilentlyContinue
$py = $null
if ($pyCmd) { $py = if ($pyCmd.Source) { $pyCmd.Source } else { $pyCmd.Definition } }
if (-not $py) {
    $pyCmd = Get-Command python3 -ErrorAction SilentlyContinue
    if ($pyCmd) { $py = if ($pyCmd.Source) { $pyCmd.Source } else { $pyCmd.Definition } }
}
if ($py) {
    # v1.1.7.2 修复: 原来写 Join-Path $proj "TwinProxy"（$proj 本身就是 TwinProxy 根，
    # 拼成 TwinProxy\TwinProxy 目录不存在，扫描必失败）
    & $py (Join-Path $PSScriptRoot "scan_mojibake.py") --root $proj
    if ($LASTEXITCODE -ne 0) { throw "源码存在乱码/非法 UTF-8，请先修复再编译" }
} else {
    Write-Warning "未找到 python，跳过乱码检测"
}

# ---------- 1. 版本号自动 +1 ----------
# v1.0.8.1: 支持 4 段版本（1.0.8.x 线），正则 {1,2} 兼容 3/4 段
# v1.0.9.0: 末位满 9 进位——1.0.8.9 → 1.0.9.0（不再出现 1.0.8.10），
#           依次向前借位：末位 9 置 0、前一位 +1；前一位也是 9 继续进位
if (-not $DllVersion) {
    $guiText = [System.IO.File]::ReadAllText((Join-Path $root "injector\ui\gui.cpp"))
    $m = [regex]::Match($guiText, 'v\d+\.\d+(\.\d+){1,2} · FramePerfect')
    if (-not $m.Success) { throw "无法从 gui.cpp 定位当前版本" }
    $cur = ($m.Value -split ' · ')[0]      # v1.0.x.y
    $parts = $cur -split '\.'
    for ($i = $parts.Count - 1; $i -ge 0; $i--) {
        $n = [int]$parts[$i]
        if ($n -ne 9) { $parts[$i] = ($n + 1).ToString(); break }
        $parts[$i] = "0"
    }
    $DllVersion = ($parts -join '.').Substring(1)     # 去掉 'v'
}
Write-Host "==> 版本: v$DllVersion"
# v1.0.7.3: Mod jar 版本默认跟随主程序版本（附属项目随主版本同步更新）
if (-not $ModVersion) {
    $ModVersion = $DllVersion
    Write-Host "==> Mod jar 版本跟随主版本: v$ModVersion"
}

# v1.2.9.0: 版本号只留一处——写回 TwinProxyMod\version.txt，
# 三个 build-*.ps1 不带 -Version 时都读它，避免默认值和实际版本各走各的
# -SkipJar 时不动 jar 版本线：EXE/DLL 和 jar 是两条独立版本线，写错会把 jar 构建串号
$verFile = Join-Path $proj "TwinProxyMod\version.txt"
if (-not $SkipJar) {
    try {
        [System.IO.File]::WriteAllText($verFile, ($ModVersion + "`r`n"), (New-Object System.Text.UTF8Encoding $true))
        Write-Host "==> 已写 version.txt: $ModVersion"
    } catch {
        Write-Warning "version.txt 写入失败: $_"
    }
} else {
    Write-Host "==> -SkipJar：跳过 version.txt（保留 $((Get-Content -LiteralPath $verFile -ErrorAction SilentlyContinue).Trim())）"
}

# ---------- 2. 版本号写入四处源码 ----------
function Set-Version($file, $pattern) {
    $c = [System.IO.File]::ReadAllText($file)     # .NET 读 UTF-8（PS5.1 Get-Content 按 ANSI 会乱码）
    $m = [regex]::Match($c, $pattern)
    if (-not $m.Success) {
        Write-Warning "未找到版本模式: $file ($pattern)"
        return
    }
    $repl = $m.Value -replace 'v\d+\.\d+(\.\d+){1,2}', "v$DllVersion"
    $c = [regex]::Replace($c, $pattern, $repl)
    [System.IO.File]::WriteAllText($file, $c, (New-Object System.Text.UTF8Encoding $false))
}
Set-Version (Join-Path $root "injector\ui\gui.cpp")          'v\d+\.\d+(\.\d+){1,2} · FramePerfect'
# v1.1.7.2 修复: 原来指向 native\server\lifecycle.cpp —— 7 个编译单元归堆后该文件已不存在，
# Set-Version 只打 warning 就返回，DLL 内版本串永远停在旧值。实际文案在 native\logging\log_texts.cpp。
Set-Version (Join-Path $root "native\logging\log_texts.cpp") 'TwinProxy DLL v\d+\.\d+(\.\d+){1,2}'
# v1.3.1.18: Java 三处版本常量 + 两个 fabric.mod.json 也必须跟随，否则 jar 版本永远停在旧号
$jVerFiles = @(
    @{ f = Join-Path $proj "TwinProxyMod\Src\Common\com\twinproxypatch\TwinProxyPatch.java";                    p = '(VERSION\s*=\s*")[^"]+(")' },
    @{ f = Join-Path $proj "TwinProxyMod\Src\Renderer\com\twinproxypatchrenderer\TwinProxyPatchRenderer.java";  p = '(VER\s*=\s*")[^"]+(")' },
    @{ f = Join-Path $proj "TwinProxyMod\Src\Renderer\fabric.mod.json";                                         p = '("version"\s*:\s*")[^"]+(")' },
    @{ f = Join-Path $proj "TwinProxyMod\Src\Patch\fabric.mod.json";                                            p = '("version"\s*:\s*")[^"]+(")' }
)
foreach ($jv in $jVerFiles) {
    if (-not $SkipJar) {
        if (-not (Test-Path -LiteralPath $jv.f)) { Write-Warning "缺文件: $($jv.f)"; continue }
        $jc = [System.IO.File]::ReadAllText($jv.f, [System.Text.Encoding]::UTF8)
        $jn = [regex]::Replace($jc, $jv.p, ('${1}' + $ModVersion + '${2}'), 1)
        if ($jn -ne $jc) { [System.IO.File]::WriteAllText($jv.f, $jn, (New-Object System.Text.UTF8Encoding $false)) }
    }
}
if ($SkipJar) {
    Write-Host "==> -SkipJar：跳过 Java/fabric.mod 版本同步（jar 线保持 1.3.5.x）"
} else {
    Write-Host "==> 版本已同步: Java/fabric.mod v$ModVersion"
}
# v1.1.0.2: DLL 端面板 web_panel.cpp 已移除（EXE 端独占 60215），无版本同步
# v1.1.6.6: EXE 内嵌 Web 面板已不显示版本号（避免每次构建后成旧提示），无版本同步
# v1.1.0.1: C# 独立控制面板（TwinProxyWeb）已弃用，不再同步版本（EXE 内嵌面板 web_panel_exe.cpp 已取代）
# Set-Version (Join-Path $proj "TwinProxyWeb\Program.cs")    'v\d+\.\d+(\.\d+){1,2} · 127\.0\.0\.1'
# v1.0.8.1: EXE 资源 VERSIONINFO 也要随版本更新（icon.rc 两处格式：逗号分隔 + 点分隔）
# 4 段版本（1.0.8.1）不再追加 .0（否则 5 段超出 VERSIONINFO 上限）
$iconRc = Join-Path $root "injector\res\icon.rc"
$iconText = [System.IO.File]::ReadAllText($iconRc)
if ($DllVersion -match '^\d+\.\d+\.\d+\.\d+$') { $verComma = $DllVersion -replace '\.', ',' } else { $verComma = ("$DllVersion.0") -replace '\.', ',' }
# v1.0.8.1: [\d,]+ 不含 \s——避免贪婪吃掉 FILEVERSION 后的换行导致 RC2167
$iconText = [System.Text.RegularExpressions.Regex]::Replace($iconText, 'FILEVERSION\s+[\d,]+', "FILEVERSION $verComma")
$iconText = [System.Text.RegularExpressions.Regex]::Replace($iconText, 'PRODUCTVERSION\s+[\d,]+', "PRODUCTVERSION $verComma")
$iconText = [System.Text.RegularExpressions.Regex]::Replace($iconText, 'FileVersion",\s*"[\d.]+"', "FileVersion`", `"$DllVersion`"")
$iconText = [System.Text.RegularExpressions.Regex]::Replace($iconText, 'ProductVersion",\s*"[\d.]+"', "ProductVersion`", `"$DllVersion`"")
[System.IO.File]::WriteAllText($iconRc, $iconText, (New-Object System.Text.UTF8Encoding $false))
Write-Host "==> 版本已同步: EXE资源 v$DllVersion"

# v1.0.8.2: DLL 版本资源（native\version.rc）此前遗漏，未随构建更新——补上
$verRc = Join-Path $root "native\version.rc"
$verText = [System.IO.File]::ReadAllText($verRc)
$verText = [System.Text.RegularExpressions.Regex]::Replace($verText, 'FILEVERSION\s+[\d,]+', "FILEVERSION $verComma")
$verText = [System.Text.RegularExpressions.Regex]::Replace($verText, 'PRODUCTVERSION\s+[\d,]+', "PRODUCTVERSION $verComma")
$verText = [System.Text.RegularExpressions.Regex]::Replace($verText, 'FileVersion",\s*"[\d.]+"', "FileVersion`", `"$DllVersion`"")
$verText = [System.Text.RegularExpressions.Regex]::Replace($verText, 'ProductVersion",\s*"[\d.]+"', "ProductVersion`", `"$DllVersion`"")
[System.IO.File]::WriteAllText($verRc, $verText, (New-Object System.Text.UTF8Encoding $false))
Write-Host "==> 版本已同步: DLL资源 v$DllVersion"

# ---------- 2c. 加密日志文案表（必须在编译 DLL 之前） ----------
# 从 log_texts.cpp 的明文表生成 native\logging\log_texts_enc.inc 密文表。
# 明文表在源码里被 #if defined(TP_USE_ENCRYPTED_TEXTS) 排除，不进二进制；
# 每次编译前重跑，保证文案改动立即生效（否则 .inc 与源码不同步）。
Write-Host "==> [0/5] 加密日志文案表..."
$encLogTexts = Join-Path $PSScriptRoot "enc_log_texts.py"
$encInc      = Join-Path $root "native\logging\log_texts_enc.inc"
if (Test-Path $encLogTexts) {
    python $encLogTexts
    if ($LASTEXITCODE -ne 0) { throw "日志文案加密生成失败" }
} elseif (Test-Path $encInc) {
    Write-Warning "未找到 enc_log_texts.py，沿用已有的 log_texts_enc.inc（可能是旧版本）"
} else {
    throw "既没有 enc_log_texts.py 也没有 log_texts_enc.inc，DLL 无法编译"
}

# ---------- 3. 编译 DLL ----------
Write-Host "==> [1/5] 编译 DLL..."
# v1.0.8.5: native/sources.txt 新增源文件后必须重新 configure，否则 ninja 不编译新文件（LNK2019）
if (Test-Path $cmake) {
    # v1.1.7.2 修复: 原命令只给 -S/-B，没指定 generator —— 本机 VS 18 不在注册表路径，
    # CMake 自动探测 Visual Studio 必失败。改为显式 Ninja + 显式 CMAKE_MAKE_PROGRAM，
    # 并且 build 目录统一为 build-ninja（与历史 native 脚本同一套配置，增量复用）。
    # v1.1.7.2 注: 每个 -Dxxx=yyy 必须整体加单引号。PowerShell 会把未加引号的
    # -DCMAKE_POLICY_VERSION_MINIMUM=3.5 在点号处拆开，CMake 收到 "3" 和多余路径 ".5" 后直接报错。
    & $cmake -S $root -B "$root\build-ninja" -G Ninja '-DCMAKE_BUILD_TYPE=Release' "-DCMAKE_MAKE_PROGRAM=$ninja" '-DCMAKE_POLICY_VERSION_MINIMUM=3.5' | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "CMake configure 失败" }
} else {
    Write-Warning "未找到 cmake.exe，跳过 configure（若新增了源文件会链接失败）"
}
C:\Windows\System32\cmd.exe /c "call `"$vcvars`" >nul 2>&1 && `"$ninja`" -C `"$root\build-ninja`" MinecraftProxy_msvc"
if ($LASTEXITCODE -ne 0) { throw "DLL 编译失败" }

# ---------- 3a. 嵌入编译期 .text 基线（必须在签名之前） ----------
# patch 会改写 DLL 文件字节：签完再改会让签名失效，所以顺序必须是
# 编译 → 嵌基线 → 签名 → 生成 dll_data.inc，保证 inc 里嵌的是最终签好的 DLL。
Write-Host "==> [1a/5] 嵌入 .text 编译期基线..."
$crcPatcher = Join-Path $PSScriptRoot "patch_text_crc.py"
$dllForCrc = Join-Path $artifacts "TwinProxy1.21.8.dll"
if (Test-Path $crcPatcher) {
    & python $crcPatcher $dllForCrc
    if ($LASTEXITCODE -ne 0) { throw ".text 基线嵌入失败" }
} else {
    Write-Warning "未找到 patch_text_crc.py，DLL 将不带编译期基线（启动校验会自动跳过）"
}

# ---------- 3b. 签名 DLL（v1.1.7.2 新增：必须在 dll_data.inc 生成之前） ----------
# 原脚本把签名放在最后一步，dll_data.inc 从"未签名 DLL"生成 —— EXE 内嵌的永远是没签的 DLL，
# 提取出来后签名校验必失败。现在先签再嵌，最后只补签 EXE。
Write-Host "==> [1b/5] 签名 DLL（先签名，再嵌入 inc）..."
$dll = Join-Path $artifacts "TwinProxy1.21.8.dll"
& C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "sign.ps1") -Only dll
if ($LASTEXITCODE -ne 0) { throw "DLL 签名失败" }
if (-not (Test-Path -LiteralPath $dll)) { throw "DLL 未生成: $dll" }
Write-Host "  DLL $( (Get-Item $dll).Length ) B 已签名"

# 已签名 DLL 归档一份：构建末尾会清掉中间产物，这份留给回退/单独分发
$bakDllDir = Join-Path $proj "Bak\DLL"
if (-not (Test-Path -LiteralPath $bakDllDir)) { New-Item -ItemType Directory -Force -Path $bakDllDir | Out-Null }
Copy-Item -LiteralPath $dll -Destination (Join-Path $bakDllDir "TwinProxy1.21.8-v$DllVersion.dll") -Force
Write-Host "==> DLL 归档: Bak\DLL\TwinProxy1.21.8-v$DllVersion.dll"

# ---------- 4. 密钥流加密 → dll_data.inc ----------
# v1.2.9.2: 原来在这里直接 XOR 并把 256 字节密钥整张落进 inc，
# 密文和密钥并排放着等于没加密。改成只落 16 字节种子，
# 运行期由 cli.cpp 的 SplitMix64 流展开（算法与 enc_dll.py 一一对应）。
Write-Host "==> [2/5] 生成加密 dll_data.inc..."
$encDllPy = Join-Path $PSScriptRoot "enc_dll.py"
if (-not (Test-Path -LiteralPath $encDllPy)) { throw "缺少 enc_dll.py: $encDllPy" }
& python $encDllPy (Join-Path $artifacts "TwinProxy1.21.8.dll") (Join-Path $root "injector\dll_data.inc")
if ($LASTEXITCODE -ne 0) { throw "dll_data.inc 生成失败" }
# PE 时间戳随机化还要用随机数，这里补建一个
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()


# ---------- 4.5 面板 HTML 加密 ----------
# v1.2.2.1: 面板 HTML 不再以明文编进 EXE。每次构建前重新生成字节表，
# 保证与 res\web_panel.html 一致（改页面只需改 html，不用碰 cpp）。
& (Join-Path $PSScriptRoot 'gen_webpanel_inc.ps1') -Version $DllVersion
# 关键字符串改写成密文字节表（幂等；已改写的不会重复处理）
& (Join-Path $PSScriptRoot 'enc_strings.ps1')

# ---------- 5. 编译 EXE ----------
Write-Host "==> [3/5] 编译 EXE..."
# v1.1.7.2 修复: 产物 EXE 被运行中的 TwinProxy.exe 占用时链接必报 LNK1104。
# 先尝试把占用文件挪到 Temp，挪不动就明确报"先关掉 TwinProxy"而不是丢一个天书错误。
$exe = Join-Path $artifacts "TwinProxy.exe"
# 旧 EXE 先按它自身的版本号归档，之后 ninja 才覆写
if (Test-Path -LiteralPath $exe) {
    $bakDllDir = Join-Path $proj "Bak\DLL"
    if (-not (Test-Path -LiteralPath $bakDllDir)) { New-Item -ItemType Directory -Force -Path $bakDllDir | Out-Null }
    $oldVer = ''
    try { $oldVer = (Get-Item -LiteralPath $exe).VersionInfo.ProductVersion } catch { }
    if (-not $oldVer) { $oldVer = 'unknown' }
    $bakName = "TwinProxy-v$oldVer.exe"
    try {
        Copy-Item -LiteralPath $exe -Destination (Join-Path $bakDllDir $bakName) -Force
        Write-Host "==> 旧 EXE 归档: Bak\DLL\$bakName"
    } catch {
        Write-Host "警告: 旧 EXE 归档失败: $_"
    }
}
if (Test-Path -LiteralPath $exe) {
    try {
        $fs = [System.IO.File]::Open($exe, 'Open', 'ReadWrite')
        $fs.Close()
    } catch {
        $hold = Join-Path $proj "Temp\TwinProxy.exe.inuse.bak"
        try { Move-Item -LiteralPath $exe -Destination $hold -Force }
        catch { throw "TwinProxy.exe 正在运行且无法移走，请先完全退出 TwinProxy.exe 再构建" }
        Write-Host "  EXE 被占用，已移到 $hold"
    }
}
C:\Windows\System32\cmd.exe /c "call `"$vcvars`" >nul 2>&1 && `"$ninja`" -C `"$root\build-ninja`" reflective_injector"
if ($LASTEXITCODE -ne 0) { throw "EXE 编译失败" }

# ---------- 6. 备份 + UPX 加壳 ----------
Write-Host "==> [4/5] UPX 加壳..."
$exe = Join-Path $artifacts "TwinProxy.exe"
# v1.1.6.4: 未加壳原件不留在 产物\ 目录（1.17MB 明文 EXE 容易在分发/打包时被一起带走），
# 统一存到 Temp\TwinProxy.exe.bak，只作"不解壳查字符串"的验证样本。
$bak = Join-Path $proj "Temp\TwinProxy.exe.bak"
Copy-Item $exe $bak -Force
Write-Host "==> 原件备份: $bak"
& $upx --best --lzma $exe | Out-Null
if ($LASTEXITCODE -ne 0) { throw "UPX 失败" }

# ---------- 6b. UPX 特征消除（v1.2.2.6） ----------
# 抹掉 UPX0/UPX1 节名、packheader 的 "UPX!" 魔数与版本串，使 upx -d / upx -l 失效。
# 必须在签名之前：Authenticode 对文件主体做哈希，签名后改字节会直接作废。
Write-Host "==> [4b/5] UPX 特征消除..."
& (Join-Path $PSScriptRoot "upx_harden.ps1") -ExePath $exe
if ($LASTEXITCODE -ne 0) { throw "UPX 特征消除失败" }

# ---------- 7. PE 时间戳随机化 ----------
# 原来 Position 写死 8，那是 DOS 头里的字段，TimeDateStamp 实际在 PE 头 e_lfanew + 8，
# 所以这步以前一直空转。随机值限定 2019-2025，避免"未来日期"这种更可疑的特征。
$fs = [System.IO.File]::Open($exe, 'Open', 'ReadWrite')
$peHdr = New-Object byte[] 96
[void]$fs.Read($peHdr, 0, 96)
$peOff = [BitConverter]::ToInt32($peHdr, 0x3C)
$lo = [DateTimeOffset]::new(2019, 1, 1, 0, 0, 0, [TimeSpan]::Zero).ToUnixTimeSeconds()
$hi = [DateTimeOffset]::new(2025, 12, 31, 23, 59, 59, [TimeSpan]::Zero).ToUnixTimeSeconds()
$r = New-Object byte[] 4
$rng.GetBytes($r)
$tsVal = [uint32]($lo + ([uint64][BitConverter]::ToUInt32($r, 0) % [uint64]($hi - $lo)))
$fs.Position = $peOff + 8
$fs.Write([BitConverter]::GetBytes($tsVal), 0, 4)
$fs.Close()
Write-Host "==> PE 时间戳已随机化: $([DateTimeOffset]::FromUnixTimeSeconds([long]$tsVal).ToString('yyyy-MM-dd HH:mm:ss'))"

# ---------- 8. Agent jar（JavaAgent 版，ProGuard + ASM 字符串加密） ----------
if (-not $SkipJar) {
    Write-Host "==> [5/5] 构建 Agent jar v$ModVersion ..."
    & C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File (Join-Path $proj "TwinProxyMod\build-agent.ps1") -Version $ModVersion
    if ($LASTEXITCODE -ne 0) { throw "Agent jar 构建失败" }
    # 自动把 -javaagent 注入 B 端版本 JSON（文本级插入，幂等，保留原格式）
    # v1.0.8.2: 实例 JSON 路径不再硬编码——优先显式参数，缺省自动发现（含 DLL反射/1.21.11/Fabric 的实例）
    $vjson = $VersionJson
    if (-not $vjson) {
        $bhl = "D:\BHL\.minecraft\versions"
        if (Test-Path $bhl) {
            # v1.1.6.4: 只认本项目自己的 B 端实例，不再用正则模糊匹配。
            # 旧逻辑的回退正则 'DLL反射|DLL$|1\.21\.11|Fabric' 会命中 26.2-fabric-0.19.3
            # 之类无关实例（-match 不区分大小写），把 agent jar 写进别人的版本 JSON。
            foreach ($n in @('1.21.8NeoForge&1.21.11Fabric@Jar@DLL', 'DLL&JAR大项目测试', 'DLL')) {
                $j = Join-Path (Join-Path $bhl $n) ($n + '.json')
                if (Test-Path -LiteralPath $j) { $vjson = $j; break }
            }
            if (-not $vjson) {
                Write-Warning "未找到 B 端实例（1.21.8NeoForge&1.21.11Fabric@Jar@DLL）——跳过 -javaagent 注入；如需指定请传 -VersionJson"
            }
        }
    }
    # v1.2.7.4: Agent 产物名早已是 TwinProxyAgent-<ver>.jar，这里原来还写着 TwinProxyPatch-agent-，
    # 导致每次构建到"同步到客户端"都报缺少 Agent jar
    $agentJar = Join-Path $proj "TwinProxyMod\TwinProxyAgent-$ModVersion.jar"
    # v1.0.8.5: $escapedJar 必须在 if/else 之外统一定义——上一版定义在 if 分支内，
    # 首次注入（无旧 -javaagent）走 else 时拿到空值，注入出 -javaagent:\"\" 坏路径
    $escapedJar = $agentJar.Replace('\', '\\')
    if ($vjson -and (Test-Path $vjson)) {
        try {
            $text = [System.IO.File]::ReadAllText($vjson, [System.Text.Encoding]::UTF8)
            # v1.2.8.1: 统一整行重写。旧三分支正则里 "-javaagent:[^\s,]*" 会把行尾闭合引号一并吃掉，
            # 写出 "-javaagent:\"D:\\...jar\", 这种缺引号的坏 JSON（deploy 那侧同样问题，已一起改）。
            $newLine = '      "-javaagent:' + $escapedJar + '",'
            $lines = [System.IO.File]::ReadAllLines($vjson)
            $hit = 0
            for ($i = 0; $i -lt $lines.Count; $i++) {
                if ($lines[$i] -match '-javaagent:') { $lines[$i] = $newLine; $hit++ }
            }
            if ($hit -gt 0) {
                [System.IO.File]::WriteAllLines($vjson, $lines, (New-Object System.Text.UTF8Encoding $false))
                Write-Host "==> 已更新 -javaagent 为当前版本: $agentJar (重写 $hit 行)"
            } else {
                $text = $text -replace '("jvm"\s*:\s*\[)', ("`$1`n" + $newLine)
                [System.IO.File]::WriteAllText($vjson, $text, (New-Object System.Text.UTF8Encoding $false))
                Write-Host "==> 已注入 -javaagent 到 B 端版本 JSON: $newLine"
            }
            # v1.0.8.5: 注入后立即用严格 JSON 解析校验（PowerShell ConvertFrom-Json 5.1 太宽松，走 python）
            # 防止坏 JSON 悄悄流到启动器；校验失败时报警但不中断构建
            $env:TP_VJSON = $vjson
            $chk = & python -c "import json,os; d=json.loads(open(os.environ['TP_VJSON'],encoding='utf-8').read()); print('OK')" 2>&1
            if ($LASTEXITCODE -ne 0) {
                Write-Warning "WARN: 注入后 JSON 校验失败 ($vjson): $chk —— 请检查该文件，启动器可能无法解析"
            } else {
                Write-Host "==> JSON 校验 OK: $vjson"
            }
            Remove-Item Env:TP_VJSON -ErrorAction SilentlyContinue
        } catch { Write-Host "警告: 更新版本 JSON 失败: $_" }
    } else {
        Write-Host "警告: 未找到 B 端版本 JSON，请手动加 -javaagent:$agentJar"
    }
}

# ---------- 8b. v1.0.8.9: Fabric Mod 主 jar（附属项目跟随主版本，此前被遗漏——
# 只构建了 agent jar，TwinProxyPatch-1.0.x.jar 停在旧版，违反"附属版本随主版本"约束） ----------
if (-not $SkipJar) {
    Write-Host "==> [5b/5] 构建 Fabric Mod jar v$ModVersion ..."
    & C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File (Join-Path $proj "TwinProxyMod\build-fabric.ps1") -Version $ModVersion
    if ($LASTEXITCODE -ne 0) { throw "Fabric Mod jar 构建失败" }
}

# ---------- 8c. v1.2.9.0: 独立渲染器 Mod jar。此前整条链路完全没编它，
# 渲染器版本只能手工升，和主版本必然脱节 ----------
if (-not $SkipJar) {
    Write-Host "==> [5c/5] 构建渲染器 Mod jar v$ModVersion ..."
    & C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File (Join-Path $proj "TwinProxyMod\build-renderer.ps1") -Version $ModVersion
    if ($LASTEXITCODE -ne 0) { throw "渲染器 Mod jar 构建失败" }
}

# ---------- 9. 代码签名（FramePerfect 证书 v2；失败仅告警，不阻断交付） ----------
$signScript = Join-Path $PSScriptRoot "sign.ps1"
if (Test-Path -LiteralPath $signScript) {
    try {
        Write-Host "==> [6/5] 代码签名（EXE；DLL 已在嵌入前签好，此处不再重签以免 dll_data.inc 与 DLL 不一致）..."
        & C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File $signScript -Only exe
        if ($LASTEXITCODE -ne 0) { Write-Host "警告: 签名未完全成功 (exit $LASTEXITCODE)" }
    } catch { Write-Host "警告: 签名步骤失败: $_" }
} else {
    Write-Host "警告: 未找到 sign.ps1，跳过签名"
}
# ---------- 10. v1.1.2.0: 自动部署最新 jar 到 B 端客户端实例 ----------
# Mod -> <实例>\mods\（同前缀旧 jar/旧 bak 移入 Temp\DeployBak 备份）
# Agent -> <实例>\twinproxy\，并改写版本 JSON 的 -javaagent 指向实例内副本
if (-not $SkipJar) {
    $deploy = Join-Path $PSScriptRoot "deploy_client.ps1"
    if (Test-Path -LiteralPath $deploy) {
        Write-Host "==> [7/6] 同步最新 jar 到客户端实例..."
        try {
            & C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -ExecutionPolicy Bypass -File $deploy -Version $ModVersion
            if ($LASTEXITCODE -ne 0) { Write-Host "警告: 客户端部署未完全成功 (exit $LASTEXITCODE)" }
        } catch { Write-Host "警告: 客户端部署失败: $_" }
    } else {
        Write-Host "警告: 未找到 deploy_client.ps1，跳过客户端部署"
    }
}
# ---------- 11. 清理构建中间产物（v1.2.1.5） ----------
# 产物目录只留 EXE：独立 DLL 仅在构建期被 File.ReadAllBytes 读一次，
# 用于生成 XOR 加密的 dll_data.inc 嵌进 EXE；运行期注入是从 EXE 内存解到
# %TEMP% 再反射加载，产物目录这份没有任何运行期用途，留着反而容易混淆
# （在 A 端注入后它还可能被当成"正在加载的 DLL"）。
# 注意：此时 EXE 已生成并签名完毕，删除 DLL 不会影响本次产物完整性；
# 下次构建由 ninja 检测到目标缺失会自动重新 link 出来。
foreach ($intermediate in @(
    (Join-Path $artifacts "TwinProxy1.21.8.dll"),
    (Join-Path $artifacts "TwinProxy1.21.8.lib")
)) {
    if (Test-Path -LiteralPath $intermediate) {
        try {
            Remove-Item -LiteralPath $intermediate -Force -ErrorAction Stop
            Write-Host "==> 已清理构建中间产物: $(Split-Path -Leaf $intermediate)"
        } catch {
            Write-Host "警告: 清理 $(Split-Path -Leaf $intermediate) 失败（可能被占用）: $_"
        }
    }
}

Write-Host "==> 完成。产物:"
Get-ChildItem $artifacts | Select-Object Name, Length | Format-Table -AutoSize | Out-String
try { Stop-Transcript | Out-Null } catch { }
