-- =====================================================================
-- Reporting Phase 1.6 (first slice) — five definitions that exercise every
-- path through the engine before the remaining 35 tier-1 reports are seeded.
--
--   sales.summary            fact-table read, date grain
--   sales.by_product         fact-table read, product grain, margin measures
--   inventory.stock_on_hand  live view, no date range, join across two views
--   cash.shift_register      live view over a legacy camelCase branch column
--   ar.open_items            live view over the subledger, non-additive filter
--
-- If these five work, the engine works: everything else is more rows in these
-- same four tables.
--
-- COLUMN NAMES ARE NOT GUESSES. Each source below was checked against the
-- table that backs it:
--   rpt_fact_sales_line_daily  V197
--   rpt_stock_balance          inventory_branch_stock_balance (V34)
--   rpt_product                inventory_product (V34) — snake_case
--   rpt_shift                  "PosShiftPeriod" (DbCompany) — quoted camelCase,
--                              branch column is "branchId", NOT branch_id
--   rpt_ar_open_item           ar_open_item (V141) + aging enrichment (V196)
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. sales.summary
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition
    (report_key, module_id, plan_module_id, capability_key, category, title_key, description_key,
     engine_type, data_source_mode, default_scope, min_plan_mode, default_view_mode,
     supports_forecast, requires_date_range, max_range_days, default_row_limit, max_row_limit,
     cache_ttl_seconds, accuracy_note_key, sort_order)
VALUES
    ('sales.summary', 'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.summary.title', 'report.sales.summary.description',
     'tabular', 'fact', 'company', 'basic', 'chart',
     FALSE, TRUE, 400, 500, 20000, 300, NULL, 10),

    ('sales.by_product', 'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.by_product.title', 'report.sales.by_product.description',
     'tabular', 'fact', 'company', 'basic', 'list',
     FALSE, TRUE, 400, 500, 20000, 300, 'report.note.margin_legacy_cost', 20),

    ('inventory.stock_on_hand', 'inventory', 'reporting_core', 'inventory.reports.stock.view', 'inventory',
     'report.inventory.stock_on_hand.title', 'report.inventory.stock_on_hand.description',
     'tabular', 'live', 'company', 'basic', 'list',
     FALSE, FALSE, 400, 500, 20000, 120, NULL, 30),

    ('cash.shift_register', 'finance', 'reporting_core', 'finance.reports.cash.view', 'cash',
     'report.cash.shift_register.title', 'report.cash.shift_register.description',
     'tabular', 'live', 'branch', 'basic', 'list',
     FALSE, TRUE, 400, 500, 20000, 120, NULL, 40),

    ('ar.open_items', 'finance', 'reporting_core', 'finance.reports.receivables.view', 'receivables',
     'report.ar.open_items.title', 'report.ar.open_items.description',
     'tabular', 'live', 'company', 'basic', 'list',
     FALSE, FALSE, 1100, 500, 20000, 120, NULL, 50)
ON CONFLICT (report_key) DO UPDATE
SET module_id          = EXCLUDED.module_id,
    plan_module_id     = EXCLUDED.plan_module_id,
    capability_key     = EXCLUDED.capability_key,
    category           = EXCLUDED.category,
    title_key          = EXCLUDED.title_key,
    description_key    = EXCLUDED.description_key,
    engine_type        = EXCLUDED.engine_type,
    data_source_mode   = EXCLUDED.data_source_mode,
    default_scope      = EXCLUDED.default_scope,
    min_plan_mode      = EXCLUDED.min_plan_mode,
    default_view_mode  = EXCLUDED.default_view_mode,
    requires_date_range= EXCLUDED.requires_date_range,
    accuracy_note_key  = EXCLUDED.accuracy_note_key,
    sort_order         = EXCLUDED.sort_order,
    definition_version = public.report_definition.definition_version + 1,
    updated_at         = NOW();

-- ---------------------------------------------------------------------
-- Sources
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_source
    (report_key, data_source_mode, from_sql, base_predicate, date_column, branch_column)
