-- =====================================================================
-- Reporting Phase 2.4 — Operations & Integrity.
--
-- WHY THESE PAY FOR THEMSELVES
-- Every other report answers a business question. These answer "is the system
-- telling the truth?" — and they read tables the platform already writes but
-- nobody has ever looked at:
--
--   rpt_tenant_schema_drift_all()   V194  missing objects per tenant
--   rpt_payment_type_unmapped       V195  tenders the classifier does not know
--   rpt_fact_watermark              V197  stale or failed fact refreshes
--   report_execution_log            V198  who ran what, how slow, what failed
--   report_reconciliation_result    V204  reports that stopped tying to the GL
--
-- Each of those is an early warning that currently reaches nobody. A posting
-- adapter that stopped firing shows up as a reconciliation variance days
-- before a customer notices their P&L is wrong; a new POS tender shows up as
-- an unmapped value before it silently distorts tender mix.
--
-- All five are company-scoped (V205): they read public tables keyed by
-- company_id, and the engine injects that predicate as the tenant boundary.
-- =====================================================================

-- ---------------------------------------------------------------------
-- Capability. Separate from the domain report families because this is
-- operational health, not business data — an Accountant has no use for it and
-- a SupportAdmin needs it without needing the sales figures.
-- ---------------------------------------------------------------------
INSERT INTO public.platform_capabilities
    (capability_key, module_id, resource, action, scope_type, status, description)
VALUES
    ('reports.operations.view', 'reporting', 'operations_report', 'view', 'company', 'active',
     'System health reports: data integrity, refresh status, reconciliation history, report usage.')
ON CONFLICT (capability_key) DO UPDATE
SET module_id   = EXCLUDED.module_id,
    resource    = EXCLUDED.resource,
    action      = EXCLUDED.action,
    scope_type  = EXCLUDED.scope_type,
    status      = EXCLUDED.status,
    description = EXCLUDED.description,
    updated_at  = NOW();

INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
VALUES
    ('Owner',        'reports.operations.view', 'company',      'allow', 'v1'),
    ('SupportAdmin', 'reports.operations.view', 'global_admin', 'allow', 'v1')
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

-- ---------------------------------------------------------------------
-- Definitions
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition
    (report_key, module_id, plan_module_id, capability_key, category, title_key, description_key,
     engine_type, data_source_mode, default_scope, min_plan_mode, default_view_mode,
     requires_date_range, max_range_days, default_row_limit, max_row_limit,
     cache_ttl_seconds, sort_order)
