# Phase 2 memory reduction progress

Date: 2026-08-23

This file is the implementation ledger for the P1/P2 items in
`docs/BACKEND_RAILWAY_MEMORY_AND_COST_PLAN.md`. It separates code that is
active from primitives that are compiled but not yet connected to a live
endpoint.

Flyway V220 moves supplier lifecycle and expense foundation ownership out of
ordinary requests. It uses a three-second PostgreSQL lock timeout and a
transactional, fail-fast backfill so deployment can be retried during a quiet
window instead of holding busy tenant tables indefinitely.

## Active reductions

### File and object-storage paths

- `StorageService` and `S3StorageService` support a known-length
  `InputStream` upload.
- Product-import originals and finance reconciliation proofs no longer call
  `MultipartFile.getBytes()`.
- Billing receipt magic-byte detection, image-dimension validation, SHA-256
  hashing and S3 upload reopen bounded streams instead of retaining a complete
  receipt byte array.
- The old byte-array storage method remains for compatibility with small
  generated artifacts.

### XLSX and PDF paths

- Inventory-audit XLSX rows use a dedicated fetch-sized JDBC template inside a
  read-only transaction. PostgreSQL can therefore use a cursor instead of
  buffering the complete result.
- Catalog and inventory-audit XLSX files use fixed tested widths; POI
  `autoSizeColumn` scanning is removed.
- Catalog and inventory-audit PDF defaults are 1,000 rows.
- The all-products catalog PDF query requests at most `pdfLimit + 1` rows in
  SQL, so rejection happens before a 50,000-row list can be built.
- Catalog PDF font bytes are loaded once and reused.

### Steady-state footprint

- The unused WebFlux starter was removed. The dependency graph no longer
  contains Spring WebFlux or Reactor Netty.
- AI schema metadata is a TTL Caffeine cache with a 256-entry default ceiling.
- The production root scan excludes the AI package when `vls.ai.enabled=false`.
  The disabled context now retains 13 compatibility/facade beans instead of
  76, creates no provider beans and avoids 63 AI bean instances.
- HR tenant sweep markers and the product-import/loyalty tenant-ready markers
  are bounded.
- Open-items reconciliation drift uses a side-only distribution summary rather
  than permanent company-tagged gauges.
- Notification SSE defaults are 200 connections per instance and two per user.
  Notifications remain disabled by default.
- Product-import repository requests no longer execute tenant DDL or retain a
  tenant-ready cache. Flyway V89-V162 owns existing import tenants and V215
  provisions and verifies new tenants.
- PostgreSQL loyalty requests no longer execute table/index DDL or retain a
  tenant-ready cache. Flyway V193 owns existing tenants and V215 owns new
  tenant provisioning. The legacy idempotent DDL is H2-test-only.
- Supplier requests no longer run six ALTER TABLE statements, a normalized-key
  backfill, duplicate scans or index creation. Flyway V220 backfills existing
  branch tables and wraps the existing V214 provisioning function for new
  branches.
- Expense requests no longer create/alter tables or silently swallow missing
  schema errors. Flyway V220 owns the operational/static columns and recurrence
  history for existing tenants and extends the existing V215 new-company
  provisioning entry point.

### POS history bounding

- Additive V2 period, client and shift order-history endpoints return headers
  only with keyset cursors, a 50-row default, a 200-row hard maximum and a
  31-day maximum live period.
- The client-details UI loads the first 50 order headers per selected branch
  and exposes an explicit manual load-more action. It no longer calls the
  unbounded legacy client-order endpoint.
- The last unused compatibility wrapper is also V2-bounded. The legacy client
  route now has a 200-row SQL cap and returns deprecation, sunset and V2
  successor headers instead of remaining an unbounded fallback.
- The generated Spring runtime endpoint inventory and frontend linkage
  baseline include all three V2 routes; the production frontend build passes.
- Branch shift history now has an additive newest-first keyset page: 50 rows by
  default, 200 maximum, and a one-row lookahead for `hasMore`. The dedicated
  shift-history UI uses this route and retains an explicit manual load-more
  action instead of loading the branch's complete shift lifetime.
