param(
    [string]$OutputApk = (Join-Path (Split-Path $PSScriptRoot -Parent) "BAYANI.apk")
)

$ErrorActionPreference = "Stop"
$project = $PSScriptRoot
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "C:\Users\DESKTOP\AppData\Local\Android\Sdk" }
$jdk = "C:\Users\DESKTOP\AppData\Local\Android\jdk17\jdk-17.0.21.1+2"
$buildTools = Join-Path $sdk "build-tools\34.0.0"
$androidJar = Join-Path $sdk "platforms\android-34\android.jar"

if (-not (Test-Path -LiteralPath $jdk)) {
    $foundJdk = Get-ChildItem -LiteralPath "C:\Users\DESKTOP\AppData\Local\Android\jdk17" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $foundJdk) { throw "JDK 17 was not found." }
    $jdk = $foundJdk.FullName
}
if (-not (Test-Path -LiteralPath $androidJar)) { throw "Android API 34 platform was not found." }

$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:PATH = "$jdk\bin;$buildTools;$env:PATH"

$build = Join-Path $project "build"
$genDir = Join-Path $build "gen"
$classesDir = Join-Path $build "classes"
$dexDir = Join-Path $build "dex"

function Invoke-Native {
    param([string]$Name, [scriptblock]$Block)
    & $Block
    if ($LASTEXITCODE -ne 0) { throw "$Name failed with exit code $LASTEXITCODE" }
}

foreach ($dir in @($genDir, $classesDir, $dexDir)) {
    if (Test-Path -LiteralPath $dir) {
        $resolved = (Resolve-Path -LiteralPath $dir).Path
        if (-not $resolved.StartsWith($build, [System.StringComparison]::OrdinalIgnoreCase)) {
            throw "Refusing to clean a directory outside the project build folder: $resolved"
        }
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
}

$resZip = Join-Path $build "resources.zip"
$baseApk = Join-Path $build "base-unaligned.apk"
$mergedApk = Join-Path $build "with-dex.apk"
$alignedApk = Join-Path $build "aligned.apk"
# Use a fresh, timestamped name: Windows can deny replacing a jar left behind
# by a previous sandbox session, while a new file is always writable here.
$classesJar = Join-Path $build ("classes-" + (Get-Date -Format "yyyyMMdd-HHmmss-fff") + ".jar")
$signedApk = Join-Path $build "BAYANI-signed.apk"
$keystore = Join-Path $project "keystore\bayani-release.p12"
$passFile = Join-Path $project "keystore\keystore.properties"

Invoke-Native "aapt2 compile" {
    & (Join-Path $buildTools "aapt2.exe") compile --dir (Join-Path $project "res") -o $resZip
}
Invoke-Native "aapt2 link" {
    & (Join-Path $buildTools "aapt2.exe") link `
        -o $baseApk `
        -I $androidJar `
        --manifest (Join-Path $project "AndroidManifest.xml") `
        -A (Join-Path $project "assets") `
        --java $genDir `
        --no-compress-regex "\.mp4$" `
        --min-sdk-version 24 `
        --target-sdk-version 34 `
        --auto-add-overlay `
        $resZip
}

$javaFiles = @(
    Get-ChildItem -LiteralPath (Join-Path $project "src\com\ceejayjose\bayani") -Filter "*.java" |
        Sort-Object Name | ForEach-Object FullName
)
$javaFiles += (Join-Path $genDir "com\ceejayjose\bayani\R.java")
Invoke-Native "javac" {
    & (Join-Path $jdk "bin\javac.exe") `
        -encoding UTF-8 -source 8 -target 8 -Xlint:-options `
        -bootclasspath $androidJar `
        -d $classesDir `
        $javaFiles
}
Invoke-Native "jar" {
    & (Join-Path $jdk "bin\jar.exe") --create --file $classesJar -C $classesDir .
}
Invoke-Native "d8" {
    & (Join-Path $buildTools "d8.bat") --release --lib $androidJar --min-api 24 --output $dexDir $classesJar
}
if (Test-Path -LiteralPath $classesJar) { Remove-Item -LiteralPath $classesJar -Force }

$python = "C:\Users\DESKTOP\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe"
Invoke-Native "package_apk" {
    & $python (Join-Path $project "package_apk.py") $baseApk (Join-Path $dexDir "classes.dex") $mergedApk
}
Invoke-Native "zipalign" {
    & (Join-Path $buildTools "zipalign.exe") -f -p 4 $mergedApk $alignedApk
}

if (-not (Test-Path -LiteralPath $keystore)) {
    New-Item -ItemType Directory -Path (Split-Path $keystore -Parent) -Force | Out-Null
    $alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $bytes = New-Object byte[] 40
    $rng.GetBytes($bytes)
    $password = -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })
    @(
        "storePassword=$password"
        "keyPassword=$password"
        "keyAlias=bayani"
        "storeType=PKCS12"
    ) | Set-Content -LiteralPath $passFile -Encoding ascii
    Invoke-Native "keytool" {
        & (Join-Path $jdk "bin\keytool.exe") -genkeypair -noprompt `
            -keystore $keystore -storetype PKCS12 -alias bayani `
            -keyalg RSA -keysize 3072 -validity 10000 `
            -dname "CN=BAYANI, OU=Android, O=BAYANI, L=Manila, C=PH" `
            -storepass $password -keypass $password
    }
}

$props = @{}
Get-Content -LiteralPath $passFile | ForEach-Object {
    if ($_ -match "^\s*([^#=]+)=(.*)$") { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
}
$env:BAYANI_STORE_PASSWORD = $props["storePassword"]
$env:BAYANI_KEY_PASSWORD = $props["keyPassword"]
$alias = if ($props["keyAlias"]) { $props["keyAlias"] } else { "bayani" }

Invoke-Native "apksigner sign" {
    & (Join-Path $buildTools "apksigner.bat") sign `
        --ks $keystore --ks-key-alias $alias `
        --ks-pass env:BAYANI_STORE_PASSWORD --key-pass env:BAYANI_KEY_PASSWORD `
        --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false `
        --out $signedApk $alignedApk
}

Copy-Item -LiteralPath $signedApk -Destination $OutputApk -Force
Write-Host "Built: $OutputApk"
Get-Item -LiteralPath $OutputApk | Select-Object FullName, Length, LastWriteTime | Format-List