VALUES
    -- sales.summary: fast path over the daily fact, exact path over the view.
    ('sales.summary', 'fact',
     '{{schema}}.rpt_fact_sales_line_daily f', NULL, 'f.sale_date', 'f.branch_id'),
    ('sales.summary', 'live',
     '{{schema}}.rpt_sales_order o', NULL, 'o.order_date', 'o.branch_id'),

    ('sales.by_product', 'fact',
     '{{schema}}.rpt_fact_sales_line_daily f', NULL, 'f.sale_date', 'f.branch_id'),

    -- Stock is a point-in-time balance, so there is no meaningful date filter;
    -- date_column is still required by the schema and simply goes unused
    -- because requires_date_range is FALSE.
    ('inventory.stock_on_hand', 'live',
     '{{schema}}.rpt_stock_balance b LEFT JOIN {{schema}}.rpt_product p ON p.product_id = b.product_id',
     'b.quantity <> 0', 'b.updated_at', 'b.branch_id'),

    -- "PosShiftPeriod" is legacy: quoted, camelCase, and its branch column is
    -- "branchId". The engine does not care, because the scope predicate binds
    -- to whatever branch_column says.
    ('cash.shift_register', 'live',
     '{{schema}}.rpt_shift s', NULL, 's."ShiftStartTime"', 's."branchId"'),

    ('ar.open_items', 'live',
     '{{schema}}.rpt_ar_open_item i LEFT JOIN {{schema}}.rpt_client c ON c.c_id = i.client_id',
     'i.remaining_amount <> 0', 'i.document_date', 'i.branch_id')
ON CONFLICT (report_key, data_source_mode) DO UPDATE
SET from_sql       = EXCLUDED.from_sql,
    base_predicate = EXCLUDED.base_predicate,
    date_column    = EXCLUDED.date_column,
    branch_column  = EXCLUDED.branch_column;

-- ---------------------------------------------------------------------
-- Fields
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_field
    (report_key, field_key, field_role, label_key, sql_expression, data_type, aggregation,
     display_format, is_default_group, is_default_measure, is_default_column, is_sortable,
     anomaly_enabled, drill_report_key, sort_order)
