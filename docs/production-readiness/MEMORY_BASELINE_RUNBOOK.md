# Phase 0 memory baseline runbook

This runbook implements the measurement phase of the backend memory plan. It
does not change heap or Railway memory limits. The baseline must exist before
Phase 1 limits are selected.

## 1. Prepare staging

1. Deploy the exact candidate image to staging with production-shaped data.
2. Activate `prod,memory-baseline`; set one stable
   `VLS_MEMORY_BASELINE_RUN_ID` for the entire run.
3. Keep `/actuator/prometheus` private. Supply a staging JWT to the capture
   script through `VLS_MEMORY_BASELINE_BEARER_TOKEN`; never commit it.
4. Confirm Prometheus contains the metrics in the table below.
5. Record the image/commit, dataset scale and Railway replica limit in
   `MEMORY_BASELINE_SHEET.md`.

The profile enables response-size histograms and Tomcat MBean metrics only
during the soak. Do not leave it enabled permanently without reviewing meter
overhead.

## 2. Capture one sample per minute for six hours

```powershell
$env:VLS_MEMORY_BASELINE_BEARER_TOKEN = "staging-jwt"
.\ops\memory-baseline\capture-prometheus.ps1 `
  -BaseUrl "https://staging-backend.example.com" `
  -OutputDirectory ".\memory-baseline-output\run-YYYYMMDD" `
  -IntervalSeconds 60 `
  -DurationHours 6
```

The output contains timestamped Prometheus snapshots and a capture manifest.
Store it with signed baseline evidence, not in Git.

After capture, create the evidence summary:

```powershell
.\ops\memory-baseline\summarize-prometheus.ps1 `
  -InputDirectory ".\memory-baseline-output\run-YYYYMMDD"
```

`series-summary.csv` records sample count, minimum, average, observed p95,
maximum, first, last and delta for every selected JVM, process, Hikari, Tomcat,
HTTP and Phase 0 application series. For monotonically increasing counters use
`delta`; for memory/concurrency gauges use average, observed p95 and maximum.

| Required measure | Prometheus series |
|---|---|
| Heap/non-heap | `jvm_memory_used_bytes`, `jvm_memory_committed_bytes`, `jvm_memory_max_bytes` |
| Direct/mapped buffers | `jvm_buffer_memory_used_bytes`, `jvm_buffer_total_capacity_bytes` |
| Threads | `jvm_threads_live_threads`, `jvm_threads_peak_threads` |
| GC pause/allocation | `jvm_gc_pause_seconds_*`, `jvm_gc_memory_allocated_bytes_total` |
| Process RSS/native indicator | `process_memory_usage_bytes`, or Railway memory if the JVM binder cannot expose RSS |
| Hikari | `hikaricp_connections_active`, `hikaricp_connections_pending`, `hikaricp_connections_max` |
| HTTP/Tomcat | `vls_memory_baseline_http_active`, `vls_memory_baseline_http_max_active`, `tomcat_threads_busy_threads`, `tomcat_threads_config_max_threads` |
| Import/export activity | `vls_memory_baseline_operation_active`, `vls_memory_baseline_operation_queue_depth` |
| Response bytes | `vls_memory_baseline_http_response_bytes_*` |

Queue depth is intentionally zero in Phase 0 because imports and exports still
run on request/Tomcat threads. Tomcat busy/max and active-operation metrics are
the authoritative contention indicators until Phase 1 introduces admission
control and bounded queues.

## 3. Workload sequence

Use five-shop production-shaped traffic for six hours. Keep the same load shape
and data between comparisons.

Copy `ops/memory-baseline/soak-config.example.json` outside source control and
replace the five placeholder company/branch IDs with staging IDs. Keep JWTs out
of JSON; provide them only through the five `VLS_SOAK_TOKEN_SHOP_*` variables.

Validate before sending traffic:

```powershell
node .\ops\memory-baseline\soak-runner.mjs `
  --config "C:\secure-staging\soak-config.json" `
  --validate
