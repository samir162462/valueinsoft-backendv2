# ValueINSoft Reporting & Analytics — Master Plan

Date: 2026-08-08 · Repo: `valueinsoft-backendv2` (backend) + `Valueinsoft` (React web) + `valueinsoft-pos` (React Native) · DB: PostgreSQL, Flyway (latest applied migration: **V192**)

Goal: a reporting layer that reaches **catalog parity with Odoo** and beats every POS/retail SaaS in the category on three axes Odoo is weak at — **correctness you can prove (GL-tied)**, **AI narrative + anomaly detection on every report**, and **forecasting / what-if simulation**.

---

## Part 1 — Discovery: what exists today

### 1.1 Platform shape (constraints the engine must respect)

One PostgreSQL schema per company, `c_<companyId>`, resolved through `util/TenantSqlIdentifiers`. Shared entities (`Company`, `Branch`, `platform_capabilities`, `role_grants`, `finance_*`, `billing_*`, `ai_*`, `*_daily_kpi`) live in `public` and are keyed by `company_id`. Inside each tenant schema there are **two naming worlds**:

- **Legacy, quoted, PascalCase, and branch-sharded**: `"PosOrder_<branchId>"`, `"PosOrderDetail_<branchId>"`, `"PosProduct_<branchId>"`, `"InventoryTransactions_<branchId>"`, `supplier_<branchId>`.
- **Modern, snake_case, company-level with a `branch_id` column**: `inventory_product`, `inventory_branch_stock_balance`, `inventory_stock_ledger`, `inventory_product_unit`, `inventory_stock_movement`, `inventory_document*`, `ar_open_item`, `ap_open_item`, `payroll_*`, `hr_*`, `pos_device*`, `client_tradein_*`, `loyalty_*`, `notification_*`.

**This split is the single biggest obstacle to a reporting layer.** Any cross-branch sales or purchase report today has to enumerate branches and stitch results in Java. That is why the existing reports are so thin. Solving it once, in a semantic layer, is Phase 0 of this plan.

Authorization is capability-based: `authorizationService.assertAuthenticatedCapability(user, companyId, branchId, "<capability_key>")`, with capabilities registered in `public.platform_capabilities` and granted per role in `public.role_grants` at scope `company` / `branch` / `self` / `global_admin`. Roles: `Owner`, `BranchManager`, `Cashier`, `InventoryClerk`, `Accountant`, `SupportAdmin`.

Commercial gating is a separate, second gate: `public.package_plans` (`starter` / `pro` / `enterprise`) × `public.platform_modules` → `public.package_module_policies (enabled, mode, limits jsonb)`. Note that `platform_modules` already holds both coarse modules (`finance`, `inventory`) and feature-grained rows (`finance_sales_reports`, `inventory_transactions`, seeded in V26), so reporting features slot into the existing model without inventing a parallel one — and the `mode` column (`basic`/`standard`/`advanced`) plus `limits` jsonb give per-tier depth and quota control for free.

Most schema changes go through Flyway. The established pattern for tenant-schema changes (V133, V149, V188) is an idempotent `public.ensure_<feature>_for_tenant(target_schema, company_id)` plpgsql function invoked from a `DO` block that loops over `public."Company"`, and reused by `DbCompany` when a new tenant is bootstrapped. Every new object in this plan follows it.

**Exception worth flagging.** `DbCompany` still creates a number of tenant tables from Java string DDL at bootstrap time — `"users"`, `"MainMajor"`, `"PosShiftPeriod"`, `shift_event`, `shift_cash_movement`, `"supplier "`, `"Branch"`, `"DamagedList"`, `"Client"`, `pos_receipt_sequences`, and the whole `loyalty_*` family (which has **no Flyway migration at all**, despite `loyalty/repository/LoyaltyRepository.java` and `TenantSqlIdentifiers` depending on it). A reporting layer that assumes every tenant schema is identical will produce silently wrong results on any tenant provisioned by a different code version. **Bringing this DDL under Flyway is a prerequisite for Phase 0**, not an optional cleanup — see 5.0.

### 1.2 What reporting already exists

| Area | What exists | Where |
|---|---|---|
| Finance | Trial Balance, General Ledger, P&L, Balance Sheet, AI insights hook | `FinanceReportingController` → `/api/finance/reports/*` |
| Finance | Daily Cash Closing (PDF) | `FinanceDailyCashClosingReportController`, capability `finance.reports.daily_cash_closing.view` |
| Finance | Obligations report (AR/AP) | `FinanceObligationsReportController`, documented in `docs/ar-ap-credit-open-items/OBLIGATIONS_REPORT.md` |
| Sales | Sales of month / of year / products by period (+ PDF export) | `DvSalesController` → `/Dv/*` |
| Sales | Company sales window, per-day series | `DVSalesCompanyController` → `/DvCompany/*` |
| Dashboards | Branch summary, company summary | `DashboardSummaryController` → `/api/dashboard/*` |
| Analytics substrate | `branch_daily_kpi`, `company_daily_kpi` (V125), product KPI + inventory snapshot (V126) | `public` |
| AI substrate | `ai_company_insight`, `company_insight_settings`, insight job infra, RAG + pgvector, usage log with USD cost, atomic daily quota | V92–V98, V127–V129, V132, V136, V163–V167 |
| Pricing analytics | `inventory_product_pricing_metrics_daily`, price recommendation runs | V101 (tenant) |
| FX | `global_fx_rate_snapshot`, `company_fx_effective_rate`, `inventory_fx_product_impact` | V102–V104 |
| Frontend | `FinanceReportsPage.js`, `ObligationsReportPage.js`, `financeReportsApi.js`, `financeAiInsights.js` (already has a rule-based fallback + snapshot builder) | `src/domains/finance` |

**Assessment.** The *data* is unusually rich — a real double-entry GL with immutability triggers, an AR/AP subledger with allocations, serialized IMEI inventory with a history ledger, document lifecycle, payroll tied to attendance, FX impact per product. Very few competitors in this segment have that. The *reporting surface over it* is roughly 8 reports. The gap between what the database knows and what the customer can see is where the entire opportunity sits.

### 1.3 Benchmark: what we must match and where Odoo is beatable

Odoo ships a metadata-driven report engine (account.report definitions + pivot/list/graph views) with roughly: Balance Sheet, P&L, Executive Summary, Cash Flow Statement, Tax Report, General Ledger, Trial Balance, Journal Audit, Aged Receivable, Aged Payable, Partner Ledger, Bank Reconciliation, Deferred Revenue/Expense, Depreciation Schedule, Budget, Analytic reports; Sales/Purchase/Inventory/POS/HR analysis pivots; Stock, Forecasted Inventory, Stock Valuation & Moves Analysis, Inventory Aging, Warehouse Performance; POS Orders / Sales Details / Session reports. Exports are PDF and XLSX.

Odoo's weaknesses, and our attack surface:

1. **No narrative.** Odoo gives you a pivot and leaves you to interpret it. We attach a plain-language summary and flagged outliers to every report.
2. **No forecasting worth the name.** No demand forecast, no reorder prediction, no rolling cash projection, no what-if. We ship all four.
3. **No proof of correctness.** Nothing tells you the sales report reconciles to the GL. We add a per-report **GL reconciliation badge**.
4. **Customisation needs Studio and a developer.** Our registry-driven definitions let a report be added by inserting rows, and let a user build a saved view without code.
5. **Weak in this vertical.** Nothing for IMEI-level unit P&L, trade-in/refurb pipeline economics, repair-station profitability, cashier till variance and fraud signals, offline-sync integrity, or FX exposure on imported stock — all of which our schema already supports and which matter enormously for electronics/mobile retail in Egypt and the region.
6. **Delivery is pull-only.** We push: scheduled reports and threshold alerts over the existing notification + WhatsApp infrastructure (V105–V106, V168–V185).

---

## Part 2 — Target architecture

### 2.1 Design principles

1. **A report is data, not code.** New reports are rows in a registry, not new controllers. One execution engine, one response contract, one frontend viewer.
2. **The semantic layer hides the schema.** Report definitions never see `PosOrder_<branchId>`; they see `rpt_sales_order`. Branch sharding and legacy naming die at the view boundary.
3. **Scope is enforced by the engine, not by the definition.** A `BranchManager` cannot widen scope by editing a filter — allowed branch ids are resolved from grants and injected as a non-bypassable predicate.
4. **Financial reports must reconcile.** Anything that reports money carries a reconciliation check against the GL control account, and shows the result.
5. **Closed periods are immutable.** Once a fiscal period closes, its reports are snapshotted; re-running yields the stored numbers, not a fresh scan.
6. **Statistics detect, the LLM explains.** Anomaly detection is deterministic (z-score / MAD / seasonal baseline). The model writes prose about findings it is given. It never invents a number.
7. **Every read is bounded.** Mandatory date range, `statement_timeout`, row caps, keyset pagination, streaming exports.

### 2.2 Layer 0 — Semantic layer (the unlock)

Per tenant schema, a set of `rpt_*` views that present one clean, company-wide, branch-tagged shape per business entity. For branch-sharded tables the view is a generated `UNION ALL` with a literal `branch_id`, which lets PostgreSQL prune non-matching branches when a branch filter is applied.

```sql
-- generated inside public.ensure_reporting_views_for_tenant(target_schema, company_id)
CREATE OR REPLACE VIEW c_42.rpt_sales_order AS
  SELECT 1::int AS branch_id, o.* FROM c_42."PosOrder_1" o
  UNION ALL
  SELECT 2::int AS branch_id, o.* FROM c_42."PosOrder_2" o;
```

The function is regenerated on branch create/delete (hook in `BranchController` → `DbCompany` bootstrap path) and is idempotent, so a nightly repair job can safely re-run it for every tenant.

| Canonical view | Underlying | Notes |
|---|---|---|
| `rpt_sales_order` | `"PosOrder_<b>"` ∀ b | + `branch_id`, normalized `payment_type` (see 2.2.1) |
| `rpt_sales_order_line` | `"PosOrderDetail_<b>"` ∀ b | + `branch_id`, joined cost basis |
| `rpt_purchase_transaction` | `"InventoryTransactions_<b>"` ∀ b | + `branch_id` |
| `rpt_supplier` | `supplier_<b>` ∀ b | + `branch_id`; dedup key on name/phone |
| `rpt_pos_product` | `"PosProduct_<b>"` ∀ b | legacy catalog, mapped to `inventory_product` via `inventory_legacy_product_mapping` |
| `rpt_product` | `inventory_product` + `inventory_branch_product` + brand/tag/uom | denormalized catalog dimension |
| `rpt_stock_balance` | `inventory_branch_stock_balance` | pass-through |
| `rpt_stock_move` | `inventory_stock_ledger` ∪ `inventory_stock_movement` | unified movement fact |
| `rpt_product_unit` | `inventory_product_unit` (+ condition audit, template overrides) | serialized/IMEI dimension |
| `rpt_document` / `rpt_document_line` | `inventory_document*` | receipts, transfers, adjustments, damages, returns |
| `rpt_ar_open_item`, `rpt_ap_open_item` | subledger + allocations + notes | with `days_overdue`, aging bucket |
| `rpt_shift`, `rpt_shift_cash_movement` | `"PosShiftPeriod"`, `shift_cash_movement`, `shift_event` | till lifecycle |
| `rpt_client`, `rpt_client_receipt` | `"Client"`, `"ClientReceipts"` | |
| `rpt_expense` | `"Expenses"`, `"ExpensesStatic"` (+ history) | recurring vs ad-hoc flag |
| `rpt_tradein_receipt` | `client_tradein_*` | |
| `rpt_repair_order` | `"FixArea"`, `fix_area_parts` | |
| `rpt_attendance_day`, `rpt_payroll_line` | `hr_*`, `payroll_*` | |
| `rpt_loyalty_ledger` | `loyalty_*` | |
| `rpt_gl_line` | `public.finance_journal_line` ⋈ `finance_journal_entry` ⋈ `finance_account`, pre-filtered to the company | company-scoped security-barrier view |

