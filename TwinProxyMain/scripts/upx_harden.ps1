# ============================================================================
# upx_harden.ps1 —— UPX 加壳后特征消除（v1.2.2.6）
#
# 目的：UPX 只是压缩器，upx -d 可原样还原。抹掉三处识别特征后，
#       通用 upx -d / upx -l 无法再识别与解包。
#
# 处理项：
#   1) 节名 UPX0 / UPX1 / UPX2 ... -> .tpr0 / .tpr1 / .tpr2 ...
#   2) packheader 魔数 "UPX!" -> 随机 4 字节
#   3) packheader 前的版本串 "4.24" -> 随机可打印 4 字节
#
# 安全性依据：
#   - PE 加载器按 RVA 定位节，不看节名
#   - UPX stub 用 packheader 内的 b_info 定位压缩流，不依赖节名
#   - packheader 通过其固定偏移访问，不通过搜索魔数
#   以上结论已用 upx -d 实测验证；启动行为需实机跑一次确认。
#
# 必须在签名（sign.ps1）之前执行，否则 Authenticode 失效。
# ============================================================================
param(
    [Parameter(Mandatory = $true)][string]$ExePath
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path -LiteralPath $ExePath)) { throw "文件不存在: $ExePath" }

$bytes = [System.IO.File]::ReadAllBytes($ExePath)
$len = $bytes.Length

# ---------- PE 头解析 ----------
if ($bytes[0] -ne 0x4D -or $bytes[1] -ne 0x5A) { throw "不是有效 PE 文件（缺 MZ）" }
$lfanew = [BitConverter]::ToInt32($bytes, 0x3C)
if ($bytes[$lfanew] -ne 0x50 -or $bytes[$lfanew + 1] -ne 0x45) { throw "PE 签名缺失" }
$nsec = [BitConverter]::ToUInt16($bytes, $lfanew + 6)
$optSz = [BitConverter]::ToUInt16($bytes, $lfanew + 20)
$secOff = $lfanew + 24 + $optSz

$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$rand = New-Object System.Random   # PS5.1 的 RNG 无 GetInt32，取下标用 System.Random

# ---------- 1) 节名替换 ----------
$secChanged = 0
$firstRaw = [uint32]::MaxValue
for ($i = 0; $i -lt $nsec; $i++) {
    $o = $secOff + $i * 40
    $raw = [BitConverter]::ToUInt32($bytes, $o + 20)
    if ($raw -gt 0 -and $raw -lt $firstRaw) { $firstRaw = $raw }

    $name = [System.Text.Encoding]::ASCII.GetString($bytes, $o, 8).TrimEnd([char]0)
    if ($name -match '^UPX\d*$') {
        $suffix = if ($name.Length -gt 3) { $name.Substring(3) } else { '0' }
        $newName = '.tpr' + $suffix
        $nb = [System.Text.Encoding]::ASCII.GetBytes($newName)
        for ($k = 0; $k -lt 8; $k++) {
            $bytes[$o + $k] = if ($k -lt $nb.Length) { $nb[$k] } else { [byte]0 }
        }
        $secChanged++
        Write-Host "    节名: $name -> $newName"
    }
}

# ---------- 2) 定位 packheader 魔数 ----------
# packheader 位于 PE 头之后、第一个节数据之前；若不在该区间则全局兜底搜索。
$scanLimit = [Math]::Min([int]$firstRaw, $len - 4)
$magicOff = -1
for ($i = 0; $i -lt $scanLimit; $i++) {
    if ($bytes[$i] -eq 0x55 -and $bytes[$i + 1] -eq 0x50 -and $bytes[$i + 2] -eq 0x58 -and $bytes[$i + 3] -eq 0x21) {
        $magicOff = $i; break
    }
}
if ($magicOff -lt 0) {
    for ($i = 0; $i -lt $len - 4; $i++) {
        if ($bytes[$i] -eq 0x55 -and $bytes[$i + 1] -eq 0x50 -and $bytes[$i + 2] -eq 0x58 -and $bytes[$i + 3] -eq 0x21) {
            $magicOff = $i; break
        }
    }
}

$magicChanged = $false
if ($magicOff -ge 0) {
    $mk = New-Object byte[] 4
    $rng.GetBytes($mk)
    # 避免生成 0x00（可能被误判为字符串结束/影响打印）
    for ($k = 0; $k -lt 4; $k++) { if ($mk[$k] -eq 0) { $mk[$k] = 0x91 } }
    [Array]::Copy($mk, 0, $bytes, $magicOff, 4)
    $magicChanged = $true
    Write-Host ("    魔数 UPX! @ 0x{0:X} -> {1}" -f $magicOff, (($mk | ForEach-Object { '{0:X2}' -f $_ }) -join ' '))

    # ---------- 3) 擦版本串 ----------
    # packheader 紧邻的前 12 字节内通常是 ASCII 版本号（如 "4.24"）。
    # v1.2.2.7: 改为从魔数向前回扫锁定数字段——原先按固定偏移 -6 推算，
    # 实际版本串前还有 \0 填充，偏移差一格导致漏擦。
    $lim = [Math]::Max(0, $magicOff - 12)
    $verStart = -1
    $i = $magicOff - 1
    # 版本串与魔数之间通常隔 1 个 \0，先跳过零填充
    while ($i -ge $lim -and $bytes[$i] -eq 0) { $i-- }
    for (; $i -ge $lim; $i--) {
        $c = $bytes[$i]
        if (($c -ge 0x30 -and $c -le 0x39) -or $c -eq 0x2E) { $verStart = $i } else { break }
    }
    if ($verStart -ge 0) {
        $verLen = $magicOff - $verStart
        $verText = [System.Text.Encoding]::ASCII.GetString($bytes, $verStart, $verLen)
        if ($verText -match '^\d+\.\d+') {
            $chars = 'abcdefghijkmnpqrstuvwxyz23456789'
            for ($k = 0; $k -lt $verLen; $k++) {
                if ($bytes[$verStart + $k] -ge 0x30 -and $bytes[$verStart + $k] -le 0x39) {
                    $bytes[$verStart + $k] = [byte][char]$chars[$rand.Next(0, $chars.Length)]
                }
            }
            Write-Host ("    版本串 {0} @ 0x{1:X} -> 已随机化" -f $verText, $verStart)
        }
    }
} else {
    Write-Warning "未找到 UPX! 魔数（可能未加壳），跳过魔数处理"
}

[System.IO.File]::WriteAllBytes($ExePath, $bytes)

# ---------- 校验 ----------
$after = [System.IO.File]::ReadAllBytes($ExePath)
$text = [System.Text.Encoding]::ASCII.GetString($after)
$left = ([regex]::Matches($text, [regex]::Escape('UPX!'))).Count
# 只认 UPX 真正使用的节名 UPX0/UPX1。压缩数据里出现 UPX+随机数字是巧合，不该判失败。
$leftSec = ([regex]::Matches($text, 'UPX[01]')).Count
$sizeOk = ($after.Length -eq $len)

Write-Host "  加固结果: 节名改 $secChanged 处 | 魔数 $magicChanged | 残留 UPX! = $left | 残留 UPX节名 = $leftSec"
if (-not $sizeOk) { throw "文件大小异常变化: $len -> $($after.Length)" }
if ($left -gt 0 -or $leftSec -gt 0) { throw "特征未清除干净（UPX!=$left, 节名=$leftSec）" }

Write-Host "  OK: UPX 特征已消除，大小 $($after.Length) B"