```

For the complete run, set the staging URL, five tokens, the absolute path to the
controlled 10,000-row import CSV, and the explicit staging-write guard. Then run
the soak and Prometheus capture concurrently from a machine separate from the
backend container:

```powershell
$env:VLS_SOAK_BASE_URL = "https://staging-backend.example.com"
$env:VLS_SOAK_IMPORT_FILE = "C:\secure-staging\products-10000.csv"
$env:VLS_SOAK_ALLOW_WRITES = "staging-only"
$env:VLS_SOAK_CONFIRMED_HOST = "staging-backend.example.com"
node .\ops\memory-baseline\soak-runner.mjs `
  --config "C:\secure-staging\soak-config.json" `
  --output ".\memory-baseline-output\soak-YYYYMMDD"
```

The example creates exactly 50 virtual users (five shops, ten each), waits
10-30 seconds between requests, and schedules import validation at minute 120,
XLSX at minute 180 and PDF at minute 240. It consumes exports as streams and
writes only interval aggregates plus a final JSON summary. Change the endpoint
mix only when the change is recorded in the signed baseline sheet.

The `pos-order-create` scenario is disabled in the template because order bodies
are tenant-specific. For the complete five-shop workload, capture one valid,
non-customer staging order JSON template per shop, point each
`VLS_SOAK_ORDER_BODY_SHOP_*` variable to its file, and enable the scenario. Its
2% weight produces roughly 150-300 orders/hour at the default pacing. Every
request gets a unique idempotency key. Never use production order payloads or
customer data.

1. Warm the application, stop traffic, and record idle/post-full-GC memory.
2. Run normal POS, search and dashboard traffic.
3. Run one controlled 10,000-row product import; settle, then record.
4. Run one large XLSX export; settle, then record.
5. Run one capped PDF export; settle, then record.
6. Continue normal traffic to six hours and record final post-full-GC memory.

Do not overlap heavy operations in Phase 0 unless the run is explicitly labeled
a stress run. Invoke controlled full GC only in staging, immediately before a
checkpoint, using the approved JVM diagnostic mechanism. Record command/time in
the sheet; never automate full GC in production.

## 4. Controlled JFR allocation recording

Record one 30-minute allocation profile around an import or export window. For
a staging JVM with `jcmd` available:

```text
jcmd <pid> JFR.start name=memory-baseline settings=profile duration=30m filename=/tmp/memory-baseline.jfr
```

Alternatively append this option for one staging deployment only:

```text
-XX:StartFlightRecording=name=memory-baseline,settings=profile,duration=30m,filename=/tmp/memory-baseline.jfr
```

Copy the JFR file out before removing the ephemeral deployment. Do not place
database credentials, JWTs or customer rows in the evidence bundle.

For a Windows staging JVM running on JDK 21, the checked-in helper validates the
target PID before invoking `jcmd`:

```powershell
.\ops\memory-baseline\start-jfr.ps1 `
  -JavaProcessId 12345 `
  -Duration 30m `
  -OutputFile ".\memory-baseline-output\memory-baseline.jfr"
```

Capture each post-GC checkpoint with:

```powershell
.\ops\memory-baseline\capture-jvm-checkpoint.ps1 `
  -JavaProcessId 12345 `
  -CheckpointName after-xlsx `
  -ForceFullGc
```

`-ForceFullGc` is staging-only. To include the native-memory summary, append
`-XX:NativeMemoryTracking=summary` to the staging JVM startup options. The
current production JRE image may not contain `jcmd`; in that environment use
the startup JFR option already shown above and copy the recording before the
ephemeral instance restarts. Do not alter production JVM flags during Phase 0.

## 5. Provider evidence and exit gate

Export seven complete days from Railway Usage/Metrics for backend, frontend,
both Redis services and object storage. Record average/p95/max memory, CPU,
egress, restarts, replica limit and actual cost. Record the same billing window
from Neon for compute CU-hours, storage, history and network transfer.

Phase 0 exits only when `MEMORY_BASELINE_SHEET.md` has no pending fields, links
to raw Prometheus/JFR/provider evidence, separates heap from native memory, and
is signed by a preparer and reviewer.
