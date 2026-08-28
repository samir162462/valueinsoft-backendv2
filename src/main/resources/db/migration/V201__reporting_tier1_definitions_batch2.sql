-- =====================================================================
-- Reporting Phase 1.6 (batch 2) — 17 more tier-1 reports.
--
-- Every column referenced below was checked against the table that backs it.
-- Two families need care and are called out where they appear:
--
--   money columns  "Expenses".amount, "FixArea".fees, "ClientReceipts".amount
--                  and "supplierReciepts".* are PostgreSQL `money`. SUM(money)
--                  returns money, which the JDBC layer surfaces as a locale
--                  formatted string. Every one is cast ::numeric here.
--
--   NULL branches  General ledger lines carry branch_id = NULL for
--                  company-level journals. Those sources set
--                  branch_allows_null so the engine admits them for a
--                  company-wide grant and hides them from a branch-scoped one.
--                  A plain IN would drop them and understate every total.
-- =====================================================================

-- Company-level rows: NULL branch is real data, not missing data.
ALTER TABLE public.report_definition_source
    ADD COLUMN IF NOT EXISTS branch_allows_null BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN public.report_definition_source.branch_allows_null IS
    'TRUE when a NULL branch means "company level" (general ledger). The engine includes those rows only for a company-wide grant.';

-- ---------------------------------------------------------------------
-- Definitions
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition
    (report_key, module_id, plan_module_id, capability_key, category, title_key, description_key,
     engine_type, data_source_mode, default_scope, min_plan_mode, default_view_mode,
     requires_date_range, max_range_days, default_row_limit, max_row_limit,
     cache_ttl_seconds, accuracy_note_key, sort_order)