**2.2.1 Payment-type normalization.** `PLAN.md` for AR/AP already records that `orderType` is free text and is classified by substring matching (`cash/direct/dirict/مباشر`, `card/visa/master`, `wallet`, `credit/later/debt`). Reporting cannot depend on substring matching scattered across services. Phase 0 introduces `public.rpt_payment_type_map(raw_value_lower, canonical_type)` seeded from the existing classifier, plus a `canonical_payment_type` expression inside `rpt_sales_order`. One place to fix, and it makes tender-mix reporting trustworthy.

**2.2.2 Fact tables for scale.** Views are correct but scan raw tables. For high-volume analytics add incrementally-refreshed fact tables in the tenant schema, keyed to a watermark:

- `rpt_fact_sales_line_daily` — grain: date × branch × product × payment_type × cashier. Measures: qty, gross, discount, net, cost, margin, order_count.
- `rpt_fact_stock_move_daily` — grain: date × branch × product × move_type. Measures: qty_in, qty_out, value_in, value_out.
- `rpt_fact_gl_daily` — grain: date × branch × account. Measures: debit, credit.

Refreshed by a scheduled job (reuse `global_scheduler_lock` from V102 for leader election) every 15 minutes for the current day and nightly for the trailing 7 days to absorb late offline-sync arrivals. `report_definition_source` declares whether a report reads the fact table (fast, ≤ last refresh) or the live view (exact, slower); the response carries `dataFreshness` so the UI can say "as of 14:32".

### 2.3 Layer 1 — Report registry (metadata)

New tables in `public` (migrations **V193–V196**, see Part 5):

| Table | Purpose |
|---|---|
| `report_definition` | `report_key` PK, `module_id` → `platform_modules` (owning module), `plan_module_id` → `platform_modules` (the feature row checked against `package_module_policies`), name/description i18n keys, `category`, `engine_type` (`tabular` \| `pivot` \| `document` \| `series`), `capability_key` → `platform_capabilities`, `min_plan_mode` (`basic`/`standard`/`advanced`), `default_scope` (`company`/`branch`), `supports_pivot/chart/export/schedule/narrative/forecast`, `data_source_mode` (`live` \| `fact` \| `snapshot`), `reconciliation_rule_key`, `status`, `definition_version` |
| `report_definition_field` | field_key, `role` (`dimension` \| `measure` \| `attribute`), data_type, `sql_expression`, `aggregation` (`sum/avg/count/count_distinct/min/max/ratio`), format, `is_default_group`, `is_default_measure`, `drill_target_report_key`, sort_order, label key |
| `report_definition_filter` | filter_key, data_type, widget (`date_range`/`select`/`multiselect`/`search`/`number_range`/`toggle`), `required`, `default_value`, `options_source` (SQL or enum), `sql_predicate` template, `is_scope_filter` |
| `report_definition_source` | base SQL/CTE template with `{{schema}}`, `{{fact}}`, `{{scope_predicate}}` placeholders; one row per `data_source_mode` |
| `report_saved_view` | user- or company-level saved config: filters, group-bys, pivot layout, chart type, column set, sort; `is_shared`, `is_default` |
| `report_execution_log` | audit + perf: user, company, branch scope, report, filter hash, row count, duration_ms, cache_hit, bytes, error_code |
| `report_snapshot` | frozen results for closed periods and for scheduled sends; `filter_hash`, `payload jsonb`/blob ref, `period_id`, `generated_at`, `is_period_locked` |
| `report_schedule` | cron, timezone, recipients (users/roles), channels (`in_app`/`email`/`whatsapp`/`push`), format, filter payload, `next_run_at`, `last_status` |
| `report_alert_rule` | bound to report + measure: `condition` (`gt`/`lt`/`pct_change`/`anomaly`), threshold, window, severity, channels, cooldown |
| `report_anomaly` | detected outliers: report, dimension key, metric, expected, actual, z_score/deviation, method, detected_at, `acknowledged_by` |
| `report_narrative` | cached AI narrative per (report, filter_hash, period), model, tokens, cost_usd, `generation_status`, `rule_based_fallback` |
| `report_forecast_run` / `report_forecast_point` | forecast metadata (model, horizon, backtest MAPE) and the points (dimension key, period, p50/p10/p90) |
| `report_reconciliation_result` | per (report, period, company/branch): reported total, GL total, difference, status `matched`/`variance`/`not_applicable` |

Definitions are seeded by Flyway per module, so a report ships as a migration and is versioned like any other schema change. `definition_version` bumps invalidate the cache.

### 2.4 Layer 2 — Execution pipeline

`Service/reporting/ReportEngineService.execute(reportKey, ReportRunRequest, Principal)`:

1. **Resolve** definition + fields + filters from a Caffeine cache keyed by `report_key:definition_version`.
2. **Authorize** — `assertAuthenticatedCapability(user, companyId, branchId, definition.capability_key)`, then a commercial check: look up the company's `package_id` and assert `package_module_policies(package_id, definition.plan_module_id).enabled = true` and its `mode` ≥ `min_plan_mode`. Two independent gates: capability answers "may this role see it", the package policy answers "did they pay for it". Row caps and schedule counts come from that policy's `limits` jsonb.
3. **Resolve scope** — allowed branch ids from the user's grants. If the grant is branch-scoped, the engine injects `branch_id IN (:allowedBranches)` regardless of what the client sent. Company-scoped users may filter branches but cannot exceed their company.
4. **Compile SQL** — identifiers (`{{schema}}`, column expressions, group-bys) come *only* from the registry and are validated against `TenantSqlIdentifiers.requireIdentifier`. All user values bind as JDBC parameters. There is no path from request body to SQL text.
5. **Guardrails** — mandatory bounded date range (reject unbounded), `SET LOCAL statement_timeout`, `maxRows` cap per plan tier, keyset pagination, read-only transaction.
6. **Execute & shape** — flat rows, pivot matrix, or time series depending on `view_mode`.
7. **Enrich** — totals/subtotals, comparison window (prior period / prior year / custom), variance and variance %, and the GL reconciliation badge if `reconciliation_rule_key` is set.
8. **Cache** — key `(companyId, reportKey, definitionVersion, filterHash, scopeHash)`; TTL by volatility (intraday 60s, daily 15m, closed period ∞).
9. **Async enrich** — publish a job for narrative + anomaly detection; the response returns `insight.status = "pending"` and the UI polls or receives it over the existing SSE/notification channel.
10. **Log** to `report_execution_log`.

**Uniform response contract** (every report, every mode):

```jsonc
{
  "reportKey": "sales.margin_by_product",
  "meta": { "columns": [...], "measures": [...], "currency": "EGP",
            "generatedAt": "2026-08-08T14:32:11Z", "dataFreshness": "2026-08-08T14:30:00Z",
            "sourceMode": "fact", "cacheHit": false, "rowCount": 128, "truncated": false },
  "scope": { "companyId": 42, "effectiveBranchIds": [1,2], "scopeNarrowedByRole": true },
  "filters": { "applied": { "dateFrom": "2026-07-01", "dateTo": "2026-07-31" } },
  "rows": [...],
  "pivot": { "rowHeaders": [...], "colHeaders": [...], "cells": [...] },
  "totals": { "netSales": 1284300.00, "margin": 231774.00, "marginPct": 18.04 },
  "comparison": { "basis": "prior_year", "totals": {...}, "variance": {...} },
  "reconciliation": { "status": "matched", "reportTotal": 1284300.00, "glTotal": 1284300.00, "difference": 0.00 },
  "insight": { "status": "ready", "narrative": "...", "anomalies": [...], "method": "mad+llm" },
  "forecast": { "status": "ready", "horizonDays": 30, "points": [...], "backtestMape": 0.11 }
}
```

### 2.5 API surface

```
GET    /api/reports/catalog                      # reports visible to me (capability ∩ plan)
GET    /api/reports/{reportKey}/schema           # fields, filters, defaults, saved views
POST   /api/reports/{reportKey}/run              # execute
POST   /api/reports/{reportKey}/export           # xlsx | csv | pdf, streaming
GET    /api/reports/{reportKey}/drill            # row -> source documents
POST   /api/reports/{reportKey}/narrative        # force regeneration
GET    /api/reports/{reportKey}/forecast
POST   /api/reports/{reportKey}/simulate         # what-if
CRUD   /api/reports/views                        # saved views
CRUD   /api/reports/schedules
CRUD   /api/reports/alerts
GET    /api/reports/anomalies                    # cross-report feed
POST   /api/reports/ask                          # NL -> report (optional, Phase 7)
```

Capability keys follow the existing convention, `<module>.reports.<resource>.<action>`, e.g. `sales.reports.margin_by_product.view`, `inventory.reports.valuation.view`, `finance.reports.cash_flow.view`, and an engine-level `reports.builder.manage` for saved-view sharing and schedule creation.

### 2.6 Frontend

A single new domain, `src/domains/reporting/`, matching the existing `src/domains/<domain>/{pages,api,components,lib}` convention and using `react-query`, `react-bootstrap`, `react-intl`, and the existing `useVirtualRows` for large tables.

```
pages/     ReportCatalogPage.js · ReportViewerPage.js · ReportSchedulesPage.js · AnomalyFeedPage.js
components/ReportFilterBar · ReportPivotGrid · ReportChartPanel · ReportInsightPanel
           ReportForecastPanel · ReportReconciliationBadge · SavedViewMenu
           ScheduleModal · AlertRuleModal · DrillThroughDrawer · ExportMenu
api/       reportsApi.js
lib/       reportUrlState.js · reportFormatters.js · pivotModel.js
```

One viewer serves every report; the schema endpoint drives the filter bar and column chooser. Full EN/AR i18n with RTL, matching the rest of the app. Existing `FinanceReportsPage` and `ObligationsReportPage` stay as-is initially and are migrated onto the engine in Phase 6 once parity is proven.

Mobile (`valueinsoft-pos`): a curated set of ~15 mobile-first reports rendered as cards with sparklines, plus the anomaly feed and one-tap WhatsApp share of a PDF snapshot.

---

## Part 3 — The intelligence layer

This is the part competitors do not have. It is built in three independent tiers so that each ships value on its own and none of them can produce a wrong number.

### 3.1 Anomaly detection — statistical, deterministic, no LLM

Detection never involves a model. Every measure in a report that is marked `anomaly_enabled` gets a baseline and a deviation score:

