-- =====================================================================
-- Reporting Phase 1.2 — modules, plan policies, capabilities, role grants.
--
-- TWO INDEPENDENT GATES
-- The engine checks both before it compiles a single line of SQL:
--   1. capability  — may this ROLE see this report?      platform_capabilities + role_grants
--   2. plan policy — did this TENANT pay for it?          package_module_policies
-- Neither can substitute for the other. A Cashier at an enterprise tenant still
-- cannot open the P&L; an Owner at a starter tenant still cannot open the
-- forecast.
--
-- Reporting features slot into the existing platform_modules table rather than
-- inventing a parallel entitlement model — V26 already established that
-- feature-grained rows (finance_sales_reports, inventory_transactions) live
-- alongside coarse modules there.
-- =====================================================================

-- ---------------------------------------------------------------------
-- 1. Modules: one for the catalog UI, three for commercial gating.
-- ---------------------------------------------------------------------
INSERT INTO public.platform_modules
    (module_id, display_name, category, status, default_enabled, config_version, description)
VALUES
    ('reporting',             'Reports & Analytics',  'analytics', 'active', TRUE,  'v1',
     'Report catalog, viewer, saved views, exports and scheduling.'),
    ('reporting_core',        'Core reports',         'analytics', 'active', TRUE,  'v1',
     'Operational report pack: sales, stock, cash, open items. List view and CSV export.'),
    ('reporting_advanced',    'Advanced reports',     'analytics', 'active', FALSE, 'v1',
     'Full catalog with pivot, charts, saved views, scheduling and AI narrative.'),
    ('reporting_forecasting', 'Forecasting & what-if','analytics', 'active', FALSE, 'v1',
     'Demand and cash forecasting, reorder suggestions, and scenario simulation.')
ON CONFLICT (module_id) DO UPDATE
SET display_name = EXCLUDED.display_name,
    category     = EXCLUDED.category,
    status       = EXCLUDED.status,
    description  = EXCLUDED.description,
    updated_at   = NOW();

-- ---------------------------------------------------------------------
-- 2. Plan policies.
--
-- `mode` gates report depth (report_definition.min_plan_mode) and `limits`
-- carries the quantitative caps the engine enforces at run time, so raising a
-- customer's row cap is a data change, not a deploy.
-- ---------------------------------------------------------------------
INSERT INTO public.package_module_policies
    (package_id, module_id, enabled, mode, limits, policy_version)
VALUES
    -- starter: operational reports only, list view, CSV.
    ('starter', 'reporting',             TRUE,  'basic', '{"max_saved_views": 3, "max_export_rows": 5000}'::jsonb,  'v1'),
    ('starter', 'reporting_core',        TRUE,  'basic', '{"max_rows": 5000, "max_range_days": 92}'::jsonb,          'v1'),
    ('starter', 'reporting_advanced',    FALSE, NULL,    '{}'::jsonb,                                                'v1'),
    ('starter', 'reporting_forecasting', FALSE, NULL,    '{}'::jsonb,                                                'v1'),

    -- pro: the full analytical catalog, pivot, scheduling, narrative.
    ('pro', 'reporting',             TRUE,  'standard', '{"max_saved_views": 25, "max_export_rows": 50000, "max_schedules": 10}'::jsonb, 'v1'),
    ('pro', 'reporting_core',        TRUE,  'standard', '{"max_rows": 50000, "max_range_days": 400}'::jsonb,                             'v1'),
    ('pro', 'reporting_advanced',    TRUE,  'standard', '{"max_rows": 50000, "max_range_days": 400, "narrative_per_day": 200}'::jsonb,   'v1'),
    ('pro', 'reporting_forecasting', FALSE, NULL,       '{}'::jsonb,                                                                     'v1'),

    -- enterprise: everything, including forecasting and what-if.
    ('enterprise', 'reporting',             TRUE, 'advanced', '{"max_saved_views": 200, "max_export_rows": 250000, "max_schedules": 100}'::jsonb, 'v1'),
    ('enterprise', 'reporting_core',        TRUE, 'advanced', '{"max_rows": 250000, "max_range_days": 1100}'::jsonb,                              'v1'),
    ('enterprise', 'reporting_advanced',    TRUE, 'advanced', '{"max_rows": 250000, "max_range_days": 1100, "narrative_per_day": 2000}'::jsonb,   'v1'),
    ('enterprise', 'reporting_forecasting', TRUE, 'advanced', '{"max_scenarios": 50, "forecast_horizon_days": 180}'::jsonb,                       'v1')
