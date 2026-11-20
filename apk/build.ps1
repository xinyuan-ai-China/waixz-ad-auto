param(
    [string]$SdkRoot = "C:\Users\xie_xinyuan\AppData\Local\Temp\opencode\apkbuild\sdk"
)

# Gradle-free Android build: aapt2 -> javac -> d8 -> zipalign -> apksigner
# NOTE: keep this file ASCII-only (Windows PowerShell 5.1 reads .ps1 as ANSI).
$ErrorActionPreference = "Stop"
$srcRoot = Split-Path -Parent $MyInvocation.MyCommand.Path

# aapt2 rejects non-ASCII paths, so mirror sources to an ASCII temp dir first
$stage = Join-Path $env:TEMP "waixz_build"
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Force $stage | Out-Null
Copy-Item (Join-Path $srcRoot "AndroidManifest.xml") $stage
Copy-Item -Recurse (Join-Path $srcRoot "res") $stage
Copy-Item -Recurse (Join-Path $srcRoot "src") $stage
$srcKs = Join-Path $srcRoot "debug.keystore"
if (Test-Path $srcKs) { Copy-Item $srcKs $stage }

$here = $stage
$finalDir = $srcRoot
$out  = Join-Path $here "out"
$gen  = Join-Path $out "gen"
$cls  = Join-Path $out "classes"
$dex  = Join-Path $out "dex"

$jdk = Join-Path $SdkRoot "jdk-17.0.21+9"
$bt  = Join-Path $SdkRoot "bt\android-15"
$pf  = Join-Path $SdkRoot "pf\android-35\android.jar"

$java      = Join-Path $jdk "bin\java.exe"
$javac     = Join-Path $jdk "bin\javac.exe"
$keytool   = Join-Path $jdk "bin\keytool.exe"
$aapt2     = Join-Path $bt "aapt2.exe"
$d8        = Join-Path $bt "d8.bat"
$zipalign  = Join-Path $bt "zipalign.exe"
$apksigner = Join-Path $bt "apksigner.bat"

$env:JAVA_HOME = $jdk
$env:PATH = (Join-Path $jdk "bin") + ";" + $env:PATH

foreach ($p in @($java, $javac, $aapt2, $d8, $zipalign, $apksigner, $pf)) {
    if (-not (Test-Path $p)) { throw "missing build tool: $p" }
}

Write-Host "==> clean"
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force $gen, $cls, $dex | Out-Null

Write-Host "==> aapt2 compile"
$resZip = Join-Path $out "res.zip"
& $aapt2 compile --dir (Join-Path $here "res") -o $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "==> aapt2 link"
$unsigned = Join-Path $out "app-unsigned.apk"
& $aapt2 link -I $pf --manifest (Join-Path $here "AndroidManifest.xml") --java $gen --min-sdk-version 21 --target-sdk-version 33 --version-code 10001 --version-name "1.0.1" -o $unsigned $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "==> javac"
$srcs = @(Get-ChildItem -Recurse -Filter *.java -Path (Join-Path $here "src") | ForEach-Object { $_.FullName })
$rsrc = @(Get-ChildItem -Recurse -Filter *.java -Path $gen | ForEach-Object { $_.FullName })
$all  = $srcs + $rsrc
& $javac -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath $pf -classpath $pf -d $cls $all
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "==> d8"
$classes = @(Get-ChildItem -Recurse -Filter *.class -Path $cls | ForEach-Object { $_.FullName })
& $d8 --lib $pf --min-api 21 --output $dex $classes
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "==> add classes.dex"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($unsigned, "Update")
$entry = $zip.CreateEntry("classes.dex", [System.IO.Compression.CompressionLevel]::Optimal)
$stream = $entry.Open()
$dexBytes = [System.IO.File]::ReadAllBytes((Join-Path $dex "classes.dex"))
$stream.Write($dexBytes, 0, $dexBytes.Length)
$stream.Close()
$zip.Dispose()

Write-Host "==> zipalign"
$aligned = Join-Path $out "app-aligned.apk"
& $zipalign -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "==> sign"
$ks = Join-Path $here "debug.keystore"
if (-not (Test-Path $ks)) {
    & $keytool -genkeypair -keystore $ks -alias androiddebugkey -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" | Out-Null
}
$final = Join-Path $finalDir ("waixz-farm.apk")
& $apksigner sign --ks $ks --ks-pass pass:android --key-pass pass:android --out $final $aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

# keep the keystore so future rebuilds keep the same signature
Copy-Item $ks $srcKs -Force
Remove-Item ($final + ".idsig") -ErrorAction SilentlyContinue

& $apksigner verify --print-certs $final | Select-Object -First 3

Write-Host ""
Write-Host "OK: $final"
Get-Item $final | Select-Object Name, Length