VALUES
    ('ops.data_integrity', 'reporting', 'reporting_advanced', 'reports.operations.view', 'operations',
     'report.ops.data_integrity.title', 'report.ops.data_integrity.description',
     'tabular', 'live', 'company', 'standard', 'list', FALSE, 1100, 500, 5000, 300, 91),

    ('ops.unmapped_tenders', 'reporting', 'reporting_core', 'reports.operations.view', 'operations',
     'report.ops.unmapped_tenders.title', 'report.ops.unmapped_tenders.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 5000, 120, 92),

    ('ops.fact_freshness', 'reporting', 'reporting_advanced', 'reports.operations.view', 'operations',
     'report.ops.fact_freshness.title', 'report.ops.fact_freshness.description',
     'tabular', 'live', 'company', 'standard', 'list', FALSE, 1100, 100, 1000, 60, 93),

    ('ops.reconciliation_history', 'reporting', 'reporting_advanced', 'reports.operations.view', 'operations',
     'report.ops.reconciliation_history.title', 'report.ops.reconciliation_history.description',
     'tabular', 'live', 'company', 'standard', 'list', TRUE, 400, 500, 20000, 120, 94),

    ('ops.report_usage', 'reporting', 'reporting_advanced', 'reports.operations.view', 'operations',
     'report.ops.report_usage.title', 'report.ops.report_usage.description',
     'tabular', 'live', 'company', 'standard', 'list', TRUE, 400, 500, 20000, 300, 95)
ON CONFLICT (report_key) DO UPDATE
SET module_id           = EXCLUDED.module_id,
    plan_module_id      = EXCLUDED.plan_module_id,
    capability_key      = EXCLUDED.capability_key,
    category            = EXCLUDED.category,
    title_key           = EXCLUDED.title_key,
    description_key     = EXCLUDED.description_key,
    requires_date_range = EXCLUDED.requires_date_range,
    definition_version  = public.report_definition.definition_version + 1,
    updated_at          = NOW();

-- ---------------------------------------------------------------------
-- Sources — all company-scoped (V205): no {{schema}}, company_column instead.
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_source
    (report_key, data_source_mode, from_sql, base_predicate, date_column,
     branch_column, branch_allows_null, scope_mode, company_column)
VALUES
    -- The drift detector is a set-returning function that walks every tenant.
    -- That is heavier than a table scan, which is why this report is capped at
    -- 5,000 rows and cached for five minutes — it is a health check run
    -- occasionally, not a dashboard tile.
    ('ops.data_integrity', 'live',
     'public.rpt_tenant_schema_drift_all() d', NULL,
     'CURRENT_DATE', NULL, FALSE, 'company', 'd.company_id'),

    ('ops.unmapped_tenders', 'live',
     'public.rpt_payment_type_unmapped u', 'u.resolved_at IS NULL',
     'u.last_seen_at', NULL, FALSE, 'company', 'u.company_id'),

    ('ops.fact_freshness', 'live',
     'public.rpt_fact_watermark w', NULL,
     'w.last_refreshed_at', NULL, FALSE, 'company', 'w.company_id'),

    ('ops.reconciliation_history', 'live',
     'public.report_reconciliation_result r', NULL,
     'r.checked_at', NULL, FALSE, 'company', 'r.company_id'),

    ('ops.report_usage', 'live',
     'public.report_execution_log l', NULL,
     'l.executed_at', NULL, FALSE, 'company', 'l.company_id')
ON CONFLICT (report_key, data_source_mode) DO UPDATE
SET from_sql           = EXCLUDED.from_sql,
    base_predicate     = EXCLUDED.base_predicate,
    date_column        = EXCLUDED.date_column,
    branch_column      = EXCLUDED.branch_column,
    branch_allows_null = EXCLUDED.branch_allows_null,
    scope_mode         = EXCLUDED.scope_mode,
    company_column     = EXCLUDED.company_column;

-- ---------------------------------------------------------------------
-- Fields
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_field
    (report_key, field_key, field_role, label_key, sql_expression, data_type, aggregation,
     display_format, is_default_group, is_default_measure, is_default_column, is_sortable,
     anomaly_enabled, sort_order)
VALUES
    -- ops.data_integrity (document list) ------------------------------
    ('ops.data_integrity','issue',      'dimension','field.issue',     'd.issue','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ops.data_integrity','object_name','dimension','field.object',    'd.object_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('ops.data_integrity','scope',      'dimension','field.scope',     'd.scope','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('ops.data_integrity','branch_id',  'dimension','field.branch',    'd.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('ops.data_integrity','owner_module','dimension','field.module',   'd.owner_module','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('ops.data_integrity','created_by_src','dimension','field.source',  'd.created_by_src','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('ops.data_integrity','issue_count','measure',  'field.issues',    'd.object_name','integer','count','number', FALSE,FALSE,TRUE,TRUE,TRUE,70),

    -- ops.unmapped_tenders --------------------------------------------
    ('ops.unmapped_tenders','raw_value','dimension','field.raw_value', 'u.raw_value_lower','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ops.unmapped_tenders','first_seen','dimension','field.first_seen','u.first_seen_at','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('ops.unmapped_tenders','last_seen', 'dimension','field.last_seen', 'u.last_seen_at','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('ops.unmapped_tenders','occurrences','measure', 'field.occurrences','u.occurrences','integer','sum','number', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- ops.fact_freshness ----------------------------------------------
    ('ops.fact_freshness','fact_name',   'dimension','field.fact',      'w.fact_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ops.fact_freshness','last_status', 'dimension','field.status',    'w.last_status','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('ops.fact_freshness','refreshed_at','dimension','field.refreshed', 'w.last_refreshed_at','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('ops.fact_freshness','age_hours',   'dimension','field.age_hours',
     'ROUND(EXTRACT(EPOCH FROM (NOW() - w.last_refreshed_at)) / 3600.0, 1)','decimal',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('ops.fact_freshness','last_error',  'dimension','field.error',     'w.last_error','text',NULL,NULL, TRUE,FALSE,TRUE,FALSE,FALSE,50),
    ('ops.fact_freshness','rows_written','measure',  'field.rows',      'w.rows_written','integer','sum','number', FALSE,FALSE,TRUE,TRUE,FALSE,60),

    -- ops.reconciliation_history --------------------------------------
    ('ops.reconciliation_history','report_key','dimension','field.report',  'r.report_key','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ops.reconciliation_history','status',    'dimension','field.status',  'r.status','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('ops.reconciliation_history','checks',    'measure',  'field.checks',  'r.result_id','integer','count','number', FALSE,TRUE,TRUE,TRUE,FALSE,30),
    ('ops.reconciliation_history','worst_difference','measure','field.worst_difference',
     'ABS(r.difference)','money','max','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- ops.report_usage -------------------------------------------------
    ('ops.report_usage','report_key','dimension','field.report',   'l.report_key','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ops.report_usage','outcome',   'dimension','field.outcome',  'l.outcome','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('ops.report_usage','runs',      'measure',  'field.runs',     'l.execution_id','integer','count','number', FALSE,TRUE,TRUE,TRUE,TRUE,30),
    ('ops.report_usage','distinct_users','measure','field.users',  'l.executed_by','integer','count_distinct','number', FALSE,TRUE,TRUE,TRUE,FALSE,40),
    ('ops.report_usage','slowest_ms','measure',  'field.slowest',  'l.duration_ms','integer','max','number', FALSE,TRUE,TRUE,TRUE,TRUE,50),
    ('ops.report_usage','rows_returned','measure','field.rows',    'l.row_count','integer','sum','number', FALSE,FALSE,TRUE,TRUE,FALSE,60)
ON CONFLICT (report_key, field_key) DO UPDATE
SET field_role         = EXCLUDED.field_role,
    label_key          = EXCLUDED.label_key,
    sql_expression     = EXCLUDED.sql_expression,
    data_type          = EXCLUDED.data_type,
    aggregation        = EXCLUDED.aggregation,
    display_format     = EXCLUDED.display_format,
    is_default_group   = EXCLUDED.is_default_group,
    is_default_measure = EXCLUDED.is_default_measure,
    is_default_column  = EXCLUDED.is_default_column,
    is_sortable        = EXCLUDED.is_sortable,
    anomaly_enabled    = EXCLUDED.anomaly_enabled,
    sort_order         = EXCLUDED.sort_order;

-- ---------------------------------------------------------------------
-- Filters
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_filter
    (report_key, filter_key, label_key, widget, data_type, sql_predicate,
     is_required, default_value, options_source, sort_order)
VALUES
    ('ops.data_integrity','issue','filter.issue','search','text',
     'd.issue ILIKE ''%'' || :issue || ''%''', FALSE, NULL, NULL, 10),
    ('ops.fact_freshness','last_status','filter.status','select','text',
     'w.last_status = :last_status', FALSE, NULL, 'enum:ok,failed,skipped', 10),
    ('ops.reconciliation_history','status','filter.status','select','text',
     'r.status = :status', FALSE, NULL, 'enum:matched,variance,not_applicable,error', 10),
    ('ops.report_usage','outcome','filter.outcome','select','text',
     'l.outcome = :outcome', FALSE, NULL, 'enum:ok,denied,error,timeout,truncated', 10),
    ('ops.report_usage','report_key','filter.report','search','text',
     'l.report_key ILIKE ''%'' || :report_key || ''%''', FALSE, NULL, NULL, 20)
ON CONFLICT (report_key, filter_key) DO UPDATE
SET label_key      = EXCLUDED.label_key,
    widget         = EXCLUDED.widget,
    data_type      = EXCLUDED.data_type,
    sql_predicate  = EXCLUDED.sql_predicate,
    options_source = EXCLUDED.options_source,
    sort_order     = EXCLUDED.sort_order;
