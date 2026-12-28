ALTER TABLE public.finance_reconciliation_source_item
    DROP CONSTRAINT uq_finance_reconciliation_source_item_external_ref,
    ADD CONSTRAINT uq_finance_reconciliation_source_item_external_ref
        UNIQUE NULLS NOT DISTINCT (company_id, branch_id, reconciliation_type, source_system, external_reference);