| Method | When used | Definition |
|---|---|---|
| **Seasonal naive + MAD** | daily/weekly business series (sales, footfall, tender mix) | baseline = median of the same weekday over the trailing 8 weeks; flag when `|actual − baseline| > 3 × MAD`. Robust to outliers, unlike z-score. |
| **Rolling z-score** | smooth continuous series (margin %, average basket) | 28-day rolling mean/σ; flag `|z| > 3`. |
| **Ratio guardrail** | bounded ratios (discount %, return %, void %, shrinkage %) | flag when outside a configured band or > 2× the company's trailing median. |
| **Rule** | integrity conditions | negative stock, margin below cost, order without a shift, unposted document older than N days, GL reconciliation variance ≠ 0. |
| **Peer comparison** | multi-branch tenants | branch vs. company median for the same metric and day type; flag > 2 σ. |

The substrate already exists: `branch_daily_kpi` and `company_daily_kpi` (V125) give a clean daily series per branch and company, and `inventory_product_pricing_metrics_daily` (V101) gives per-product daily metrics. A nightly job writes findings to `report_anomaly`; a lighter intraday pass runs on cash and till metrics only.

Anomalies surface in three places: an `insight.anomalies[]` array on the report response, a cross-report **Anomaly Feed** page, and — where an `report_alert_rule` matches — a push/WhatsApp/in-app notification through the existing notification control plane (V179–V185).

Vertical-specific detectors worth building because the schema supports them and nobody else has them:

- **Till variance clustering** — repeated small negative cash variances on the same cashier across shifts (`shift_cash_movement`, `PosShiftPeriod`).
- **Discount abuse** — cashier discount rate vs. peer median, weighted by transaction count.
- **Void/return pattern** — returns concentrated near shift close, or on the same IMEI.
- **Serial churn** — an IMEI sold, returned, and resold repeatedly (`inventory_product_unit` + history ledger, V153).
- **Phantom stock** — `inventory_branch_stock_balance` positive while no unit rows exist for a serialized product.
- **Offline-sync integrity** — orders imported from `pos_offline_order_import` that never produced a finance posting request.

### 3.2 Narrative — the LLM explains, it never computes

After execution, the engine builds a compact **report snapshot**: totals, top-N and bottom-N rows, period-over-period variance, and the anomaly list. Nothing else goes to the model — no raw rows, no PII, no full result sets. The frontend already has this shape in `src/domains/finance/lib/financeAiInsights.js` (`buildFinanceReportSnapshot`); Phase 3 generalizes it into a backend `ReportSnapshotBuilder` per report category.

A category-specific prompt template turns that snapshot into 3–5 sentences plus 2–3 recommended actions, in the user's locale (EN/AR). Results cache in `report_narrative` keyed by `(report_key, filter_hash, definition_version)`, so re-opening a report is free. Cost, tokens, and cached-token counts already have a home in `ai_usage_log` (V93, V136), and the atomic per-user daily quota from V163 applies unchanged.

Two safety properties: (a) the model receives pre-computed figures and is instructed to restate them, never to derive new ones; (b) `buildFinanceRuleBasedInsights` is generalized into a **rule-based fallback** that produces a usable, if plainer, narrative when the model is unavailable, over quota, or the tenant has AI disabled. Narrative is therefore never a hard dependency.

### 3.3 Forecasting and what-if

All forecasting is classical and computed in Java over SQL aggregates — explainable, cheap, testable, no external inference in the request path. Every forecast is backtested on a hold-out window and ships its own error, so the UI can show a confidence band rather than a false-precision number.

| Forecast | Method | Inputs | Output |
|---|---|---|---|
| **Demand per product/branch** | Holt-Winters (additive, weekly seasonality); seasonal-naive fallback for sparse items | `rpt_fact_sales_line_daily` | p10/p50/p90 daily units, 30/60/90-day horizon, MAPE |
| **Revenue & margin** | aggregate of demand × forecast price, adjusted by `company_fx_effective_rate` for imported lines | demand forecast + pricing metrics | monthly revenue/margin band |
| **Reorder point & suggested PO** | `ROP = μ_daily × L + z·σ·√L`; lead time from supplier receipt history | demand forecast, `rpt_document` receipts, supplier terms (V142) | per product: days of cover, stockout risk %, suggested qty, suggested supplier |
| **13-week rolling cash flow** | deterministic roll-forward | `ar_open_item` by due date, `ap_open_item` by due date, `"ExpensesStatic"` recurring, `payroll_run` schedule, `finance_account_balance` opening cash | weekly inflow/outflow/closing cash, with a shortfall week flagged |
| **Aging roll-forward** | transition matrix on historical bucket movement | `ar_open_item` history | expected collections and expected write-off by bucket |
| **Dead-stock risk** | days-since-last-sale + forecast demand ≈ 0 | fact sales + stock balance | value at risk, suggested markdown |

**What-if simulation** — `POST /api/reports/{key}/simulate` takes a scenario and recomputes the report's measures without writing anything:

- price / discount change on a product, category, or brand → margin and demand-elasticity impact (elasticity estimated from `inventory_product_price_history` + `inventory_product_pricing_metrics_daily`)
- FX rate shift → landed cost, margin, and required price change to hold margin (`inventory_fx_product_impact`, `company_fx_effective_rate`) — highly relevant given EGP volatility
- payment-terms change → AR aging and cash-flow effect
- headcount / salary change → payroll cost and break-even volume
- branch open/close → contribution-margin effect

Scenarios are saveable and comparable side by side. This is the single feature most likely to be quoted back in a sales demo.

### 3.4 GL reconciliation — the trust differentiator

`reconciliation_rule_key` on a report definition points to a rule that computes the same figure from the GL and compares. Examples: `sales.net_revenue` vs. movement on the revenue accounts for the period; `inventory.valuation` vs. the inventory asset account; `ar.open_items_total` vs. control account `1100`; `ap.open_items_total` vs. `2100`; `payroll.total_cost` vs. the salaries expense accounts.

Results land in `report_reconciliation_result` and render as a badge on the report: **Reconciled to GL** / **Variance EGP X** with a drill-through to the difference. Nightly, unmatched results raise an anomaly. The AR/AP plan already specifies exactly this check for the subledger — this generalizes it to every money report.

Two consequences worth stating plainly: it converts "do I trust this dashboard?" from a feeling into a fact, and it turns silent data bugs into visible, fixable variances before a customer finds them.

---

## Part 4 — The report catalog

**Legend.** *Build* = build phase (see Part 5). *Plan* = minimum commercial tier (S = starter, P = pro, E = enterprise). ✦ marks a report Odoo does not have or has only weakly — these are the competitive wedge. Every report inherits the standard filter set (date range, branch, currency, comparison basis) plus its own filters, and every report supports list/pivot/chart, XLSX/CSV/PDF export, scheduling, and narrative unless noted.

### 4.1 Sales & POS — 19 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `sales.summary` | Sales Summary | date, branch | orders, gross, discount, returns, net, tax, margin, AOV | `rpt_fact_sales_line_daily` | 1 | S |
| `sales.by_product` | Sales by Product | product, brand, category | qty, net, cost, margin, margin % | fact | 1 | S |
| `sales.by_category` | Sales by Category | category, subcategory | qty, net, margin, mix % | fact | 1 | S |
| `sales.by_branch` | Sales by Branch | branch, date | net, margin, orders, contribution % | fact | 1 | S |
| `sales.by_cashier` | Sales by Cashier / Salesperson | user, branch | orders, net, AOV, items/order, discount %, margin | fact | 1 | S |
| `sales.by_payment_type` | Tender Mix | canonical_payment_type, branch | count, amount, share % | `rpt_sales_order` | 1 | S |
| `sales.by_hour` | Sales by Hour & Weekday ✦ | hour, weekday, branch | orders, net, basket | fact | 2 | P |
| `sales.order_register` | Order Register (detail) | — (document list) | order, client, cashier, tender, total, status, posting status | `rpt_sales_order` | 1 | S |
| `sales.line_detail` | Sales Line Detail | — | order, product, IMEI, qty, price, discount, cost, margin | `rpt_sales_order_line` | 1 | P |
| `sales.margin_by_product` | Margin Analysis ✦ | product, brand, branch | revenue, COGS, margin, margin %, vs. target | fact | 1 | P |
| `sales.returns` | Returns & Bounced-Back | product, reason, cashier, branch | qty, value, return rate %, days-to-return | `rpt_sales_order` + `"DamagedList"` | 2 | P |
| `sales.discounts` | Discount Analysis ✦ | cashier, product, offer, branch | discount amount, discount %, margin erosion | fact + `pos_offers` | 2 | P |
| `sales.offers` | Offer / Promotion Performance | offer, product | redemptions, uplift vs. baseline, incremental margin | `pos_offers` + fact | 3 | P |
| `sales.basket_affinity` | Basket Affinity / Cross-Sell ✦ | product pair | co-occurrence, lift, attach rate | `rpt_sales_order_line` | 3 | E |
| `sales.velocity_abc` | Product Velocity & ABC-XYZ ✦ | product | revenue rank, ABC class, demand variability, XYZ class | fact | 2 | P |
| `sales.price_realization` | Price Realization ✦ | product, branch | list price, avg realized, leakage, leakage % | fact + `inventory_product_price_history` | 3 | E |
| `sales.no_sale_products` | Non-Moving Products | product, branch | days since last sale, on-hand, tied-up value | fact + `rpt_stock_balance` | 2 | P |
| `sales.forecast` | Sales Forecast ✦ | product / category / branch | p10/p50/p90 units & revenue, MAPE | forecast engine | 4 | E |
| `sales.target_vs_actual` | Target vs Actual ✦ | branch, salesperson, month | target, actual, attainment %, run-rate to close | fact + targets table | 3 | P |

