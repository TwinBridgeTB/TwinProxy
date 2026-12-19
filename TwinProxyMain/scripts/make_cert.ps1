# make_cert.ps1 - 生成一张自签名代码签名证书，导出成 pfx 给 sign.ps1 用
# 用法: powershell -ExecutionPolicy Bypass -File .\make_cert.ps1 -Password '你的口令'
# 产物: %APPDATA%\TwinProxy\codesign.pfx（仓库外，别拷回项目目录）
#
# 自签名证书只在自己机器上算数，别人那边照样弹"未知发布者"。
# 想要别人也不弹，得买 OV/EV 证书，自签做不到。
param(
    [Parameter(Mandatory = $true)][string]$Password,
    [string]$Subject = "CN=TwinBridgeTB",
    [int]$Years = 5
)
$ErrorActionPreference = "Stop"

$outDir = Join-Path $env:APPDATA "TwinProxy"
if (-not (Test-Path -LiteralPath $outDir)) { New-Item -ItemType Directory -Force -Path $outDir | Out-Null }
$outPfx = Join-Path $outDir "codesign.pfx"

Write-Host "==> 生成证书 $Subject（有效期 $Years 年）"
$cert = New-SelfSignedCertificate `
    -Type CodeSigningCert `
    -Subject $Subject `
    -KeyUsage DigitalSignature `
    -CertStoreLocation Cert:\CurrentUser\My `
    -NotAfter (Get-Date).AddYears($Years) `
    -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3")

$sec = ConvertTo-SecureString $Password -Force -AsPlainText
Export-PfxCertificate -Cert $cert -FilePath $outPfx -Password $sec | Out-Null

# 顺手把公钥证书装进当前用户的受信任发布者，本机看属性不会显示红色警告
Export-Certificate -Cert $cert -FilePath (Join-Path $outDir "codesign.cer") | Out-Null
Import-Certificate -FilePath (Join-Path $outDir "codesign.cer") -CertStoreLocation Cert:\CurrentUser\TrustedPublisher | Out-Null

Write-Host ""
Write-Host "证书指纹: $($cert.Thumbprint)"
Write-Host "pfx 位置: $outPfx"
Write-Host ""
Write-Host "接着设两个环境变量就能签名："
Write-Host "  `$env:TWINPROXY_PFX     = '$outPfx'"
Write-Host "  `$env:TWINPROXY_PFX_PWD = '你的口令'"
Write-Host "然后跑 TwinProxyMain\scripts\sign.ps1"
