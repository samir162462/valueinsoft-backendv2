param(
    [Parameter(Mandatory = $true)]
    [ValidateRange(1, 2147483647)]
    [int]$JavaProcessId,
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[a-zA-Z0-9_-]+$')]
    [string]$CheckpointName,
    [string]$OutputDirectory = ".\memory-baseline-output\jvm-checkpoints",
    [switch]$ForceFullGc,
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
$resolvedOutput = [System.IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Path $resolvedOutput -Force | Out-Null
$timestamp = (Get-Date).ToUniversalTime().ToString("yyyyMMddTHHmmssZ")
$outputFile = Join-Path $resolvedOutput "checkpoint-$CheckpointName-$timestamp.txt"

"checkpoint=$CheckpointName`ncaptured_at_utc=$((Get-Date).ToUniversalTime().ToString('o'))`nprocess_id=$JavaProcessId" |
    Set-Content -LiteralPath $outputFile -Encoding utf8

if ($ForceFullGc) {
    "`n=== controlled full GC ===" | Add-Content -LiteralPath $outputFile -Encoding utf8
    & $jcmd $JavaProcessId "GC.run" 2>&1 | Add-Content -LiteralPath $outputFile -Encoding utf8
    if ($LASTEXITCODE -ne 0) { throw "jcmd GC.run failed; checkpoint is incomplete" }
}

$javaProcess.Refresh()
@(
    "",
    "=== process memory ===",
    "working_set_bytes=$($javaProcess.WorkingSet64)",
    "private_memory_bytes=$($javaProcess.PrivateMemorySize64)",
    "virtual_memory_bytes=$($javaProcess.VirtualMemorySize64)",
    "thread_count=$($javaProcess.Threads.Count)",
    "handle_count=$($javaProcess.HandleCount)",
    "",
    "=== heap info ==="
) | Add-Content -LiteralPath $outputFile -Encoding utf8

& $jcmd $JavaProcessId "GC.heap_info" 2>&1 | Add-Content -LiteralPath $outputFile -Encoding utf8
"`n=== native memory summary ===" | Add-Content -LiteralPath $outputFile -Encoding utf8
& $jcmd $JavaProcessId "VM.native_memory" "summary" "scale=MB" 2>&1 |
    Add-Content -LiteralPath $outputFile -Encoding utf8

Write-Output "JVM checkpoint captured: $outputFile"