VALUES
    -- sales.summary ---------------------------------------------------
    ('sales.summary', 'sale_date',  'dimension', 'field.date',     'f.sale_date', 'date',   NULL, NULL, TRUE,  FALSE, TRUE, TRUE,  FALSE, NULL, 10),
    ('sales.summary', 'branch_id',  'dimension', 'field.branch',   'f.branch_id', 'integer',NULL, NULL, FALSE, FALSE, TRUE, TRUE,  FALSE, NULL, 20),
    ('sales.summary', 'payment_type','dimension','field.tender',   'f.payment_type','text', NULL, NULL, FALSE, FALSE, TRUE, TRUE,  FALSE, NULL, 30),
    ('sales.summary', 'cashier',    'dimension', 'field.cashier',  'f.cashier',   'text',   NULL, NULL, FALSE, FALSE, TRUE, TRUE,  FALSE, NULL, 40),
    ('sales.summary', 'order_count','measure',   'field.orders',   'f.order_count','integer','sum','number', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 50),
    ('sales.summary', 'gross_amount','measure',  'field.gross',    'f.gross_amount','money','sum','money',  FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 60),
    ('sales.summary', 'discount_amount','measure','field.discount','f.discount_amount','money','sum','money',FALSE,TRUE,TRUE,TRUE, TRUE, NULL, 70),
    ('sales.summary', 'net_amount', 'measure',   'field.net',      'f.net_amount','money',  'sum','money',  FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 80),
    ('sales.summary', 'margin_amount','measure', 'field.margin',   'f.margin_amount','money','sum','money', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 90),

    -- sales.by_product ------------------------------------------------
    -- product_name is an ATTRIBUTE, not a dimension: its expression is an
    -- aggregate so it rides along with the product_id grouping without
    -- changing the grain. A dimension expression must never be an aggregate —
    -- dimensions are added to GROUP BY by ordinal, and grouping by MIN(x) is
    -- a syntax error.
    ('sales.by_product', 'product_id',  'dimension','field.product_id',  'f.product_id',  'integer',NULL,NULL, TRUE,  FALSE, TRUE, TRUE, FALSE, NULL, 10),
    ('sales.by_product', 'product_name','attribute','field.product',     'MIN(f.product_name)','text',NULL,NULL,FALSE,FALSE,TRUE, FALSE,FALSE, NULL, 20),
    ('sales.by_product', 'branch_id',   'dimension','field.branch',      'f.branch_id',   'integer',NULL,NULL, FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 30),
    ('sales.by_product', 'quantity',    'measure',  'field.quantity',    'f.quantity',    'decimal','sum','number', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 40),
    ('sales.by_product', 'net_amount',  'measure',  'field.net',         'f.net_amount',  'money',  'sum','money',  FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 50),
    ('sales.by_product', 'cost_amount', 'measure',  'field.cost',        'f.cost_amount', 'money',  'sum','money',  FALSE, FALSE,TRUE, TRUE, FALSE,NULL, 60),
    ('sales.by_product', 'margin_amount','measure', 'field.margin',      'f.margin_amount','money', 'sum','money',  FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 70),

    -- inventory.stock_on_hand -----------------------------------------
    ('inventory.stock_on_hand', 'product_id',  'dimension','field.product_id','b.product_id','integer',NULL,NULL, TRUE,  FALSE, TRUE, TRUE, FALSE, NULL, 10),
    ('inventory.stock_on_hand', 'product_name','attribute','field.product',   'MIN(p.product_name)','text',NULL,NULL,FALSE,FALSE,TRUE,FALSE,FALSE,NULL, 20),
    ('inventory.stock_on_hand', 'major',       'dimension','field.category',  'p.major','text',       NULL,NULL, FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 30),
    ('inventory.stock_on_hand', 'branch_id',   'dimension','field.branch',    'b.branch_id','integer',NULL,NULL, FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 40),
    ('inventory.stock_on_hand', 'on_hand',     'measure',  'field.on_hand',   'b.quantity','integer','sum','number', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 50),
    ('inventory.stock_on_hand', 'reserved',    'measure',  'field.reserved',  'b.reserved_qty','integer','sum','number', FALSE, FALSE,TRUE, TRUE, FALSE,NULL, 60),
    ('inventory.stock_on_hand', 'free_to_use', 'measure',  'field.free',      'GREATEST(b.quantity - b.reserved_qty, 0)','integer','sum','number', FALSE, TRUE, TRUE, TRUE, FALSE, NULL, 70),
    ('inventory.stock_on_hand', 'stock_value', 'measure',  'field.value',     'b.quantity * COALESCE(p.buying_price, 0)','money','sum','money', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 80),

    -- cash.shift_register ---------------------------------------------
    -- A document list, not an aggregate: every column is a default group and
    -- no measure is default, so the compiler emits a plain SELECT with no
    -- GROUP BY. shift_count exists for callers who want a rollup by branch.
    ('cash.shift_register', 'shift_id',   'dimension','field.shift',      's."PosSOID"','integer',NULL,NULL, TRUE,  FALSE, TRUE, TRUE, FALSE, NULL, 10),
    ('cash.shift_register', 'branch_id',  'dimension','field.branch',     's."branchId"','integer',NULL,NULL,TRUE,  FALSE, TRUE, TRUE, FALSE, NULL, 20),
    ('cash.shift_register', 'started_at', 'dimension','field.started_at', 's."ShiftStartTime"','timestamp',NULL,'datetime', TRUE, FALSE, TRUE, TRUE, FALSE, NULL, 30),
    ('cash.shift_register', 'ended_at',   'dimension','field.ended_at',   's."ShiftEndTime"','timestamp',NULL,'datetime', TRUE, FALSE, TRUE, TRUE, FALSE, NULL, 40),
    ('cash.shift_register', 'is_open',    'dimension','field.is_open',    '(s."ShiftEndTime" IS NULL)','boolean',NULL,NULL, TRUE, FALSE, TRUE, TRUE, FALSE, NULL, 50),
    ('cash.shift_register', 'shift_count','measure',  'field.shifts',     's."PosSOID"','integer','count','number', FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 60),

    -- ar.open_items ---------------------------------------------------
    ('ar.open_items', 'client_id',    'dimension','field.client_id',   'i.client_id','integer',NULL,NULL, TRUE,  FALSE, TRUE, TRUE, FALSE, NULL, 10),
    ('ar.open_items', 'client_name',  'attribute','field.client',      'MIN(c."clientName")','text',NULL,NULL, FALSE, FALSE, TRUE, FALSE, FALSE, NULL, 20),
    ('ar.open_items', 'branch_id',    'dimension','field.branch',      'i.branch_id','integer',NULL,NULL, FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 30),
    ('ar.open_items', 'aging_bucket', 'dimension','field.aging_bucket','i.aging_bucket','text',NULL,NULL, FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 40),
    ('ar.open_items', 'status',       'dimension','field.status',      'i.status','text',NULL,NULL, FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 50),
    ('ar.open_items', 'item_count',   'measure',  'field.documents',   'i.open_item_id','integer','count_distinct','number', FALSE, TRUE, TRUE, TRUE, FALSE, NULL, 60),
    ('ar.open_items', 'total_amount', 'measure',  'field.total',       'i.total_amount','money','sum','money', FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 70),
    ('ar.open_items', 'settled_amount','measure', 'field.settled',     'i.settled_amount','money','sum','money', FALSE, FALSE, TRUE, TRUE, FALSE, NULL, 80),
    ('ar.open_items', 'outstanding',  'measure',  'field.outstanding', 'i.remaining_amount','money','sum','money', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 90),
    ('ar.open_items', 'max_days_overdue','measure','field.days_overdue','i.days_overdue','integer','max','number', FALSE, TRUE, TRUE, TRUE, TRUE, NULL, 100)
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
--
-- Every predicate binds a named parameter matching its filter_key; the
-- report_definition_filter_bound_ck constraint enforces that a predicate
-- without a placeholder cannot be inserted at all.
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_filter
    (report_key, filter_key, label_key, widget, data_type, sql_predicate,
     is_required, default_value, options_source, sort_order)
