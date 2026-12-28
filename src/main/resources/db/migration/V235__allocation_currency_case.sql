-- Preserve V144 allocation checks while accepting legacy mixed-case currency codes.
CREATE OR REPLACE FUNCTION public.ar_receipt_allocation_insert_guard()
RETURNS TRIGGER AS $$
DECLARE
    oi RECORD;
    rc RECORD;
    cn RECORD;
    orig RECORD;
    active_sum NUMERIC(19,4);
BEGIN
    IF NEW.status <> 'POSTED' THEN
        RAISE EXCEPTION 'ar_receipt_allocation must be inserted as POSTED'
            USING ERRCODE = 'check_violation';
    END IF;

    EXECUTE format(
        'SELECT company_id, client_id, currency_code, remaining_amount, status
           FROM %I.ar_open_item WHERE open_item_id = $1',
        TG_TABLE_SCHEMA)
    INTO oi USING NEW.open_item_id;

    IF oi IS NULL THEN
        RAISE EXCEPTION 'ar_receipt_allocation: open item % not found', NEW.open_item_id
            USING ERRCODE = 'foreign_key_violation';
    END IF;
    IF oi.company_id <> NEW.company_id OR oi.client_id <> NEW.client_id THEN
        RAISE EXCEPTION 'ar_receipt_allocation: company/client mismatch with open item %', NEW.open_item_id
            USING ERRCODE = 'check_violation';
    END IF;
    IF upper(oi.currency_code) <> upper(NEW.currency_code) THEN
        RAISE EXCEPTION 'ar_receipt_allocation: currency % does not match open item currency %',
            NEW.currency_code, oi.currency_code
            USING ERRCODE = 'check_violation';
    END IF;

    IF NEW.reversal_of_allocation_id IS NULL THEN
        IF oi.status NOT IN ('OPEN', 'PARTIALLY_SETTLED') THEN
            RAISE EXCEPTION 'ar_receipt_allocation: open item % is % and cannot receive allocations',
                NEW.open_item_id, oi.status
                USING ERRCODE = 'check_violation';
        END IF;
        IF NEW.amount > oi.remaining_amount THEN
            RAISE EXCEPTION 'ar_receipt_allocation: amount % exceeds open item remaining %',
                NEW.amount, oi.remaining_amount
                USING ERRCODE = 'check_violation';
        END IF;
    ELSE
        EXECUTE format(
            'SELECT receipt_id, credit_note_id, open_item_id, amount, status, reversal_of_allocation_id
               FROM %I.ar_receipt_allocation WHERE allocation_id = $1',
            TG_TABLE_SCHEMA)
        INTO orig USING NEW.reversal_of_allocation_id;
        IF orig IS NULL
           OR orig.status <> 'POSTED'
           OR orig.reversal_of_allocation_id IS NOT NULL
           OR orig.receipt_id IS DISTINCT FROM NEW.receipt_id
           OR orig.credit_note_id IS DISTINCT FROM NEW.credit_note_id
           OR orig.open_item_id <> NEW.open_item_id
           OR orig.amount <> NEW.amount THEN
            RAISE EXCEPTION 'ar_receipt_allocation: reversal must mirror an active POSTED allocation exactly (target %)',
                NEW.reversal_of_allocation_id
                USING ERRCODE = 'check_violation';
        END IF;
    END IF;

    -- Source A: client receipt
    IF NEW.receipt_id IS NOT NULL THEN
        EXECUTE format(
            'SELECT "clientId" AS client_id, amount::numeric AS amount, status
               FROM %I."ClientReceipts" WHERE "crId" = $1',
            TG_TABLE_SCHEMA)
        INTO rc USING NEW.receipt_id;
        IF rc IS NULL THEN
            RAISE EXCEPTION 'ar_receipt_allocation: receipt % not found', NEW.receipt_id
                USING ERRCODE = 'foreign_key_violation';
        END IF;
        IF rc.client_id <> NEW.client_id THEN
            RAISE EXCEPTION 'ar_receipt_allocation: receipt % belongs to client %, not client %',
                NEW.receipt_id, rc.client_id, NEW.client_id
                USING ERRCODE = 'check_violation';
        END IF;
        IF NEW.reversal_of_allocation_id IS NULL THEN
            IF rc.status IS DISTINCT FROM 'POSTED' THEN
                RAISE EXCEPTION 'ar_receipt_allocation: receipt % is % and cannot be allocated',
                    NEW.receipt_id, rc.status
                    USING ERRCODE = 'check_violation';
            END IF;
            EXECUTE format(
                'SELECT COALESCE(SUM(amount), 0)
                   FROM %I.ar_receipt_allocation
                  WHERE receipt_id = $1 AND status = ''POSTED''
                    AND reversal_of_allocation_id IS NULL',
                TG_TABLE_SCHEMA)
            INTO active_sum USING NEW.receipt_id;
            IF active_sum + NEW.amount > rc.amount THEN
                RAISE EXCEPTION 'ar_receipt_allocation: allocations (% + %) would exceed receipt % amount %',
                    active_sum, NEW.amount, NEW.receipt_id, rc.amount
                    USING ERRCODE = 'check_violation';
            END IF;
        END IF;
    END IF;

    -- Source B: credit note
    IF NEW.credit_note_id IS NOT NULL THEN
        EXECUTE format(
            'SELECT company_id, client_id, currency_code, total_amount, status
               FROM %I.ar_credit_note WHERE credit_note_id = $1',
            TG_TABLE_SCHEMA)
        INTO cn USING NEW.credit_note_id;
        IF cn IS NULL THEN
            RAISE EXCEPTION 'ar_receipt_allocation: credit note % not found', NEW.credit_note_id
                USING ERRCODE = 'foreign_key_violation';
        END IF;
        IF cn.company_id <> NEW.company_id OR cn.client_id <> NEW.client_id THEN
            RAISE EXCEPTION 'ar_receipt_allocation: credit note % party mismatch', NEW.credit_note_id
                USING ERRCODE = 'check_violation';
        END IF;
        IF upper(cn.currency_code) <> upper(NEW.currency_code) THEN
            RAISE EXCEPTION 'ar_receipt_allocation: credit note % currency mismatch', NEW.credit_note_id
                USING ERRCODE = 'check_violation';
        END IF;
        IF NEW.reversal_of_allocation_id IS NULL THEN
            IF cn.status NOT IN ('OPEN', 'PARTIALLY_APPLIED') THEN
                RAISE EXCEPTION 'ar_receipt_allocation: credit note % is % and cannot be applied',
                    NEW.credit_note_id, cn.status
                    USING ERRCODE = 'check_violation';
            END IF;
            EXECUTE format(
                'SELECT COALESCE(SUM(amount), 0)
                   FROM %I.ar_receipt_allocation
                  WHERE credit_note_id = $1 AND status = ''POSTED''
                    AND reversal_of_allocation_id IS NULL',
                TG_TABLE_SCHEMA)
            INTO active_sum USING NEW.credit_note_id;
            IF active_sum + NEW.amount > cn.total_amount THEN
                RAISE EXCEPTION 'ar_receipt_allocation: applications (% + %) would exceed credit note % total %',
                    active_sum, NEW.amount, NEW.credit_note_id, cn.total_amount
                    USING ERRCODE = 'check_violation';
            END IF;
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION public.ap_payment_allocation_insert_guard()
RETURNS TRIGGER AS $$
DECLARE
    oi RECORD;
    rc RECORD;
    dn RECORD;
    orig RECORD;
    active_sum NUMERIC(19,4);
