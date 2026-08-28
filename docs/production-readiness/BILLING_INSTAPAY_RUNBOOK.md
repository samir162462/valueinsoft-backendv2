# InstaPay receipt reconciliation runbook

## Signals

- `valueinsoft_billing_instapay_receipts_total` counts new and idempotently
  replayed receipt submissions by bounded OCR outcome.
- `valueinsoft_billing_instapay_decisions_total` counts applied and replayed
  approval/rejection decisions.
- `valueinsoft_billing_instapay_pending_receipts` is the latest backlog observed
  by an authorized `PENDING` review query. It is not a real-time database gauge;
  check the platform review queue before escalating on a stale value.

Metrics intentionally exclude company IDs, user IDs, receipt references, bank
references, amounts, filenames, and storage keys.

## Replay spike

1. Confirm whether retries originate from one client release or multiple users.
2. Check API latency and 5xx/timeout rates for the receipt submission route.
3. Verify callers reuse the same idempotency key only for the same company,
   branch, amount, and file. Never ask an operator to bypass idempotency.
4. Confirm replay responses return the original receipt and do not create a
   second invoice, payment attempt, storage object, or balance credit.

## Review backlog

1. Refresh the platform-admin pending receipt queue to confirm the current
   authoritative count.
2. Confirm the bank statement and private receipt evidence URLs are available.
3. Prioritize oldest receipts. OCR is advisory; the bank record remains the
   approval authority.
4. Require a note for rejection and for approval of an OCR mismatch/unreadable
   receipt. Never approve from the screenshot alone.
5. Escalate if row-lock conflicts, duplicate bank references, or payment-attempt
   state conflicts repeat. Do not edit billing tables manually.

## Recovery checks

- An approval must produce exactly one allocated billing payment, one invoice
  payment projection, one balance ledger credit, and an approved receipt row.
- A rejection must close the payment attempt and void the invoice projection
  without a balance credit.
- Use Flyway only for schema or data-structure changes. Production reconciliation
  records must not be repaired with ad-hoc DDL.
