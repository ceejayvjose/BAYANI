[CmdletBinding()]
param(
    [string]$Message = ""
)

$ErrorActionPreference = "Stop"
$project = $PSScriptRoot
$owner = "ceejayvjose"
$repo = "BAYANI"
$gh = "C:\Program Files\GitHub CLI\gh.exe"
$node = "C:\Users\DESKTOP\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\node\bin\node.exe"

if (-not (Test-Path -LiteralPath $gh)) {
    $foundGh = Get-Command gh -ErrorAction SilentlyContinue
    if (-not $foundGh) { throw "GitHub CLI (gh) was not found." }
    $gh = $foundGh.Source
}
if (-not (Test-Path -LiteralPath $node)) {
    $foundNode = Get-Command node -ErrorAction SilentlyContinue
    if (-not $foundNode) { throw "Node.js was not found." }
    $node = $foundNode.Source
}

function Invoke-Git {
    param([string[]]$GitArgs)
    & git -C $project @GitArgs
    if ($LASTEXITCODE -ne 0) {
        throw "git $($GitArgs -join ' ') failed with exit code $LASTEXITCODE"
    }
}

if (-not [string]::IsNullOrWhiteSpace($Message)) {
    Invoke-Git -GitArgs @("add", "-A")
    $staged = & git -C $project diff --cached --name-only
    if ($LASTEXITCODE -ne 0) { throw "Could not inspect staged changes." }
    if ($staged) {
        Invoke-Git -GitArgs @("commit", "-m", $Message)
    } else {
        Write-Host "No source changes to commit."
    }
}

$dirty = & git -C $project status --porcelain
if ($LASTEXITCODE -ne 0) { throw "Could not read git status." }
if ($dirty) {
    throw "The working tree has uncommitted changes. Commit them or pass -Message."
}

# Reuse the permanent credential already stored in Windows Credential Manager.
. (Join-Path $project "tools\github_auth.ps1")
$token = Get-GitHubAccessToken
$env:GH_TOKEN = $token

$previousPreference = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$remoteMain = (& $gh api "repos/$owner/$repo/git/ref/heads/main" --jq ".object.sha" 2>$null | Out-String).Trim()
$remoteExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($remoteExit -ne 0 -or $remoteMain -notmatch "^[0-9a-f]{40}$") {
    throw "Could not read GitHub's main branch."
}
$localHead = (& git -C $project rev-parse HEAD | Out-String).Trim()
if ($localHead -eq $remoteMain) {
    Write-Host "GitHub main is already up to date with local HEAD."
    return
}

# GitHub's public read is fine here; OpenSSL avoids the Windows sandbox's
# unavailable schannel credentials.
$ErrorActionPreference = "Continue"
& git -C $project -c http.sslBackend=openssl fetch origin 2>$null
$fetchExit = $LASTEXITCODE
$ErrorActionPreference = $previousPreference
if ($fetchExit -ne 0) { throw "Could not fetch GitHub main for comparison." }

& git -C $project merge-base --is-ancestor $remoteMain HEAD
if ($LASTEXITCODE -ne 0) {
    throw "Local main does not contain GitHub main. Sync or rebase local main first."
}

$diffLines = & git -C $project diff --name-status --no-renames $remoteMain HEAD
if ($LASTEXITCODE -ne 0) { throw "Could not diff local HEAD against GitHub main." }
$files = @()
$deletions = @()
foreach ($line in $diffLines) {
    if ($line -match "^(D)\t(.+)$") {
        $deletions += $Matches[2]
        continue
    }
    if ($line -match "^[AMT]\t(.+)$") {
        $path = $Matches[1]
        $treeLine = & git -C $project ls-tree HEAD -- $path
        if ($LASTEXITCODE -ne 0 -or $treeLine -notmatch "^(\d+) blob ([0-9a-f]{40})\t(.+)$") {
            throw "Could not read the git object for $path."
        }
        $files += [ordered]@{
            path = $Matches[3]
            mode = $Matches[1]
            sha = $Matches[2]
        }
    }
}
if ($files.Count -eq 0 -and $deletions.Count -eq 0) {
    Write-Host "No source differences to push."
    return
}

$stamp = Get-Date -Format "yyyyMMdd-HHmmss-fff"
$metaPath = Join-Path $project "build\push-meta-$stamp.json"
New-Item -ItemType Directory -Path (Split-Path $metaPath -Parent) -Force | Out-Null
$message = (& git -C $project show -s --format=%B HEAD) -join "`n"
$meta = [ordered]@{
    projectRoot = $project
    owner = $owner
    repo = $repo
    parent = $remoteMain
    localTree = (& git -C $project rev-parse "HEAD^{tree}" | Out-String).Trim()
    message = $message
    author = [ordered]@{
        name = (& git -C $project show -s --format=%an HEAD | Out-String).Trim()
        email = (& git -C $project show -s --format=%ae HEAD | Out-String).Trim()
        date = (& git -C $project show -s --format=%aI HEAD | Out-String).Trim()
    }
    committer = [ordered]@{
        name = (& git -C $project show -s --format=%cn HEAD | Out-String).Trim()
        email = (& git -C $project show -s --format=%ce HEAD | Out-String).Trim()
        date = (& git -C $project show -s --format=%cI HEAD | Out-String).Trim()
    }
    files = $files
    deletions = $deletions
}
[System.IO.File]::WriteAllText(
    $metaPath,
    ($meta | ConvertTo-Json -Depth 8),
    (New-Object System.Text.UTF8Encoding($false))
)

$env:GH_API_TOKEN = $token
try {
    & $node (Join-Path $project "tools\push_via_api.mjs") $metaPath
    if ($LASTEXITCODE -ne 0) { throw "GitHub API push failed." }
} finally {
    Remove-Item Env:GH_API_TOKEN -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $metaPath -Force -ErrorAction SilentlyContinue
}

# The API creates a server-side commit with the same tree. Sync local main so
# the next push starts from GitHub's exact commit.
$ErrorActionPreference = "Continue"
& git -C $project -c http.sslBackend=openssl fetch origin 2>$null
$syncExit = $LASTEXITCODE
if ($syncExit -eq 0) {
    & git -C $project reset --hard origin/main | Out-Null
    & git -C $project branch --set-upstream-to=origin/main main *> $null
}
$ErrorActionPreference = $previousPreference
if ($syncExit -ne 0) {
    throw "Source pushed, but local main could not be synced. Fetch and reset manually."
}
Write-Host "Source pushed to https://github.com/$owner/$repo"