BEGIN
    IF NEW.status <> 'POSTED' THEN
        RAISE EXCEPTION 'ap_payment_allocation must be inserted as POSTED'
            USING ERRCODE = 'check_violation';
    END IF;

    EXECUTE format(
        'SELECT company_id, branch_id, supplier_id, currency_code, remaining_amount, status
           FROM %I.ap_open_item WHERE open_item_id = $1',
        TG_TABLE_SCHEMA)
    INTO oi USING NEW.open_item_id;

    IF oi IS NULL THEN
        RAISE EXCEPTION 'ap_payment_allocation: open item % not found', NEW.open_item_id
            USING ERRCODE = 'foreign_key_violation';
    END IF;
    IF oi.company_id <> NEW.company_id
       OR oi.branch_id <> NEW.branch_id
       OR oi.supplier_id <> NEW.supplier_id THEN
        RAISE EXCEPTION 'ap_payment_allocation: company/branch/supplier mismatch with open item %', NEW.open_item_id
            USING ERRCODE = 'check_violation';
    END IF;
    IF upper(oi.currency_code) <> upper(NEW.currency_code) THEN
        RAISE EXCEPTION 'ap_payment_allocation: currency % does not match open item currency %',
            NEW.currency_code, oi.currency_code
            USING ERRCODE = 'check_violation';
    END IF;

    IF NEW.reversal_of_allocation_id IS NULL THEN
        IF oi.status NOT IN ('OPEN', 'PARTIALLY_SETTLED') THEN
            RAISE EXCEPTION 'ap_payment_allocation: open item % is % and cannot receive allocations',
                NEW.open_item_id, oi.status
                USING ERRCODE = 'check_violation';
        END IF;
        IF NEW.amount > oi.remaining_amount THEN
            RAISE EXCEPTION 'ap_payment_allocation: amount % exceeds open item remaining %',
                NEW.amount, oi.remaining_amount
                USING ERRCODE = 'check_violation';
        END IF;
    ELSE
        EXECUTE format(
            'SELECT receipt_id, debit_note_id, open_item_id, amount, status, reversal_of_allocation_id
               FROM %I.ap_payment_allocation WHERE allocation_id = $1',
            TG_TABLE_SCHEMA)
        INTO orig USING NEW.reversal_of_allocation_id;
        IF orig IS NULL
           OR orig.status <> 'POSTED'
           OR orig.reversal_of_allocation_id IS NOT NULL
           OR orig.receipt_id IS DISTINCT FROM NEW.receipt_id
           OR orig.debit_note_id IS DISTINCT FROM NEW.debit_note_id
           OR orig.open_item_id <> NEW.open_item_id
           OR orig.amount <> NEW.amount THEN
            RAISE EXCEPTION 'ap_payment_allocation: reversal must mirror an active POSTED allocation exactly (target %)',
                NEW.reversal_of_allocation_id
                USING ERRCODE = 'check_violation';
        END IF;
    END IF;

    IF NEW.receipt_id IS NOT NULL THEN
        EXECUTE format(
            'SELECT "supplierId" AS supplier_id, "branchId" AS branch_id,
                    "amountPaid"::numeric AS amount, status
               FROM %I."supplierReciepts" WHERE "srId" = $1',
            TG_TABLE_SCHEMA)
        INTO rc USING NEW.receipt_id;
        IF rc IS NULL THEN
            RAISE EXCEPTION 'ap_payment_allocation: supplier receipt % not found', NEW.receipt_id
                USING ERRCODE = 'foreign_key_violation';
        END IF;
        IF rc.supplier_id <> NEW.supplier_id OR rc.branch_id <> NEW.branch_id THEN
            RAISE EXCEPTION 'ap_payment_allocation: receipt % party mismatch', NEW.receipt_id
                USING ERRCODE = 'check_violation';
        END IF;
        IF NEW.reversal_of_allocation_id IS NULL THEN
            IF rc.status IS DISTINCT FROM 'POSTED' THEN
                RAISE EXCEPTION 'ap_payment_allocation: receipt % is % and cannot be allocated',
                    NEW.receipt_id, rc.status
                    USING ERRCODE = 'check_violation';
            END IF;
            EXECUTE format(
                'SELECT COALESCE(SUM(amount), 0)
                   FROM %I.ap_payment_allocation
                  WHERE receipt_id = $1 AND status = ''POSTED''
                    AND reversal_of_allocation_id IS NULL',
                TG_TABLE_SCHEMA)
            INTO active_sum USING NEW.receipt_id;
            IF active_sum + NEW.amount > rc.amount THEN
                RAISE EXCEPTION 'ap_payment_allocation: allocations (% + %) would exceed receipt % amount %',
                    active_sum, NEW.amount, NEW.receipt_id, rc.amount
                    USING ERRCODE = 'check_violation';
            END IF;
        END IF;
    END IF;

    IF NEW.debit_note_id IS NOT NULL THEN
        EXECUTE format(
            'SELECT company_id, branch_id, supplier_id, currency_code, total_amount, status
               FROM %I.ap_debit_note WHERE debit_note_id = $1',
            TG_TABLE_SCHEMA)
        INTO dn USING NEW.debit_note_id;
        IF dn IS NULL THEN
            RAISE EXCEPTION 'ap_payment_allocation: debit note % not found', NEW.debit_note_id
                USING ERRCODE = 'foreign_key_violation';
        END IF;
        IF dn.company_id <> NEW.company_id
           OR dn.branch_id <> NEW.branch_id
           OR dn.supplier_id <> NEW.supplier_id THEN
            RAISE EXCEPTION 'ap_payment_allocation: debit note % party mismatch', NEW.debit_note_id
                USING ERRCODE = 'check_violation';
        END IF;
        IF upper(dn.currency_code) <> upper(NEW.currency_code) THEN
            RAISE EXCEPTION 'ap_payment_allocation: debit note % currency mismatch', NEW.debit_note_id
                USING ERRCODE = 'check_violation';
        END IF;
        IF NEW.reversal_of_allocation_id IS NULL THEN
            IF dn.status NOT IN ('OPEN', 'PARTIALLY_APPLIED') THEN
                RAISE EXCEPTION 'ap_payment_allocation: debit note % is % and cannot be applied',
                    NEW.debit_note_id, dn.status
                    USING ERRCODE = 'check_violation';
            END IF;
            EXECUTE format(
                'SELECT COALESCE(SUM(amount), 0)
                   FROM %I.ap_payment_allocation
                  WHERE debit_note_id = $1 AND status = ''POSTED''
                    AND reversal_of_allocation_id IS NULL',
                TG_TABLE_SCHEMA)
            INTO active_sum USING NEW.debit_note_id;
            IF active_sum + NEW.amount > dn.total_amount THEN
                RAISE EXCEPTION 'ap_payment_allocation: applications (% + %) would exceed debit note % total %',
                    active_sum, NEW.amount, NEW.debit_note_id, dn.total_amount
                    USING ERRCODE = 'check_violation';
            END IF;
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