- The V2 shift-history route has reviewed endpoint ownership metadata for the
  branch UI, company/branch data scope and `pos.shift.read` authorization. The
  generated backend contract and frontend linkage baseline include the route.
- The finance sales page now reads exact lifetime open/closed counts and net
  sales from one PostgreSQL aggregate attached to the first shift page. It
  renders 50 shift headers initially and loads later keyset pages only on an
  explicit user action.
- POS shift-ID search now uses a branch-scoped `LIMIT 1` query. Order search
  performs at most one receipt-number query plus one numeric order-ID query;
  the browser fallback that downloaded every shift and every embedded order
  was removed.
- Both legacy branch-shift list variants have an absolute 200-row SQL ceiling.
  The rich compatibility route is deprecated, advertises the V2 successor and
  is recorded as reviewed internal compatibility ownership.
- `ShiftSalesPos` and `ShiftSalesTable` now load selected-shift order headers
  through the existing V2 keyset endpoint (50 rows initially, 200 maximum),
  expose manual load-more, and fetch one order's details only on selection.
  Modern active/by-ID shift responses no longer embed any order list.
- Active-shift reconciliation cards retain exact totals through one SQL
  `COUNT`/`SUM` aggregate over the selected shift; closed shifts use their
  persisted close snapshot. The two unused legacy detailed-shift paths use a
  separate 200-order SQL-capped compatibility query.
- Shift close now persists order count, gross, discount, refund and net totals
  from that same one-row aggregate. Nullable legacy money columns are coalesced
  per row, and the unused unbounded detailed-order repository method was
  removed. Closing no longer retains an order/detail graph proportional to the
  lifetime size of the shift.

### Customer behavior analytics

- Overview metrics and all primary-segment summaries now consume the existing
  fetch-sized PostgreSQL cursor through a constant-retention accumulator. The
  previous all-customer row list and per-segment row lists were removed.
- Customer profile lookup now wraps the same metrics SQL with a parameterized
  customer ID and `LIMIT 1`; it no longer materializes every customer before
  selecting one.
- Customer search now performs segment/secondary-flag filtering, escaped
  free-text matching, minimum-order filtering, safe enum-backed sorting, exact
  counting and offset paging in PostgreSQL. Only the requested page is mapped
  in Java, with a hard maximum of 100 rows.
- Characterization locks totals, segment priority/secondary flags, search,
  sort and offset-page behavior. Repository tests lock the one-row/profile and
  bounded search SQL contracts, and an opt-in PostgreSQL equivalence test locks
  actual classification, filtering, count and page-transition semantics.

### Client lookup bounding

- Phone, name and latest-client lookups now issue one company query scoped to
  the full authorized branch-ID set. The controller no longer performs one
  query per branch and then merges every returned list in heap.
- All three lookup paths have a global SQL-side maximum of 50 rows. Name
  lookup normalizes whitespace and ignores inputs shorter than two characters;
  the frontend's latest-client selector now tops out at 50.
- Repository, service and controller tests lock the allowed-branch `IN` query,
  SQL limit parameters, hard clamp, minimum name length and single delegation.

### Platform-admin detail bounds

- Tenant client/product detail requests now validate positive tenant/branch/max
  values and reject a `max` above 1,000 at the controller boundary.
- Platform product detail applies the same newest-first ordering and limit in
  PostgreSQL for each selected branch before the service merge. It no longer
  materializes every branch catalog and truncate only after sorting in heap.
- Platform client detail uses a separate SQL-bounded 1,000-row repository path;
  the user-facing client lookup paths retain their stricter 50-row ceiling.
- Reflection, repository and service tests lock request annotations, SQL order,
  both hard limits and pre-merge branch calls.

### Product-import bulk paths

- Error-report rows use a fetch-sized PostgreSQL cursor in a new read-only
  transaction and are written directly to the HTTP response stream.
- Error-report archival writes to a temporary file and streams that known-size
  file to object storage; the old String and byte-array APIs were removed.
