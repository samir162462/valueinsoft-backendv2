-- =====================================================================
-- Reporting Phase 3.1 (part 2) — surface the anomalies, fix two display types.
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. Display formats.
--
-- EXTRACT(ISODOW ...) and EXTRACT(HOUR ...) return integers, so the
-- sales-by-hour report was rendering a weekday column of 1-7 and an hour
-- column of 0-23. Both are technically correct and neither is readable.
-- The frontend formats by display_format, so this is a metadata fix rather
-- than a code change — which is the point of the engine.
-- ---------------------------------------------------------------------
UPDATE public.report_definition_field
   SET display_format = 'weekday'
 WHERE report_key = 'sales.by_hour' AND field_key = 'weekday';

UPDATE public.report_definition_field
   SET display_format = 'hour'
 WHERE report_key = 'sales.by_hour' AND field_key = 'hour_of_day';

UPDATE public.report_definition
   SET definition_version = definition_version + 1, updated_at = NOW()
 WHERE report_key = 'sales.by_hour';

-- ---------------------------------------------------------------------
-- 2. The anomaly feed.
--
-- Detection that nobody can see is detection that never happened. This is a
-- normal registry report over public.report_anomaly, company-scoped like the
-- other operations reports (V205), so it inherits the viewer, filters,
-- exports and scheduling for free.
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition
    (report_key, module_id, plan_module_id, capability_key, category, title_key, description_key,
     engine_type, data_source_mode, default_scope, min_plan_mode, default_view_mode,
     requires_date_range, max_range_days, default_row_limit, max_row_limit,
     cache_ttl_seconds, sort_order)
VALUES
    ('ops.anomaly_feed', 'reporting', 'reporting_advanced', 'reports.operations.view', 'operations',
     'report.ops.anomaly_feed.title', 'report.ops.anomaly_feed.description',
     'tabular', 'live', 'company', 'standard', 'list', TRUE, 400, 500, 20000, 60, 90)
ON CONFLICT (report_key) DO UPDATE
SET title_key          = EXCLUDED.title_key,
    description_key    = EXCLUDED.description_key,
    definition_version = public.report_definition.definition_version + 1,
    updated_at         = NOW();

INSERT INTO public.report_definition_source
    (report_key, data_source_mode, from_sql, base_predicate, date_column,
     branch_column, branch_allows_null, scope_mode, company_column)
VALUES
    ('ops.anomaly_feed', 'live',
     'public.report_anomaly a', 'a.acknowledged_at IS NULL',
     'a.observed_on', NULL, FALSE, 'company', 'a.company_id')
ON CONFLICT (report_key, data_source_mode) DO UPDATE
SET from_sql       = EXCLUDED.from_sql,
    base_predicate = EXCLUDED.base_predicate,
    date_column    = EXCLUDED.date_column,
    scope_mode     = EXCLUDED.scope_mode,
    company_column = EXCLUDED.company_column;

INSERT INTO public.report_definition_field
    (report_key, field_key, field_role, label_key, sql_expression, data_type, aggregation,
     display_format, is_default_group, is_default_measure, is_default_column, is_sortable,
     anomaly_enabled, sort_order)
VALUES
    ('ops.anomaly_feed','observed_on','dimension','field.date',     'a.observed_on','date',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ops.anomaly_feed','severity',   'dimension','field.severity', 'a.severity','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('ops.anomaly_feed','branch_id',  'dimension','field.branch',   'a.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('ops.anomaly_feed','metric_key', 'dimension','field.metric',   'a.metric_key','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('ops.anomaly_feed','direction',  'dimension','field.direction','a.direction','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('ops.anomaly_feed','actual_value','dimension','field.actual',  'a.actual_value','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('ops.anomaly_feed','baseline_value','dimension','field.expected','a.baseline_value','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    -- The score is what makes the flag defensible: "3.8 MADs from the median
    -- of the last 8 same weekdays" is an argument, "unusual" is not.
    ('ops.anomaly_feed','robust_score','dimension','field.score',   'a.robust_score','decimal',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,80),
    ('ops.anomaly_feed','sample_size','dimension','field.samples',  'a.sample_size','integer',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,90),
    ('ops.anomaly_feed','anomaly_count','measure','field.anomalies','a.anomaly_id','integer','count','number', FALSE,FALSE,TRUE,TRUE,FALSE,100)
ON CONFLICT (report_key, field_key) DO UPDATE
SET label_key        = EXCLUDED.label_key,
    sql_expression   = EXCLUDED.sql_expression,
    data_type        = EXCLUDED.data_type,
    display_format   = EXCLUDED.display_format,
    is_default_group = EXCLUDED.is_default_group,
    sort_order       = EXCLUDED.sort_order;

INSERT INTO public.report_definition_filter
    (report_key, filter_key, label_key, widget, data_type, sql_predicate,
     is_required, default_value, options_source, sort_order)
VALUES
    ('ops.anomaly_feed','severity','filter.severity','select','text',
     'a.severity = :severity', FALSE, NULL, 'enum:info,warning,critical', 10),
    ('ops.anomaly_feed','metric_key','filter.metric','select','text',
     'a.metric_key = :metric_key', FALSE, NULL, 'enum:net_sales,order_count,gross_profit', 20),
    ('ops.anomaly_feed','direction','filter.direction','select','text',
     'a.direction = :direction', FALSE, NULL, 'enum:above,below', 30)
ON CONFLICT (report_key, filter_key) DO UPDATE
SET label_key      = EXCLUDED.label_key,
    sql_predicate  = EXCLUDED.sql_predicate,
    options_source = EXCLUDED.options_source,
    sort_order     = EXCLUDED.sort_order;
