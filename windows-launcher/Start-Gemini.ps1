[CmdletBinding()]
param([switch]$NewPairing, [switch]$Preflight)

$ErrorActionPreference = 'Stop'
$tailscale = Join-Path $env:ProgramFiles 'Tailscale\tailscale.exe'
$node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$name = 'desktop-c33qs9o.tailaa60b1.ts.net:8443'
$url = "https://$name"
$config = & $tailscale serve status --json | ConvertFrom-Json
if ($LASTEXITCODE -ne 0 -or $config.Web.$name.Handlers.'/'.Proxy -ne 'http://127.0.0.1:18187' -or $config.AllowFunnel.$name) {
    throw 'Stride requires its private HTTPS route on port 8443.'
}
if (Get-NetTCPConnection -LocalPort 18187 -State Listen -ErrorAction SilentlyContinue) {
    throw 'Port 18187 is already in use. Existing process left alone.'
}
if ($Preflight) { Write-Output 'Private Stride route ready. Port available.'; return }

$Host.UI.RawUI.WindowTitle = 'Stride - Gemini server'
function Read-StrideSecret([string]$prompt) {
    $value = Read-Host $prompt -AsSecureString
    try { return [Net.NetworkCredential]::new('', $value).Password.Trim() }
    finally { $value.Dispose() }
}
if (!$NewPairing) {
    $token = Read-StrideSecret 'Existing Stride device token (hidden)'
    if ($token -notmatch '^[A-Za-z0-9_-]{32,256}$') { throw 'Expected the existing device token.' }
}
$key = Read-StrideSecret 'Paste Google AI Studio key (hidden), then press Enter'
if (!$key) { return }
if ($NewPairing) {
    $bytes = New-Object byte[] 24
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    $token = [Convert]::ToBase64String($bytes).Replace('+','-').Replace('/','_')
}
if ($token -eq $key) { throw 'The pairing token must differ from the Google key.' }
$settings = New-Object Diagnostics.ProcessStartInfo
$settings.FileName = $node
$settings.WorkingDirectory = $PSScriptRoot
$settings.Arguments = 'server.mjs'
$settings.UseShellExecute = $false
$settings.EnvironmentVariables['PORT'] = '18187'
$settings.EnvironmentVariables['DEVICE_TOKEN'] = $token
$settings.EnvironmentVariables['GEMINI_API_KEY'] = $key
$key = $null
$server = [Diagnostics.Process]::Start($settings)
$settings.EnvironmentVariables.Remove('GEMINI_API_KEY')
$settings.EnvironmentVariables.Remove('DEVICE_TOKEN')
try {
    for ($i=0; $i -lt 30; $i++) {
        if ($server.HasExited) { throw 'Server exited before startup.' }
        Start-Sleep -Milliseconds 200
        try { if ((Invoke-RestMethod "$url/health" -TimeoutSec 3 -MaximumRedirection 0).ok) { break } } catch {}
    }
    $owner = Get-NetTCPConnection -LocalPort 18187 -LocalAddress '127.0.0.1' -State Listen
    if ($i -eq 30 -or $owner.OwningProcess -ne $server.Id -or $server.HasExited) { throw 'Private server check failed.' }
    try {
        $grant = Invoke-RestMethod "$url/gemini/session" -Method Post -Body '{}' -ContentType 'application/json' -Headers @{Authorization="Bearer $token"} -TimeoutSec 15 -MaximumRedirection 0
        if ($grant.model -ne 'gemini-4-live' -or $grant.token -notlike 'auth_tokens/*') { throw 'Invalid response' }
        $grant = $null
    } catch { throw 'Gemini session check failed. Verify the key, network and quota.' }
    $Host.UI.RawUI.WindowTitle = 'Stride - Gemini verified'
    Write-Host 'Gemini 4 Live session verified through private HTTPS. Keep this window open.'
    Write-Host "Settings > Audio > Backend HTTPS URL: $url"
    if ($NewPairing) { Write-Host "Device token for Android: $token" }
    Write-Host 'Turn off Use voice coach, save the connection, then open Coach.'
    $token = $null
    $server.WaitForExit()
} finally {
    if (!$server.HasExited) { $server.Kill() }
}