- New import approval drafts store a cursor-computed SHA-256 row fingerprint
  and count instead of serializing up to 10,000 rich staged rows. Existing
  drafts with the legacy frozen-list payload remain compatible.
- Live validation now uses two bounded CSV passes. The first retains only
  compact duplicate, barcode, serialized-identifier and first-group indexes;
  the second validates and persists immutable chunks capped at 500 rows. File
  hash and row count must match across passes.
- Confirmation reads standard rows in 500-row keyset pages, serialized group
  cursors in 250-group pages, and at most one 500-unit serialized group. It
  preserves standard-before-serialized and first-row group ordering.
- Persisted row statuses provide exact retry totals. An `IMPORTING` batch is
  resumable after five minutes, completed rows are not repeated, receipt
  idempotency protects partially completed serialized groups, and the original
  payment settings are frozen in the existing batch settings JSON.

### Conditional AI module cutover

- `AiEnabledModuleConfiguration` scans the complete AI package only when AI is
  enabled. The disabled configuration explicitly imports the small shared
  security, rate-limit, usage-billing, audit and cache facade set needed by
  non-AI modules.
- AI-off uses one lightweight model client and one wildcard controller facade;
  authenticated AI and admin-AI requests retain HTTP 503, code `AI_DISABLED`
  and the existing message instead of changing to 404.
- The full disabled application context writes
  `target/production-readiness/disabled-ai-context.json`. Current evidence is
  13 AI-package beans (down from 76), zero providers and one disabled model
  client: 63 bean instances are avoided. The complementary AI-enabled context
  verifies both providers, the primary router and real controller graph still
  load.

### Readiness evidence for remaining cutovers

- `ProductionMemoryEnvelopeContractTest` locks the 640 MB heap, 128 MB direct
  memory ceiling, absence of percentage/Xms sizing, Hikari 5/0 settings, all
  approved guardrail defaults, and admission-control markers for every named
  bulk import/export endpoint.
- `HighVolumeCollectionEndpointContractTest` inventories raw collection
  responses in order, client, supplier and shift controllers. Any addition or
  removal fails until it is converted to a bounded page DTO or deliberately
  reviewed in the legacy exception set.

## Completed shift close/history cutover

- `ShiftService.closeShiftWithReconciliation` now loads one exact aggregate row
  to persist order count, gross, discount, refund and net totals. It never loads
  order headers or nested details.
- Modern `getActiveShift` and `getShiftById` now return reconciliation data and
  exact/persisted totals without embedded orders. Both identified order-table
  consumers are V2-paged and the cross-shift scan is removed.
- Characterization tests preserve the legacy arithmetic and the
  `SHIFT_NOT_CLOSABLE` / `SHIFT_CLOSE_FAILED` ordering. Repository tests lock
  shift scoping, no detail join, per-row null normalization and net arithmetic.

## Remaining high-impact work

1. Run Flyway V220 against a production-scale PostgreSQL clone during a quiet
   window and retain the migration logs. A lock-timeout failure is safe and
   must be retried; do not raise the timeout without measuring the blocked
   tenant table.
2. Complete the production-container canary, six-hour five-shop soak and
   before/after RSS/metaspace comparison.

## Verification completed

- Main backend compilation passes on Java 21.
- Streaming S3, product-import file storage and billing receipt tests pass.
- Catalog PDF limit-before-render test passes.
- AI schema tenant-key flood and SSE default tests pass.
- Low-cardinality open-items metrics test passes.
- POS V2 service/controller tests and the full frontend production build pass.
- Cursor CSV, streaming object-storage and bounded import-draft snapshot tests
  pass.
- Flyway ownership/runtime-DDL retirement tests pass for product import,
  loyalty, suppliers and expenses. The V220 inventory contract verifies its
  lock timeout, existing-tenant loops and unchanged Flyway-owned onboarding
  entry points. The real PostgreSQL smoke test is defined but was skipped on
  the current machine because Docker is unavailable.
