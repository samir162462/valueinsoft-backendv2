# Phase 1 low-memory guardrails

This runbook covers the provider settings that cannot be committed with the application code.
Complete it in staging first, then repeat it for production after the six-hour soak passes.

## Railway backend

1. Keep one backend replica and keep Serverless disabled for the first production canary.
2. Set the service memory limit to **1.25 GB**. This is a safety ceiling; billing follows actual use.
3. Confirm the deployed container reports an effective maximum Java heap close to **640 MB**.
4. Keep `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=5` and minimum idle at zero.
5. Use the following guard defaults unless the soak test records a justified exception:

   ```text
   VLS_LOCAL_CACHE_MAX_ENTRIES_PER_CACHE=256
   VLS_LOGIN_RATE_LIMIT_MAX_KEYS=50000
   VLS_LOGIN_RATE_LIMIT_RETENTION_SECONDS=960
   VLS_HEAVY_OPERATION_ENABLED=true
   VLS_HEAVY_OPERATION_ACTIVE_LIMIT=1
   VLS_HEAVY_OPERATION_QUEUE_LIMIT=2
   VLS_HEAVY_OPERATION_WAIT_SECONDS=3
   VLS_HEAVY_OPERATION_RETRY_AFTER_SECONDS=15
   VLS_HEAVY_OPERATION_PER_COMPANY_LIMIT=1
   ```

6. Configure a compute email alert at **$25/month**. Leave the hard limit unset because reaching it stops workloads.

## Redis service audit

1. Open the backend's resolved variables and verify `REDIS_URL` references `Prod Redis`, never `Local-dev Redis`.
2. Record `VLS_NOTIFICATION_ENABLED` and `VLS_REDIS_CACHE_ENABLED`.
3. Retain `Prod Redis` when notifications are enabled. Retain it for this phase even when both switches are false; removal is a separate canary decision.
4. Search every production service variable for references to `Local-dev Redis`.
5. If no production reference exists, snapshot its volume if recovery is required, then delete the `Local-dev Redis` service and its unused volume.

## Neon

1. Use the pooled Neon hostname for normal application connections and require SSL.
2. Use the direct hostname only for the controlled Flyway deployment connection.
3. Configure the production endpoint for 0.25 CU minimum, up to 1 CU maximum, and scale-to-zero after inactivity.
4. Keep Railway and Neon in the closest practical regions; the current Neon project is in Frankfurt.
5. Do not add or change database objects for this phase. Any later database change must be a new Flyway migration.

## Canary gate

- Run the five-shop soak for six hours with import, XLSX, CSV, and PDF bursts.
- Require zero OOMs/restarts, post-GC live heap at or below 350 MB, p95 RSS at or below 950 MB, and normal maximum RSS below 1.1 GB.
- Confirm overload returns `429`, `Retry-After: 15`, and `HEAVY_OPERATION_BUSY` while normal POS requests remain responsive.
- Observe the canary for 24 hours, then retain it for seven days before changing limits or recalculating Railway and Neon cost.