ON CONFLICT (package_id, module_id) DO UPDATE
SET enabled        = EXCLUDED.enabled,
    mode           = EXCLUDED.mode,
    limits         = EXCLUDED.limits,
    policy_version = EXCLUDED.policy_version,
    updated_at     = NOW();

-- ---------------------------------------------------------------------
-- 3. Capabilities.
--
-- Engine-level capabilities control the viewer itself; domain capabilities
-- control families of reports. Deliberately coarse — one capability per report
-- would make 155 rows nobody can reason about, and the interesting boundary is
-- "can this role see money" not "can this role see this exact grid".
-- ---------------------------------------------------------------------
INSERT INTO public.platform_capabilities
    (capability_key, module_id, resource, action, scope_type, status, description)
VALUES
    -- Engine
    ('reports.catalog.view',     'reporting', 'catalog',    'view',   'company', 'active',
     'Open the report catalog and run reports the role is otherwise entitled to.'),
    ('reports.view.manage',      'reporting', 'saved_view', 'manage', 'company', 'active',
     'Create, update and share saved report views.'),
    ('reports.schedule.manage',  'reporting', 'schedule',   'manage', 'company', 'active',
     'Create and manage scheduled report deliveries.'),
    ('reports.alert.manage',     'reporting', 'alert',      'manage', 'company', 'active',
     'Create and manage threshold and anomaly alert rules on reports.'),

    -- Domain report families
    ('pos.reports.sales.view',            'pos',       'sales_report',       'view', 'branch',  'active',
     'Sales, margin, cashier, tender-mix and discount reports.'),
    ('inventory.reports.stock.view',      'inventory', 'stock_report',       'view', 'branch',  'active',
     'Stock on hand, movements, adjustments, damages and receipts.'),
    ('inventory.reports.valuation.view',  'inventory', 'valuation_report',   'view', 'company', 'active',
     'Stock valuation and inventory financial reports.'),
    ('inventory.reports.serial.view',     'inventory', 'serial_report',      'view', 'branch',  'active',
     'Serialized/IMEI unit register, traceability and unit profitability.'),
    ('suppliers.reports.purchasing.view', 'suppliers', 'purchasing_report',  'view', 'company', 'active',
     'Purchase, supplier statement, aging and spend reports.'),
    ('finance.reports.statements.view',   'finance',   'statement_report',   'view', 'company', 'active',
     'Trial balance, general ledger, profit and loss, balance sheet, journals.'),
    ('finance.reports.receivables.view',  'finance',   'receivable_report',  'view', 'company', 'active',
     'AR open items, client statements, aging and credit exposure.'),
    ('finance.reports.payables.view',     'finance',   'payable_report',     'view', 'company', 'active',
     'AP open items, supplier aging and payables reports.'),
    ('finance.reports.cash.view',         'finance',   'cash_report',        'view', 'branch',  'active',
     'Shift register, till variance, cash movements and cash position.'),
    ('finance.reports.expenses.view',     'finance',   'expense_report',     'view', 'company', 'active',
     'Expense analysis and recurring expense reports.'),
    ('clients.reports.clients.view',      'clients',   'client_report',      'view', 'company', 'active',
     'Client register, top clients, segmentation and loyalty reports.')
ON CONFLICT (capability_key) DO UPDATE
SET module_id   = EXCLUDED.module_id,
    resource    = EXCLUDED.resource,
    action      = EXCLUDED.action,
    scope_type  = EXCLUDED.scope_type,
    status      = EXCLUDED.status,
    description = EXCLUDED.description,
    updated_at  = NOW();

