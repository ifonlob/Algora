param([ValidateSet('install','start','stop','update','doctor','uninstall')][string]$Action='install')
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$arch = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString()
if ($arch -ne '@ARCH@') { throw "Descarga Algora para Windows $arch." }
if ((Get-FileHash -LiteralPath '.\algora.tar.gz' -Algorithm SHA256).Hash -ne '@SHA@') {
    throw 'SHA-256 incorrecto.'
}
$os = Get-CimInstance Win32_OperatingSystem
Write-Host "$($os.Caption) $arch build $($os.BuildNumber); paquete íntegro."
if ($Action -eq 'doctor') { exit 0 }
if ($os.ProductType -ne 1 -or [int]$os.BuildNumber -lt 22000) { throw 'Se requiere Windows 11.' }
$wsl = "$env:SystemRoot\System32\wsl.exe"
$tar = "$env:SystemRoot\System32\tar.exe"
$name = 'Algora-Debian-1'
function Invoke-Wsl {
    & $wsl @args
    if ($LASTEXITCODE) { throw 'WSL 2 no está disponible o ha fallado. Consulta LEEME.txt.' }
}
$distros = (& $wsl --list --quiet) -replace "`0", ''
if ($LASTEXITCODE) { throw 'Instala WSL 2 y reinicia Windows. Consulta LEEME.txt.' }
if ($distros -notcontains $name) {
    if ($Action -ne 'install') { throw 'Primero instala Algora.' }
    Invoke-Wsl --install Debian --name $name --version 2 --no-launch
    Invoke-Wsl -d $name -u root --cd / --exec /bin/bash -ec 'printf ''[boot]\nsystemd=true\n[automount]\nenabled=false\n[interop]\nenabled=false\nappendWindowsPath=false\n'' > /etc/wsl.conf; touch /etc/algora-wsl'
    Invoke-Wsl --terminate $name
}
Invoke-Wsl -d $name -u root --cd / --exec /bin/bash -ec 'test -f /etc/algora-wsl && test -d /run/systemd/system && ! mountpoint -q /mnt/c && test ! -e /proc/sys/fs/binfmt_misc/WSLInterop'
if ($Action -eq 'stop' -or $Action -eq 'uninstall') {
    if ($Action -eq 'uninstall') { Invoke-Wsl -d $name -u root --cd / --exec /opt/algora/control uninstall }
    else { Invoke-Wsl -d $name -u root --cd / --exec systemctl stop algora.service }
    Invoke-Wsl --terminate $name
    exit 0
}
if ($Action -eq 'install' -or $Action -eq 'update') {
    # Native byte streams: PowerShell 5 pipelines would recode the archive as text.
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $tar
    $info.Arguments = '-cf - install.sh activate.py run.sh algora.tar.gz'
    $info.WorkingDirectory = $PSScriptRoot
    $info.UseShellExecute = $false
    $info.RedirectStandardOutput = $true
    $source = [Diagnostics.Process]::Start($info)
    $info.RedirectStandardOutput = $false
    $info.RedirectStandardInput = $true
    $info.FileName = $wsl
    $info.Arguments = '-d Algora-Debian-1 -u root --cd / --exec /bin/bash -ec "d=$(mktemp -d); cd $d; tar -xf -; bash install.sh; cd /; rm -rf -- $d"'
    $target = [Diagnostics.Process]::Start($info)
    try { $source.StandardOutput.BaseStream.CopyTo($target.StandardInput.BaseStream) }
    finally { $target.StandardInput.Close() }
    $source.WaitForExit()
    $target.WaitForExit()
    if ($source.ExitCode -or $target.ExitCode) { throw 'Falló la instalación en Debian.' }
}
if ($Action -eq 'start') { Invoke-Wsl -d $name -u root --cd / --exec /opt/algora/control start }
$generation = Invoke-Wsl -d $name -u root --cd / --exec /opt/algora/control generation
$url = 'http://127.0.0.1:18741'
$workspace = Invoke-RestMethod "$url/api/v1/workspace" -TimeoutSec 10
if (!$generation -or $workspace.generation -ne $generation.Trim()) { throw 'El puerto 18741 pertenece a otra instancia.' }
# WSL may shut down when the last client exits, even with systemd services.
Start-Process -FilePath $wsl -WindowStyle Hidden -ArgumentList "-d $name -u algora --cd / --exec flock -n /var/lib/algora/session.lock sleep infinity"
Start-Process $url
