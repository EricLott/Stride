# Start the loopback backend while Windows sign-in and phone setup are in progress.
$ErrorActionPreference = 'Stop'
$Host.UI.RawUI.WindowTitle = 'Stride local backend'
$node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$tokenBytes = New-Object byte[] 24
$random = [Security.Cryptography.RandomNumberGenerator]::Create()
try { $random.GetBytes($tokenBytes) } finally { $random.Dispose() }
$token = [Convert]::ToBase64String($tokenBytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
$port = 18187
$backend = $null

function Start-LocalBackend([Security.SecureString]$key) {
    $settings = New-Object Diagnostics.ProcessStartInfo
    $settings.FileName = $node
    $settings.WorkingDirectory = $PSScriptRoot
    $settings.Arguments = 'server.mjs'
    $settings.UseShellExecute = $false
    $settings.EnvironmentVariables['PORT'] = [string]$port
    $settings.EnvironmentVariables['DEVICE_TOKEN'] = $token
    $settings.EnvironmentVariables.Remove('OPENAI_API_KEY')
    $settings.EnvironmentVariables.Remove('FITBIT_WRITE_TOKEN')
    if ($key) {
        $settings.EnvironmentVariables['OPENAI_API_KEY'] = [Net.NetworkCredential]::new('', $key).Password
    }
    $process = [Diagnostics.Process]::Start($settings)
    try {
        for ($attempt = 0; $attempt -lt 30; $attempt++) {
            Start-Sleep -Milliseconds 200
            if ($process.HasExited) { throw 'Stride exited. Check whether another launcher already uses port 18187.' }
            try { $health = Invoke-RestMethod "http://127.0.0.1:$port/health" -TimeoutSec 2 } catch { continue }
            if ($health.ok -eq $true -and !$process.HasExited) { return $process }
        }
        throw 'The Stride health check timed out.'
    } catch {
        if (!$process.HasExited) { $process.Kill() }
        throw
    } finally {
        $settings.EnvironmentVariables.Remove('OPENAI_API_KEY')
    }
}

try {
    $backend = Start-LocalBackend
    Write-Host "Local health check passed. Device token for Android: $token"
    do { $key = Read-Host 'Enter your OpenAI API key (hidden)' -AsSecureString } until ($key.Length)
    $backend.Kill()
    $backend.WaitForExit()
    $backend = Start-LocalBackend $key
    $key.Dispose()
    Write-Host 'The backend is running with your key. Leave this window open while testing.'
    $backend.WaitForExit()
} finally {
    if ($backend -and !$backend.HasExited) { $backend.Kill() }
}