VALUES
    -- Sales -----------------------------------------------------------
    ('sales.by_branch',       'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.by_branch.title', 'report.sales.by_branch.description',
     'tabular', 'fact', 'company', 'basic', 'chart', TRUE, 400, 500, 20000, 300, NULL, 11),
    ('sales.by_cashier',      'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.by_cashier.title', 'report.sales.by_cashier.description',
     'tabular', 'fact', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 300, NULL, 12),
    ('sales.by_payment_type', 'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.by_payment_type.title', 'report.sales.by_payment_type.description',
     'tabular', 'fact', 'company', 'basic', 'chart', TRUE, 400, 500, 20000, 300, NULL, 13),
    ('sales.by_hour',         'pos', 'reporting_advanced', 'pos.reports.sales.view', 'sales',
     'report.sales.by_hour.title', 'report.sales.by_hour.description',
     'tabular', 'live', 'company', 'standard', 'chart', TRUE, 92, 500, 20000, 300, NULL, 14),
    ('sales.order_register',  'pos', 'reporting_core', 'pos.reports.sales.view', 'sales',
     'report.sales.order_register.title', 'report.sales.order_register.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 92, 500, 20000, 60, NULL, 15),
    ('sales.line_detail',     'pos', 'reporting_advanced', 'pos.reports.sales.view', 'sales',
     'report.sales.line_detail.title', 'report.sales.line_detail.description',
     'tabular', 'live', 'company', 'standard', 'list', TRUE, 92, 500, 20000, 60, NULL, 16),

    -- Inventory -------------------------------------------------------
    ('inventory.stock_ledger', 'inventory', 'reporting_core', 'inventory.reports.stock.view', 'inventory',
     'report.inventory.stock_ledger.title', 'report.inventory.stock_ledger.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 60, NULL, 31),
    ('inventory.damages',      'inventory', 'reporting_core', 'inventory.reports.stock.view', 'inventory',
     'report.inventory.damages.title', 'report.inventory.damages.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 300, NULL, 32),

    -- Serialized ------------------------------------------------------
    ('serial.unit_register',   'inventory', 'reporting_advanced', 'inventory.reports.serial.view', 'inventory',
     'report.serial.unit_register.title', 'report.serial.unit_register.description',
     'tabular', 'live', 'company', 'standard', 'list', FALSE, 1100, 500, 20000, 120, NULL, 35),

    -- Purchasing ------------------------------------------------------
    ('purchase.summary',       'suppliers', 'reporting_core', 'suppliers.reports.purchasing.view', 'purchasing',
     'report.purchase.summary.title', 'report.purchase.summary.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 300, NULL, 41),
    ('purchase.by_product',    'suppliers', 'reporting_core', 'suppliers.reports.purchasing.view', 'purchasing',
     'report.purchase.by_product.title', 'report.purchase.by_product.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 300, NULL, 42),
    ('purchase.supplier_aging','suppliers', 'reporting_core', 'suppliers.reports.purchasing.view', 'payables',
     'report.purchase.supplier_aging.title', 'report.purchase.supplier_aging.description',
     'tabular', 'live', 'company', 'basic', 'list', FALSE, 1100, 500, 20000, 120, NULL, 43),

    -- Finance ---------------------------------------------------------
    ('finance.trial_balance',  'finance', 'reporting_core', 'finance.reports.statements.view', 'finance',
     'report.finance.trial_balance.title', 'report.finance.trial_balance.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 1100, 500, 20000, 300, NULL, 51),
    ('finance.general_ledger', 'finance', 'reporting_core', 'finance.reports.statements.view', 'finance',
     'report.finance.general_ledger.title', 'report.finance.general_ledger.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 60, NULL, 52),
    ('finance.expenses',       'finance', 'reporting_core', 'finance.reports.expenses.view', 'finance',
     'report.finance.expenses.title', 'report.finance.expenses.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 300, NULL, 53),

    -- Cash ------------------------------------------------------------
    ('cash.movements',         'finance', 'reporting_core', 'finance.reports.cash.view', 'cash',
     'report.cash.movements.title', 'report.cash.movements.description',
     'tabular', 'live', 'branch', 'basic', 'list', TRUE, 400, 500, 20000, 60, NULL, 61),
    ('cash.unclosed_shifts',   'finance', 'reporting_core', 'finance.reports.cash.view', 'cash',
     'report.cash.unclosed_shifts.title', 'report.cash.unclosed_shifts.description',
     'tabular', 'live', 'branch', 'basic', 'list', FALSE, 1100, 500, 20000, 30, NULL, 62),

    -- Clients ---------------------------------------------------------
    ('client.top_clients',     'clients', 'reporting_core', 'clients.reports.clients.view', 'sales',
     'report.client.top_clients.title', 'report.client.top_clients.description',
     'tabular', 'live', 'company', 'basic', 'list', TRUE, 400, 500, 20000, 300, NULL, 71)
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
    max_range_days      = EXCLUDED.max_range_days,
    sort_order          = EXCLUDED.sort_order,
    definition_version  = public.report_definition.definition_version + 1,
    updated_at          = NOW();

-- ---------------------------------------------------------------------
-- Sources
-- ---------------------------------------------------------------------
INSERT INTO public.report_definition_source
    (report_key, data_source_mode, from_sql, base_predicate, date_column, branch_column, branch_allows_null)
VALUES
    ('sales.by_branch',       'fact', '{{schema}}.rpt_fact_sales_line_daily f', NULL, 'f.sale_date', 'f.branch_id', FALSE),
    ('sales.by_cashier',      'fact', '{{schema}}.rpt_fact_sales_line_daily f', NULL, 'f.sale_date', 'f.branch_id', FALSE),
    ('sales.by_payment_type', 'fact', '{{schema}}.rpt_fact_sales_line_daily f', NULL, 'f.sale_date', 'f.branch_id', FALSE),

    -- Hour-of-day is lost in the daily fact, so this one must read the view.
    ('sales.by_hour',         'live', '{{schema}}.rpt_sales_order o', NULL, 'o.order_date', 'o.branch_id', FALSE),
    ('sales.order_register',  'live', '{{schema}}.rpt_sales_order o LEFT JOIN {{schema}}.rpt_client c ON c.c_id = o."clientId"',
     NULL, 'o.order_date', 'o.branch_id', FALSE),
    ('sales.line_detail',     'live',
     '{{schema}}.rpt_sales_order o JOIN {{schema}}.rpt_sales_order_line d ON d.branch_id = o.branch_id AND d."orderId" = o."orderId"',
     NULL, 'o.order_date', 'o.branch_id', FALSE),

    ('inventory.stock_ledger','live', '{{schema}}.rpt_stock_ledger l LEFT JOIN {{schema}}.rpt_product p ON p.product_id = l.product_id',
     NULL, 'l.created_at', 'l.branch_id', FALSE),
    ('inventory.damages',     'live', '{{schema}}.rpt_damaged_item d', NULL, 'd."Time"', 'd."branchId"', FALSE),

    ('serial.unit_register',  'live', '{{schema}}.rpt_product_unit u LEFT JOIN {{schema}}.rpt_product p ON p.product_id = u.product_id',
     NULL, 'u.received_at', 'u.branch_id', FALSE),

    ('purchase.summary',      'live', '{{schema}}.rpt_purchase_transaction tx', NULL, 'tx."time"', 'tx.branch_id', FALSE),
    ('purchase.by_product',   'live', '{{schema}}.rpt_purchase_transaction tx LEFT JOIN {{schema}}.rpt_pos_product p ON p.branch_id = tx.branch_id AND p."productId" = tx."productId"',
     NULL, 'tx."time"', 'tx.branch_id', FALSE),
    ('purchase.supplier_aging','live','{{schema}}.rpt_ap_open_item i', 'i.remaining_amount <> 0', 'i.document_date', 'i.branch_id', FALSE),

    -- The three GL-backed reports admit company-level (NULL branch) rows.
    ('finance.trial_balance', 'live', '{{schema}}.rpt_gl_line g', 'g.entry_status = ''posted''', 'g.gl_date', 'g.branch_id', TRUE),
    ('finance.general_ledger','live', '{{schema}}.rpt_gl_line g', 'g.entry_status = ''posted''', 'g.gl_date', 'g.branch_id', TRUE),
    ('finance.expenses',      'live', '{{schema}}.rpt_expense e', NULL, 'e."time"', 'e."branchId"', FALSE),

    ('cash.movements',        'live', '{{schema}}.rpt_shift_cash_movement m', NULL, 'm.created_at', 'm.branch_id', FALSE),
    ('cash.unclosed_shifts',  'live', '{{schema}}.rpt_shift s', 's."ShiftEndTime" IS NULL', 's."ShiftStartTime"', 's."branchId"', FALSE),

    ('client.top_clients',    'live', '{{schema}}.rpt_sales_order o JOIN {{schema}}.rpt_client c ON c.c_id = o."clientId"',
     'o."clientId" IS NOT NULL AND o."clientId" > 0', 'o.order_date', 'o.branch_id', FALSE)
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
    -- sales.by_branch --------------------------------------------------
    ('sales.by_branch', 'branch_id',   'dimension','field.branch',  'f.branch_id',   'integer',NULL,NULL, TRUE, FALSE,TRUE,TRUE, FALSE,10),
    ('sales.by_branch', 'order_count', 'measure',  'field.orders',  'f.order_count', 'integer','sum','number',FALSE,TRUE,TRUE,TRUE,TRUE,20),
    ('sales.by_branch', 'net_amount',  'measure',  'field.net',     'f.net_amount',  'money',  'sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,30),
    ('sales.by_branch', 'margin_amount','measure', 'field.margin',  'f.margin_amount','money', 'sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- sales.by_cashier -------------------------------------------------
    ('sales.by_cashier','cashier',     'dimension','field.cashier', 'f.cashier',     'text',   NULL,NULL, TRUE, FALSE,TRUE,TRUE, FALSE,10),
    ('sales.by_cashier','branch_id',   'dimension','field.branch',  'f.branch_id',   'integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE, FALSE,20),
    ('sales.by_cashier','order_count', 'measure',  'field.orders',  'f.order_count', 'integer','sum','number',FALSE,TRUE,TRUE,TRUE,TRUE,30),
    ('sales.by_cashier','net_amount',  'measure',  'field.net',     'f.net_amount',  'money',  'sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),
    ('sales.by_cashier','discount_amount','measure','field.discount','f.discount_amount','money','sum','money',FALSE,TRUE,TRUE,TRUE,TRUE,50),
    ('sales.by_cashier','margin_amount','measure', 'field.margin',  'f.margin_amount','money', 'sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,60),

    -- sales.by_payment_type --------------------------------------------
    ('sales.by_payment_type','payment_type','dimension','field.tender','f.payment_type','text',NULL,NULL, TRUE, FALSE,TRUE,TRUE,FALSE,10),
    ('sales.by_payment_type','branch_id',   'dimension','field.branch','f.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('sales.by_payment_type','order_count', 'measure',  'field.orders','f.order_count','integer','sum','number',FALSE,TRUE,TRUE,TRUE,TRUE,30),
    ('sales.by_payment_type','net_amount',  'measure',  'field.net',   'f.net_amount','money','sum','money',   FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- sales.by_hour ----------------------------------------------------
    ('sales.by_hour','hour_of_day','dimension','field.hour',    'EXTRACT(HOUR FROM o."orderTime")::int','integer',NULL,NULL, TRUE, FALSE,TRUE,TRUE,FALSE,10),
    ('sales.by_hour','weekday',    'dimension','field.weekday', 'EXTRACT(ISODOW FROM o."orderTime")::int','integer',NULL,NULL,FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('sales.by_hour','branch_id',  'dimension','field.branch',  'o.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('sales.by_hour','order_count','measure',  'field.orders',  'o."orderId"','integer','count','number', FALSE,TRUE,TRUE,TRUE,TRUE,40),
    ('sales.by_hour','net_amount', 'measure',  'field.net',     'o.net_amount','money','sum','money',      FALSE,TRUE,TRUE,TRUE,TRUE,50),
    ('sales.by_hour','avg_basket', 'measure',  'field.avg_basket','o.net_amount','money','avg','money',    FALSE,TRUE,TRUE,TRUE,FALSE,60),

    -- sales.order_register (document list: every column a default group) --
    ('sales.order_register','order_id',    'dimension','field.order',   'o."orderId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('sales.order_register','order_time',  'dimension','field.datetime','o."orderTime"','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('sales.order_register','branch_id',   'dimension','field.branch',  'o.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('sales.order_register','client_name', 'dimension','field.client',  'COALESCE(c."clientName", o."clientName")','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('sales.order_register','payment_type','dimension','field.tender',  'o.payment_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('sales.order_register','cashier',     'dimension','field.cashier', 'o."salesUser"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('sales.order_register','receipt_no',  'dimension','field.receipt', 'o."receipt_number"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('sales.order_register','net_amount',  'dimension','field.net',     'o.net_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,80),
    ('sales.order_register','order_total', 'measure',  'field.net',     'o.net_amount','money','sum','money', FALSE,FALSE,TRUE,TRUE,FALSE,90),

    -- sales.line_detail ------------------------------------------------
    ('sales.line_detail','order_id',   'dimension','field.order',   'o."orderId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('sales.line_detail','order_time', 'dimension','field.datetime','o."orderTime"','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('sales.line_detail','branch_id',  'dimension','field.branch',  'o.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('sales.line_detail','item_name',  'dimension','field.product', 'd."itemName"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('sales.line_detail','quantity',   'dimension','field.quantity','d.quantity','integer',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('sales.line_detail','price',      'dimension','field.price',   'd.price','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('sales.line_detail','line_total', 'dimension','field.total',   'd.total','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('sales.line_detail','line_sum',   'measure',  'field.total',   'd.total','money','sum','money', FALSE,FALSE,TRUE,TRUE,FALSE,80),

    -- inventory.stock_ledger -------------------------------------------
    ('inventory.stock_ledger','moved_at',    'dimension','field.datetime','l.created_at','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('inventory.stock_ledger','branch_id',   'dimension','field.branch',  'l.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('inventory.stock_ledger','product_name','dimension','field.product', 'p.product_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('inventory.stock_ledger','movement_type','dimension','field.movement','l.movement_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('inventory.stock_ledger','reference',   'dimension','field.reference','l.reference_type || '' '' || COALESCE(l.reference_id, '''')','text',NULL,NULL, TRUE,FALSE,TRUE,FALSE,FALSE,50),
    ('inventory.stock_ledger','actor',       'dimension','field.actor',   'l.actor_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('inventory.stock_ledger','qty_delta',   'dimension','field.qty_delta','l.quantity_delta','integer',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('inventory.stock_ledger','net_change',  'measure',  'field.net_change','l.quantity_delta','integer','sum','number', FALSE,FALSE,TRUE,TRUE,FALSE,80),

    -- inventory.damages ------------------------------------------------
    ('inventory.damages','product_name','dimension','field.product','d."ProductName"','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('inventory.damages','reason',      'dimension','field.reason', 'd."Reason"','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('inventory.damages','branch_id',   'dimension','field.branch', 'd."branchId"','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('inventory.damages','damaged_qty', 'measure',  'field.quantity','d.quantity','integer','sum','number', FALSE,TRUE,TRUE,TRUE,TRUE,40),
    ('inventory.damages','damaged_value','measure', 'field.value',  'COALESCE(d."AmountTP",0)','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,50),

    -- serial.unit_register ---------------------------------------------
    ('serial.unit_register','unit_identifier','dimension','field.imei',   'u.unit_identifier','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('serial.unit_register','product_name',   'dimension','field.product','p.product_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('serial.unit_register','branch_id',      'dimension','field.branch', 'u.branch_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('serial.unit_register','status',         'dimension','field.status', 'u.status','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('serial.unit_register','condition_code', 'dimension','field.condition','u.condition_code','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('serial.unit_register','received_at',    'dimension','field.received','u.received_at','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('serial.unit_register','days_in_stock',  'dimension','field.days_in_stock','(CURRENT_DATE - u.received_at::date)','integer',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('serial.unit_register','unit_count',     'measure',  'field.units',  'u.product_unit_id','integer','count','number', FALSE,FALSE,TRUE,TRUE,FALSE,80),

    -- purchase.summary -------------------------------------------------
    ('purchase.summary','supplier_id',  'dimension','field.supplier_id','tx."supplierId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('purchase.summary','branch_id',    'dimension','field.branch',     'tx.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('purchase.summary','trans_type',   'dimension','field.type',       'tx."transactionType"','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('purchase.summary','trans_count',  'measure',  'field.transactions','tx."transId"','integer','count','number', FALSE,TRUE,TRUE,TRUE,FALSE,40),
    ('purchase.summary','items',        'measure',  'field.quantity',   'tx."NumItems"','integer','sum','number', FALSE,TRUE,TRUE,TRUE,FALSE,50),
    ('purchase.summary','total_value',  'measure',  'field.total',      'tx."transTotal"','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,60),
    ('purchase.summary','outstanding',  'measure',  'field.outstanding','tx."RemainingAmount"','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,70),

    -- purchase.by_product ----------------------------------------------
    ('purchase.by_product','product_id',  'dimension','field.product_id','tx."productId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('purchase.by_product','product_name','attribute','field.product',   'MIN(p."productName")','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,20),
    ('purchase.by_product','items',       'measure',  'field.quantity',  'tx."NumItems"','integer','sum','number', FALSE,TRUE,TRUE,TRUE,FALSE,30),
    ('purchase.by_product','total_value', 'measure',  'field.total',     'tx."transTotal"','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),

    -- purchase.supplier_aging ------------------------------------------
    ('purchase.supplier_aging','supplier_id', 'dimension','field.supplier_id','i.supplier_id','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('purchase.supplier_aging','aging_bucket','dimension','field.aging_bucket','i.aging_bucket','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('purchase.supplier_aging','doc_count',   'measure',  'field.documents','i.open_item_id','integer','count_distinct','number', FALSE,TRUE,TRUE,TRUE,FALSE,30),
    ('purchase.supplier_aging','outstanding', 'measure',  'field.outstanding','i.remaining_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,40),
    ('purchase.supplier_aging','max_days_overdue','measure','field.days_overdue','i.days_overdue','integer','max','number', FALSE,TRUE,TRUE,TRUE,TRUE,50),

    -- finance.trial_balance --------------------------------------------
    ('finance.trial_balance','account_code','dimension','field.account_code','g.account_code','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.trial_balance','account_name','attribute','field.account',     'MIN(g.account_name)','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,20),
    ('finance.trial_balance','account_type','dimension','field.account_type','g.account_type','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('finance.trial_balance','total_debit', 'measure',  'field.debit',       'g.debit_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,FALSE,40),
    ('finance.trial_balance','total_credit','measure',  'field.credit',      'g.credit_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,FALSE,50),
    ('finance.trial_balance','balance',     'measure',  'field.balance',     'g.natural_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,60),

    -- finance.general_ledger -------------------------------------------
    ('finance.general_ledger','gl_date',     'dimension','field.date',       'g.gl_date','date',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.general_ledger','journal_number','dimension','field.journal',  'g.journal_number','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.general_ledger','account_code','dimension','field.account_code','g.account_code','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('finance.general_ledger','account_name','dimension','field.account',    'g.account_name','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('finance.general_ledger','source_type', 'dimension','field.source',     'g.source_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,50),
    ('finance.general_ledger','debit_amount','dimension','field.debit',      'g.debit_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,60),
    ('finance.general_ledger','credit_amount','dimension','field.credit',    'g.credit_amount','money',NULL,'money', TRUE,FALSE,TRUE,TRUE,FALSE,70),
    ('finance.general_ledger','line_debit',  'measure',  'field.debit',      'g.debit_amount','money','sum','money', FALSE,FALSE,TRUE,TRUE,FALSE,80),

    -- finance.expenses (money cast) ------------------------------------
    ('finance.expenses','expense_type','dimension','field.type',   'e.type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('finance.expenses','expense_name','dimension','field.name',   'e.name','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('finance.expenses','branch_id',   'dimension','field.branch', 'e."branchId"','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('finance.expenses','entry_count', 'measure',  'field.entries','e."eId"','integer','count','number', FALSE,TRUE,TRUE,TRUE,FALSE,40),
    ('finance.expenses','total_amount','measure',  'field.total',  'e.amount::numeric','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,50),

    -- cash.movements ----------------------------------------------------
    ('cash.movements','movement_type','dimension','field.movement','m.movement_type','text',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('cash.movements','branch_id',    'dimension','field.branch',  'm.branch_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,20),
    ('cash.movements','shift_id',     'dimension','field.shift',   'm.shift_id','integer',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,30),
    ('cash.movements','actor',        'dimension','field.actor',   'm.actor_user_id','text',NULL,NULL, FALSE,FALSE,TRUE,TRUE,FALSE,40),
    ('cash.movements','movement_count','measure', 'field.entries', 'm.movement_id','integer','count','number', FALSE,TRUE,TRUE,TRUE,FALSE,50),
    ('cash.movements','total_amount', 'measure',  'field.total',   'm.amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,60),

    -- cash.unclosed_shifts ----------------------------------------------
    ('cash.unclosed_shifts','shift_id',  'dimension','field.shift',     's."PosSOID"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('cash.unclosed_shifts','branch_id', 'dimension','field.branch',    's."branchId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,20),
    ('cash.unclosed_shifts','started_at','dimension','field.started_at','s."ShiftStartTime"','timestamp',NULL,'datetime', TRUE,FALSE,TRUE,TRUE,FALSE,30),
    ('cash.unclosed_shifts','hours_open','dimension','field.hours_open','ROUND(EXTRACT(EPOCH FROM (NOW() - s."ShiftStartTime")) / 3600.0, 1)','decimal',NULL,'number', TRUE,FALSE,TRUE,TRUE,FALSE,40),
    ('cash.unclosed_shifts','open_count','measure',  'field.shifts',    's."PosSOID"','integer','count','number', FALSE,FALSE,TRUE,TRUE,FALSE,50),

    -- client.top_clients -------------------------------------------------
    ('client.top_clients','client_id',   'dimension','field.client_id','o."clientId"','integer',NULL,NULL, TRUE,FALSE,TRUE,TRUE,FALSE,10),
    ('client.top_clients','client_name', 'attribute','field.client',   'MIN(c."clientName")','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,20),
    ('client.top_clients','client_phone','attribute','field.phone',    'MIN(c."clientPhone")','text',NULL,NULL, FALSE,FALSE,TRUE,FALSE,FALSE,30),
    ('client.top_clients','order_count', 'measure',  'field.orders',   'o."orderId"','integer','count_distinct','number', FALSE,TRUE,TRUE,TRUE,FALSE,40),
    ('client.top_clients','net_amount',  'measure',  'field.net',      'o.net_amount','money','sum','money', FALSE,TRUE,TRUE,TRUE,TRUE,50)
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
    ('sales.by_cashier','cashier','filter.cashier','search','text',
     'f.cashier ILIKE ''%'' || :cashier || ''%''', FALSE, NULL, NULL, 10),
    ('sales.order_register','payment_type','filter.tender','select','text',
     'o.payment_type = :payment_type', FALSE, NULL, 'enum:cash,card,wallet,receivable,other', 10),
    ('sales.order_register','cashier','filter.cashier','search','text',
     'o."salesUser" ILIKE ''%'' || :cashier || ''%''', FALSE, NULL, NULL, 20),
    ('sales.line_detail','item_name','filter.product','search','text',
     'd."itemName" ILIKE ''%'' || :item_name || ''%''', FALSE, NULL, NULL, 10),
    ('inventory.stock_ledger','movement_type','filter.movement','search','text',
     'l.movement_type ILIKE ''%'' || :movement_type || ''%''', FALSE, NULL, NULL, 10),
    ('inventory.damages','reason','filter.reason','search','text',
     'd."Reason" ILIKE ''%'' || :reason || ''%''', FALSE, NULL, NULL, 10),
    ('serial.unit_register','status','filter.status','select','text',
     'u.status = :status', FALSE, NULL,
     'enum:AVAILABLE,RESERVED,SOLD,RETURNED,DAMAGED,LOST,TRANSFERRED,UNDER_REPAIR', 10),
    ('serial.unit_register','unit_identifier','filter.imei','search','text',
     'u.unit_identifier ILIKE ''%'' || :unit_identifier || ''%''', FALSE, NULL, NULL, 20),
    ('purchase.summary','supplier_id','filter.supplier','search','integer',
     'tx."supplierId" = :supplier_id', FALSE, NULL, NULL, 10),
    ('purchase.supplier_aging','aging_bucket','filter.aging_bucket','select','text',
     'i.aging_bucket = :aging_bucket', FALSE, NULL, 'enum:current,1-30,31-60,61-90,90+,unknown', 10),
    ('finance.trial_balance','account_type','filter.account_type','select','text',
     'g.account_type = :account_type', FALSE, NULL, 'enum:asset,liability,equity,revenue,expense', 10),
    ('finance.general_ledger','account_code','filter.account_code','search','text',
     'g.account_code = :account_code', FALSE, NULL, NULL, 10),
    ('finance.general_ledger','source_type','filter.source','search','text',
     'g.source_type ILIKE ''%'' || :source_type || ''%''', FALSE, NULL, NULL, 20),
    ('finance.expenses','expense_type','filter.type','search','text',
     'e.type ILIKE ''%'' || :expense_type || ''%''', FALSE, NULL, NULL, 10),
    ('cash.movements','movement_type','filter.movement','select','text',
     'm.movement_type = :movement_type', FALSE, NULL,
     'enum:OPENING_FLOAT,CASH_SALE,CASH_REFUND,PAID_IN,PAID_OUT,SAFE_DROP,CASH_ADJUSTMENT,CLOSE_COUNT', 10)
ON CONFLICT (report_key, filter_key) DO UPDATE
SET label_key      = EXCLUDED.label_key,
    widget         = EXCLUDED.widget,
    data_type      = EXCLUDED.data_type,
    sql_predicate  = EXCLUDED.sql_predicate,
    options_source = EXCLUDED.options_source,
    sort_order     = EXCLUDED.sort_order;