### 4.2 Inventory & Stock — 21 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `inventory.stock_on_hand` | Stock on Hand | product, branch, location | on hand, reserved, free to use, value | `rpt_stock_balance` | 1 | S |
| `inventory.valuation` | Stock Valuation ✦ (GL-tied) | product, category, branch | qty, unit cost, total value, vs. GL asset account | `rpt_stock_balance` + `rpt_gl_line` | 1 | P |
| `inventory.valuation_movement` | Valuation Movement (opening → closing) | category, branch, period | opening, receipts, issues, adjustments, closing | `rpt_stock_move` | 2 | P |
| `inventory.stock_ledger` | Stock Movement Ledger | product, date, move type | qty in/out, running balance, value, document ref | `rpt_stock_move` | 1 | S |
| `inventory.aging` | Inventory Aging | product, age bucket | qty and value in 0–30 / 31–60 / 61–90 / 90+ | `rpt_stock_move` FIFO layers | 2 | P |
| `inventory.dead_stock` | Dead & Slow-Moving Stock ✦ | product, branch | days idle, on-hand value, forecast demand, markdown suggestion | fact + forecast | 2 | P |
| `inventory.reorder` | Reorder / Replenishment ✦ | product, branch, supplier | on hand, ROP, days of cover, stockout risk %, suggested qty | forecast engine | 4 | P |
| `inventory.stockout_risk` | Stockout Risk & Lost Sales ✦ | product, branch | out-of-stock days, estimated lost units and revenue | fact + balance history | 4 | E |
| `inventory.forecast` | Demand Forecast ✦ | product, branch | p10/p50/p90 units, MAPE, seasonality index | forecast engine | 4 | E |
| `inventory.adjustments` | Stock Adjustments | reason, user, branch | qty +/−, value impact, count | `rpt_document` (`ADJUSTMENT`) | 1 | S |
| `inventory.shrinkage` | Shrinkage & Loss ✦ | reason, branch, product | qty lost, value lost, shrinkage % of sales | adjustments + `"DamagedList"` | 2 | P |
| `inventory.damages` | Damaged Items | reason, product, branch, status | qty, cost value, recovery, lifecycle state | `"DamagedList"` + V150 lifecycle | 1 | S |
| `inventory.transfers` | Branch Transfers | from branch, to branch, product | qty, value, in transit, avg transit days | `rpt_document` (`TRANSFER`) | 2 | P |
| `inventory.receipts` | Goods Receipts | supplier, product, branch | qty received, value, price variance vs. last cost | `rpt_document` (`RECEIPT`) | 1 | S |
| `inventory.supplier_returns` | Supplier Returns | supplier, reason, product | qty, credit value, resolution status | `rpt_document` (`SUPPLIER_RETURN`) | 2 | P |
| `inventory.count_variance` | Stock Count Variance ✦ | product, branch, counter | counted, system, variance qty, variance value, accuracy % | `InventoryAuditController` data | 2 | P |
| `inventory.document_register` | Document Register | doc type, status, branch | count, value, age, approvals pending | `rpt_document` | 1 | S |
| `inventory.turnover` | Inventory Turnover & DIO ✦ | category, brand, branch | COGS, avg inventory, turns, days inventory outstanding | fact + balance | 2 | P |
| `inventory.gmroi` | GMROI & Contribution ✦ | product, category, brand | gross margin, avg inventory cost, GMROI, sell-through % | fact + balance | 3 | E |
| `inventory.assortment_gap` | Assortment Gap by Branch ✦ | product, branch | sold elsewhere but not stocked here, est. lost revenue | `inventory_branch_product` + fact | 3 | E |
| `inventory.catalog_quality` | Catalog Data Quality ✦ | product | missing cost/barcode/category/image, duplicate barcodes, draft backlog | catalog tables + `inventory_product_draft` | 2 | S |

### 4.3 Serialized / IMEI — 7 reports (no competitor in this segment has this depth)

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `serial.unit_register` | Unit Register (IMEI/Serial) | unit, product, branch, status | acquisition cost, current status, age in stock, location | `rpt_product_unit` | 1 | P |
| `serial.unit_pnl` | Unit-Level P&L ✦ | unit | acquisition cost, refurb cost, sale price, margin, days held | unit + history ledger (V152, V153) | 2 | P |
| `serial.traceability` | Full Unit Traceability ✦ | unit | complete chain: receipt → transfer → repair → sale → return, with actor and timestamp | unit history ledger | 2 | P |
| `serial.aging` | Serialized Aging & Depreciation ✦ | product, condition, branch | units by age bucket, carrying value, suggested markdown | unit + condition audit | 3 | P |
| `serial.condition_mix` | Condition Grade Mix ✦ | product, condition grade | units, avg cost, avg realized price, margin by grade | `inventory_unit_condition_audit` | 3 | E |
| `serial.warranty` | Warranty & Return Window ✦ | product, unit | units in warranty, expiring in 30d, claim rate | unit + sale date | 3 | E |
| `serial.integrity` | Serial Integrity Exceptions ✦ | product, branch | balance-vs-unit mismatch, duplicate IMEI, Luhn failures, orphan units | unit + balance + V137 constraints | 2 | P |

### 4.4 Purchasing & Suppliers — 10 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `purchase.summary` | Purchase Summary | supplier, branch, date | orders, qty, value, paid, outstanding | `rpt_purchase_transaction` | 1 | S |
| `purchase.by_product` | Purchases by Product | product, supplier | qty, value, avg unit cost, cost trend | `rpt_purchase_transaction` | 1 | S |
| `purchase.price_variance` | Purchase Price Variance ✦ | product, supplier | last cost, current cost, variance, variance % | receipts history | 2 | P |
| `purchase.supplier_scorecard` | Supplier Scorecard ✦ | supplier | spend, on-time %, lead time avg/σ, defect/return rate, price competitiveness, composite score | receipts + returns + terms | 3 | P |
| `purchase.lead_time` | Supplier Lead Time ✦ | supplier, product | order→receipt days avg/p90, variability | receipts | 3 | P |
| `purchase.spend_analysis` | Spend Analysis (Pareto) | supplier, category | spend, share %, cumulative %, concentration risk | `rpt_purchase_transaction` | 2 | P |
| `purchase.supplier_statement` | Supplier Statement | supplier | opening, debits, credits, running balance, posting status | existing `SupplierService` → engine | 1 | S |
| `purchase.supplier_aging` | Supplier Aging | supplier, bucket | outstanding by 0–30/31–60/61–90/90+ | `rpt_ap_open_item` | 1 | S |
| `purchase.receivables_from_supplier` | Supplier Receivables | supplier | amounts owed *to us* (returns, rebates), allocation status | `ar_supplier_receipt*` (V148) | 2 | P |
| `purchase.landed_cost_fx` | Landed Cost & FX Impact ✦ | product, supplier, period | base cost, FX rate applied, EGP landed cost, margin at risk | `inventory_fx_product_impact`, `company_fx_effective_rate` | 3 | E |

### 4.5 Finance & Accounting — 23 reports (Odoo parity block)

| Key | Report | Notes | Source | Build | Plan |
|---|---|---|---|---|---|
| `finance.trial_balance` | Trial Balance — exists; migrate to engine, add branch pivot & comparison | `finance_account_balance` | 1 | S |
| `finance.general_ledger` | General Ledger — exists; add drill-through and keyset paging | `rpt_gl_line` | 1 | S |
| `finance.profit_loss` | Profit & Loss — exists; add branch columns, budget column, prior-year | `rpt_gl_line` | 1 | S |
| `finance.balance_sheet` | Balance Sheet — exists; add comparative and note drill | `finance_account_balance` | 1 | S |
| `finance.cash_flow` | **Cash Flow Statement** (indirect) — missing today | GL + balances | 2 | P |
| `finance.executive_summary` | **Executive Summary** ✦ — one page: revenue, margin, cash, AR/AP, runway, top movers, anomalies | cross-module | 2 | P |
| `finance.journal_register` | Journal Register / Audit Trail | `finance_journal_entry/line` | 1 | S |
| `finance.account_ledger` | Account Ledger (single account detail) | `rpt_gl_line` | 1 | S |
| `finance.partner_ledger` | Partner Ledger (client + supplier movement) | GL + subledger | 2 | P |
| `finance.aged_receivable` | Aged Receivable | `rpt_ar_open_item` | 1 | S |
| `finance.aged_payable` | Aged Payable | `rpt_ap_open_item` | 1 | S |
| `finance.tax_report` | Tax / VAT Report | `finance_tax_line` | 2 | P |
| `finance.daily_cash_closing` | Daily Cash Closing — exists (PDF); wrap in engine, add variance history | existing service | 1 | S |
| `finance.expenses` | Expense Analysis | category, branch, recurring vs ad-hoc | `rpt_expense` | 1 | S |
| `finance.expense_budget` | Budget vs Actual ✦ | budget table + GL | 3 | P |
| `finance.reconciliation_status` | Reconciliation Status | `finance_reconciliation_run` + items | 2 | P |
| `finance.period_close` | Period Close Readiness ✦ — checklist: unposted docs, unreconciled items, imbalanced entries, missing mappings | cross-module | 2 | P |
| `finance.posting_exceptions` | Posting Exceptions ✦ — failed/pending posting requests, orphaned outbox rows | `finance_posting_request`, `inventory_document_finance_outbox` | 2 | P |
| `finance.account_mapping_audit` | Account Mapping Audit ✦ — sources with missing or ambiguous account mappings | `finance_*_mapping` | 2 | P |
| `finance.cash_flow_forecast` | **13-Week Cash Flow Forecast** ✦ | AR/AP due dates + recurring expenses + payroll | 4 | E |
| `finance.profitability_by_branch` | Branch P&L / Contribution ✦ | GL with branch dimension | 2 | P |
| `finance.fx_exposure` | FX Exposure & Revaluation ✦ | `global_fx_rate_snapshot`, `company_fx_effective_rate` | 3 | E |
| `finance.gl_reconciliation` | GL Reconciliation Dashboard ✦ — every money report vs. its control account | `report_reconciliation_result` | 3 | P |

### 4.6 Receivables, Credit & Clients — 14 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `ar.open_items` | AR Open Items | client, branch, bucket | outstanding, days overdue, allocation status | `rpt_ar_open_item` | 1 | S |
| `ar.client_statement` | Client Statement | client | opening, invoices, receipts, credit notes, closing | subledger | 1 | S |
| `ar.aging_by_client` | Client Aging | client, bucket | balance by bucket, oldest item age | `rpt_ar_open_item` | 1 | S |
| `ar.credit_exposure` | Credit Exposure vs Limit ✦ | client | limit, exposure, utilization %, over-limit flag, blocked orders | subledger + credit control (V146) | 2 | P |
| `ar.collection_effectiveness` | Collection Effectiveness (CEI/DSO) ✦ | branch, month | DSO, CEI %, avg days to collect, promise-to-pay kept % | subledger history | 3 | P |
| `ar.collection_priority` | Collection Priority List ✦ | client | risk score, amount, days overdue, last contact, suggested action | subledger + AI scoring | 4 | E |
| `ar.bad_debt_risk` | Bad Debt Risk Forecast ✦ | client, bucket | expected write-off, aging transition probability | aging roll-forward | 4 | E |
| `ar.credit_notes` | Credit Notes Issued | client, reason | count, value, % of revenue | `ar_credit_note` | 2 | P |
| `client.register` | Client Register | — | client list with balance, lifetime value, last purchase | `rpt_client` | 1 | S |
| `client.rfm` | Client RFM Segmentation ✦ | segment | recency, frequency, monetary, segment size and value | fact + client | 3 | P |
| `client.cohort_retention` | Cohort Retention ✦ | acquisition month | repeat rate by month, revenue retention curve | fact | 3 | E |
| `client.churn_risk` | Churn Risk ✦ | client | days since last purchase vs. personal cadence, risk score, value at risk | fact + behavior config (V100) | 4 | E |
| `client.top_clients` | Top Clients & Concentration | client | revenue, margin, share %, cumulative % | fact | 1 | S |
| `client.loyalty` | Loyalty Program Performance | tier, reward | points issued/redeemed, liability, redemption rate, incremental spend | `loyalty_*` | 3 | P |

### 4.7 Cash, Shifts & Till Control — 8 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `cash.shift_register` | Shift Register | shift, cashier, branch | opening float, sales by tender, payouts, expected, counted, variance | `rpt_shift` | 1 | S |
| `cash.shift_detail` | Shift Detail / Session Report | shift | full movement list, events, orders, voids | `shift_event`, `shift_cash_movement` | 1 | S |
| `cash.variance_trend` | Till Variance Trend ✦ | cashier, branch, date | variance amount, absolute variance, frequency, cumulative | shift history | 2 | P |
| `cash.cashier_risk` | Cashier Risk Score ✦ | cashier | composite of variance pattern, discount rate, void rate, return rate, no-sale count | multi-source | 3 | E |
| `cash.movements` | Cash In / Out Movements | type, reason, user | count, amount, approval status | `shift_cash_movement` | 1 | S |
| `cash.position` | Cash Position by Branch | branch, date | opening, in, out, closing, bank vs. till split | shift + GL cash accounts | 2 | P |
| `cash.banking` | Banking / Deposit Reconciliation ✦ | date, branch | cash collected, deposited, undeposited, ageing of undeposited | movements + GL | 3 | P |
| `cash.unclosed_shifts` | Unclosed / Overdue Shifts ✦ | branch, cashier | shifts open > N hours, orders at risk, unposted value | `rpt_shift` | 1 | S |

