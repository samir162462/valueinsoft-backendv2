# Phase 0 memory baseline sheet

Status: **Not signed - measurements pending**

Deviation: live Railway/Neon dashboard collection was deferred by the user on
2026-08-18. Those rows remain required for the Phase 0 exit gate and must not be
estimated or marked complete without provider evidence.

Run ID: `____________________`  
Environment/deployment: `____________________`  
Git commit/image: `____________________`  
Start/end UTC: `____________________`  
Dataset scale: `____________________`

## Railway seven-day service baseline

Use Railway Usage, Metrics and deployment history. Record measured usage rather
than configured limits.

| Service | Replica limit | Avg/p95/max memory | Avg/p95/max CPU | Egress | Restarts | Seven-day cost |
|---|---:|---:|---:|---:|---:|---:|
| Backend | pending | pending | pending | pending | pending | pending |
| Frontend | pending | pending | pending | pending | pending | pending |
| Production Redis | pending | pending | pending | pending | pending | pending |
| Local-dev Redis | pending | pending | pending | pending | pending | pending |
| Object storage | n/a | n/a | n/a | pending | n/a | pending |

## Neon baseline

| Metric | Current value | Soak value | Source window |
|---|---:|---:|---|
| Compute CU-hours | 0.19 | pending | Screenshot: since 2026-08-01 |
| Storage | 0.12 GB | pending | Screenshot: 2026-08-18 |
| History storage | 0 GB | pending | Screenshot: 2026-08-18 |
| Public network transfer | 0.02 GB | pending | Screenshot: since 2026-08-01 |

## Six-hour staging soak checkpoints

For every checkpoint record process RSS, heap used after controlled full GC,
non-heap, direct/mapped buffers, threads, GC pause/allocation, Hikari
active/pending, HTTP active/max, import/export active/queue and response bytes.

| Checkpoint | Timestamp UTC | RSS | Post-GC heap | Non-heap | Buffers | Threads | Hikari active/pending | HTTP active/max | Import active/queue | Export active/queue | Response bytes p95/max | Notes |
|---|---|---:|---:|---:|---:|---:|---|---|---|---|---|---|
| Idle/warm | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | |
| Normal five-shop load | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | |
| After 10,000-row import | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | |
| After large XLSX | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | |
| After capped PDF | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | |
| End of six-hour soak | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | pending | |

## JFR allocation profile

Recording file/link: `____________________`  
Recording interval: `____________________`  
Top allocation classes/stacks: `____________________`  
Evidence attached: `yes / no`

## Cost and component separation

| Provider/component | Baseline monthly projection | Evidence |
|---|---:|---|
| Railway backend compute/memory/egress | pending | Railway Usage export |
| Railway frontend compute/memory/egress | pending | Railway Usage export |
| Railway production Redis | pending | Railway Usage export |
| Railway object storage | pending | Railway Usage export |
| Neon PostgreSQL | pending | Neon usage dashboard/export |
| Total | pending | Sum of measured providers |

## Sign-off

The exit gate is satisfied only when every `pending` value is replaced by
measured evidence and heap is explicitly separated from native/non-heap memory.

Prepared by/date: `____________________`  
Reviewed by/date: `____________________`  
Decision: `accept baseline / repeat soak`  
Signature or approval link: `____________________`