- Bounded CSV validation/persistence and confirmation tests pass across chunk
  boundaries, standard/serialized ordering, row/group failures, exact counts,
  stale recovery, completed-row skipping, frozen retry payment settings and the
  500-unit serialized-group rejection boundary. The production memory contract
  prevents reintroducing full import-row materialization.
- Disabled/enabled AI full application-context tests pass. The AI-off HTTP 503
  contract is preserved and machine-readable evidence records 13 retained AI
  beans, zero providers and 63 avoided bean instances. A production-container
  before/after RSS comparison remains a deployment gate rather than a code gate.
- Production JVM/Hikari/default-value and named heavy-endpoint gate contracts
  pass.
- The high-volume raw-collection architecture baseline passes and prevents new
  unreviewed list endpoints in the four audited legacy controllers.
- Shift-close accounting tests pass for exact aggregate totals, per-row null
  compatibility, invalid-status rejection before aggregation, failed-close
  response ordering and removal of the unbounded detailed-order repository API.
- Customer overview cursor equivalence, segment/filter/sort/paging
  characterization, one-row profile SQL, bounded search SQL and hard 100-row
  service-cap contracts pass. The opt-in PostgreSQL 18 equivalence test also
  passes with exact totals, primary and secondary segment filters, escaped
  search semantics and gap-free page transitions.
- Branch shift keyset SQL, default/hard caps, gap-free page transitions and
  controller authorization tests pass. The endpoint/linkage contracts and full
  frontend production build also pass after the shift-history UI cutover.
- Client lookup branch scoping, global 50-row SQL limits, normalization and
  minimum-length tests pass; the high-volume collection architecture baseline
  still passes with these compatibility routes in its reviewed exception set.
- Platform-admin detail validation and pre-merge SQL limit tests pass for both
  the 1,000-row administrative ceiling and the separate 50-row user lookup cap.
- Supplier sales/return SQL cursor ordering, gap/no-duplicate transitions,
  controller authorization, 200-row legacy ceilings, deprecation headers and
  frontend multi-page export traversal tests pass. Generated endpoint/linkage
  contracts are synchronized at 453/664 UI operations, and the full production
  frontend build passes.
- Supplier receipt repository hard-cap/cursor, exact aggregate, service legacy
  ceiling, controller authorization/deprecation and frontend traversal tests
  pass.
- Client receipt repository hard-cap/cursor ordering, optional branch scope,
  exact aggregates, partial-cursor and 31-day range validation, controller
  authorization/deprecation, frontend traversal, all 325 frontend tests, and
  the production frontend/backend package builds pass. Generated contracts are
  synchronized at 455/666 UI operations with 13 pre-existing unresolved calls.
- Dashboard coordinator and live-service tests pass for the two-thread ceiling,
  eight-task queue, fair two-request admission, queue rejection metrics,
  timeout cancellation/interruption, read-only transaction deadlines,
  successful responses, partial-section responses and `DASHBOARD_BUSY` overload.
  The production package and full Spring application contexts also pass.
- Shift SQL contracts pass for first-page-only aggregate summaries, later-page
  non-recomputation, exact branch-scoped `LIMIT 1` lookup, 50/200 page limits,
  both 200-row compatibility ceilings and receipt/order-ID reference lookup.
  Frontend API tests, all 327 frontend tests, endpoint/linkage contracts and
  the full production frontend/backend package builds pass.
- Modern shift-read tests prove active responses use one exact aggregate and
  closed responses use persisted snapshots without calling the detailed-order
  repository. The legacy rich-order query is SQL-capped at 200. All 328 frontend
  tests and both production builds pass after the selected-shift V2 cutover.
- Maven dependency analysis confirms WebFlux and Reactor Netty are absent.

The latest repository-wide backend run executes 993 tests. It reproduced the
two unrelated `CompanyCreationIntegrationTest` failures and nine unrelated
`RuleBasedNarrativeWriterTest` errors caused by their declared package/method
visibility mismatch. It also found one new OpenAPI assertion on the disabled AI
wildcard facade; explicit HTTP methods were added and the OpenAPI plus both AI
context suites pass on rerun. All import, shift-close, POS and AI memory tests
pass and the production package builds.
