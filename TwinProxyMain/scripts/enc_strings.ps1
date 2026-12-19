# enc_strings.ps1 —— 把源码里的 TPS("明文") 改写成 TPSD(0x..) 密文字节表
#
# 为什么要改写：MSVC 在 /Od 下只折叠 constexpr 的返回值，参数字面量仍留在 .rdata，
# 明文照样能被搜到。改写成整数常量后，源码与二进制里都只剩密文。
# 幂等：已经改写成 TPSD(...) 的部分不会被再次处理。
# 算法与 injector\include\str_crypt.h 的 decList 一致：byte ^ ((0xA7 + i*31) & 0xFF)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$files = @(
    (Join-Path $root 'injector\core\cli.cpp'),
    (Join-Path $root 'injector\web\web_panel_exe.cpp')
)

$pattern = [regex]'TPS\("((?:[^"\\]|\\.)*)"\)'
$total = 0

function Convert-Literal([string]$lit) {
    $bytes = New-Object System.Collections.Generic.List[byte]
    $i = 0
    while ($i -lt $lit.Length) {
        $c = $lit[$i]
        if ($c -eq '\') {
            $i++
            if ($i -ge $lit.Length) { break }
            $n = $lit[$i]
            switch -CaseSensitive ($n) {
                'n'   { $bytes.Add(10) }
                't'   { $bytes.Add(9) }
                'r'   { $bytes.Add(13) }
                '0'   { $bytes.Add(0) }
                '\\'  { $bytes.Add(92) }
                '"'   { $bytes.Add(34) }
                default {
                    # 其余转义按字符本身处理（本工程只有路径/路由，够用）
                    foreach ($x in [Text.Encoding]::UTF8.GetBytes([string]$n)) { $bytes.Add($x) }
                }
            }
            $i++
        } else {
            foreach ($x in [Text.Encoding]::UTF8.GetBytes([string]$c)) { $bytes.Add($x) }
            $i++
        }
    }
    return $bytes
}

foreach ($file in $files) {
    if (-not (Test-Path -LiteralPath $file)) { continue }
    $text = [IO.File]::ReadAllText($file, [Text.Encoding]::UTF8)
    $count = 0
    $replacer = {
        param($m)
        $bytes = Convert-Literal $m.Groups[1].Value
        $sb = New-Object Text.StringBuilder
        [void]$sb.Append('TPSD(')
        for ($k = 0; $k -lt $bytes.Count; $k++) {
            $e = $bytes[$k] -bxor ((0xA7 + $k * 31) -band 0xFF)
            if ($k -gt 0) { [void]$sb.Append(',') }
            [void]$sb.Append(('0x{0:X2}' -f $e))
        }
        [void]$sb.Append(')')
        return $sb.ToString()
    }
    $new = $pattern.Replace($text, $replacer)
    $count = ([regex]::Matches($text, $pattern)).Count
    if ($count -gt 0) {
        [IO.File]::WriteAllText($file, $new, (New-Object Text.UTF8Encoding($true)))
        Write-Host "==> $([IO.Path]::GetFileName($file)): $count 处字符串已改为密文"
        $total += $count
    }
}

if ($total -eq 0) { Write-Host '==> 字符串均为密文，无需改写' }