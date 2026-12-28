function Get-GitHubAccessToken {
    if (-not [string]::IsNullOrWhiteSpace($env:GH_TOKEN)) {
        return $env:GH_TOKEN.Trim()
    }

    $gcmCandidates = @(
        "C:\Program Files\Git\ucrt64\bin\git-credential-manager.exe",
        "C:\Program Files\Git\mingw64\bin\git-credential-manager.exe",
        "C:\Program Files\Git\cmd\git-credential-manager.exe"
    )
    $gcm = $gcmCandidates |
        Where-Object { Test-Path -LiteralPath $_ } |
        Select-Object -First 1
    if (-not $gcm) {
        $foundGcm = Get-Command git-credential-manager -ErrorAction SilentlyContinue
        if ($foundGcm) { $gcm = $foundGcm.Source }
    }
    if (-not $gcm) {
        throw "Git Credential Manager was not found. Set GH_TOKEN or install Git for Windows."
    }

    $oldGcmInteractive = $env:GCM_INTERACTIVE
    $oldTerminalPrompt = $env:GIT_TERMINAL_PROMPT
    try {
        $env:GCM_INTERACTIVE = "never"
        $env:GIT_TERMINAL_PROMPT = "0"
        $credentialLines = @(
            "protocol=https`nhost=github.com`n`n" | & $gcm get 2>$null
        )
    } finally {
        $env:GCM_INTERACTIVE = $oldGcmInteractive
        $env:GIT_TERMINAL_PROMPT = $oldTerminalPrompt
    }

    $passwordLine = $credentialLines |
        Where-Object { $_ -match "^password=" } |
        Select-Object -First 1
    if (-not $passwordLine) {
        throw "No saved GitHub credential was found in Windows Credential Manager."
    }
    $token = $passwordLine.Substring($passwordLine.IndexOf("=") + 1).Trim()
    if ($token.Length -lt 20 -or $token -match "\s") {
        throw "The saved GitHub credential is not valid."
    }
    return $token
}
