-- =====================================================================
-- Reporting Phase 1.6 (batch 3) — 14 more tier-1 reports.
--
-- Brings the seeded catalog to 36. The four still missing
-- (inventory.receipts, inventory.document_register, purchase.supplier_statement,
-- cash.shift_detail line view) all read inventory_document* / supplierReciepts,
-- which are not yet in the reporting test fixture — they are held back
-- deliberately so every seeded report stays covered by
-- ReportDefinitionExecutionIT rather than shipping unverified.
--
-- VERIFIED ENUMS (Service/finance/FinanceSetupService):
--   account_type    asset | liability | equity | revenue | expense   (lowercase)
--   normal_balance  debit | credit                                   (lowercase)
-- The P&L and balance sheet filter on these, so a case mismatch would
-- silently return an empty statement rather than an error.
-- =====================================================================

INSERT INTO public.report_definition
    (report_key, module_id, plan_module_id, capability_key, category, title_key, description_key,
     engine_type, data_source_mode, default_scope, min_plan_mode, default_view_mode,
     requires_date_range, max_range_days, default_row_limit, max_row_limit,
     cache_ttl_seconds, accuracy_note_key, sort_order)
VALUES
    ('sales.by_category',      'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.by_category.title', 'report.sales.by_category.description',
     'tabular', 'live', 'company', 'basic', 'chart', TRUE, 400, 500, 20000, 300, NULL, 17),
    ('sales.margin_by_product','pos', 'reporting_advanced', 'pos.reports.sales.view', 'sales',
     'report.sales.margin_by_product.title', 'report.sales.margin_by_product.description',
     'tabular', 'fact', 'company', 'standard', 'list', TRUE, 400, 500, 20000, 300,
     'report.note.margin_legacy_cost', 18),

    ('inventory.valuation',    'inventory', 'reporting_advanced', 'inventory.reports.valuation.view', 'inventory',
     'report.inventory.valuation.title', 'report.inventory.valuation.description',
     'tabular', 'live', 'company', 'standard', 'list', FALSE, 1100, 500, 20000, 300,
     'report.note.valuation_legacy_cost', 33),
    ('inventory.adjustments',  'inventory', 'reporting_core', 'inventory.reports.stock.view', 'inventory',
     'report.inventory.adjustments.title', 'report.inventory.adjustments.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 120, NULL, 34),

    ('finance.profit_loss',    'finance', 'reporting_core', 'finance.reports.statements.view', 'finance',
     'report.finance.profit_loss.title', 'report.finance.profit_loss.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 1100, 500, 20000, 300, NULL, 54),
    ('finance.balance_sheet',  'finance', 'reporting_core', 'finance.reports.statements.view', 'finance',
     'report.finance.balance_sheet.title', 'report.finance.balance_sheet.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 1100, 500, 20000, 300, NULL, 55),
    ('finance.journal_register','finance','reporting_core', 'finance.reports.statements.view', 'finance',
     'report.finance.journal_register.title', 'report.finance.journal_register.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 60, NULL, 56),
    ('finance.account_ledger', 'finance', 'reporting_core', 'finance.reports.statements.view', 'finance',
     'report.finance.account_ledger.title', 'report.finance.account_ledger.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 1100, 500, 20000, 60, NULL, 57),
    ('finance.aged_receivable','finance', 'reporting_core', 'finance.reports.receivables.view', 'receivables',
     'report.finance.aged_receivable.title', 'report.finance.aged_receivable.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 20000, 120, NULL, 58),
    ('finance.aged_payable',   'finance', 'reporting_core', 'finance.reports.payables.view', 'payables',
     'report.finance.aged_payable.title', 'report.finance.aged_payable.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 20000, 120, NULL, 59),

    ('ar.client_statement',    'finance', 'reporting_core', 'finance.reports.receivables.view', 'receivables',
     'report.ar.client_statement.title', 'report.ar.client_statement.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 20000, 60, NULL, 63),
    ('ar.aging_by_client',     'finance', 'reporting_core', 'finance.reports.receivables.view', 'receivables',
     'report.ar.aging_by_client.title', 'report.ar.aging_by_client.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 20000, 120, NULL, 64),

    ('client.register',        'clients', 'reporting_core', 'clients.reports.clients.view', 'sales',
     'report.client.register.title', 'report.client.register.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 20000, 300, NULL, 72),

    ('cash.shift_detail',      'finance', 'reporting_core', 'finance.reports.cash.view', 'cash',
     'report.cash.shift_detail.title', 'report.cash.shift_detail.description',
     'tabular', 'live', 'branch', 'basic', 'list', TRUE, 400, 500, 20000, 60, NULL, 63)
ON CONFLICT (report_key) DO UPDATE
SET module_id           = EXCLUDED.module_id,
    plan_module_id      = EXCLUDED.plan_module_id,
    capability_key      = EXCLUDED.capability_key,
    category            = EXCLUDED.category,
    title_key           = EXCLUDED.title_key,
    description_key     = EXCLUDED.description_key,
    data_source_mode    = EXCLUDED.data_source_mode,
    min_plan_mode       = EXCLUDED.min_plan_mode,
    default_view_mode   = EXCLUDED.default_view_mode,
    requires_date_range = EXCLUDED.requires_date_range,
    accuracy_note_key   = EXCLUDED.accuracy_note_key,
    sort_order          = EXCLUDED.sort_order,
    definition_version  = public.report_definition.definition_version + 1,
    updated_at          = NOW();

-- ---------------------------------------------------------------------
-- Sources
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_source
    (report_key, data_source_mode, from_sql, base_predicate, date_column, branch_column, branch_allows_null)
VALUES
    -- Category lives on the legacy per-branch catalog ("major"), not on the
    -- daily fact, so this one reads the view.
    ('sales.by_category', 'live',
     '{{schema}}.rpt_sales_order o '
     || 'JOIN {{schema}}.rpt_sales_order_line d ON d.branch_id = o.branch_id AND d."orderId" = o."orderId" '
     || 'LEFT JOIN {{schema}}.rpt_pos_product p ON p.branch_id = o.branch_id AND p."productId" = d."productId"',
     NULL, 'o.order_date', 'o.branch_id', FALSE),

    ('sales.margin_by_product', 'fact', '{{schema}}.rpt_fact_sales_line_daily f',
     'f.net_amount <> 0', 'f.sale_date', 'f.branch_id', FALSE),

    ('inventory.valuation', 'live',
     '{{schema}}.rpt_stock_balance b LEFT JOIN {{schema}}.rpt_product p ON p.product_id = b.product_id',
     'b.quantity <> 0', 'b.updated_at', 'b.branch_id', FALSE),

    -- Adjustments are derived from the movement ledger rather than from
    -- inventory_document: the ledger is the authoritative record and exists
    -- for every tenant, including those provisioned before the document
    -- lifecycle landed in V188.
    ('inventory.adjustments', 'live',
     '{{schema}}.rpt_stock_ledger l LEFT JOIN {{schema}}.rpt_product p ON p.product_id = l.product_id',
     'l.movement_type ILIKE ''%ADJUST%''', 'l.created_at', 'l.branch_id', FALSE),

    ('finance.profit_loss', 'live', '{{schema}}.rpt_gl_line g',
     'g.entry_status = ''posted'' AND g.account_type IN (''revenue'', ''expense'')',
     'g.gl_date', 'g.branch_id', TRUE),
    ('finance.balance_sheet', 'live', '{{schema}}.rpt_gl_line g',
     'g.entry_status = ''posted'' AND g.account_type IN (''asset'', ''liability'', ''equity'')',
     'g.gl_date', 'g.branch_id', TRUE),
    ('finance.journal_register', 'live', '{{schema}}.rpt_gl_line g',
     'g.entry_status = ''posted''', 'g.gl_date', 'g.branch_id', TRUE),
    ('finance.account_ledger', 'live', '{{schema}}.rpt_gl_line g',
     'g.entry_status = ''posted''', 'g.gl_date', 'g.branch_id', TRUE),

    ('finance.aged_receivable', 'live', '{{schema}}.rpt_ar_open_item i',
     'i.remaining_amount <> 0', 'i.document_date', 'i.branch_id', FALSE),
    ('finance.aged_payable', 'live', '{{schema}}.rpt_ap_open_item i',
     'i.remaining_amount <> 0', 'i.document_date', 'i.branch_id', FALSE),

    ('ar.client_statement', 'live',
     '{{schema}}.rpt_ar_open_item i LEFT JOIN {{schema}}.rpt_client c ON c.c_id = i.client_id',
     NULL, 'i.document_date', 'i.branch_id', FALSE),
    ('ar.aging_by_client', 'live',
     '{{schema}}.rpt_ar_open_item i LEFT JOIN {{schema}}.rpt_client c ON c.c_id = i.client_id',
     'i.remaining_amount <> 0', 'i.document_date', 'i.branch_id', FALSE),

    ('client.register', 'live', '{{schema}}.rpt_client c', NULL, 'c."registeredTime"', 'c."branchId"', FALSE),

    ('cash.shift_detail', 'live',
     '{{schema}}.rpt_shift s LEFT JOIN {{schema}}.rpt_shift_cash_movement m ON m.shift_id = s."PosSOID"',
     NULL, 's."ShiftStartTime"', 's."branchId"', FALSE)
ON CONFLICT (report_key, data_source_mode) DO UPDATE
SET from_sql           = EXCLUDED.from_sql,
    base_predicate     = EXCLUDED.base_predicate,
    date_column        = EXCLUDED.date_column,
    branch_column      = EXCLUDED.branch_column,
    branch_allows_null = EXCLUDED.branch_allows_null;

-- ---------------------------------------------------------------------
-- Fields
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_field
    (report_key, field_key, field_role, label_key, sql_expression, data_type, aggregation,
     display_format, is_default_group, is_default_measure, is_default_column, is_sortable,
     anomaly_enabled, sort_order)
VALUES
    -- sales.by_category -------------------------------------------------
    ('sales.by_category','category',   'dimension','field.category','COALESCE(p."major", ''Uncategorised'')','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('sales.by_category','branch_id',  'dimension','field.branch',  'o.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('sales.by_category','quantity',   'measure',  'field.quantity','d.quantity','integer','sum','number', FALSE,TRUE,TRUE,TRUE,TRUE,30),
    ('sales.by_category','line_total', 'measure',  'field.net',     'd.total','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- sales.margin_by_product -------------------------------------------
    ('sales.margin_by_product','product_id',  'dimension','field.product_id','f.product_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('sales.margin_by_product','product_name','attribute','field.product',   'MIN(f.product_name)','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,20),
    ('sales.margin_by_product','net_amount',  'measure',  'field.net',       'f.net_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,30),
    ('sales.margin_by_product','cost_amount', 'measure',  'field.cost',      'f.cost_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,FALSE,40),
    ('sales.margin_by_product','margin_amount','measure', 'field.margin',    'f.margin_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,50),
    -- Margin % must be computed from the SUMs, not averaged per row: the mean
    -- of per-row percentages is not the overall percentage.
    ('sales.margin_by_product','margin_pct',  'measure',  'field.margin_pct',
     'CASE WHEN SUM(f.net_amount) = 0 THEN NULL ELSE ROUND(100.0 * SUM(f.margin_amount) / SUM(f.net_amount), 2) END',
     'percent','max','percent', FALSE,TRUE,TRUE,TRUE,TRUE,60),

    -- inventory.valuation -----------------------------------------------
    ('inventory.valuation','major',       'dimension','field.category','COALESCE(p.major, ''Uncategorised'')','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('inventory.valuation','branch_id',   'dimension','field.branch',  'b.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('inventory.valuation','sku_count',   'measure',  'field.skus',    'b.product_id','integer','count_distinct','number', FALSE,TRUE,TRUE,TRUE,FALSE,30),
    ('inventory.valuation','on_hand',     'measure',  'field.on_hand', 'b.quantity','integer','sum','number', FALSE,TRUE,TRUE,TRUE,TRUE,40),
    ('inventory.valuation','stock_value', 'measure',  'field.value',   'b.quantity * COALESCE(p.buying_price,0)','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,50),
    ('inventory.valuation','retail_value','measure',  'field.retail_value','b.quantity * COALESCE(p.retail_price,0)','money','sum','money', FALSE,TRUE,TRUE,TRUE,FALSE,60),

    -- inventory.adjustments ----------------------------------------------
    ('inventory.adjustments','moved_at',    'dimension','field.datetime','l.created_at','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('inventory.adjustments','branch_id',   'dimension','field.branch',  'l.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('inventory.adjustments','product_name','dimension','field.product', 'p.product_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('inventory.adjustments','movement_type','dimension','field.movement','l.movement_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('inventory.adjustments','actor',       'dimension','field.actor',   'l.actor_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('inventory.adjustments','note',        'dimension','field.note',    'l.note','text',NULL,NULL, TRUE,FALSE,TRUE,FALSE,FALSE,60),
    ('inventory.adjustments','qty_delta',   'dimension','field.qty_delta','l.quantity_delta','integer',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('inventory.adjustments','net_change',  'measure',  'field.net_change','l.quantity_delta','integer','sum','number', FALSE,FALSE,TRUE,TRUE,TRUE,80),

    -- finance.profit_loss --------------------------------------------------
    ('finance.profit_loss','account_type','dimension','field.account_type','g.account_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.profit_loss','account_code','dimension','field.account_code','g.account_code','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.profit_loss','account_name','attribute','field.account',     'MIN(g.account_name)','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,30),
    -- natural_amount is already signed by the account's normal balance
    -- (V196), so revenue and expense both come out positive and the two
    -- sections read the way an accountant expects.
    ('finance.profit_loss','amount',      'measure',  'field.amount',      'g.natural_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- finance.balance_sheet ------------------------------------------------
    ('finance.balance_sheet','account_type','dimension','field.account_type','g.account_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.balance_sheet','account_code','dimension','field.account_code','g.account_code','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.balance_sheet','account_name','attribute','field.account',     'MIN(g.account_name)','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,30),
    ('finance.balance_sheet','amount',      'measure',  'field.balance',     'g.natural_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- finance.journal_register ---------------------------------------------
    ('finance.journal_register','journal_number','dimension','field.journal','g.journal_number','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.journal_register','gl_date',       'dimension','field.date',   'g.gl_date','date',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.journal_register','journal_type',  'dimension','field.type',   'g.journal_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('finance.journal_register','source_type',   'dimension','field.source', 'g.source_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('finance.journal_register','line_count',    'measure',  'field.lines',  'g.journal_line_id','integer','count','number', FALSE,TRUE,TRUE,TRUE,FALSE,50),
    ('finance.journal_register','total_debit',   'measure',  'field.debit',  'g.debit_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,FALSE,60),
    ('finance.journal_register','total_credit',  'measure',  'field.credit', 'g.credit_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,FALSE,70),

    -- finance.account_ledger -----------------------------------------------
    ('finance.account_ledger','gl_date',      'dimension','field.date',       'g.gl_date','date',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.account_ledger','journal_number','dimension','field.journal',   'g.journal_number','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.account_ledger','description',  'dimension','field.description','g.description','text',NULL,NULL, TRUE,FALSE,TRUE,FALSE,FALSE,30),
    ('finance.account_ledger','debit_amount', 'dimension','field.debit',      'g.debit_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('finance.account_ledger','credit_amount','dimension','field.credit',     'g.credit_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('finance.account_ledger','movement',     'measure',  'field.balance',    'g.natural_amount','money','sum','money', FALSE,FALSE,TRUE,TRUE,FALSE,60),

    -- finance.aged_receivable -----------------------------------------------
    ('finance.aged_receivable','aging_bucket','dimension','field.aging_bucket','i.aging_bucket','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.aged_receivable','branch_id',   'dimension','field.branch',      'i.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.aged_receivable','doc_count',   'measure',  'field.documents',   'i.open_item_id','integer','count_distinct','number', FALSE,TRUE,TRUE,TRUE,FALSE,30),
    ('finance.aged_receivable','outstanding', 'measure',  'field.outstanding', 'i.remaining_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- finance.aged_payable ---------------------------------------------------
    ('finance.aged_payable','aging_bucket','dimension','field.aging_bucket','i.aging_bucket','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.aged_payable','branch_id',   'dimension','field.branch',      'i.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.aged_payable','doc_count',   'measure',  'field.documents',   'i.open_item_id','integer','count_distinct','number', FALSE,TRUE,TRUE,TRUE,FALSE,30),
    ('finance.aged_payable','outstanding', 'measure',  'field.outstanding', 'i.remaining_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- ar.client_statement (document list) -------------------------------------
    ('ar.client_statement','document_date','dimension','field.date',       'i.document_date','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ar.client_statement','document_ref', 'dimension','field.document',   'i.document_ref','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('ar.client_statement','client_name',  'dimension','field.client',     'c."clientName"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('ar.client_statement','source_type',  'dimension','field.source',     'i.source_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('ar.client_statement','due_date',     'dimension','field.due_date',   'i.due_date','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('ar.client_statement','total_amount', 'dimension','field.total',      'i.total_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('ar.client_statement','settled_amount','dimension','field.settled',   'i.settled_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('ar.client_statement','remaining',    'dimension','field.outstanding','i.remaining_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,80),
    ('ar.client_statement','status',       'dimension','field.status',     'i.status','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,90),
    ('ar.client_statement','balance',      'measure',  'field.outstanding','i.remaining_amount','money','sum','money', FALSE,FALSE,TRUE,TRUE,FALSE,100),

    -- ar.aging_by_client -------------------------------------------------------
    ('ar.aging_by_client','client_id',   'dimension','field.client_id','i.client_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('ar.aging_by_client','client_name', 'attribute','field.client',   'MIN(c."clientName")','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,20),
    ('ar.aging_by_client','aging_bucket','dimension','field.aging_bucket','i.aging_bucket','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('ar.aging_by_client','outstanding', 'measure',  'field.outstanding','i.remaining_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),
    ('ar.aging_by_client','max_days_overdue','measure','field.days_overdue','i.days_overdue','integer','max','number', FALSE,TRUE,TRUE,TRUE,TRUE,50),

    -- client.register (document list) ------------------------------------------
    ('client.register','client_id',   'dimension','field.client_id','c.c_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('client.register','client_name', 'dimension','field.client',   'c."clientName"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('client.register','client_phone','dimension','field.phone',    'c."clientPhone"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('client.register','branch_id',   'dimension','field.branch',   'c."branchId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('client.register','registered_at','dimension','field.registered','c."registeredTime"','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('client.register','client_count','measure',  'field.clients',  'c.c_id','integer','count','number', FALSE,FALSE,TRUE,TRUE,FALSE,60),

    -- cash.shift_detail ---------------------------------------------------------
    ('cash.shift_detail','shift_id',     'dimension','field.shift',    's."PosSOID"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('cash.shift_detail','branch_id',    'dimension','field.branch',   's."branchId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('cash.shift_detail','started_at',   'dimension','field.started_at','s."ShiftStartTime"','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('cash.shift_detail','movement_type','dimension','field.movement', 'm.movement_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('cash.shift_detail','movement_count','measure', 'field.entries',  'm.movement_id','integer','count','number', FALSE,TRUE,TRUE,TRUE,FALSE,50),
    ('cash.shift_detail','movement_total','measure', 'field.total',    'm.amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,60)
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
    ('sales.by_category','category','filter.category','search','text',
     'p."major" ILIKE ''%'' || :category || ''%''', FALSE, NULL, NULL, 10),
    ('inventory.valuation','major','filter.category','search','text',
     'p.major ILIKE ''%'' || :major || ''%''', FALSE, NULL, NULL, 10),
    ('inventory.adjustments','actor','filter.actor','search','text',
     'l.actor_name ILIKE ''%'' || :actor || ''%''', FALSE, NULL, NULL, 10),
    ('finance.profit_loss','account_type','filter.account_type','select','text',
     'g.account_type = :account_type', FALSE, NULL, 'enum:revenue,expense', 10),
    ('finance.balance_sheet','account_type','filter.account_type','select','text',
     'g.account_type = :account_type', FALSE, NULL, 'enum:asset,liability,equity', 10),
    ('finance.journal_register','source_type','filter.source','search','text',
     'g.source_type ILIKE ''%'' || :source_type || ''%''', FALSE, NULL, NULL, 10),
    -- Required: an account ledger without an account is the general ledger,
    -- and running it unfiltered would scan every posted line in the company.
    ('finance.account_ledger','account_code','filter.account_code','search','text',
     'g.account_code = :account_code', TRUE, NULL, NULL, 10),
    ('finance.aged_receivable','aging_bucket','filter.aging_bucket','select','text',
     'i.aging_bucket = :aging_bucket', FALSE, NULL, 'enum:current,1-30,31-60,61-90,90+,unknown', 10),
    ('finance.aged_payable','aging_bucket','filter.aging_bucket','select','text',
     'i.aging_bucket = :aging_bucket', FALSE, NULL, 'enum:current,1-30,31-60,61-90,90+,unknown', 10),
    -- Required for the same reason: a "client statement" for every client at
    -- once is not a statement, it is an unbounded subledger dump.
    ('ar.client_statement','client_id','filter.client','search','integer',
     'i.client_id = :client_id', TRUE, NULL, NULL, 10),
    ('ar.aging_by_client','aging_bucket','filter.aging_bucket','select','text',
     'i.aging_bucket = :aging_bucket', FALSE, NULL, 'enum:current,1-30,31-60,61-90,90+,unknown', 10),
    ('client.register','client_name','filter.client','search','text',
     'c."clientName" ILIKE ''%'' || :client_name || ''%''', FALSE, NULL, NULL, 10),
    ('cash.shift_detail','shift_id','filter.shift','search','integer',
     's."PosSOID" = :shift_id', FALSE, NULL, NULL, 10)
ON CONFLICT (report_key, filter_key) DO UPDATE
SET label_key      = EXCLUDED.label_key,
    widget         = EXCLUDED.widget,
    data_type      = EXCLUDED.data_type,
    sql_predicate  = EXCLUDED.sql_predicate,
    is_required    = EXCLUDED.is_required,
    options_source = EXCLUDED.options_source,
    sort_order     = EXCLUDED.sort_order;
