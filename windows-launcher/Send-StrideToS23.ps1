[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9]+(\.[0-9]+)+$')]
    [string]$Version,
    [ValidateSet('RD', 'Bridge')]
    [string]$App = 'RD'
)

$ErrorActionPreference = 'Stop'
$tailscale = Join-Path $env:ProgramFiles 'Tailscale\tailscale.exe'
$release = Get-Item -LiteralPath (Join-Path $PSScriptRoot "../releases/Stride-$App-$Version.apk")
$statusJson = & $tailscale status --json
if ($LASTEXITCODE -ne 0) { throw 'Could not read Tailscale status on this PC.' }
$status = $statusJson | ConvertFrom-Json
if ($status.BackendState -ne 'Running') { throw 'Connect this PC to Tailscale first.' }

$phone = @($status.Peer.PSObject.Properties.Value | Where-Object {
    $_.DNSName.Split('.')[0] -eq 'erics-s23' -and
    $_.OS -eq 'android' -and $_.UserID -eq $status.Self.UserID
})
if ($phone.Count -ne 1) { throw 'Could not identify erics-s23 under the same Tailscale account as this PC.' }
$destination = $phone[0].DNSName.TrimEnd('.')
Write-Output "$($release.Name) -> $destination (online: $($phone[0].Online))"
if ($PSCmdlet.ShouldProcess($destination, "Send $($release.Name) via Taildrop")) {
    if (!$phone[0].Online) { throw 'Connect Tailscale on the S23, then retry this command.' }
    & $tailscale file cp $release.FullName ("${destination}:")
    if ($LASTEXITCODE -ne 0) { throw 'Taildrop did not confirm delivery.' }
    Write-Output 'Transfer complete. Open the received APK on the S23 and tap Update.'
}
