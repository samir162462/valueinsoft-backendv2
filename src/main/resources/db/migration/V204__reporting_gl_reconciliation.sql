-- =====================================================================
-- Reporting Phase 2.2 — GL reconciliation.
--
-- THE CLAIM THIS MAKES TRUE
-- Every money report can state whether it ties to the general ledger. No
-- competitor in this segment does that, and it converts "do I trust this
-- dashboard?" from a feeling into a checkable fact. It also turns silent data
-- bugs — a posting adapter that stopped firing, an unmapped account — into a
-- visible variance before a customer finds it.
--
-- HOW IT WORKS
-- A report names a rule. The rule says which GL accounts hold the same figure
-- and how to read them:
--
--   period_movement  sum the signed movement over the report's date range.
--                    Correct for flows: revenue, expenses, payroll cost.
--   closing_balance  sum every posted line up to the report's end date.
--                    Correct for stocks: AR, AP, inventory value. Summing only
--                    the period would report the CHANGE in the balance and
--                    compare it against the balance itself — the two agree only
--                    by accident.
--
-- The engine then compares that to a named measure on the report and stores
-- the outcome. `tolerance` exists because rounding across thousands of lines
-- can legitimately differ in the last piaster; anything larger is a real
-- variance and is reported as one.
-- =====================================================================

CREATE TABLE IF NOT EXISTS public.report_reconciliation_rule (
    rule_key            TEXT        NOT NULL,
    description         TEXT        NOT NULL,
    basis               TEXT        NOT NULL,
    account_predicate   TEXT        NOT NULL,
    measure_key         TEXT        NOT NULL,
    invert_sign         BOOLEAN     NOT NULL DEFAULT FALSE,
    tolerance           NUMERIC(19,4) NOT NULL DEFAULT 0.05,
    status              TEXT        NOT NULL DEFAULT 'active',
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT report_reconciliation_rule_pk PRIMARY KEY (rule_key),
    CONSTRAINT report_reconciliation_rule_basis_ck
        CHECK (basis IN ('period_movement', 'closing_balance')),
    CONSTRAINT report_reconciliation_rule_status_ck
        CHECK (status IN ('active', 'disabled')),
    CONSTRAINT report_reconciliation_rule_tolerance_ck
        CHECK (tolerance >= 0)
);

COMMENT ON TABLE public.report_reconciliation_rule IS
    'How to recompute a report figure from the general ledger. Flyway-owned: account_predicate is interpolated into SQL.';
COMMENT ON COLUMN public.report_reconciliation_rule.account_predicate IS
    'Predicate over rpt_gl_line selecting the control accounts, e.g. "g.account_type = ''revenue''". Flyway-owned, never user input.';
COMMENT ON COLUMN public.report_reconciliation_rule.invert_sign IS
    'TRUE when the GL natural amount is the opposite sign to the report measure — a revenue credit against a positive sales figure.';

-- Link report_definition.reconciliation_rule_key to the rule table now that
-- one exists. ON DELETE SET NULL rather than RESTRICT: retiring a rule should
-- silently stop reconciling, not block the migration.
ALTER TABLE public.report_definition
    DROP CONSTRAINT IF EXISTS report_definition_reconciliation_rule_fk;
ALTER TABLE public.report_definition
    ADD CONSTRAINT report_definition_reconciliation_rule_fk
    FOREIGN KEY (reconciliation_rule_key)
    REFERENCES public.report_reconciliation_rule (rule_key)
    ON UPDATE CASCADE ON DELETE SET NULL;

