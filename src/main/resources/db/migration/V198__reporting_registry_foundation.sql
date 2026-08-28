-- =====================================================================
-- Reporting Phase 1.1 — the report registry.
--
-- THE IDEA
-- A report is data, not code. Everything the engine needs to authorize,
-- compile, execute, shape and cache a report lives in these tables, so adding
-- a report is a Flyway migration with no Java or React change. That is what
-- lets a 155-report catalog ship without 155 controllers.
--
-- SECURITY MODEL
-- Only Flyway writes report_definition* rows. The engine interpolates
-- IDENTIFIERS and SQL FRAGMENTS from these tables directly into the compiled
-- statement — which is exactly why nothing user-supplied may ever land here.
-- Every value that comes from a request is bound as a JDBC parameter. There is
-- no code path from a request body to SQL text.
--
-- Two independent gates guard every report:
--   capability_key   -> "may this role see it"      (platform_capabilities)
--   plan_module_id   -> "did this tenant pay for it" (package_module_policies)
-- =====================================================================

-- ---------------------------------------------------------------------
-- report_definition
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_definition (
    report_key             TEXT        NOT NULL,
    module_id              TEXT        NOT NULL,
    plan_module_id         TEXT        NOT NULL,
    capability_key         TEXT        NOT NULL,
    category               TEXT        NOT NULL,
    title_key              TEXT        NOT NULL,
    description_key        TEXT,
    engine_type            TEXT        NOT NULL DEFAULT 'tabular',
    data_source_mode       TEXT        NOT NULL DEFAULT 'live',
    default_scope          TEXT        NOT NULL DEFAULT 'company',
    min_plan_mode          TEXT        NOT NULL DEFAULT 'basic',
    default_view_mode      TEXT        NOT NULL DEFAULT 'list',
    supports_pivot         BOOLEAN     NOT NULL DEFAULT TRUE,
    supports_chart         BOOLEAN     NOT NULL DEFAULT TRUE,
    supports_export        BOOLEAN     NOT NULL DEFAULT TRUE,
    supports_schedule      BOOLEAN     NOT NULL DEFAULT TRUE,
    supports_narrative     BOOLEAN     NOT NULL DEFAULT TRUE,
    supports_forecast      BOOLEAN     NOT NULL DEFAULT FALSE,
    requires_date_range    BOOLEAN     NOT NULL DEFAULT TRUE,
    max_range_days         INTEGER     NOT NULL DEFAULT 400,
    default_row_limit      INTEGER     NOT NULL DEFAULT 500,
    max_row_limit          INTEGER     NOT NULL DEFAULT 20000,
    cache_ttl_seconds      INTEGER     NOT NULL DEFAULT 900,
    reconciliation_rule_key TEXT,
    accuracy_note_key      TEXT,
    sort_order             INTEGER     NOT NULL DEFAULT 100,
    status                 TEXT        NOT NULL DEFAULT 'active',
    definition_version     INTEGER     NOT NULL DEFAULT 1,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT report_definition_pk PRIMARY KEY (report_key),
    CONSTRAINT report_definition_module_fk
        FOREIGN KEY (module_id) REFERENCES public.platform_modules (module_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT report_definition_plan_module_fk
        FOREIGN KEY (plan_module_id) REFERENCES public.platform_modules (module_id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT report_definition_capability_fk
        FOREIGN KEY (capability_key) REFERENCES public.platform_capabilities (capability_key)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT report_definition_key_ck
        CHECK (report_key ~ '^[a-z][a-z0-9_]*\.[a-z][a-z0-9_]*$'),
    CONSTRAINT report_definition_engine_ck
        CHECK (engine_type IN ('tabular', 'pivot', 'series', 'document')),
    CONSTRAINT report_definition_source_mode_ck
        CHECK (data_source_mode IN ('live', 'fact', 'snapshot')),
    CONSTRAINT report_definition_scope_ck
        CHECK (default_scope IN ('company', 'branch')),
    CONSTRAINT report_definition_plan_mode_ck
        CHECK (min_plan_mode IN ('basic', 'standard', 'advanced')),
    CONSTRAINT report_definition_view_mode_ck
        CHECK (default_view_mode IN ('list', 'pivot', 'chart')),
    CONSTRAINT report_definition_status_ck
        CHECK (status IN ('active', 'beta', 'deprecated', 'disabled')),
    CONSTRAINT report_definition_limits_ck
        CHECK (default_row_limit > 0
               AND max_row_limit >= default_row_limit
               AND max_range_days > 0
               AND cache_ttl_seconds >= 0)
);

COMMENT ON TABLE public.report_definition IS
    'One row per report. Flyway-owned: the engine interpolates identifiers from here into SQL, so nothing user-supplied may ever be written to this table.';
COMMENT ON COLUMN public.report_definition.plan_module_id IS
    'platform_modules row checked against package_module_policies for the tenant''s package. Separate from module_id, which is only for grouping in the catalog UI.';
COMMENT ON COLUMN public.report_definition.data_source_mode IS
    'live = read the rpt_* views (exact, slower). fact = read the daily fact tables (fast, as-of last refresh). snapshot = frozen closed-period result.';
COMMENT ON COLUMN public.report_definition.definition_version IS
    'Bumped by any migration that changes fields, filters or source. Invalidates the engine cache and every cached narrative.';
COMMENT ON COLUMN public.report_definition.accuracy_note_key IS
    'i18n key for a caveat shown with the report, e.g. margin computed from legacy bPrice rather than moving-average cost.';

CREATE INDEX IF NOT EXISTS idx_report_definition_catalog
    ON public.report_definition (module_id, category, sort_order)
    WHERE status IN ('active', 'beta');

DROP TRIGGER IF EXISTS trg_report_definition_set_updated_at ON public.report_definition;
CREATE TRIGGER trg_report_definition_set_updated_at
BEFORE UPDATE ON public.report_definition
FOR EACH ROW EXECUTE PROCEDURE valueinsoft_set_updated_at();

-- ---------------------------------------------------------------------
-- report_definition_source
--
-- The FROM clause. `{{schema}}` is replaced with the tenant schema, which the
-- engine derives from the authenticated identity — never from the request.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_definition_source (
    report_key       TEXT        NOT NULL,
    data_source_mode TEXT        NOT NULL,
    from_sql         TEXT        NOT NULL,
    base_predicate   TEXT,
    date_column      TEXT        NOT NULL,
    branch_column    TEXT        NOT NULL DEFAULT 'branch_id',
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT report_definition_source_pk PRIMARY KEY (report_key, data_source_mode),
    CONSTRAINT report_definition_source_report_fk
        FOREIGN KEY (report_key) REFERENCES public.report_definition (report_key)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT report_definition_source_mode_ck
        CHECK (data_source_mode IN ('live', 'fact', 'snapshot')),
    CONSTRAINT report_definition_source_schema_ck
        CHECK (from_sql LIKE '%{{schema}}%')
);

COMMENT ON COLUMN public.report_definition_source.from_sql IS
    'FROM/JOIN clause with {{schema}} placeholders, e.g. "{{schema}}.rpt_sales_order o". Must reference {{schema}} so a report can never read another tenant.';
COMMENT ON COLUMN public.report_definition_source.date_column IS
    'Qualified column the mandatory date range binds to, e.g. o.order_date.';
COMMENT ON COLUMN public.report_definition_source.branch_column IS
    'Qualified column the non-bypassable branch scope predicate binds to, e.g. o.branch_id.';

-- ---------------------------------------------------------------------
-- report_definition_field
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_definition_field (
    report_key         TEXT        NOT NULL,
    field_key          TEXT        NOT NULL,
    field_role         TEXT        NOT NULL,
    label_key          TEXT        NOT NULL,
    sql_expression     TEXT        NOT NULL,
    data_type          TEXT        NOT NULL DEFAULT 'text',
    aggregation        TEXT,
    display_format     TEXT,
    is_default_group   BOOLEAN     NOT NULL DEFAULT FALSE,
    is_default_measure BOOLEAN     NOT NULL DEFAULT FALSE,
    is_default_column  BOOLEAN     NOT NULL DEFAULT TRUE,
    is_sortable        BOOLEAN     NOT NULL DEFAULT TRUE,
    anomaly_enabled    BOOLEAN     NOT NULL DEFAULT FALSE,
    drill_report_key   TEXT,
    sort_order         INTEGER     NOT NULL DEFAULT 100,
    CONSTRAINT report_definition_field_pk PRIMARY KEY (report_key, field_key),
    CONSTRAINT report_definition_field_report_fk
        FOREIGN KEY (report_key) REFERENCES public.report_definition (report_key)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT report_definition_field_drill_fk
        FOREIGN KEY (drill_report_key) REFERENCES public.report_definition (report_key)
        ON UPDATE CASCADE ON DELETE SET NULL,
    CONSTRAINT report_definition_field_key_ck
        CHECK (field_key ~ '^[a-z][a-z0-9_]*$'),
    CONSTRAINT report_definition_field_role_ck
        CHECK (field_role IN ('dimension', 'measure', 'attribute')),
    CONSTRAINT report_definition_field_type_ck
        CHECK (data_type IN ('text', 'integer', 'decimal', 'money', 'percent', 'date', 'timestamp', 'boolean', 'uuid')),
    CONSTRAINT report_definition_field_agg_ck
        CHECK (aggregation IS NULL
               OR aggregation IN ('sum', 'avg', 'min', 'max', 'count', 'count_distinct')),
    -- A measure must aggregate; a dimension must not. Without this the compiler
    -- could emit a GROUP BY that silently changes the grain of a report.
    CONSTRAINT report_definition_field_measure_ck
        CHECK ((field_role = 'measure' AND aggregation IS NOT NULL)
               OR (field_role <> 'measure' AND aggregation IS NULL)),
    -- A dimension is added to GROUP BY by ordinal, so its expression must not
    -- itself be an aggregate — "GROUP BY MIN(x)" is a syntax error, and the
    -- failure would only surface at run time on one report. Descriptive
    -- columns that need an aggregate (a product name beside a product id) use
    -- field_role = 'attribute', which is projected but never grouped.
    CONSTRAINT report_definition_field_dimension_not_aggregate_ck
        CHECK (field_role <> 'dimension'
               OR sql_expression !~* '^\s*(sum|min|max|avg|count|string_agg|array_agg)\s*\(')
);

COMMENT ON COLUMN public.report_definition_field.sql_expression IS
    'Raw SQL expression, Flyway-owned. Interpolated into the SELECT list verbatim — never from user input.';
COMMENT ON COLUMN public.report_definition_field.anomaly_enabled IS
    'Whether the Phase 3 detectors build a baseline for this measure.';

CREATE INDEX IF NOT EXISTS idx_report_definition_field_report
    ON public.report_definition_field (report_key, field_role, sort_order);

-- ---------------------------------------------------------------------
-- report_definition_filter
--
-- sql_predicate uses named JDBC parameters (:filterKey). The engine binds the
-- request value; it never substitutes it as text.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_definition_filter (
    report_key     TEXT        NOT NULL,
    filter_key     TEXT        NOT NULL,
    label_key      TEXT        NOT NULL,
    widget         TEXT        NOT NULL,
    data_type      TEXT        NOT NULL DEFAULT 'text',
    sql_predicate  TEXT        NOT NULL,
    is_required    BOOLEAN     NOT NULL DEFAULT FALSE,
    default_value  TEXT,
    options_source TEXT,
    sort_order     INTEGER     NOT NULL DEFAULT 100,
    CONSTRAINT report_definition_filter_pk PRIMARY KEY (report_key, filter_key),
    CONSTRAINT report_definition_filter_report_fk
        FOREIGN KEY (report_key) REFERENCES public.report_definition (report_key)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT report_definition_filter_key_ck
        CHECK (filter_key ~ '^[a-z][a-z0-9_]*$'),
    CONSTRAINT report_definition_filter_widget_ck
        CHECK (widget IN ('select', 'multiselect', 'search', 'number_range', 'date_range', 'toggle')),
    CONSTRAINT report_definition_filter_type_ck
        CHECK (data_type IN ('text', 'integer', 'decimal', 'date', 'boolean')),
    -- Enforce parameter binding at the schema level: a predicate with no
    -- placeholder is either dead code or someone concatenating a literal.
    CONSTRAINT report_definition_filter_bound_ck
        CHECK (sql_predicate LIKE '%:%'),
    -- The engine binds the value under filter_key, so the predicate must use
    -- exactly that name. A mismatch is invisible in review and fails at run
    -- time with "no value supplied for parameter" — on one report, in
    -- production, only when someone happens to set that filter.
    CONSTRAINT report_definition_filter_param_name_ck
        CHECK (sql_predicate LIKE '%:' || filter_key || '%')
);

COMMENT ON COLUMN public.report_definition_filter.sql_predicate IS
    'Predicate fragment using a named parameter, e.g. "o.payment_type = :payment_type". The named parameter must match filter_key.';
COMMENT ON COLUMN public.report_definition_filter.options_source IS
    'Where the UI gets choices: a static enum list (enum:a,b,c) or a registered lookup key. Never raw SQL from a request.';

-- ---------------------------------------------------------------------
-- report_saved_view — user- or company-level saved configurations.
-- This one IS written from user input, which is why it stores a JSON payload
-- the engine validates against the definition rather than SQL.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_saved_view (
    saved_view_id  BIGSERIAL   PRIMARY KEY,
    company_id     INTEGER     NOT NULL,
    report_key     TEXT        NOT NULL,
    owner_user_id  INTEGER,
    view_name      VARCHAR(120) NOT NULL,
    config         JSONB       NOT NULL DEFAULT '{}'::jsonb,
    is_shared      BOOLEAN     NOT NULL DEFAULT FALSE,
    is_default     BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by     INTEGER,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_by     INTEGER,
    CONSTRAINT report_saved_view_company_fk
        FOREIGN KEY (company_id) REFERENCES public."Company" (id) ON DELETE CASCADE,
    CONSTRAINT report_saved_view_report_fk
        FOREIGN KEY (report_key) REFERENCES public.report_definition (report_key)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT report_saved_view_config_ck CHECK (jsonb_typeof(config) = 'object'),
    CONSTRAINT report_saved_view_name_ck CHECK (length(btrim(view_name)) > 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_report_saved_view_name
    ON public.report_saved_view (company_id, report_key, COALESCE(owner_user_id, -1), lower(btrim(view_name)));
CREATE INDEX IF NOT EXISTS idx_report_saved_view_lookup
    ON public.report_saved_view (company_id, report_key, owner_user_id);
-- At most one default per user per report.
CREATE UNIQUE INDEX IF NOT EXISTS uq_report_saved_view_default
    ON public.report_saved_view (company_id, report_key, COALESCE(owner_user_id, -1))
    WHERE is_default;

DROP TRIGGER IF EXISTS trg_report_saved_view_set_updated_at ON public.report_saved_view;
CREATE TRIGGER trg_report_saved_view_set_updated_at
BEFORE UPDATE ON public.report_saved_view
FOR EACH ROW EXECUTE PROCEDURE valueinsoft_set_updated_at();

-- ---------------------------------------------------------------------
-- report_execution_log — audit and performance.
--
-- No result payload is stored, only shape and timing: this table grows with
-- usage and must stay cheap. Filter values are hashed, not kept, so the log
-- cannot become a back door to tenant data.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_execution_log (
    execution_id     BIGSERIAL   PRIMARY KEY,
    company_id       INTEGER     NOT NULL,
    report_key       TEXT        NOT NULL,
    executed_by      VARCHAR(120),
    executed_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    scope_branch_ids INTEGER[]   NOT NULL DEFAULT '{}',
    scope_narrowed   BOOLEAN     NOT NULL DEFAULT FALSE,
    filter_hash      VARCHAR(64) NOT NULL,
    source_mode      TEXT        NOT NULL,
    view_mode        TEXT,
    row_count        INTEGER     NOT NULL DEFAULT 0,
    truncated        BOOLEAN     NOT NULL DEFAULT FALSE,
    duration_ms      INTEGER     NOT NULL DEFAULT 0,
    cache_hit        BOOLEAN     NOT NULL DEFAULT FALSE,
    outcome          TEXT        NOT NULL DEFAULT 'ok',
    error_code       VARCHAR(64),
    CONSTRAINT report_execution_log_outcome_ck
        CHECK (outcome IN ('ok', 'denied', 'error', 'timeout', 'truncated'))
);

COMMENT ON TABLE public.report_execution_log IS
    'Who ran what, how long it took, how many rows. Backs the ops.report_usage report and the Phase 2 latency budget. Stores no result data and no raw filter values.';

CREATE INDEX IF NOT EXISTS idx_report_execution_log_company_time
    ON public.report_execution_log (company_id, executed_at DESC);
CREATE INDEX IF NOT EXISTS idx_report_execution_log_report_time
    ON public.report_execution_log (report_key, executed_at DESC);
CREATE INDEX IF NOT EXISTS idx_report_execution_log_slow
    ON public.report_execution_log (duration_ms DESC, executed_at DESC)
    WHERE outcome <> 'ok' OR duration_ms > 3000;
