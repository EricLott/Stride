param([Parameter(Mandatory=$true)][int]$OriginalServerId)
$ErrorActionPreference = 'Stop'
$Host.UI.RawUI.WindowTitle = 'Stride - paste OpenAI key here'
$statusFile = Join-Path $PSScriptRoot '..\setup-evidence\voice-check.status'
function Set-Stage([string]$stage) {
    [IO.File]::WriteAllText($statusFile, $stage)
    Write-Host $stage
}
try {
    $original = Get-Process -Id $OriginalServerId
    $null = $original.Handle
    $node = (Get-Command node.exe).Source
    $live = Get-CimInstance Win32_Process -Filter "ProcessId=$OriginalServerId"
    $launcher = Get-CimInstance Win32_Process -Filter "ProcessId=$($live.ParentProcessId)"
    if ($live.Name -ne 'node.exe' -or $launcher.CommandLine -notlike '*Start-LocalStride.ps1*') {
        throw 'The original Stride launcher is not running.'
    }
    Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
    $ui = [Windows.Automation.AutomationElement]
    $scope = [Windows.Automation.TreeScope]
    $window = $ui::RootElement.FindFirst($scope::Children,[Windows.Automation.PropertyCondition]::new($ui::NameProperty,'Stride local backend'))
    if (!$window) { throw 'The original Stride window was not found.' }
    $texts = $window.FindAll($scope::Subtree,[Windows.Automation.PropertyCondition]::new($ui::IsTextPatternAvailableProperty,$true))
    foreach ($element in $texts) {
        $range = $element.GetCurrentPattern([Windows.Automation.TextPattern]::Pattern).DocumentRange
        $paired = [regex]::Match($range.GetText(-1),'Device token for Android:\s*([A-Za-z0-9_-]{32})(?![A-Za-z0-9_-])')
        if ($paired.Success) { $env:DEVICE_TOKEN = $paired.Groups[1].Value; break }
    }
    if (!$paired.Success) { throw 'Could not retain the current phone pairing.' }
    $privateBase = 'https://desktop-c33qs9o.tailaa60b1.ts.net:8443'
    $auth = @{Authorization = 'Bearer ' + $env:DEVICE_TOKEN}
    # Invalid JSON is rejected after device authentication and before any provider call.
    try {
        $null = Invoke-RestMethod "$privateBase/realtime/session" -Headers $auth -Method Post -ContentType 'application/json' -Body '{' -TimeoutSec 8 -MaximumRedirection 0
        throw 'Unexpected pairing check response.'
    } catch {
        if ([int]$_.Exception.Response.StatusCode -ne 400) { throw 'Could not verify the current phone pairing.' }
    }
    Set-Stage 'Ready for hidden key entry'
    do {
        $key = Read-Host 'Paste OpenAI API key here, then press Enter (hidden)' -AsSecureString
        try { $env:OPENAI_API_KEY = [Net.NetworkCredential]::new('', $key).Password.Trim() } finally { $key.Dispose() }
        Set-Stage 'Testing a real OpenAI voice session'
        & $node (Join-Path $PSScriptRoot 'check-voice.mjs')
        $passed = $LASTEXITCODE -eq 0
        if (!$passed) {
            Remove-Item Env:OPENAI_API_KEY
            Set-Stage 'Voice check failed before switching. Paste another key to retry.'
        }
    } until ($passed)
    $listener = Get-NetTCPConnection -LocalAddress '127.0.0.1' -LocalPort 18187 -State Listen
    if ($original.HasExited -or $listener.OwningProcess -ne $original.Id) { throw 'The original listener changed.' }
    Set-Stage 'Voice credential verified. Switching the paired backend.'
    $original.Kill()
    $original.WaitForExit()
    $env:PORT = '18187'
    $running = Start-Process -FilePath $node -ArgumentList 'server.mjs' -WorkingDirectory $PSScriptRoot -NoNewWindow -PassThru
    Remove-Item Env:OPENAI_API_KEY
    for ($i = 0; $i -lt 30; $i++) {
        if ($running.HasExited) { throw 'The replacement backend exited.' }
        try { if ((Invoke-RestMethod 'http://127.0.0.1:18187/health' -TimeoutSec 2).ok) { break } } catch {}
        Start-Sleep -Milliseconds 200
    }
    $session = Invoke-RestMethod "$privateBase/realtime/session" -Headers $auth -Method Post -ContentType 'application/json' -Body '{"context":"Stride private route check."}' -TimeoutSec 20 -MaximumRedirection 0
    if (!$session.token -or !$session.model -or $running.HasExited) { throw 'Private route voice check failed.' }
    $session = $null
    Set-Stage 'Verified private HTTPS and OpenAI voice session. Keep this window open.'
    $running.WaitForExit()
} catch {
    Set-Stage ('Recovery stopped: ' + $_.Exception.GetType().Name + ' at script line ' + $_.InvocationInfo.ScriptLineNumber)
    if ($running -and !$running.HasExited) { $running.WaitForExit() }
}