### 4.8 Repair Station — 6 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `repair.order_register` | Repair Order Register | status, technician, branch | count, value, age, SLA state | `rpt_repair_order` | 2 | P |
| `repair.profitability` | Repair Profitability ✦ | service type, technician | revenue, parts cost, labour, margin, margin % | repair + `fix_area_parts` | 2 | P |
| `repair.technician_performance` | Technician Performance ✦ | technician | jobs closed, avg turnaround, rework rate, revenue per technician | repair orders | 3 | P |
| `repair.parts_consumption` | Parts Consumption | part, service type | qty used, cost, attach rate, stock impact | `fix_area_parts` + stock | 2 | P |
| `repair.turnaround` | Turnaround Time & SLA ✦ | branch, service type | intake→ready avg/p90, SLA breach %, WIP ageing | repair orders | 3 | P |
| `repair.warranty_vs_paid` | Warranty vs Paid Repairs ✦ | product, service type | count and cost split, warranty cost as % of product revenue | repair + serial | 3 | E |

### 4.9 Trade-In & Refurbishment — 5 reports ✦ (entire block is a category-first)

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `tradein.register` | Trade-In Register | client, product, grade, branch | units, acquisition value, paid, outstanding | `rpt_tradein_receipt` | 2 | P |
| `tradein.margin` | Trade-In Resale Margin ✦ | product, grade | acquisition cost, refurb cost, resale price, margin, days to resell | tradein + serial P&L | 3 | P |
| `tradein.pipeline` | Refurb Pipeline & WIP ✦ | stage, branch | units by stage, WIP value, ageing, throughput | condition audit + repair | 3 | E |
| `tradein.grading_accuracy` | Grading Accuracy ✦ | grader, product | initial grade vs. final grade, downgrade rate, cost of misgrading | `inventory_unit_condition_audit` | 4 | E |
| `tradein.payment_obligations` | Trade-In Payment Obligations | client | owed, paid, outstanding, ageing | `client_tradein_payment*` | 2 | P |

### 4.10 HR, Attendance & Payroll — 12 reports

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `hr.attendance_summary` | Attendance Summary | employee, branch, month | days present, absent, late, early leave, hours worked | `rpt_attendance_day` | 2 | P |
| `hr.attendance_detail` | Attendance Detail | employee, date | sessions, in/out times, breaks, anomalies | `hr_attendance_log` (V159 multi-session) | 2 | P |
| `hr.lateness_trend` | Lateness & Absence Trend ✦ | employee, branch | late count, avg minutes late, trend, peer comparison | attendance | 3 | P |
| `hr.overtime` | Overtime Analysis | employee, branch | OT hours, OT cost, % of base, approval status | attendance + payroll | 3 | P |
| `hr.leave_balance` | Leave Balance & Liability ✦ | employee, leave type | entitlement, taken, remaining, accrued liability value | `hr_leave_request`, V157 | 2 | P |
| `hr.headcount` | Headcount & Movement | branch, role, month | opening, joiners, leavers, closing, turnover % | `hr_employee` | 3 | P |
| `payroll.run_summary` | Payroll Run Summary | run, branch | gross, allowances, deductions, net, employer cost | `payroll_run*` | 2 | P |
| `payroll.payslip_register` | Payslip Register | employee, run | full component breakdown | `payroll_run_line_component` | 2 | P |
| `payroll.cost_by_branch` | Payroll Cost by Branch ✦ | branch, month | total cost, cost per employee, % of revenue, revenue per employee | payroll + fact sales | 3 | P |
| `payroll.component_analysis` | Component Analysis | component type | totals and trend per allowance/deduction | payroll components | 3 | P |
| `payroll.attendance_linkage` | Attendance → Payroll Reconciliation ✦ | employee, run | attendance days vs. paid days, unexplained deltas | `payroll_run_attendance_day` (V158) | 3 | P |
| `payroll.staff_productivity` | Staff Productivity ✦ | employee, branch | sales per hour worked, margin per labour EGP, ranking | payroll + attendance + fact | 4 | E |

### 4.11 Pricing & FX — 6 reports ✦

| Key | Report | Group by | Measures | Source | Build | Plan |
|---|---|---|---|---|---|---|
| `pricing.price_change_log` | Price Change Log | product, user, date | old, new, delta %, reason, approver | `inventory_product_price_history` | 2 | P |
| `pricing.margin_by_price_band` | Margin by Price Band | band, category | units, revenue, margin %, elasticity signal | pricing metrics daily | 3 | P |
| `pricing.recommendation_review` | Price Recommendation Review | product, run | recommended vs. current, expected margin gain, adoption rate | `inventory_price_recommendation_*` | 3 | E |
| `pricing.elasticity` | Price Elasticity ✦ | product, category | estimated elasticity, confidence, optimal price band | price history + fact | 4 | E |
| `fx.rate_history` | FX Rate History & Volatility | currency, date | rate, daily change, 30-day σ | `global_fx_rate_snapshot` | 2 | P |
| `fx.product_impact` | FX Impact on Product Margin ✦ | product, supplier | cost at booked rate vs. current rate, margin erosion, price action needed | `inventory_fx_product_impact` | 3 | E |

### 4.12 Operations, Integrity & System Health — 8 reports ✦

| Key | Report | Measures | Source | Build | Plan |
|---|---|---|---|---|---|
| `ops.offline_sync_health` | Batches pending/failed, orders unimported, oldest unsynced age, device last-seen | `pos_sync_batch`, `pos_offline_order_import`, `pos_device` | 2 | P |
| `ops.posting_backlog` | Unposted documents and orders by age and value, blocked reason | posting requests + outbox | 2 | P |
| `ops.data_integrity` | Negative stock, orphan units, duplicate barcodes/IMEI, unmapped accounts, imbalanced entries | cross-module rules | 2 | P |
| `ops.device_fleet` | POS devices: last sync, app version, session state, error rate | `pos_device*` | 3 | P |
| `ops.user_activity` | Logins, actions by capability, unusual access patterns | `tenant_access_audit_events` (V151) | 3 | P |
| `ops.import_quality` | Product import batches: rows, errors by type, resolution rate | `inventory_import_*` | 2 | S |
| `ops.notification_delivery` | Sent, delivered, failed by channel and template; WhatsApp cost | `notification_*`, WhatsApp log | 3 | P |
| `ops.report_usage` | Which reports are run, by whom, cost and latency — feeds roadmap and pricing | `report_execution_log` | 3 | E |

### 4.13 Executive & Cross-Module — 8 reports ✦

| Key | Report | Content | Build | Plan |
|---|---|---|---|---|
| `exec.daily_brief` | One page, auto-delivered each morning: yesterday's sales vs. plan and vs. same day last week, cash position, top anomalies, actions | 3 | P |
| `exec.company_scorecard` | KPI grid across sales, margin, inventory turns, DSO, shrinkage, labour %, with trend arrows and peer-branch comparison | 2 | P |
| `exec.branch_league_table` | All branches ranked on a weighted composite, with the single biggest lever per branch | 3 | P |
| `exec.pnl_waterfall` | Revenue → margin → opex → net, with period-over-period bridge showing what moved the number | 3 | P |
| `exec.working_capital` | Inventory + AR − AP, cash conversion cycle, trend, and the levers ranked by impact | 3 | E |
| `exec.growth_drivers` | Decomposition of revenue change into volume, price, mix, and new-vs-returning customers | 4 | E |
| `exec.scenario_board` | Saved what-if scenarios compared side by side | 4 | E |
| `exec.anomaly_feed` | Cross-report anomaly stream with severity, ownership, and acknowledgement | 2 | P |

### 4.14 Platform Admin (SaaS operator, not tenant) — 8 reports

| Key | Report | Content | Build |
|---|---|---|---|
| `platform.mrr` | MRR/ARR, new/expansion/contraction/churn bridge, by plan and package | 3 |
| `platform.tenant_health` | Per-tenant activity score, feature adoption, last login, risk of churn | 3 |
| `platform.billing_collections` | Invoices, balances, failed payments by gateway (Paymob/Fawry), dunning state | 3 |
| `platform.plan_adoption` | Feature usage vs. plan entitlement — who is hitting limits and should upgrade | 3 |
| `platform.ai_cost` | AI spend per tenant/user/feature, cached-token ratio, quota exhaustion | 2 |
| `platform.system_performance` | Report latencies, slow queries, error rates, cache hit rate by tenant | 3 |
| `platform.provisioning` | New tenant funnel: signup → schema bootstrap → first sale → activation | 4 |
| `platform.support_signals` | Tenants with integrity failures, sync backlogs, or GL variances — proactive support queue | 3 |

**Total: 155 reports.** Around 70 exist to reach Odoo parity — table stakes. The ~85 marked ✦ are the ones Odoo and the POS incumbents do not have, and they are almost all buildable *because the schema already captures the data*.

---

## Part 5 — Build roadmap

Estimates assume one backend engineer and one frontend engineer working in parallel, and are given in calendar weeks for that pair. Migration numbers continue from **V192**.

> **Progress:** Phase 0 ▓▓▓▓▓▓▓▓░░ · Phase 1 ▓▓▓▓▓▓▓▓▓░ · Phase 2 ▓▓▓▓▓▓░░░░ · Phase 3 ▓▓▓▓▓▓▓░░░ · Phase 4 ░░░░░░░░░░ · Phase 5 ░░░░░░░░░░
> Last updated 2026-08-08. Tick a box only when the work is merged and its test passes.
>
> **Phase 0 delivered:** V193–V197, `reporting/job/*`, `DbCompany`/`DbBranch` wiring, `ReportingSemanticLayerMigrationIT`. Outstanding: 0.0c (retire the remaining Java DDL), 0.7 (scale benchmark).
>
> **Phase 1 delivered:** V198–V200, `reporting/{model,registry,security,engine,api}`, `ReportSqlCompilerTest`. Outstanding: exports and drill-through (1.4b), the frontend viewer (1.5), the remaining 35 tier-1 definitions (1.6), and the cross-role integration suite (1.7).

### Phase 0 — Foundation (4 weeks) · migrations V193–V197

The unglamorous phase that makes everything after it cheap. Do not skip or compress it.

