param(
    [Parameter(Mandatory = $true)]
    [string]$BaseUrl,
    [string]$OutputDirectory = ".\memory-baseline-output",
    [int]$IntervalSeconds = 60,
    [double]$DurationHours = 6,
    [string]$BearerToken = $env:VLS_MEMORY_BASELINE_BEARER_TOKEN
)

$ErrorActionPreference = "Stop"

if ($IntervalSeconds -lt 10) {
    throw "IntervalSeconds must be at least 10 to avoid turning monitoring into load."
}
if ($DurationHours -le 0) {
    throw "DurationHours must be greater than zero."
}

$resolvedOutput = [System.IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Path $resolvedOutput -Force | Out-Null
$headers = @{}
if (-not [string]::IsNullOrWhiteSpace($BearerToken)) {
    $headers["Authorization"] = "Bearer $BearerToken"
}

$endpoint = $BaseUrl.TrimEnd('/') + "/actuator/prometheus"
$deadline = (Get-Date).ToUniversalTime().AddHours($DurationHours)
$manifestPath = Join-Path $resolvedOutput "capture-manifest.csv"
"captured_at_utc,status,file" | Set-Content -LiteralPath $manifestPath -Encoding utf8

while ((Get-Date).ToUniversalTime() -lt $deadline) {
    $capturedAt = (Get-Date).ToUniversalTime()
    $stamp = $capturedAt.ToString("yyyyMMddTHHmmssZ")
    $fileName = "prometheus-$stamp.txt"
    $filePath = Join-Path $resolvedOutput $fileName
    try {
        $body = Invoke-RestMethod -Uri $endpoint -Headers $headers -Method Get -TimeoutSec 30
        $body | Set-Content -LiteralPath $filePath -Encoding utf8
        "$($capturedAt.ToString('o')),ok,$fileName" | Add-Content -LiteralPath $manifestPath -Encoding utf8
    }
    catch {
        $message = $_.Exception.Message.Replace(',', ';')
        "$($capturedAt.ToString('o')),error,$message" | Add-Content -LiteralPath $manifestPath -Encoding utf8
    }
    Start-Sleep -Seconds $IntervalSeconds
}

Write-Output "Baseline capture complete: $resolvedOutput"
