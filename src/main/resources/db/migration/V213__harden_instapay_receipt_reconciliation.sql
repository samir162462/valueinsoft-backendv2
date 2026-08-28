ALTER TABLE public.billing_top_up_receipts
    ADD COLUMN IF NOT EXISTS verified_amount NUMERIC(12, 2),
    ADD COLUMN IF NOT EXISTS bank_reference VARCHAR(128),
    ADD COLUMN IF NOT EXISTS billing_payment_id BIGINT,
    ADD COLUMN IF NOT EXISTS billing_payment_allocation_id BIGINT,
    ADD COLUMN IF NOT EXISTS billing_account_ledger_id BIGINT,
    ADD COLUMN IF NOT EXISTS reconciliation_version INTEGER NOT NULL DEFAULT 0;

ALTER TABLE public.billing_top_up_receipts
    DROP CONSTRAINT IF EXISTS uq_billing_top_up_receipts_company_file_hash;

CREATE UNIQUE INDEX IF NOT EXISTS uq_billing_top_up_receipts_file_hash
    ON public.billing_top_up_receipts (file_sha256);

CREATE UNIQUE INDEX IF NOT EXISTS uq_billing_top_up_receipts_bank_reference
    ON public.billing_top_up_receipts (LOWER(bank_reference))
    WHERE bank_reference IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_billing_top_up_receipts_payment
    ON public.billing_top_up_receipts (billing_payment_id)
    WHERE billing_payment_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_billing_top_up_receipts_allocation
    ON public.billing_top_up_receipts (billing_payment_allocation_id)
    WHERE billing_payment_allocation_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_billing_top_up_receipts_ledger
    ON public.billing_top_up_receipts (billing_account_ledger_id)
    WHERE billing_account_ledger_id IS NOT NULL;

ALTER TABLE public.billing_top_up_receipts
    ADD CONSTRAINT fk_billing_top_up_receipts_payment
        FOREIGN KEY (billing_payment_id)
        REFERENCES public.billing_payments (billing_payment_id),
    ADD CONSTRAINT fk_billing_top_up_receipts_allocation
        FOREIGN KEY (billing_payment_allocation_id)
        REFERENCES public.billing_payment_allocations (billing_payment_allocation_id),
    ADD CONSTRAINT fk_billing_top_up_receipts_ledger
        FOREIGN KEY (billing_account_ledger_id)
        REFERENCES public.billing_account_ledger (billing_account_ledger_id),
    ADD CONSTRAINT chk_billing_top_up_receipts_verified_amount
        CHECK (verified_amount IS NULL OR verified_amount > 0),
    ADD CONSTRAINT chk_billing_top_up_receipts_decision_integrity
        CHECK (
            (reconciliation_status = 'PENDING'
                AND reconciled_by IS NULL
                AND reconciled_at IS NULL
                AND verified_amount IS NULL
                AND bank_reference IS NULL
                AND billing_payment_id IS NULL
                AND billing_payment_allocation_id IS NULL
                AND billing_account_ledger_id IS NULL)
            OR
            (reconciliation_status = 'APPROVED'
                AND reconciled_by IS NOT NULL
                AND reconciled_at IS NOT NULL
                AND verified_amount = expected_amount
                AND bank_reference IS NOT NULL
                AND billing_payment_id IS NOT NULL
                AND billing_payment_allocation_id IS NOT NULL
                AND billing_account_ledger_id IS NOT NULL)
            OR
            (reconciliation_status = 'REJECTED'
                AND reconciled_by IS NOT NULL
                AND reconciled_at IS NOT NULL
                AND verified_amount IS NULL
                AND bank_reference IS NULL
                AND billing_payment_id IS NULL
                AND billing_payment_allocation_id IS NULL
                AND billing_account_ledger_id IS NULL)
        );

COMMENT ON COLUMN public.billing_top_up_receipts.bank_reference IS
    'Authoritative bank-side transaction reference supplied during reconciliation; globally unique when present.';

COMMENT ON COLUMN public.billing_top_up_receipts.reconciliation_version IS
    'Monotonic decision version. The row is locked during review so an InstaPay receipt can settle at most once.';
