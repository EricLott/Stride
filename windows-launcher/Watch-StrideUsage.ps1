param([Parameter(Mandatory=$true)][string]$OutputFile, [int]$Minutes = 60)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
$ui = [Windows.Automation.AutomationElement]
$scope = [Windows.Automation.TreeScope]
$name = [Windows.Automation.PropertyCondition]::new($ui::NameProperty,'Stride - paste OpenAI key here')
$text = [Windows.Automation.PropertyCondition]::new($ui::IsTextPatternAvailableProperty,$true)
$until = [DateTime]::UtcNow.AddMinutes($Minutes)
if (Test-Path -LiteralPath $OutputFile) { throw 'A separate output file is required for each run.' }

function Save-Sample($state, $rows, $inputSum, $outputSum, $estimate, $errorsFound, $lastCode) {
    [pscustomobject]@{
        observed_utc = [DateTime]::UtcNow.ToString('o')
        state = $state
        decision_rows = $rows
        input_tokens = $inputSum
        output_tokens = $outputSum
        estimated_usd = $estimate
        provider_errors = $errorsFound
        last_http_error = $lastCode
    } | Export-Csv -LiteralPath $OutputFile -NoTypeInformation -Append
}

$window = $ui::RootElement.FindFirst($scope::Children,$name)
if (!$window) { throw 'Stride console unavailable.' }
$last = ''
do {
    try {
        $regions = $window.FindAll($scope::Subtree,$text)
        $buffer = ''
        foreach ($region in $regions) {
            $candidate = $region.GetCurrentPattern([Windows.Automation.TextPattern]::Pattern).DocumentRange.GetText(-1)
            if ($candidate.Length -gt $buffer.Length) { $buffer = $candidate }
        }
        $start = $buffer.LastIndexOf('Verified private HTTPS and OpenAI voice session.')
        if ($start -ge 0) { $buffer = $buffer.Substring($start) }
        # Console line wrapping can split a JSON object. Only numeric counters leave memory.
        $flat = $buffer.Replace("`r",'').Replace("`n",'')
        $rows = 0
        [long]$inputSum = 0
        [long]$outputSum = 0
        [decimal]$estimate = 0
        foreach ($match in [regex]::Matches($flat,'\{"kind":"decision",[^{}]{1,300}\}')) {
            try { $row = ConvertFrom-Json $match.Value } catch { continue }
            if ($null -eq $row.input -or $null -eq $row.output) { continue }
            $rows++
            $inputSum += $row.input
            $outputSum += $row.output
            $estimate += [decimal]$row.estimatedUsd
        }
        $errorsFound = [regex]::Matches($buffer,'(?m)^\s*provider ([45]\d\d)\s*$')
        $lastCode = if ($errorsFound.Count) { $errorsFound[$errorsFound.Count-1].Groups[1].Value }
        $fingerprint = "$rows/$inputSum/$outputSum/$estimate/$($errorsFound.Count)/$lastCode"
        if ($fingerprint -ne $last) {
            Save-Sample 'console snapshot' $rows $inputSum $outputSum $estimate $errorsFound.Count $lastCode
            $last = $fingerprint
        }
    } catch {
        Save-Sample 'console unavailable' $null $null $null $null $null $null
        break
    }
    Start-Sleep -Seconds 5
} while ([DateTime]::UtcNow -lt $until)
Save-Sample 'monitor stopped' $null $null $null $null $null $null
