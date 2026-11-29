# ============================================================
# 重打 MCOC 一键包 APK
#   powershell -NoProfile -ExecutionPolicy Bypass -File D:\04-mcoc\tools\build_apk.ps1
# 输入：D:\04-mcoc\build\apk\{src,res,assets,AndroidManifest.xml}
# 输出：D:\04-mcoc\build\out\MCOC辅助-v2.apk（用交接包里的 rea.keystore 签名）
# 注意：全程纯 ASCII 路径，aapt2 不认中文路径
# ============================================================
param(
    [string]$Work = 'D:\04-mcoc\build\apk',
    [string]$Out  = 'D:\04-mcoc\build\out'
)
$ErrorActionPreference = 'Stop'

$JDK   = 'D:\soft\jdk17\jdk-17.0.2'
$BT    = 'D:\soft\android-sdk\build-tools\34.0.0'
$JAR   = 'D:\soft\android-sdk\platforms\android-34\android.jar'
$KS    = 'D:\04-mcoc\交接包\apk\rea.keystore'
$KSPW  = 'reakey123'
$env:JAVA_HOME = $JDK
$env:PATH = "$JDK\bin;$BT;$env:PATH"

New-Item -ItemType Directory -Force -Path $Out | Out-Null
$cls = Join-Path $Work 'classes'
$dex = Join-Path $Work 'dex'
Remove-Item $cls, $dex -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $cls, $dex | Out-Null

function Step([string]$name, [scriptblock]$blk) {
    Write-Host "=== $name ===" -ForegroundColor Cyan
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $out = (& $blk 2>&1 | Out-String)
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prev
    if ($out.Trim()) { $out.Trim() -split "`n" | ForEach-Object { "    $_" } }
    if ($code -ne 0) { throw "FAILED: $name (exit $code)" }
}

$t0 = Get-Date
Step 'javac' {
    $files = (Get-ChildItem (Join-Path $Work 'src') -Recurse -Filter *.java).FullName
    & "$JDK\bin\javac.exe" -encoding UTF-8 -Xlint:-deprecation --release 11 -classpath $JAR -d $cls $files
}
Step 'd8' {
    $cf = (Get-ChildItem $cls -Recurse -Filter *.class).FullName
    & "$BT\d8.bat" --lib $JAR --min-api 29 --output $dex $cf
}
Step 'aapt2 compile' {
    & "$BT\aapt2.exe" compile --dir (Join-Path $Work 'res') -o (Join-Path $Work 'res.zip')
}
Step 'aapt2 link' {
    & "$BT\aapt2.exe" link -o (Join-Path $Work 'base.apk') -I $JAR `
        --manifest (Join-Path $Work 'AndroidManifest.xml') `
        -A (Join-Path $Work 'assets') (Join-Path $Work 'res.zip') `
        --min-sdk-version 29 --target-sdk-version 34
}
Step 'jar uf classes.dex' {
    & "$JDK\bin\jar.exe" uf (Join-Path $Work 'base.apk') -C $dex classes.dex
}
Step 'zipalign' {
    & "$BT\zipalign.exe" -f 4 (Join-Path $Work 'base.apk') (Join-Path $Work 'aligned.apk')
}

$signed = Join-Path $Out 'app-signed.apk'
Remove-Item $signed -ErrorAction SilentlyContinue
Step 'apksigner' {
    & "$BT\apksigner.bat" sign --ks $KS --ks-pass "pass:$KSPW" --key-pass "pass:$KSPW" `
        --v1-signing-enabled true --v2-signing-enabled true `
        --out $signed (Join-Path $Work 'aligned.apk')
}

Write-Host "`n=== 校验 ===" -ForegroundColor Cyan
$verify = & "$BT\apksigner.bat" verify --print-certs $signed 2>&1 | Out-String
$verify
if ($verify -notmatch 'SHA-256 digest') { throw 'signature verify failed' }

$final = Join-Path $Out 'MCOC辅助-v2.apk'
Copy-Item $signed $final -Force
$fi = Get-Item $final
"输出: $($fi.FullName)"
"大小: {0:N2} MB" -f ($fi.Length / 1MB)
"耗时: {0:N1}s" -f ((Get-Date) - $t0).TotalSeconds

# 与已发布包的签名一致性（必须一致才能覆盖安装）
$old = 'D:\04-mcoc\交接包\apk\MCOC辅助-一键版.apk'
if (Test-Path $old) {
    $o = & "$BT\apksigner.bat" verify --print-certs $old 2>&1 | Out-String
    $sn = { param($t) ([regex]::Match($t, 'SHA-256 digest:\s*([0-9a-f]{64})')).Groups[1].Value }
    $a = & $sn $verify; $b = & $sn $o
    "旧包签名: $b"
    "新包签名: $a"
    if ($a -eq $b) { Write-Host "签名一致 -> 可直接覆盖安装" -ForegroundColor Green }
    else { Write-Host "签名不一致 -> 必须卸载重装" -ForegroundColor Red }
}
