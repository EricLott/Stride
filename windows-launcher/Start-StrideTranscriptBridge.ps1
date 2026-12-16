param([switch]$CheckOnly, [switch]$RemoveStaleRoute)
$ErrorActionPreference = 'Stop'
if ($CheckOnly -and $RemoveStaleRoute) { throw 'Choose one operation.' }
$tailscale = Join-Path $env:ProgramFiles 'Tailscale\tailscale.exe'
$rootTarget = 'http://127.0.0.1:18187'
$bridgeTarget = 'http://127.0.0.1:18188'
$mount = '/research/'
function Read-ServeConfig {
    $json = & $tailscale serve status --json
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read Tailscale Serve configuration.' }
    return ($json | Out-String | ConvertFrom-Json)
}
function Assert-PrivateRoot($config) {
    if (!$config.TCP.'8443'.HTTPS -or $config.AllowFunnel.$hostPort -or
        $config.Web.$hostPort.Handlers.'/'.Proxy -ne $rootTarget) {
        throw 'The expected private Stride root route is not active.'
    }
}
function Remove-BridgeRoute {
    $config = Read-ServeConfig
    if ($config.Web.$hostPort.Handlers.$mount.Proxy -eq $bridgeTarget) {
        & $tailscale serve --https=8443 "--set-path=$mount" off
        if ($LASTEXITCODE -ne 0) { throw 'Could not remove the transcript route.' }
    }
}
$status = & $tailscale status --json
if ($LASTEXITCODE -ne 0) { throw 'Cannot read local Tailscale state.' }
$state = $status | Out-String | ConvertFrom-Json
if ($state.BackendState -ne 'Running') { throw 'Tailscale is not connected.' }
$hostPort = $state.Self.DNSName.TrimEnd('.') + ':8443'
$config = Read-ServeConfig
Assert-PrivateRoot $config
$listeners = Get-NetTCPConnection -State Listen
if ($listeners | Where-Object LocalPort -eq 18188) { throw 'Port 18188 is already in use.' }
if ($RemoveStaleRoute) {
    Remove-BridgeRoute
    return
}
$handlers = $config.Web.$hostPort.Handlers
foreach ($path in $handlers.PSObject.Properties.Name) {
    if (($path -eq '/research' -or $path.StartsWith('/research/')) -and
        !($path -eq $mount -and $handlers.$path.Proxy -eq $bridgeTarget)) {
        throw 'An existing route overlaps the transcript path.'
    }
}
$voiceListener = @($listeners | Where-Object { $_.LocalAddress -eq '127.0.0.1' -and $_.LocalPort -eq 18187 })
if ($voiceListener.Count -ne 1) { throw 'The loopback voice listener was not found.' }
$voice = Get-Process -Id $voiceListener[0].OwningProcess
$null = $voice.Handle
$nodeProcess = Get-CimInstance Win32_Process -Filter "ProcessId=$($voice.Id)"
$launcher = Get-CimInstance Win32_Process -Filter "ProcessId=$($nodeProcess.ParentProcessId)"
if ($voice.ProcessName -ne 'node' -or $nodeProcess.CommandLine -notmatch 'server\.mjs' -or
    $launcher.CommandLine -notmatch '(Restore-StrideVoice|Start-LocalStride)\.ps1') {
    throw 'Port 18187 is not owned by the expected Stride voice launcher.'
}
if ((Invoke-RestMethod "$rootTarget/health" -TimeoutSec 4).ok -ne $true) { throw 'Voice health check failed.' }
if ($CheckOnly) {
    Write-Host "Ready to add https://$hostPort/research/ without restarting voice PID $($voice.Id)."
    return
}
$bridge = $null
$managedRoute = $false
try {
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $voice.Path
    $start.Arguments = 'transcript-bridge.mjs ' + $voice.Id
    $start.WorkingDirectory = $PSScriptRoot
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    foreach ($name in 'OPENAI_API_KEY','DEVICE_TOKEN','FITBIT_WRITE_TOKEN') {
        $start.EnvironmentVariables.Remove($name)
    }
    $bridge = [Diagnostics.Process]::Start($start)
    $ready = $false
    for ($i = 0; $i -lt 30; $i++) {
        if ($voice.HasExited -or $bridge.HasExited) { throw 'A required local process stopped.' }
        try {
            $ready = (Invoke-RestMethod "$bridgeTarget/health" -TimeoutSec 2).service -eq 'stride-transcript-bridge'
        } catch { $ready = $false }
        if ($ready) { break }
        Start-Sleep -Milliseconds 200
    }
    $bound = Get-NetTCPConnection -State Listen -LocalAddress 127.0.0.1 -LocalPort 18188
    if (!$ready -or $bound.OwningProcess -ne $bridge.Id) { throw 'The new transcript process did not bind its loopback port.' }
    $config = Read-ServeConfig
    Assert-PrivateRoot $config
    if ($config.Web.$hostPort.Handlers.$mount -and $config.Web.$hostPort.Handlers.$mount.Proxy -ne $bridgeTarget) {
        throw 'The transcript route changed during startup.'
    }
    & $tailscale serve --bg --https=8443 "--set-path=$mount" $bridgeTarget
    if ($LASTEXITCODE -ne 0) { throw 'Could not add the private transcript route.' }
    $managedRoute = $true
    $config = Read-ServeConfig
    Assert-PrivateRoot $config
    if ($config.Web.$hostPort.Handlers.$mount.Proxy -ne $bridgeTarget) { throw 'The transcript route failed verification.' }
    if ((Invoke-RestMethod "https://$hostPort/research/health" -TimeoutSec 8).service -ne 'stride-transcript-bridge') {
        throw 'Private transcript health check failed.'
    }
    Write-Host 'Private transcript receiver is ready. The original voice server is running.'
    while (!$voice.WaitForExit(1000) -and !$bridge.HasExited) {}
} finally {
    try {
        if ($managedRoute) { Remove-BridgeRoute }
    } finally {
        if ($bridge -and !$bridge.HasExited) { $bridge.Kill(); $bridge.WaitForExit() }
    }
}
