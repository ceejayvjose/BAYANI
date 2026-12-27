[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$Tag,
    [Parameter(Mandatory = $true)]
    [string]$NotesFile,
    [string]$Title = "",
    [string]$Repo = "ceejayvjose/BAYANI",
    [string]$ApkPath = "",
    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"
$project = $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $ApkPath = Join-Path (Split-Path $project -Parent) "BAYANI.apk"
}
$manifestPath = Join-Path $project "AndroidManifest.xml"
$gh = "C:\Program Files\GitHub CLI\gh.exe"
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "C:\Users\DESKTOP\AppData\Local\Android\Sdk" }
$buildTools = Join-Path $sdk "build-tools\34.0.0"
$jdk = "C:\Users\DESKTOP\AppData\Local\Android\jdk17\jdk-17.0.21.1+2"
if (-not (Test-Path -LiteralPath $jdk)) {
    $foundJdk = Get-ChildItem -LiteralPath "C:\Users\DESKTOP\AppData\Local\Android\jdk17" -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $foundJdk) { throw "JDK 17 was not found." }
    $jdk = $foundJdk.FullName
}
$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;$buildTools;$env:PATH"

if (-not (Test-Path -LiteralPath $gh)) { throw "GitHub CLI (gh) was not found." }
if (-not (Test-Path -LiteralPath $NotesFile)) { throw "Release notes file was not found: $NotesFile" }

$manifest = Get-Content -LiteralPath $manifestPath -Raw
$versionMatch = [regex]::Match(
    $manifest,
    'android:versionCode="(\d+)"\s+android:versionName="([^"]+)"'
)
if (-not $versionMatch.Success) { throw "Could not read the version from AndroidManifest.xml." }
$versionCode = [int]$versionMatch.Groups[1].Value
$versionName = $versionMatch.Groups[2].Value
if ($Tag -ne "v$versionName") {
    throw "Tag '$Tag' must match the manifest version 'v$versionName'."
}
if ([string]::IsNullOrWhiteSpace($Title)) {
    $Title = "BAYANI $Tag - GitHub Auto-Update"
}

if (-not $SkipBuild) {
    & (Join-Path $project "build.ps1") -OutputApk $ApkPath
}
if (-not (Test-Path -LiteralPath $ApkPath)) { throw "APK not found: $ApkPath" }

$previousPreference = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $gh auth status *> $null
$authExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($authExit -ne 0) { throw "GitHub CLI is not logged in. Run: gh auth login" }

& (Join-Path $buildTools "apksigner.bat") verify $ApkPath *> $null
if ($LASTEXITCODE -ne 0) { throw "APK signature verification failed." }

$badging = (& (Join-Path $buildTools "aapt2.exe") dump badging $ApkPath 2>&1) -join "`n"
$expectedPackage = "package: name='com.ceejayjose.bayani' versionCode='$versionCode' versionName='$versionName'"
if (-not $badging.Contains($expectedPackage)) {
    throw "The built APK does not match AndroidManifest.xml version/package."
}
if (-not $badging.Contains("application-label:'BAYANI'")) {
    throw "The built APK does not have the BAYANI label."
}

$ErrorActionPreference = "Continue"
$existing = & $gh release view $Tag --repo $Repo --json url 2>$null
$lookupExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($lookupExit -eq 0) { throw "Release $Tag already exists in $Repo." }

$releaseDir = Join-Path $project "build\release\$Tag"
New-Item -ItemType Directory -Path $releaseDir -Force | Out-Null
$metadataPath = Join-Path $releaseDir "update.json"
$apkInfo = Get-Item -LiteralPath $ApkPath
$sha256 = (Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash.ToLowerInvariant()
$notes = (Get-Content -LiteralPath $NotesFile -Raw).Trim()
$metadata = [ordered]@{
    versionCode = $versionCode
    versionName = $versionName
    tag = $Tag
    apkFile = "BAYANI.apk"
    sha256 = $sha256
    sizeBytes = $apkInfo.Length
    minAndroid = "7.0"
    notes = $notes
}
$json = $metadata | ConvertTo-Json -Depth 4
[System.IO.File]::WriteAllText(
    $metadataPath,
    $json + "`n",
    (New-Object System.Text.UTF8Encoding($false))
)

Write-Host "Publishing $Title ($($apkInfo.Length) bytes)"
Write-Host "SHA-256: $sha256"
$ErrorActionPreference = "Continue"
& $gh release create $Tag $ApkPath $metadataPath `
    --repo $Repo --target main --title $Title --notes-file $NotesFile --latest
$createExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($createExit -ne 0) { throw "GitHub release creation failed." }

$releaseUrl = & $gh release view $Tag --repo $Repo --json url --jq ".url"
Write-Host "Release published: $releaseUrl"
