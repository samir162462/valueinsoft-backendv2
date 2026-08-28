param(
    [Parameter(Mandatory = $true)]
    [ValidateRange(1, 2147483647)]
    [int]$JavaProcessId,
    [string]$OutputFile = ".\memory-baseline-output\memory-baseline.jfr",
    [ValidatePattern('^[a-zA-Z0-9_-]+$')]
    [string]$RecordingName = "memory-baseline",
    [ValidatePattern('^\d+[smh]$')]
    [string]$Duration = "30m",
    [string]$JcmdPath = ""
)

$ErrorActionPreference = "Stop"

function Resolve-Jcmd([string]$RequestedPath) {
    if (-not [string]::IsNullOrWhiteSpace($RequestedPath)) {
        return (Resolve-Path -LiteralPath $RequestedPath).Path
    }
    if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $candidate = Join-Path $env:JAVA_HOME "bin\jcmd.exe"
        if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
    }
    $command = Get-Command jcmd -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    throw "jcmd was not found. Run this from a JDK 21 environment or supply -JcmdPath."
}

$javaProcess = Get-Process -Id $JavaProcessId -ErrorAction Stop
if ($javaProcess.ProcessName -notin @("java", "javaw")) {
    throw "Process $JavaProcessId is '$($javaProcess.ProcessName)', not a Java process."
}

$jcmd = Resolve-Jcmd $JcmdPath
$resolvedOutput = [System.IO.Path]::GetFullPath($OutputFile)
$outputParent = Split-Path -Parent $resolvedOutput
New-Item -ItemType Directory -Path $outputParent -Force | Out-Null

& $jcmd $JavaProcessId "JFR.start" "name=$RecordingName" "settings=profile" "duration=$Duration" "filename=$resolvedOutput"
if ($LASTEXITCODE -ne 0) {
    throw "jcmd JFR.start failed with exit code $LASTEXITCODE"
}

Write-Output "JFR recording scheduled: $resolvedOutput"