-- ---------------------------------------------------------------------
-- 4. Role grants.
--
-- scope_type on the grant is what the engine turns into a non-bypassable
-- branch predicate: a 'branch' grant can never widen to the company, no matter
-- what the request asks for.
--
-- Cashier gets nothing on purpose. A cashier needs their own shift summary,
-- which is a self-scoped screen, not the reporting engine.
-- ---------------------------------------------------------------------
INSERT INTO public.role_grants
    (role_id, capability_key, scope_type, grant_mode, grant_version)
VALUES
    -- Owner: everything, company-wide.
    ('Owner', 'reports.catalog.view',            'company', 'allow', 'v1'),
    ('Owner', 'reports.view.manage',             'company', 'allow', 'v1'),
    ('Owner', 'reports.schedule.manage',         'company', 'allow', 'v1'),
    ('Owner', 'reports.alert.manage',            'company', 'allow', 'v1'),
    ('Owner', 'pos.reports.sales.view',          'company', 'allow', 'v1'),
    ('Owner', 'inventory.reports.stock.view',    'company', 'allow', 'v1'),
    ('Owner', 'inventory.reports.valuation.view','company', 'allow', 'v1'),
    ('Owner', 'inventory.reports.serial.view',   'company', 'allow', 'v1'),
    ('Owner', 'suppliers.reports.purchasing.view','company','allow', 'v1'),
    ('Owner', 'finance.reports.statements.view', 'company', 'allow', 'v1'),
    ('Owner', 'finance.reports.receivables.view','company', 'allow', 'v1'),
    ('Owner', 'finance.reports.payables.view',   'company', 'allow', 'v1'),
    ('Owner', 'finance.reports.cash.view',       'company', 'allow', 'v1'),
    ('Owner', 'finance.reports.expenses.view',   'company', 'allow', 'v1'),
    ('Owner', 'clients.reports.clients.view',    'company', 'allow', 'v1'),

    -- Accountant: the money, company-wide. No serialized unit detail.
    ('Accountant', 'reports.catalog.view',            'company', 'allow', 'v1'),
    ('Accountant', 'reports.view.manage',             'company', 'allow', 'v1'),
    ('Accountant', 'reports.schedule.manage',         'company', 'allow', 'v1'),
    ('Accountant', 'pos.reports.sales.view',          'company', 'allow', 'v1'),
    ('Accountant', 'inventory.reports.valuation.view','company', 'allow', 'v1'),
    ('Accountant', 'suppliers.reports.purchasing.view','company','allow', 'v1'),
    ('Accountant', 'finance.reports.statements.view', 'company', 'allow', 'v1'),
    ('Accountant', 'finance.reports.receivables.view','company', 'allow', 'v1'),
    ('Accountant', 'finance.reports.payables.view',   'company', 'allow', 'v1'),
    ('Accountant', 'finance.reports.cash.view',       'company', 'allow', 'v1'),
    ('Accountant', 'finance.reports.expenses.view',   'company', 'allow', 'v1'),

    -- BranchManager: operational reports, their branch only.
    ('BranchManager', 'reports.catalog.view',         'branch', 'allow', 'v1'),
    ('BranchManager', 'reports.view.manage',          'branch', 'allow', 'v1'),
    ('BranchManager', 'pos.reports.sales.view',       'branch', 'allow', 'v1'),
    ('BranchManager', 'inventory.reports.stock.view', 'branch', 'allow', 'v1'),
    ('BranchManager', 'inventory.reports.serial.view','branch', 'allow', 'v1'),
    ('BranchManager', 'finance.reports.cash.view',    'branch', 'allow', 'v1'),
    ('BranchManager', 'clients.reports.clients.view', 'branch', 'allow', 'v1'),

    -- InventoryClerk: stock only, their branch only.
    ('InventoryClerk', 'reports.catalog.view',          'branch', 'allow', 'v1'),
    ('InventoryClerk', 'inventory.reports.stock.view',  'branch', 'allow', 'v1'),
    ('InventoryClerk', 'inventory.reports.serial.view', 'branch', 'allow', 'v1')
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode    = EXCLUDED.grant_mode,
    grant_version = EXCLUDED.grant_version;