-- ---------------------------------------------------------------------
-- Results, kept so a variance has a history rather than only a current state.
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.report_reconciliation_result (
    result_id       BIGSERIAL   PRIMARY KEY,
    company_id      INTEGER     NOT NULL,
    report_key      TEXT        NOT NULL,
    rule_key        TEXT        NOT NULL,
    period_start    DATE        NOT NULL,
    period_end      DATE        NOT NULL,
    branch_scope    INTEGER[]   NOT NULL DEFAULT '{}',
    report_total    NUMERIC(19,4) NOT NULL DEFAULT 0,
    gl_total        NUMERIC(19,4) NOT NULL DEFAULT 0,
    difference      NUMERIC(19,4) NOT NULL DEFAULT 0,
    status          TEXT        NOT NULL,
    checked_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT report_reconciliation_result_company_fk
        FOREIGN KEY (company_id) REFERENCES public."Company" (id) ON DELETE CASCADE,
    CONSTRAINT report_reconciliation_result_status_ck
        CHECK (status IN ('matched', 'variance', 'not_applicable', 'error'))
);

CREATE INDEX IF NOT EXISTS idx_report_reconciliation_result_lookup
    ON public.report_reconciliation_result (company_id, report_key, checked_at DESC);
-- Partial index: the interesting rows are the ones that did not match.
CREATE INDEX IF NOT EXISTS idx_report_reconciliation_result_variance
    ON public.report_reconciliation_result (company_id, checked_at DESC)
    WHERE status = 'variance';

-- ---------------------------------------------------------------------
-- Rules.
--
-- Account codes follow FinanceDefaultAccountsService: 1100 Accounts
-- Receivable, 2100 Accounts Payable. Types are lowercase per
-- FinanceSetupService (asset | liability | equity | revenue | expense).
-- ---------------------------------------------------------------------
INSERT INTO public.report_reconciliation_rule
    (rule_key, description, basis, account_predicate, measure_key, invert_sign, tolerance)
VALUES
    -- Revenue is a credit-balance account, so its natural amount is positive
    -- already (V196 signs by normal_balance). No inversion needed.
    ('sales.net_revenue',
     'Net sales against movement on revenue accounts for the period.',
     'period_movement', 'g.account_type = ''revenue''', 'net_amount', FALSE, 1.00),

    ('ar.control_account',
     'Outstanding receivables against the balance of control account 1100.',
     'closing_balance', 'g.account_code = ''1100''', 'outstanding', FALSE, 1.00),

    ('ap.control_account',
     'Outstanding payables against the balance of control account 2100.',
     'closing_balance', 'g.account_code = ''2100''', 'outstanding', FALSE, 1.00),

    ('finance.expense_total',
     'Reported expenses against movement on expense accounts for the period.',
     'period_movement', 'g.account_type = ''expense''', 'total_amount', FALSE, 1.00)
ON CONFLICT (rule_key) DO UPDATE
SET description       = EXCLUDED.description,
    basis             = EXCLUDED.basis,
    account_predicate = EXCLUDED.account_predicate,
    measure_key       = EXCLUDED.measure_key,
    invert_sign       = EXCLUDED.invert_sign,
    tolerance         = EXCLUDED.tolerance;

-- ---------------------------------------------------------------------
-- Attach rules to reports.
--
-- Deliberately conservative: only reports whose headline measure is genuinely
-- the same figure the GL holds. Attaching a rule that "nearly" matches would
-- produce a permanent false variance and train everyone to ignore the badge,
-- which is worse than having no badge at all.
-- ---------------------------------------------------------------------
UPDATE public.report_definition SET reconciliation_rule_key = 'sales.net_revenue'
 WHERE report_key IN ('sales.summary', 'sales.by_branch');

UPDATE public.report_definition SET reconciliation_rule_key = 'ar.control_account'
 WHERE report_key IN ('ar.open_items', 'finance.aged_receivable');

UPDATE public.report_definition SET reconciliation_rule_key = 'ap.control_account'
 WHERE report_key IN ('finance.aged_payable', 'purchase.supplier_aging');

UPDATE public.report_definition SET reconciliation_rule_key = 'finance.expense_total'
 WHERE report_key = 'finance.expenses';

UPDATE public.report_definition
   SET definition_version = definition_version + 1, updated_at = NOW()
 WHERE reconciliation_rule_key IS NOT NULL;