- [x] **0.0a — Close the real schema gap.** `loyalty_program_config`, `loyalty_account`, `loyalty_ledger`, `loyalty_reward`, `loyalty_redemption` exist only in `DbCompany` Java DDL with no Flyway migration at all. Move them into `public.ensure_loyalty_for_tenant`. → **V193**
- [x] **0.0b — Detect drift for everything else.** `public.rpt_tenant_schema_drift(target_schema)` + `public.rpt_tenant_schema_drift_all()` returning missing objects per tenant, so divergence is visible instead of silent. Feeds the `ops.data_integrity` report. → **V194**
- [ ] **0.0c — Retire the remaining Java DDL.** Move `"users"`, `"MainMajor"`, `"PosShiftPeriod"`, `shift_event`, `shift_cash_movement`, `"supplier "`, `"Branch"`, `"DamagedList"`, `"Client"`, `"FixArea"`, `"Expenses"`, `"ExpensesStatic"`, `"supplierReciepts"`, `"SupplierBProduct"`, `"CompanyAnalysis"`, `"PosCateJson"`, `"ClientReceipts"`, `pos_receipt_sequences` and the duplicated `inventory_*` block out of `DbCompany`/`DbBranch` into `ensure_*_for_tenant` functions. *Large; can run in parallel with Phase 1 once 0.0b makes drift visible.*
- [x] **0.1 — Payment-type normalization.** `public.rpt_payment_type_map` + `public.rpt_canonical_payment_type(text)`, seeded to exactly mirror `Service/finance/PaymentTypeClassifier`, plus an unmapped-value view. → **V195**
- [x] **0.2 — Semantic layer.** `public.ensure_reporting_views_for_tenant(schema, company_id)` generating every `rpt_*` view, with branch-sharded tables introspected from `information_schema` and unioned with a literal `branch_id`. → **V196**
  - **2026-08-08 correction:** AR/AP aging now casts timestamp `due_date` values to calendar dates before subtraction and integer bucket comparisons. This fixes PostgreSQL `42804` (`GREATEST` integer/interval mismatch) consistently for `days_overdue` and every aging boundary. The non-database migration contract suite passed 21/21, and a real-PostgreSQL regression scenario was added for CI. Applying V196 to the configured local database remains pending an explicitly approved migration run.
- [x] **0.3 — Fact tables.** `rpt_fact_sales_line_daily`, `rpt_fact_stock_move_daily`, `rpt_fact_gl_daily`, watermark table, refresh functions and indexes. → **V197**
- [x] **0.4 — Refresh job.** `reporting/job/ReportFactRefreshService` + `ReportFactRefreshJob`, using `global_scheduler_lock` (V102) for leader election. Intraday current-day pass and a trailing 7-day rebuild. Implemented as `SmartLifecycle` with its own single-thread scheduler, **not** `@Scheduled` — this app has no global `@EnableScheduling`, so an annotated method would be inert and switching scheduling on would wake every other dormant job. Off by default (`vls.reporting.facts.scheduler-enabled`) because idle polling keeps PostgreSQL awake.
- [x] **0.5 — Bootstrap wiring.** `ensure_reporting_views_for_tenant` + `ensure_reporting_facts_for_tenant` called last in `DbCompany` tenant bootstrap, and from a new `DbBranch.rebuildReportingViews` on branch create **and delete** — branch deletion drops shards with `CASCADE`, which also drops every view built over them.
- [x] **0.6 — Consistency tests.** `ReportingSemanticLayerMigrationIT` (Testcontainers): branch union completeness, branch tagging, payment normalization incl. unknown-tender fallthrough, discount arithmetic, new-branch pickup after regeneration, column-drift tolerance, GL company predicate, fact idempotency, unmapped-tender recording. Object existence added to `FlywayMigrationSmokeTest`.
- [ ] **0.7 — Scale benchmark.** Run the semantic layer against the largest production tenant shape (branch count × order-line volume) and decide fact-vs-live defaults per report from the measurement, not the guess.

**Exit criteria:** every tenant schema is provably identical in structure; a single query against `c_<id>.rpt_sales_order` returns every branch's orders correctly; a new branch appears in the view automatically; the fact refresh reconciles to the view within tolerance zero.

### Phase 1 — Engine + core catalog (6 weeks) · migrations V198–V202

- [x] **1.1** Registry tables: `report_definition`, `_field`, `_filter`, `_source`, `report_saved_view`, `report_execution_log` → **V198**. Includes a CHECK that a dimension expression is never an aggregate — `GROUP BY MIN(x)` is a syntax error that would otherwise surface only at run time, on one report.
- [x] **1.2** `reporting` module, feature rows `reporting_core` / `reporting_advanced` / `reporting_forecasting`, `package_module_policies` for `starter`/`pro`/`enterprise` with `mode` and `limits`, 4 engine + 11 domain capabilities, role grants for Owner / Accountant / BranchManager / InventoryClerk → **V199**
- [x] **1.3** `ReportRegistry` (whole-catalog snapshot), `ReportAccessService` (capability + plan + scope), `ReportSqlCompiler`, `ReportQueryExecutor`, `ReportEngineService`
  - **Transaction boundary — do not collapse these two beans.** The read lives in `ReportQueryExecutor` under `@Transactional(readOnly = true, REQUIRES_NEW)`; the audit write and the freshness lookup run *after* it, outside any transaction. Putting them together fails: PostgreSQL rejects a write in a read-only transaction (25006), and an aborted transaction then rejects every following statement (25P02), so a swallowed audit error takes the next read down with it and a successful report returns 500. `ReportTransactionBoundaryTest` asserts the split.
  - `scope_branch_ids` is bound as a `{1,2}` text literal cast with `?::int[]`, not as `Integer[]` — PgJDBC cannot infer a SQL type for a Java array.
- [x] **1.4** `ReportController` — `/api/reports/catalog`, `/{key}/schema`, `/{key}/run`
- [x] **1.4b** Export (CSV / XLSX / PDF), drill-through and saved views delivered.
  - **PDF is a document, not a third data format.** It carries a title block, the filters that produced it, a generated-at stamp and page numbers — a printed report whose period and branch are unknown cannot be checked by whoever reads it later. Capped at 5,000 rows and applied as a SQL `LIMIT`: it is the one format that cannot stream, because the renderer needs the whole table to paginate, so the memory ceiling is set by policy rather than hope.
  - Arabic in PDF needs three things together, and missing any one looks like a different bug: the embedded Tajawal font (missing → boxes), the ICU BiDi splitter and reorderer (missing → unjoined letters in reverse order), and `dir="rtl"`. All three are wired, following the pattern already used by `ProductCatalogExportService`.
  - The heading and text direction are passed from the client: the registry stores i18n **keys**, not translations, so the server cannot resolve a localized title on its own.
  - **openhtmltopdf parses its input as XML, not HTML.** Only the five predefined XML entities and numeric character references are legal — a named entity such as `&nbsp;` aborts the whole render, and since rendering happens inside the streaming callback the user sees a broken download rather than an error. `ReportPdfWriterTest` renders real PDFs with Arabic, markup and ampersands in tenant data, nulls, and an empty result, asserting the `%PDF` magic bytes come back. Any change that makes the document invalid XML fails there instead of in production.
  - **Saved views** (`ReportSavedViewService`, `GET/POST/PUT/DELETE /{key}/views`). This is the **only** table in the reporting stack written from user input, which makes it the one place the compiler's safety argument could leak. So the config JSON is validated against the definition on write — an unknown field, filter or sort key is rejected rather than stored. Persisting it would produce a saved view that fails every time it is opened, with the error surfacing far from the mistake. Sharing and editing someone else's shared view both require `reports.view.manage`; quota comes from the plan's `max_saved_views`.
  - **Drill-through (V203).** `drill_filter_key` added beside `drill_report_key`, with a **composite FK** onto `report_definition_filter(report_key, filter_key)` — a link cannot be created pointing at a filter that does not exist, and deleting a filter cannot leave a dangling link. A `CHECK` enforces both-or-neither. Seven links seeded (aging→statement, trial balance→account ledger, cashier→orders, shift→movements, supplier aging→purchases, tender→orders). The schema endpoint hides a link when the caller cannot open the target, so a cell never renders as a link that answers 403. The workspace keeps a breadcrumb so "back" returns to the summary, not the catalog.
  - **Server-side on purpose.** The viewer holds one page, so a client-side save produces a file that looks complete and silently omits everything past the row limit. The endpoint re-runs the query up to the plan's `max_export_rows` and streams it.
  - Two-phase: `prepare()` authorizes and compiles synchronously so a denial is a clean 403; `write()` runs inside the streaming callback where the status line is already sent.
  - Cursor-based, on a **dedicated** `JdbcTemplate` — setting `fetchSize` on the shared bean would change every query in the app. PostgreSQL only honours `fetchSize` with autocommit off, which is why `write()` is transactional; without it the driver buffers the whole result and the streaming is an illusion. XLSX uses `SXSSFWorkbook` with a 500-row window and `dispose()` in a `finally` so spill files are not leaked.
  - CSV carries a **UTF-8 BOM** — without it Excel on Windows opens Arabic columns as mojibake. Cells starting with `=`, `+`, `-` or `@` are prefixed with a quote: quoting alone does not stop Excel treating them as formulas.
- [x] **1.5** Frontend `src/domains/reporting/` — `ReportsWorkspace` (one app-shell view for the whole catalog), `ReportCatalogPage` (search, module filter, category grouping, category-derived icons), `ReportViewerPage` (schema-driven filter bar, table / pivot / chart, saved views, drill-through, CSV + Excel + PDF, scope + freshness + truncation banners), `ReportChartPanel`, `ReportPivotGrid`, `SavedViewMenu`, `reportsApi`, `reportFormatters`, `reportIcons`, and an EN/AR `reporting` bundle carrying the backend registry's i18n keys. A `Reports` tile is registered in the app launcher.
  - **Choosing pivot axes re-runs the query.** A pivot is not a reshape of whatever is on screen: crossing product against branch requires the result to be grouped by *both*, otherwise every branch column collapses into one. Selecting an axis therefore asks the server for that grouping, and the choice is held in state so a subsequent Run from the filter bar does not silently revert to the report's default grouping.
  - **Charts are honest by construction.** They render the *fetched page*, not the full result set, and say so when the run was truncated. Overflow categories roll into an "Other" bucket only when the measure is additive — summing a column of averages produces a number that looks right and is wrong — otherwise the tail is hidden and counted. A doughnut is offered only for `sum`/`count` measures, because a pie of percentages does not sum to a whole. Axis ticks are compact (`1.2M`), tooltips exact.
  - **Missing translations degrade, they do not leak.** The registry stores i18n *keys*, so a report added by a migration reaches the catalog before anyone writes its strings — and react-intl's default is to render the key, producing a card titled `client.register` with the body `report.client.register.description`. `reportLabels.js` humanises a missing title ("Client Register"), drops a missing description entirely (an invented sentence is worse than silence), humanises column headers, and warns once per key in development so it gets fixed rather than living behind the fallback.
  - Icons resolve by **category**, then module, then a default — never per report. A report added by a backend migration therefore gets the right icon with no frontend change, which is the point of the engine.
  - **Saved views store a duration, not two dates.** A view called "Last 30 days — margin" that freezes the dates it was created with is wrong a day later, and wrong silently. The config carries `rangeDays` and the dates are recomputed on apply. Applying a view passes the new values to the run explicitly rather than reading them back from state — React setters have not taken effect in the same tick, so reading state would query with the filters that were on screen a moment ago.
- [~] **1.6** Definitions seeded: **22 of 40** tier-1 reports. V200 = 5-report vertical slice; **V201 = 17 more** across sales, inventory, serialized, purchasing, finance, cash and clients. Remaining 18 → V202.
  - V201 also added `report_definition_source.branch_allows_null`. General ledger lines carry `branch_id = NULL` for company-level journals; a plain `IN` predicate drops them and quietly understates every total on the trial balance. The engine now admits NULL branches **only** when the source declares them *and* the caller holds a company-wide grant — a branch manager still cannot see company-level journals. Both directions are tested.