VALUES
    ('sales.summary', 'payment_type', 'filter.tender', 'select', 'text',
     'f.payment_type = :payment_type', FALSE, NULL, 'enum:cash,card,wallet,receivable,other', 10),
    ('sales.summary', 'cashier', 'filter.cashier', 'search', 'text',
     'f.cashier ILIKE ''%'' || :cashier || ''%''', FALSE, NULL, NULL, 20),

    ('sales.by_product', 'product_id', 'filter.product', 'search', 'integer',
     'f.product_id = :product_id', FALSE, NULL, NULL, 10),
    ('sales.by_product', 'min_quantity', 'filter.min_quantity', 'number_range', 'decimal',
     'f.quantity >= :min_quantity', FALSE, NULL, NULL, 20),

    ('inventory.stock_on_hand', 'major', 'filter.category', 'search', 'text',
     'p.major ILIKE ''%'' || :major || ''%''', FALSE, NULL, NULL, 10),
    ('inventory.stock_on_hand', 'product_name', 'filter.product', 'search', 'text',
     'p.product_name ILIKE ''%'' || :product_name || ''%''', FALSE, NULL, NULL, 20),

    ('cash.shift_register', 'open_only', 'filter.open_only', 'toggle', 'boolean',
     '(:open_only = FALSE OR s."ShiftEndTime" IS NULL)', FALSE, 'false', NULL, 10),

    ('ar.open_items', 'aging_bucket', 'filter.aging_bucket', 'select', 'text',
     'i.aging_bucket = :aging_bucket', FALSE, NULL, 'enum:current,1-30,31-60,61-90,90+,unknown', 10),
    ('ar.open_items', 'client_id', 'filter.client', 'search', 'integer',
     'i.client_id = :client_id', FALSE, NULL, NULL, 20),
    ('ar.open_items', 'overdue_only', 'filter.overdue_only', 'toggle', 'boolean',
     '(:overdue_only = FALSE OR i.days_overdue > 0)', FALSE, 'false', NULL, 30)
ON CONFLICT (report_key, filter_key) DO UPDATE
SET label_key      = EXCLUDED.label_key,
    widget         = EXCLUDED.widget,
    data_type      = EXCLUDED.data_type,
    sql_predicate  = EXCLUDED.sql_predicate,
    is_required    = EXCLUDED.is_required,
    default_value  = EXCLUDED.default_value,
    options_source = EXCLUDED.options_source,
    sort_order     = EXCLUDED.sort_order;
