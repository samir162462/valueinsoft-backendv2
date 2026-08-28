CREATE INDEX IF NOT EXISTS idx_billing_invoices_source_account_latest
    ON public.billing_invoices (source_type, source_id, billing_account_id, billing_invoice_id DESC);

CREATE INDEX IF NOT EXISTS idx_branch_subscriptions_account_branch_latest
    ON public.branch_subscriptions (billing_account_id, branch_id, branch_subscription_id DESC);

CREATE INDEX IF NOT EXISTS idx_billing_account_ledger_company_currency_created
    ON public.billing_account_ledger (company_id, currency_code, created_at DESC, billing_account_ledger_id DESC);
