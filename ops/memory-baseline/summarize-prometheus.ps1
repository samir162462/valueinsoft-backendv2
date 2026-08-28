param(
    [Parameter(Mandatory = $true)]
    [string]$InputDirectory,
    [string]$OutputCsv = ""
)

$ErrorActionPreference = "Stop"
$culture = [System.Globalization.CultureInfo]::InvariantCulture
$resolvedInput = [System.IO.Path]::GetFullPath($InputDirectory)
if (-not (Test-Path -LiteralPath $resolvedInput -PathType Container)) {
    throw "InputDirectory does not exist: $resolvedInput"
}

$files = @(Get-ChildItem -LiteralPath $resolvedInput -Filter "prometheus-*.txt" -File | Sort-Object Name)
if ($files.Count -eq 0) {
    throw "No prometheus-*.txt snapshots found in $resolvedInput"
}

if ([string]::IsNullOrWhiteSpace($OutputCsv)) {
    $OutputCsv = Join-Path $resolvedInput "series-summary.csv"
}
$resolvedOutput = [System.IO.Path]::GetFullPath($OutputCsv)

$prefixes = @(
    "jvm_memory_",
    "jvm_buffer_",
    "jvm_threads_",
    "jvm_gc_",
    "process_",
    "system_",
    "hikaricp_",
    "tomcat_threads_",
    "http_server_requests_",
    "vls_memory_baseline_"
)

$series = @{}
$linePattern = '^(?<metric>[a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{(?<labels>.*)\})?\s+(?<value>[-+]?(?:[0-9]*\.)?[0-9]+(?:[eE][-+]?[0-9]+)?|NaN|[+-]Inf)(?:\s+\d+)?$'

foreach ($file in $files) {
    foreach ($line in Get-Content -LiteralPath $file.FullName) {
        if ($line.Length -eq 0 -or $line[0] -eq '#') {
            continue
        }
        if ($line -notmatch $linePattern) {
            continue
        }
        $metric = $Matches.metric
        $selected = $false
        foreach ($prefix in $prefixes) {
            if ($metric.StartsWith($prefix, [System.StringComparison]::Ordinal)) {
                $selected = $true
                break
            }
        }
        if (-not $selected) {
            continue
        }

        $numeric = 0.0
        if (-not [double]::TryParse($Matches.value,
                [System.Globalization.NumberStyles]::Float, $culture, [ref]$numeric)) {
            continue
        }
        if ([double]::IsNaN($numeric) -or [double]::IsInfinity($numeric)) {
            continue
        }

        $labels = if ($Matches.labels) { $Matches.labels } else { "" }
        $key = "$metric{$labels}"
        if (-not $series.ContainsKey($key)) {
            $series[$key] = [System.Collections.Generic.List[double]]::new()
        }
        $series[$key].Add($numeric)
    }
}

function Get-Percentile([double[]]$Values, [double]$Percentile) {
    if ($Values.Count -eq 0) {
        return 0.0
    }
    $sorted = @($Values | Sort-Object)
    $index = [Math]::Max(0, [Math]::Ceiling($Percentile * $sorted.Count) - 1)
    return [double]$sorted[$index]
}

$rows = foreach ($key in ($series.Keys | Sort-Object)) {
    $values = [double[]]$series[$key].ToArray()
    $brace = $key.IndexOf('{')
    $metric = $key.Substring(0, $brace)
    $labels = $key.Substring($brace + 1, $key.Length - $brace - 2)
    $average = ($values | Measure-Object -Average).Average
    $minimum = ($values | Measure-Object -Minimum).Minimum
    $maximum = ($values | Measure-Object -Maximum).Maximum
    $first = $values[0]
    $last = $values[$values.Count - 1]
    [pscustomobject]@{
        metric = $metric
        labels = $labels
        samples = $values.Count
        minimum = [double]$minimum
        average = [double]$average
        p95_observed = Get-Percentile $values 0.95
        maximum = [double]$maximum
        first = [double]$first
        last = [double]$last
        delta = [double]($last - $first)
    }
}

$parent = Split-Path -Parent $resolvedOutput
New-Item -ItemType Directory -Path $parent -Force | Out-Null
$rows | Export-Csv -LiteralPath $resolvedOutput -NoTypeInformation -Encoding utf8

Write-Output "Summarized $($files.Count) snapshots and $($rows.Count) metric series: $resolvedOutput"
