-- Claim the request in the same transaction as the receipt and its allocation.
CREATE TABLE public.supplier_payment_request (
    company_id integer NOT NULL,
    branch_id integer NOT NULL,
    supplier_id integer NOT NULL,
    request_key varchar(256) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (company_id, branch_id, supplier_id, request_key)
);