- [~] **1.7** Two suites:
  - `ReportSqlCompilerTest` (unit) pins the injection boundary, scope containment, the attribute/GROUP BY contract, and NULL-branch handling in both directions.
  - `ReportDefinitionExecutionIT` (Testcontainers) loads **every** registered definition, compiles it with the real compiler, and executes it against a real tenant schema — company-wide scope, branch-scoped, and once per declared filter. A definition is hand-written SQL in a migration: a bad column name compiles fine, passes review, and fails the first time a customer opens that one report. This is what catches it, and the failure message names the report key.
  - `ReportPdfWriterTest` renders real PDFs (Arabic, markup in tenant data, nulls, empty results) and asserts the `%PDF` magic bytes.
  - `ReportTransactionBoundaryTest` asserts the read/write transaction split by reflection, so the bug cannot be reintroduced by "tidying up" the annotation.
  - **CI added.** The repository had none: unit tests ran only when someone remembered, and the Postgres-tagged suites were excluded from the default build by `surefire.excludedGroups=postgres`, so `ReportDefinitionExecutionIT` — the suite that catches a bad column name in a report definition — effectively never ran. `.github/workflows/ci.yml` in each repo now runs unit tests, the Testcontainers suites (clearing the excluded group), and the web build. Tests only; deployment is untouched.
  - Still to add: role-driven end-to-end runs through `ReportAccessService`, which need the Spring context rather than a fabricated `ReportScope`.

> **Field roles.** `dimension` is grouped (by ordinal, so its expression must not be an aggregate). `measure` is aggregated. `attribute` is projected alongside a grouping without changing its grain — a product name beside a product id — so its expression *must* be an aggregate, and it is dropped entirely in list mode where there is no `GROUP BY`.

**Exit criteria:** a new report can be added by writing one migration with no Java or React changes; a `BranchManager` provably cannot see another branch's rows; p95 latency < 1.5 s on a tenant with 2 M order lines.

### Phase 2 — Breadth and integrity (6 weeks) · migrations V203–V208

- [x] **2.1** Period-locked snapshots → **V207** + `ReportSnapshotService`. Once every fiscal period a window touches is `hard_closed`, the first run stores the result and every run after serves the stored copy.
  - **`hard_closed`, not `soft_locked`.** V49 models four states; only the last guarantees no further postings, and V139's immutability triggers back it. Freezing at `soft_locked` would cache a number that can still legitimately change.
  - **Identity is the whole question** — report, definition version, window, branch scope, filters. Two are easy to forget and both serve a wrong answer: a branch manager and an owner asking for the same month get genuinely different numbers, and a report whose columns changed is a different report.
  - `rpt_period_is_closed` errs to `false` — no fiscal calendar, or a window running past the end of one, counts as open. Caching a period that can still change is the expensive mistake; recomputing one that cannot is merely slower.
  - A truncated page is never stored. A partial result frozen as the permanent answer for a closed month would be worse than no snapshot.
  - `ReportDefinitionExecutionIT.periodClosureRequiresFullCoverage` pins the coverage rule specifically, because it is the part that looks right when it is wrong: a window overlapping an open period, starting before the calendar, or falling outside it entirely must all read as open.
- [x] **2.2** GL reconciliation → **V204**. `report_reconciliation_rule` + `report_reconciliation_result`, `ReportReconciliationService`, and the badge in the viewer. Four rules attached to eight reports: sales↔revenue, AR↔`1100`, AP↔`2100`, expenses↔expense accounts.
  - **`basis` is the load-bearing idea.** `period_movement` sums the signed movement over the report's range — right for flows like revenue. `closing_balance` sums everything posted up to the end date — right for stocks like AR and AP. Using the period for a balance would compare the *change* in the balance against the balance itself; the two agree only by accident.
  - Rules are attached conservatively. A rule that "nearly" matches produces a permanent false variance and trains everyone to ignore the badge, which is worse than having no badge.
  - Skipped when the page was truncated: a partial sum against the full ledger reports a variance that is an artefact of paging, not a disagreement.
  - Never fatal — a missing rule, an unselected measure, or a failed GL query downgrades the badge to "not checked" and the report still returns its rows.
- [ ] **2.2b** Remaining rules: valuation↔inventory asset, payroll↔salary expense. Both need a confirmed account mapping first.
- [ ] **2.3** Cash Flow Statement, Executive Summary, Tax Report, Period Close Readiness, Posting Exceptions
- [x] **2.4** Operations & Integrity → **V205–V206**. Five reports over tables the platform already writes but nobody has ever read: schema drift (V194), unmapped tenders (V195), fact refresh status (V197), report usage (V198), reconciliation history (V204). Each is an early warning that currently reaches nobody — a posting adapter that stopped firing shows up as a variance days before a customer notices their P&L is wrong.
  - **V205 added a second isolation mode rather than a hole in the first.** These read *public* tables keyed by `company_id`, so there is no `{{schema}}` to substitute and V198's check would reject them. `scope_mode = 'company'` requires a `company_column` and the engine injects `company_column = :__scopeCompanyId`; `scope_mode = 'tenant'` still requires `{{schema}}` and a branch column. A DB `CHECK` makes a source that declares neither impossible to insert, so the compiler's if/else is exhaustive by construction rather than by hope.
  - Gated by a separate `reports.operations.view` capability: this is system health, not business data. An Accountant has no use for it; a SupportAdmin needs it without needing the sales figures.
- [ ] **2.5** Build-tier-2 definitions (51 reports) → V205–V208
- [ ] **2.6** Migrate existing Finance reports onto the engine behind a feature flag; run old and new side by side until totals match for every tenant for 14 consecutive days

### Phase 3 — Intelligence: narrative, anomaly, delivery (6 weeks) · migrations V209–V214

- [~] **3.1** `report_anomaly` + the seasonal-MAD detector → **V208–V209**, plus `ops.anomaly_feed` so detections are visible. Remaining detector families (ratio guardrail, rule, peer comparison) are modelled in the `method` column but not yet implemented.
  - **Median and MAD, not mean and standard deviation.** Retail daily series are full of legitimate spikes — a holiday, a promotion, one large trade-in. A mean and σ are dragged around by exactly those outliers, so the days you want to catch inflate the threshold meant to catch them.
  - **Same-weekday baseline.** A Friday in this market is not a Tuesday; comparing Friday to a trailing 30-day window flags every Friday forever.
  - Two guards against false alarms that would train people to ignore the feed: a minimum sample size (a flag from three data points is not evidence), and skipping rows the aggregator marked `data_quality_status <> 'COMPLETE'` — a short day caused by an unfinished sync is a data gap, not a business anomaly.
  - A flat history gives MAD = 0, which would divide by zero and flag any change as infinitely abnormal; that case falls back to a proportional test against the median.
  - The feed shows the score in MADs on purpose. "3.8 MADs from the median of the last eight same weekdays" is an argument; "unusual" is not.
- [x] **3.1b** Weekday and hour display formats. `EXTRACT(ISODOW)` and `EXTRACT(HOUR)` return integers, so *Sales by Hour* was rendering columns of 1–7 and 0–23 — both correct and neither readable. Fixed as **metadata** (`display_format`), not code, which is the engine working as intended.
- [~] **3.2** `AnomalyDetectionService` + `AnomalyDetectionJob` — nightly, lock-guarded, `SmartLifecycle` (no global `@EnableScheduling` in this app), off by default. Trailing 3-day window, because a missed night must not become a blind spot and a KPI row rebuilt by a late offline batch deserves a fresh verdict; detection is idempotent so re-running a day updates its flags. Runs on **yesterday backwards** — today is still accumulating and would read as a collapse every morning. Outstanding: pricing-metric and intraday cash passes.
  - Tested on behaviour, not plumbing: `anomalyDetectorDistinguishesSignalFromNoise` gives two branches the same wobbling history and then a collapse on one and an ordinary day on the other, asserting exactly one flag. A detector that fires on ordinary variation trains people to ignore the feed, at which point the real anomaly goes unread too — so the negative case matters more than the positive one. `incompleteDaysAreNotAnomalies` covers the `PARTIAL` guard.
- [x] **3.3** The narrative layer → **V210**. `report_narrative`, `ReportFactsBuilder`, `NarrativeNumberGuard`, `RuleBasedNarrativeWriter`, `ReportNarrativeService`, `POST /api/reports/{key}/narrative`, `ReportNarrativePanel` (EN/AR).
  - **The rule is now enforced, not requested.** "Statistics detect, the LLM explains" was previously a line in a system prompt, which is a request a model mostly honours. `ReportFactsBuilder` computes every figure; the model receives that closed set and nothing else; `NarrativeNumberGuard` then checks the generated prose against it and discards any output containing a figure that is not there or derivable from it. `facts_json` is stored alongside the prose so a disputed narrative can be audited against the numbers it was actually given.
  - **The guard tolerates rounding, restatement and implied differences** but rejects a subtly wrong figure — 12.9% for 12.4% fails while 12% passes, because tolerance is scaled to the precision the model chose to write in. It normalises Arabic-Indic digits first: without that it would find no digits in Arabic prose and pass everything, which is the most dangerous way for a safety check to fail.
  - **Comparisons are refused rather than approximated.** A truncated page gets no prior-period change, no shares and no concentration figure — arithmetic over the first 500 of 40,000 rows describes the page, not the business, and no caveat attached to prose survives being read quickly. The prior period is the preceding window of *equal length*, run back through `ReportEngineService` so it inherits the same authorization, scope and SQL.
  - **The rule-based writer is the floor, not a degraded mode.** It answers whenever AI is off, unlicensed, rate-limited, over budget, unavailable, or rejected by the guard. `ownOutputPassesTheGuard` asserts the fallback can itself satisfy the standard the guard imposes — otherwise the system would be enforcing a rule it cannot meet.
  - **Risk level is derived from facts, never taken from the model.** A ledger mismatch outranks everything: if the figures do not tie to the GL, no statement about them is safe, however healthy the trend looks.
  - **`supports_narrative` defaulted to TRUE**, so V210's job was to turn it *off* for the row-level registers and ledgers, where a summary restates the totals row and teaches people the button is noise. `definition_version` deliberately not bumped — it keys the snapshot cache and means "the numbers changed", which a presentation flag does not.
  - **Fixed on first run:** V210 granted to a role called `Manager`, which does not exist — the seeded set (V7) is Owner, BranchManager, Cashier, InventoryClerk, Accountant, SupportAdmin — and the FK on `role_grants` refused it, so the backend would not boot. `reportingGrantsReferenceRealRoles` now fails in CI instead, and also catches the quieter version: a reporting capability seeded with no grants at all, which violates no constraint and just means nobody can use the feature.
- [ ] **3.4** `report_schedule` + `report_alert_rule` + delivery through the notification control plane (in-app, push, email, WhatsApp) → V211–V212
- [ ] **3.5** Anomaly Feed page, Insight panel, Schedule and Alert modals
- [ ] **3.6** Vertical detectors: till variance clustering, discount abuse, serial churn, phantom stock, offline-sync integrity → V213
- [ ] **3.7** Build-tier-3 definitions (49 reports) → V214

