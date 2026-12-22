# Only after candidate.py vm --legacy on a disposable Windows 11 account.
param(
    [Parameter(Mandatory)][ValidateSet('before','after')][string]$Phase,
    [Parameter(Mandatory)][string]$Package,
    [Parameter(Mandatory)][string]$Evidence
)
$ErrorActionPreference = 'Stop'
$os = Get-CimInstance Win32_OperatingSystem
if ($os.ProductType -ne 1 -or [int]$os.BuildNumber -lt 22000 -or
    [Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString() -ne 'X64') {
    throw 'Windows 11 x64 required'
}
$boot = $os.LastBootUpTime.ToUniversalTime().ToString('o')
$name = 'Algora-Debian-1'
$wsl = "$env:SystemRoot\System32\wsl.exe"
$listing = (& $wsl --list --verbose) -replace "`0", ''
if ($LASTEXITCODE -or !($listing -match '^\s*\*?\s*Algora-Debian-1\s+.+\s+2\s*$')) {
    throw 'Run candidate.py on disposable WSL 2 first'
}
$launcher = Join-Path $Package 'Algora.ps1'
$payload = (Get-FileHash -LiteralPath (Join-Path $Package 'algora.tar.gz')).Hash
if ($payload -ne '426b09e12d3bf01c337c44f884e1b29cba9781f4c31a485de3969bc8a25b10ff') {
    throw 'Unexpected rc.72 payload'
}
if ($Phase -eq 'before') {
    if (Test-Path -LiteralPath $Evidence) { throw 'Refusing to overwrite evidence' }
    $action = 'install'
} else {
    $saved = Get-Content -Raw -LiteralPath $Evidence | ConvertFrom-Json
    if ($saved.boot -eq $boot -or $saved.payload -ne $payload) { throw 'Expected a host reboot and identical package' }
    $action = 'start'
}
& powershell.exe -NoProfile -File $launcher $action
if ($LASTEXITCODE) { throw 'Launcher failed' }
$url = 'http://127.0.0.1:18741/api/v1'
$generation = (Invoke-RestMethod "$url/workspace" -TimeoutSec 10).generation
$inside = & $wsl -d $name -u root --cd / --exec /opt/algora/control generation
if ($LASTEXITCODE -or !$generation -or $generation -ne $inside.Trim()) { throw 'Loopback identity mismatch' }
$ids = @((Invoke-RestMethod "$url/learning-observations?problemId=595" -TimeoutSec 10) |
    Where-Object { $_.decision -eq 'INCLUDED' } | ForEach-Object { $_.sessionId } | Sort-Object)
if (!$ids.Count -or !$ids[0]) { throw 'Missing linked AC observations' }
$record = [ordered]@{boot=$boot; build=$os.BuildNumber; generation=$generation; payload=$payload; sessions=$ids}
if ($Phase -eq 'before') {
    $record | ConvertTo-Json | Set-Content -LiteralPath $Evidence -Encoding UTF8
    Write-Output 'Reboot the disposable Windows host manually, then run after.'
} else {
    if ($saved.generation -ne $generation -or ($saved.sessions -join ',') -ne ($ids -join ',')) {
        throw 'Workspace or observations changed across reboot'
    }
    $record | ConvertTo-Json
    & powershell.exe -NoProfile -File $launcher uninstall
    if ($LASTEXITCODE) { throw 'Uninstall failed' }
}
