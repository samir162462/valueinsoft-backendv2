-- =====================================================================
-- Reporting Phase 1.4b — drill-through.
--
-- A field could already name a target report (`drill_report_key`), but nothing
-- said WHICH filter on that target receives the clicked value, so the link was
-- unusable. This adds `drill_filter_key` and wires the first set of links.
--
-- THE CONSTRAINT IS THE POINT
-- (drill_report_key, drill_filter_key) is a composite foreign key onto
-- report_definition_filter(report_key, filter_key). A drill link therefore
-- cannot be created pointing at a filter that does not exist, and deleting a
-- filter cannot leave a dangling link behind. Without it a broken drill is a
-- run-time 400 on one report, discovered by a customer.
-- =====================================================================

ALTER TABLE public.report_definition_field
    ADD COLUMN IF NOT EXISTS drill_filter_key TEXT;

COMMENT ON COLUMN public.report_definition_field.drill_filter_key IS
    'Filter on drill_report_key that receives this cell''s value. Composite FK guarantees the filter exists.';

-- Both or neither: a target with no filter would open the detail report
-- unfiltered, which looks like a bug rather than a drill.
ALTER TABLE public.report_definition_field
    DROP CONSTRAINT IF EXISTS report_definition_field_drill_pair_ck;
ALTER TABLE public.report_definition_field
    ADD CONSTRAINT report_definition_field_drill_pair_ck
    CHECK ((drill_report_key IS NULL AND drill_filter_key IS NULL)
           OR (drill_report_key IS NOT NULL AND drill_filter_key IS NOT NULL));

ALTER TABLE public.report_definition_field
    DROP CONSTRAINT IF EXISTS report_definition_field_drill_target_fk;
ALTER TABLE public.report_definition_field
    ADD CONSTRAINT report_definition_field_drill_target_fk
    FOREIGN KEY (drill_report_key, drill_filter_key)
    REFERENCES public.report_definition_filter (report_key, filter_key)
    ON UPDATE CASCADE ON DELETE SET NULL;

-- ---------------------------------------------------------------------
-- Links.
--
-- Each one answers the question a user actually asks next after reading the
-- summary row — "which documents make up this number?" — rather than linking
-- for the sake of it.
-- ---------------------------------------------------------------------

-- Aged receivable / open items -> that client's statement.
UPDATE public.report_definition_field
   SET drill_report_key = 'ar.client_statement', drill_filter_key = 'client_id'
 WHERE report_key IN ('ar.open_items', 'ar.aging_by_client')
   AND field_key = 'client_id';

-- Trial balance -> the ledger for that account.
UPDATE public.report_definition_field
   SET drill_report_key = 'finance.account_ledger', drill_filter_key = 'account_code'
 WHERE report_key = 'finance.trial_balance'
   AND field_key = 'account_code';

-- Cashier summary -> that cashier's orders.
UPDATE public.report_definition_field
   SET drill_report_key = 'sales.order_register', drill_filter_key = 'cashier'
 WHERE report_key = 'sales.by_cashier'
   AND field_key = 'cashier';

-- Shift register -> the movements inside that shift.
UPDATE public.report_definition_field
   SET drill_report_key = 'cash.shift_detail', drill_filter_key = 'shift_id'
 WHERE report_key = 'cash.shift_register'
   AND field_key = 'shift_id';

-- Supplier aging -> that supplier's purchases.
UPDATE public.report_definition_field
   SET drill_report_key = 'purchase.summary', drill_filter_key = 'supplier_id'
 WHERE report_key = 'purchase.supplier_aging'
   AND field_key = 'supplier_id';

-- Tender mix -> the orders paid that way.
UPDATE public.report_definition_field
   SET drill_report_key = 'sales.order_register', drill_filter_key = 'payment_type'
 WHERE report_key IN ('sales.summary', 'sales.by_payment_type')
   AND field_key = 'payment_type';

-- Bump the version of every report whose fields changed so the registry
-- snapshot and any cached narrative are invalidated.
UPDATE public.report_definition
   SET definition_version = definition_version + 1,
       updated_at = NOW()
 WHERE report_key IN (
        'ar.open_items', 'ar.aging_by_client', 'finance.trial_balance',
        'sales.by_cashier', 'cash.shift_register', 'purchase.supplier_aging',
        'sales.summary', 'sales.by_payment_type');