**Exit criteria:** every report returns a narrative within 3 s or a rule-based fallback immediately; anomalies are reproducible (same input → same flags) and every flag links to the rows that caused it.

### Phase 4 — Forecasting and what-if (6 weeks) · migrations V215–V218

- [ ] **4.1** `report_forecast_run` / `report_forecast_point` + Holt-Winters and seasonal-naive with backtesting → V215
- [ ] **4.2** Demand, revenue/margin, reorder point, dead-stock risk → V216
- [ ] **4.3** 13-week rolling cash flow forecast; AR aging roll-forward and bad-debt expectation → V217
- [ ] **4.4** `POST /simulate` what-if engine + scenario storage + Scenario Board → V218
- [ ] **4.5** Build-tier-4 definitions (15 reports)

**Exit criteria:** every forecast ships a backtested MAPE and a p10/p90 band; no forecast is displayed without its error; the reorder report produces a suggested PO that a buyer accepts without editing at least half the time.

### Phase 5 — Consolidation and reach (4 weeks)

- [ ] **5.1** Retire `DvSalesController`, `DVSalesCompanyController`, `DVCompanyAnalysisController` and the bespoke finance report services once engine parity is proven; keep thin compatibility shims for the mobile app for one release
- [ ] **5.2** Mobile report pack in `valueinsoft-pos`: ~15 card reports, anomaly feed, WhatsApp share
- [ ] **5.3** Finish the platform-admin pack (§4.14 items are seeded across build tiers 2–4; Phase 5 completes the operator console around them)
- [ ] **5.4** *Optional:* `POST /api/reports/ask` — natural-language to report, using the existing pgvector RAG (V98, V164–V167) to map a question onto a registered report plus filters. Deliberately constrained: the model **selects a report and fills filters**, it never writes SQL. Low risk, high demo value.

### Timeline summary

| Phase | Weeks | Cumulative | Reports live | Headline capability |
|---|---|---|---|---|
| 0 Foundation | 4 | 4 | 0 | Schema drift closed, branch sharding solved |
| 1 Engine + core | 6 | 10 | 40 | Odoo-class engine, self-serve pivots |
| 2 Breadth + integrity | 6 | 16 | 91 | GL-reconciled, period-locked |
| 3 Intelligence | 6 | 22 | 140 | Narrative, anomalies, scheduled delivery |
| 4 Forecasting | 6 | 28 | 155 | Forecasts, reorder, cash projection, what-if |
| 5 Consolidation | 4 | 32 | 155 | Mobile, legacy retired, NL query |

Roughly eight months for the full programme, with something demonstrable every six weeks. If the timeline has to compress, cut Phase 4 scope before Phase 2 — being *right* beats being *clever*, and the GL reconciliation badge is a better sales story than an extra forecast.

---

## Part 6 — Risks and decisions

### 6.1 Technical risks

| Risk | Impact | Mitigation |
|---|---|---|
| Branch `UNION ALL` views degrade on tenants with many branches | Slow reports | Constant `branch_id` literals let Postgres prune; heavy reports read fact tables instead; add per-branch partial indexes; benchmark at 50 branches × 5 M lines in Phase 0 |
| Legacy `orderType` free text mis-classifies tender | Wrong tender mix, wrong cash reports | `rpt_payment_type_map` as the single source of truth, plus an "unmapped payment type" integrity report that surfaces new raw values within a day |
| Registry-driven SQL becomes an injection vector | Critical | Identifiers only ever come from the registry and pass `requireIdentifier`; user values are always bound parameters; a unit test asserts no request field reaches SQL text; definitions are only insertable via Flyway |
| Report load competes with POS transactions | Checkout latency | Reports run on a read replica when configured, in read-only transactions with `statement_timeout`; fact refresh throttled and lock-guarded |
| AI cost grows with report usage | Margin erosion | Narrative cached by filter hash, rule-based fallback always available, per-tenant quota already exists (V163), `platform.ai_cost` report makes spend visible from day one |
| Fact tables drift from source after late offline-sync arrivals | Numbers change under the user | Nightly 7-day rebuild, `dataFreshness` shown in the UI, exact-mode toggle reads live views |
| Scope enforcement bug leaks cross-branch or cross-tenant data | Severe | Scope predicate injected by the engine, never by the definition; a dedicated test suite runs every registered report as each role and asserts row-level containment; add to CI so a new report cannot ship without passing |
| Tenant schemas differ because some DDL lives in `DbCompany` Java strings | A report works for one customer and errors or under-reports for another | Task 0.0 moves that DDL into Flyway `ensure_*_for_tenant` functions and adds a CI schema-drift check; until it lands, the engine refuses to register a definition whose source objects are missing in a tenant and logs it to `ops.data_integrity` |

### 6.2 Product decisions to confirm

1. **Commercial packaging.** Suggested: `starter` gets ~25 operational reports, list view, CSV (`reporting_core`, mode `basic`); `pro` gets ~110 reports, pivot, charts, saved views, scheduling, narrative (`reporting_advanced`, mode `standard`); `enterprise` gets everything plus forecasting, what-if, cross-branch analytics, and API access (`reporting_forecasting`, mode `advanced`). Reporting depth is one of the easiest upgrade drivers to sell, and `package_module_policies.limits` already gives a place to put row caps, schedule counts, and AI narrative quotas per tier.
2. **Read replica.** Worth provisioning before Phase 2 if any tenant is already latency-sensitive at POS.
3. **Report builder for end users.** The registry supports it. Recommendation: expose *saved views* (filters, groupings, columns, chart) in Phase 1, and defer a true user-defined-report builder until after Phase 4 — it is a large surface and saved views cover most of the demand.
4. **Statutory/tax formats.** Egyptian e-invoicing and VAT return layouts are `engine_type = document` reports and need a separate compliance review; scoped into Phase 2 as the generic Tax Report, with jurisdiction-specific layouts as follow-on work.
5. **Retention.** `report_execution_log` and `report_anomaly` grow quickly; propose 12-month retention with monthly rollups, configurable per plan.

### 6.3 What "better than everyone in this category" concretely means

Five claims that will be demonstrably true when this ships, and that no competitor in the POS/retail SaaS segment can currently make:

1. Every money report displays whether it reconciles to the general ledger, to the piaster.
2. Every report explains itself in plain Arabic or English, and flags what is abnormal — with the detection done statistically, so it is reproducible and auditable.
3. Forecasts ship with their own measured error, so the user knows how much to trust them.
4. Unit-level (IMEI) profitability, trade-in and refurbishment economics, and repair-station performance are first-class — the actual economics of an electronics retailer, not a generic ERP's approximation.
5. Reports come to you — on a schedule or when a threshold breaks — over WhatsApp and push, not only when you remember to log in.

---

## Part 7 — Immediate next steps

1. Confirm the commercial packaging in 6.2.1 and the Phase 0 exit criteria.
2. Benchmark the largest production tenant: branch count, order-line volume, and the current cost of the existing `/Dv/*` queries. This sizes the fact-table decision.
3. Write V193–V197 and the semantic-layer consistency tests. Nothing else starts until every tenant schema is provably identical and `rpt_sales_order` is trustworthy.
4. Pick the five Phase 1 reports to build first as the vertical slice that proves the engine end to end — recommended: `sales.summary`, `sales.by_product`, `inventory.stock_on_hand`, `cash.shift_register`, `ar.open_items`. They cover a fact-table read, a live-view read, a branch-scoped read, a document list, and a subledger join.

---

## Appendix A — Referenced schema

Tenant schema `c_<companyId>` via `util/TenantSqlIdentifiers`. Key objects this plan reads:

**Legacy, branch-sharded:** `"PosOrder_<b>"`, `"PosOrderDetail_<b>"`, `"PosProduct_<b>"`, `"InventoryTransactions_<b>"`, `supplier_<b>`
**Legacy, company-level:** `"Client"`, `"ClientReceipts"`, `"DamagedList"`, `"FixArea"`, `"PosShiftPeriod"`, `"supplierReciepts"`, `"SupplierBProduct"`, `"Expenses"`, `"ExpensesStatic"`, `"CompanyAnalysis"`, `"MainMajor"`, `"PosCateJson"`
**Modern tenant:** `inventory_product`, `inventory_branch_product`, `inventory_branch_stock_balance`, `inventory_stock_ledger`, `inventory_stock_movement`, `inventory_product_unit`, `inventory_unit_condition_audit`, `inventory_document*`, `inventory_product_draft*`, `inventory_import_*`, `inventory_product_price_history`, `inventory_product_pricing_metrics_daily`, `inventory_price_recommendation_*`, `inventory_fx_product_impact`, `inventory_brand`, `inventory_tag`, `ar_open_item`, `ar_receipt_allocation`, `ar_credit_note`, `ar_supplier_receipt*`, `ap_open_item`, `ap_payment_allocation`, `ap_debit_note`, `client_tradein_*`, `loyalty_*`, `hr_employee`, `hr_shift`, `hr_attendance_log`, `hr_attendance_day`, `hr_leave_request`, `payroll_*`, `pos_device*`, `pos_sync_batch`, `pos_offline_order_import`, `pos_offers`, `shift_event`, `shift_cash_movement`, `fix_area_parts`, `notification_*`
**Shared `public`:** `Company`, `Branch`, `users`, `platform_modules`, `platform_capabilities`, `role_definitions`, `role_grants`, `package_plans`, `package_module_policies`, `finance_account`, `finance_fiscal_period`, `finance_journal_entry`, `finance_journal_line`, `finance_tax_line`, `finance_account_balance`, `finance_trial_balance_snapshot`, `finance_reconciliation_run`, `finance_posting_request`, `branch_daily_kpi`, `company_daily_kpi`, `ai_company_insight`, `ai_usage_log`, `global_fx_rate_snapshot`, `company_fx_effective_rate`, `global_scheduler_lock`, `tenant_access_audit_events`, `billing_*`

> **Not yet in Flyway:** `loyalty_program_config`, `loyalty_account`, `loyalty_ledger`, `loyalty_reward`, `loyalty_redemption` are created only by `DbCompany` Java DDL. The `client.loyalty` report is blocked until task 0.0 lands.

## Appendix B — Sources consulted for parity benchmarking

- [Reporting — Odoo 19.0 documentation](https://www.odoo.com/documentation/19.0/applications/finance/accounting/reporting.html)
- [Custom reports — Odoo 19.0 documentation](https://www.odoo.com/documentation/19.0/applications/finance/accounting/reporting/customize.html)
- [Stock report — Odoo 19.0 documentation](https://www.odoo.com/documentation/19.0/applications/inventory_and_mrp/inventory/warehouses_storage/reporting/stock.html)
- [Stock valuation reporting — Odoo 19.0 documentation](https://www.odoo.com/documentation/19.0/applications/inventory_and_mrp/inventory/warehouses_storage/reporting/aging.html)
- [A Complete Guide to Odoo 19 Point of Sale Reports — Cybrosys](https://www.cybrosys.com/blog/a-complete-guide-to-odoo-19-point-of-sale-reports)
- [Lightspeed Retail vs Loyverse POS — GetApp 2026](https://www.getapp.com/retail-consumer-services-software/a/lightspeed-retail/compare/loyverse-pos/)
- [Lightspeed vs Shopify POS comparison 2026 — TechnologyAdvice](https://technologyadvice.com/blog/sales/lightspeed-vs-shopify/)
