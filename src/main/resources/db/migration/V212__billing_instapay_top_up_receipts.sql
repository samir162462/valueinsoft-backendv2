CREATE TABLE IF NOT EXISTS public.billing_top_up_receipts (
    billing_top_up_receipt_id BIGSERIAL PRIMARY KEY,
    company_id INTEGER NOT NULL,
    branch_id INTEGER NOT NULL,
    billing_account_id BIGINT NOT NULL,
    billing_invoice_id BIGINT NOT NULL,
    billing_payment_attempt_id BIGINT NOT NULL,
    payment_method VARCHAR(24) NOT NULL DEFAULT 'INSTAPAY',
    expected_amount NUMERIC(12, 2) NOT NULL,
    extracted_amount NUMERIC(12, 2),
    currency_code VARCHAR(3) NOT NULL DEFAULT 'EGP',
    ocr_status VARCHAR(24) NOT NULL,
    ocr_confidence NUMERIC(5, 2),
    ocr_engine VARCHAR(64),
    receipt_reference VARCHAR(128),
    reconciliation_status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    file_key VARCHAR(512) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    file_content_type VARCHAR(64) NOT NULL,
    file_size BIGINT NOT NULL,
    file_sha256 CHAR(64) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    note VARCHAR(500),
    submitted_by VARCHAR(255) NOT NULL,
    submitted_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    reconciled_by VARCHAR(255),
    reconciled_at TIMESTAMPTZ,
    reconciliation_note VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT fk_billing_top_up_receipts_company FOREIGN KEY (company_id)
        REFERENCES public."Company" (id),
    CONSTRAINT fk_billing_top_up_receipts_branch FOREIGN KEY (branch_id)
        REFERENCES public."Branch" ("branchId"),
    CONSTRAINT fk_billing_top_up_receipts_account FOREIGN KEY (billing_account_id)
        REFERENCES public.billing_accounts (billing_account_id),
    CONSTRAINT fk_billing_top_up_receipts_invoice FOREIGN KEY (billing_invoice_id)
        REFERENCES public.billing_invoices (billing_invoice_id),
    CONSTRAINT fk_billing_top_up_receipts_attempt FOREIGN KEY (billing_payment_attempt_id)
        REFERENCES public.billing_payment_attempts (billing_payment_attempt_id),
    CONSTRAINT uq_billing_top_up_receipts_company_idempotency UNIQUE (company_id, idempotency_key),
    CONSTRAINT uq_billing_top_up_receipts_company_file_hash UNIQUE (company_id, file_sha256),
    CONSTRAINT chk_billing_top_up_receipts_method CHECK (payment_method = 'INSTAPAY'),
    CONSTRAINT chk_billing_top_up_receipts_expected_amount CHECK (expected_amount > 0),
    CONSTRAINT chk_billing_top_up_receipts_extracted_amount CHECK (extracted_amount IS NULL OR extracted_amount > 0),
    CONSTRAINT chk_billing_top_up_receipts_ocr_status CHECK (
        ocr_status IN ('AMOUNT_MATCHED', 'AMOUNT_MISMATCH', 'AMOUNT_UNREADABLE')
    ),
    CONSTRAINT chk_billing_top_up_receipts_reconciliation_status CHECK (
        reconciliation_status IN ('PENDING', 'APPROVED', 'REJECTED')
    ),
    CONSTRAINT chk_billing_top_up_receipts_file_size CHECK (file_size > 0 AND file_size <= 5242880)
);

CREATE INDEX IF NOT EXISTS idx_billing_top_up_receipts_company_submitted
    ON public.billing_top_up_receipts (company_id, submitted_at DESC);

CREATE INDEX IF NOT EXISTS idx_billing_top_up_receipts_pending
    ON public.billing_top_up_receipts (reconciliation_status, submitted_at)
    WHERE reconciliation_status = 'PENDING';

COMMENT ON TABLE public.billing_top_up_receipts IS
    'InstaPay top-up evidence. OCR amount matching is advisory; only authoritative reconciliation may approve settlement and credit the company balance.';

COMMENT ON COLUMN public.billing_top_up_receipts.ocr_status IS
    'Client-side OCR evidence check. AMOUNT_MATCHED does not mean the bank transfer has settled.';
