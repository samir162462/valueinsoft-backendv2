-- Branch creation is retry-safe and serialized per company. Runtime code calls
-- the Flyway-owned provisioning function instead of carrying an independent
-- copy of tenant DDL.

ALTER TABLE public."Branch"
    ADD COLUMN IF NOT EXISTS "creationRequestId" UUID,
    ALTER COLUMN "branchEstTime" SET DEFAULT CURRENT_TIMESTAMP;

CREATE UNIQUE INDEX IF NOT EXISTS uq_branch_company_creation_request
    ON public."Branch" ("companyId", "creationRequestId")
    WHERE "creationRequestId" IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_branch_company_normalized_name
    ON public."Branch" (
        "companyId",
        lower(regexp_replace(btrim("branchName"), '\s+', ' ', 'g'))
    );

CREATE OR REPLACE FUNCTION public.enforce_branch_creation_invariants()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW."branchName" := regexp_replace(btrim(NEW."branchName"), '\s+', ' ', 'g');
    NEW."branchLocation" := NULLIF(regexp_replace(btrim(NEW."branchLocation"), '\s+', ' ', 'g'), '');
    NEW."branchMajor" := COALESCE(NULLIF(regexp_replace(btrim(NEW."branchMajor"), '\s+', ' ', 'g'), ''), 'Mobiles');
    NEW."branchEstTime" := COALESCE(NEW."branchEstTime", CURRENT_TIMESTAMP);

    IF NEW."branchName" IS NULL OR NEW."branchName" = '' THEN
        RAISE EXCEPTION USING
            ERRCODE = '23514',
            CONSTRAINT = 'branch_name_required',
            MESSAGE = 'Branch name is required';
    END IF;

    -- The trigger itself takes the lock, so every writer participates even if
    -- it does not originate in this application instance.
    PERFORM pg_advisory_xact_lock(214, NEW."companyId");

    IF EXISTS (
        SELECT 1
        FROM public."Branch" existing
        WHERE existing."companyId" = NEW."companyId"
          AND lower(regexp_replace(btrim(existing."branchName"), '\s+', ' ', 'g')) = lower(NEW."branchName")
          AND existing."branchId" <> COALESCE(NEW."branchId", -1)
          AND (
              NEW."creationRequestId" IS NULL
              OR existing."creationRequestId" IS DISTINCT FROM NEW."creationRequestId"
          )
    ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23505',
            CONSTRAINT = 'uq_branch_company_normalized_name',
            MESSAGE = 'A branch with this name already exists in the company';
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_branch_creation_invariants ON public."Branch";
CREATE TRIGGER trg_branch_creation_invariants
    BEFORE INSERT OR UPDATE OF "companyId", "branchName", "branchLocation", "branchMajor"
    ON public."Branch"
    FOR EACH ROW
    EXECUTE FUNCTION public.enforce_branch_creation_invariants();

-- Prevent concurrent checkout recovery from creating another pending payment.
-- Existing historical duplicates are left untouched; the repository reuses the
-- newest pending row and this trigger rejects any new duplicate.
CREATE OR REPLACE FUNCTION public.enforce_one_pending_branch_subscription()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF lower(NEW.status) <> 'pending_payment' THEN
        RETURN NEW;
    END IF;

    PERFORM pg_advisory_xact_lock(215, NEW.branch_id);
    IF EXISTS (
        SELECT 1
        FROM public.branch_subscriptions existing
        WHERE existing.branch_id = NEW.branch_id
          AND lower(existing.status) = 'pending_payment'
          AND existing.branch_subscription_id <> COALESCE(NEW.branch_subscription_id, -1)
    ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23505',
            CONSTRAINT = 'one_pending_branch_subscription',
            MESSAGE = 'A pending branch subscription already exists';
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_one_pending_branch_subscription ON public.branch_subscriptions;
CREATE TRIGGER trg_one_pending_branch_subscription
    BEFORE INSERT OR UPDATE OF branch_id, status
    ON public.branch_subscriptions
    FOR EACH ROW
    EXECUTE FUNCTION public.enforce_one_pending_branch_subscription();

CREATE OR REPLACE FUNCTION public.provision_branch_legacy_tables(
    target_company_id INTEGER,
    target_branch_id INTEGER
)
RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    target_schema TEXT := format('c_%s', target_company_id);
    product_table TEXT := format('PosProduct_%s', target_branch_id);
    order_table TEXT := format('PosOrder_%s', target_branch_id);
    order_detail_table TEXT := format('PosOrderDetail_%s', target_branch_id);
    supplier_table TEXT := format('supplier_%s', target_branch_id);
    transaction_table TEXT := format('InventoryTransactions_%s', target_branch_id);
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_branch_id IS NULL OR target_branch_id <= 0 THEN
        RAISE EXCEPTION 'target_branch_id must be positive';
    END IF;
    IF to_regnamespace(target_schema) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % does not exist', target_schema;
    END IF;
    IF NOT EXISTS (
        SELECT 1
        FROM public."Branch"
        WHERE "branchId" = target_branch_id
          AND "companyId" = target_company_id
    ) THEN
        RAISE EXCEPTION 'Branch % does not belong to company %', target_branch_id, target_company_id;
    END IF;

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I.%I (
            "productId" SERIAL PRIMARY KEY,
            "productName" VARCHAR(30), "buyingDay" TIMESTAMP,
            "activationPeriod" INTEGER, "rPrice" INTEGER, "lPrice" INTEGER,
            "bPrice" INTEGER, "companyName" VARCHAR(30), type VARCHAR(15),
            "ownerName" VARCHAR(20), serial VARCHAR(35), "desc" VARCHAR(60),
            "batteryLife" INTEGER, "ownerPhone" VARCHAR(14), "ownerNI" VARCHAR(18),
            quantity INTEGER, "pState" VARCHAR(10), "supplierId" INTEGER,
            major VARCHAR(30), "imgFile" TEXT
        )', target_schema, product_table);

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I.%I (
            "orderId" SERIAL PRIMARY KEY, "orderTime" TIMESTAMP NOT NULL,
            "clientName" VARCHAR, "orderType" VARCHAR(10), "orderDiscount" INTEGER,
            "orderTotal" INTEGER, "salesUser" VARCHAR, "clientId" INTEGER,
            "orderIncome" INTEGER, "orderBouncedBack" INTEGER, shift_id INTEGER,
            receipt_number VARCHAR(14), idempotency_key VARCHAR(255)
        )', target_schema, order_table);

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I.%I (
            "orderDetailsId" SERIAL PRIMARY KEY, "itemId" INTEGER,
            "itemName" VARCHAR, quantity INTEGER, price INTEGER, total INTEGER,
            "orderId" INTEGER, "productId" INTEGER, "bouncedBack" INTEGER,
            FOREIGN KEY ("orderId") REFERENCES %I.%I ("orderId")
                ON DELETE CASCADE ON UPDATE CASCADE
        )', target_schema, order_detail_table, target_schema, order_table);

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I.%I (
            "supplierId" SERIAL PRIMARY KEY, "SupplierName" VARCHAR NOT NULL,
            "supplierPhone1" VARCHAR(14), "supplierPhone2" VARCHAR(14),
            "SupplierLocation" VARCHAR, "suplierMajor" VARCHAR(20),
            "supplierRemainig" INTEGER DEFAULT 0, "supplierTotalSales" INTEGER DEFAULT 0,
            payment_terms_days INTEGER NOT NULL DEFAULT 0,
            "supplierStatus" VARCHAR(32) NOT NULL DEFAULT ''active'',
            "archivedAt" TIMESTAMP NULL, "archivedBy" INTEGER NULL,
            "archiveReason" VARCHAR(500) NULL, "normalizedSupplierName" VARCHAR(255),
            "normalizedSupplierPhone1" VARCHAR(64)
        )', target_schema, supplier_table);

    EXECUTE format(
        'CREATE TABLE IF NOT EXISTS %I.%I (
            "transId" SERIAL PRIMARY KEY, "productId" INTEGER,
            "userName" VARCHAR(15), "supplierId" INTEGER,
            "transactionType" VARCHAR(15), "NumItems" INTEGER,
            "transTotal" INTEGER, "payType" VARCHAR, time TIMESTAMP,
            "RemainingAmount" INTEGER
        )', target_schema, transaction_table);

    EXECUTE format('ALTER TABLE %I.%I ADD COLUMN IF NOT EXISTS shift_id INTEGER', target_schema, order_table);
    EXECUTE format(
        'ALTER TABLE %I.%I
            ADD COLUMN IF NOT EXISTS payment_terms_days INTEGER NOT NULL DEFAULT 0,
            ADD COLUMN IF NOT EXISTS "supplierStatus" VARCHAR(32) NOT NULL DEFAULT ''active'',
            ADD COLUMN IF NOT EXISTS "archivedAt" TIMESTAMP NULL,
            ADD COLUMN IF NOT EXISTS "archivedBy" INTEGER NULL,
            ADD COLUMN IF NOT EXISTS "archiveReason" VARCHAR(500) NULL,
            ADD COLUMN IF NOT EXISTS "normalizedSupplierName" VARCHAR(255),
            ADD COLUMN IF NOT EXISTS "normalizedSupplierPhone1" VARCHAR(64)',
        target_schema, supplier_table);

    PERFORM public.add_offline_sync_columns_to_table(target_schema, order_table);
    PERFORM public.add_offline_sync_columns_to_table(target_schema, order_detail_table);
    PERFORM public.add_offline_sync_columns_to_table(target_schema, transaction_table);
    PERFORM public.create_pos_receipt_sequences_tables_for_tenant(target_schema, target_company_id);

    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("orderTime" DESC)',
        'idx_posorder_' || target_branch_id || '_time', target_schema, order_table);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("clientId", "orderTime" DESC)',
        'idx_posorder_' || target_branch_id || '_client_time', target_schema, order_table);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("clientId", "orderTime" DESC) WHERE "clientId" IS NOT NULL AND "clientId" > 0',
        'idx_posorder_' || target_branch_id || '_valid_client_time', target_schema, order_table);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("orderId")',
        'idx_posorderdetail_' || target_branch_id || '_order', target_schema, order_detail_table);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("productId")',
        'idx_posorderdetail_' || target_branch_id || '_product', target_schema, order_detail_table);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("orderId", "productId")',
        'idx_posorderdetail_' || target_branch_id || '_order_product', target_schema, order_detail_table);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.%I ("bouncedBack")',
        'idx_posorderdetail_' || target_branch_id || '_bounced', target_schema, order_detail_table);
END;
$$;
