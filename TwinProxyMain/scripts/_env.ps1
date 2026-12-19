# 路径集中解析，构建脚本都从这里取，别在各个脚本里写死盘符。
# 设了环境变量就用环境变量，没设就按默认位置猜，猜不到让调用方传参。

$__repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

$projRoot = if ($env:TWINPROXY_ROOT) { $env:TWINPROXY_ROOT } else { $__repoRoot }

# 客户端根目录：一般是 <用户>\.minecraft
$mcHome = if ($env:MC_HOME) {
    $env:MC_HOME
} elseif ($env:APPDATA) {
    Join-Path $env:APPDATA '.minecraft'
} else {
    ''
}
$libDir = if ($mcHome) { Join-Path $mcHome 'libraries' } else { '' }
$verDir = if ($mcHome) { Join-Path $mcHome 'versions' } else { '' }

# 猜到的地方不存在就当没猜到，别指向一个空壳目录
if ($libDir -and -not (Test-Path -LiteralPath $libDir)) {
    $mcHome = ''
    $libDir = ''
    $verDir = ''
}

# JDK：默认 JAVA_HOME，17 单独一个变量（有些机器装了两套）
$jdkHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { '' }
$jdk17   = if ($env:JDK17_HOME) { $env:JDK17_HOME } else { $jdkHome }

# 编译与构建工具
$cmakeExe = if ($env:CMAKE_EXE) { $env:CMAKE_EXE } else { 'cmake.exe' }
$ninjaExe = if ($env:NINJA_EXE) { $env:NINJA_EXE } else { 'ninja.exe' }
$vsRoot   = if ($env:VS_HOME) { $env:VS_HOME } else { '' }

function Get-JavacPath {
    param([string]$Override)
    if ($Override) { return $Override }
    if ($jdkHome) { return (Join-Path $jdkHome 'bin\javac.exe') }
    return 'javac.exe'
}

function Get-JarPath {
    param([string]$Override)
    if ($Override) { return $Override }
    if ($jdkHome) { return (Join-Path $jdkHome 'bin\jar.exe') }
    return 'jar.exe'
}

function Resolve-McInstance {
    param([string[]]$Names, [string]$Pattern)
    if (-not $verDir) { throw '找不到客户端目录：先设 MC_HOME 指向 .minecraft 根目录' }
    foreach ($n in $Names) {
        $p = Join-Path $verDir $n
        if (Test-Path -LiteralPath $p) { return $p }
    }
    if ($Pattern) {
        $d = Get-ChildItem -LiteralPath $verDir -Directory -Filter $Pattern -ErrorAction SilentlyContinue |
             Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($d) { return $d.FullName }
    }
    throw "找不到客户端实例（候选：$($Names -join '、')）"
}
