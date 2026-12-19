$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot '..\TwinProxyMain\scripts\_env.ps1')
# 两个输入都来自本机：A 端导出的方块表、B 端实例里的自定义方块配置
$dump = Join-Path $projRoot 'logs\block_registry_dump_fixed.json'
$mcInst = Resolve-McInstance -Names @('1.21.8NeoForge&1.21.11Fabric@Jar@DLL') -Pattern '1.21.8*'
$cfg  = Join-Path $mcInst 'config\twinproxy\custom_blocks.json'
$assets = Join-Path $mcInst 'resourcepacks\bedrock-loader-resource\assets'

$j = Get-Content -LiteralPath $dump -Raw | ConvertFrom-Json
$min = [int]$j.entries[0].id

function Rot-Of([string]$state) {
    $i = $state.IndexOf('[')
    if ($i -lt 0) { return 0 }
    $props = $state.Substring($i + 1).TrimEnd(']')
    $rot = 0
    foreach ($kv in $props.Split(',')) {
        $p = $kv.Split('=')
        if ($p.Count -ne 2) { continue }
        $k = $p[0].Trim(); $v = $p[1].Trim()
        switch ($k) {
            'facing' {
                switch ($v) {
                    'north' { $rot = 0 }
                    'east'  { $rot = 1 }
                    'south' { $rot = 2 }
                    'west'  { $rot = 3 }
                    'up'    { $rot = 0 }
                    'down'  { $rot = 2 }
                }
            }
            'axis' { if ($v -eq 'x') { $rot = 1 } elseif ($v -eq 'z') { $rot = 0 } }
            'rotation' {
                $n = 0
                if ([int]::TryParse($v, [ref]$n)) { $rot = [int]([math]::Floor($n / 4)) % 4 }
            }
        }
    }
    return $rot
}

$names = New-Object System.Collections.ArrayList
$variantJsons = @{}
$stats = @{0=0;1=0;2=0;3=0}
foreach ($e in $j.entries) {
    $base = [string]$e.block
    $rot = Rot-Of ([string]$e.state)
    $stats[$rot]++
    if ($rot -eq 0) {
        [void]$names.Add($base)
    } else {
        $suffix = '_r' + (90 * $rot)
        $newName = $base + $suffix
        [void]$names.Add($newName)
        $variantJsons[$newName] = $base
    }
}

# 写 blockstate：变体方块引用原模型并加 y 旋转
$written = 0
foreach ($kv in $variantJsons.GetEnumerator()) {
    $newName = $kv.Key
    $base = $kv.Value
    $idx = $newName.LastIndexOf('_r')
    $rot = [int](($newName.Substring($idx + 2))) / 90
    $parts = $base.Split(':', 2)
    $ns = $parts[0]; $path = $parts[1]
    $dir = Join-Path $assets "$ns\blockstates"
    if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    $json = '{"variants":{"":{"model":"' + $ns + ':block/' + $path + '","y":' + (90 * $rot) + '}}}'
    Set-Content -LiteralPath (Join-Path $dir ($path + '_r' + (90 * $rot) + '.json')) -Value $json -Encoding UTF8 -NoNewline
    $written++
}

# 写 config
$sb = New-Object System.Text.StringBuilder
[void]$sb.Append('{"min":').Append($min).Append(',"blocks":[')
for ($i = 0; $i -lt $names.Count; $i++) {
    if ($i -gt 0) { [void]$sb.Append(',') }
    [void]$sb.Append('"').Append($names[$i]).Append('"')
}
[void]$sb.Append(']}')
[System.IO.File]::WriteAllText($cfg, $sb.ToString(), (New-Object System.Text.UTF8Encoding $false))

"条目=$($names.Count) 唯一=$((($names | Sort-Object -Unique)).Count) 变体json=$written"
"旋转分布 0=$($stats[0]) 90=$($stats[1]) 180=$($stats[2]) 270=$($stats[3])"