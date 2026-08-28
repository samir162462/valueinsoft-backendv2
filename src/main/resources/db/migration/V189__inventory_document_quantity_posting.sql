-- Phase 5 quantity-tracked completion, backorder linkage, and linked reversal.
-- Serialized/IMEI stock remains intentionally excluded by the Java adapter until
-- an identifier-aware posting increment is delivered.

CREATE OR REPLACE FUNCTION public.inventory_document_protect_snapshot()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.status IN ('COMPLETED', 'REVERSED') OR OLD.completion_snapshot IS NOT NULL THEN
            RAISE EXCEPTION 'Completed inventory documents are immutable';
        END IF;
        RETURN OLD;
    END IF;

    IF OLD.status IN ('COMPLETED', 'REVERSED') THEN
        IF OLD.status = 'COMPLETED'
           AND NEW.status = 'REVERSED'
           AND NEW.version = OLD.version + 1
           AND (to_jsonb(NEW) - ARRAY[
                   'status', 'updated_at', 'version', 'reversed_by', 'reversed_at'
               ]::TEXT[])
               IS NOT DISTINCT FROM
               (to_jsonb(OLD) - ARRAY[
                   'status', 'updated_at', 'version', 'reversed_by', 'reversed_at'
               ]::TEXT[]) THEN
            RETURN NEW;
        END IF;
        RAISE EXCEPTION 'Completed inventory documents are immutable';
    END IF;

    IF OLD.completion_snapshot IS NOT NULL
       AND NEW.completion_snapshot IS DISTINCT FROM OLD.completion_snapshot THEN
        RAISE EXCEPTION 'Completed inventory document snapshots are immutable';
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.inventory_document_validate_backorder()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    source_status TEXT;
    source_type TEXT;
    source_branch_id INTEGER;
    source_reversal_of BIGINT;
BEGIN
    IF TG_OP = 'UPDATE'
       AND NEW.backorder_of_document_id IS DISTINCT FROM OLD.backorder_of_document_id THEN
        RAISE EXCEPTION USING
            ERRCODE = 'check_violation',
            MESSAGE = 'Inventory document backorder linkage is immutable';
    END IF;

    IF NEW.backorder_of_document_id IS NULL THEN
        RETURN NEW;
    END IF;
    IF NEW.backorder_of_document_id = NEW.document_id THEN
        RAISE EXCEPTION USING
            ERRCODE = 'check_violation',
            MESSAGE = 'An inventory document cannot be its own backorder';
    END IF;

    EXECUTE format(
        'SELECT status, document_type, branch_id, reversal_of_document_id
           FROM %I.inventory_document
          WHERE company_id = $1 AND document_id = $2
          FOR UPDATE',
        TG_TABLE_SCHEMA
    )
    INTO source_status, source_type, source_branch_id, source_reversal_of
    USING NEW.company_id, NEW.backorder_of_document_id;

    IF source_status IS NULL
       OR source_status NOT IN ('IN_PROGRESS', 'COMPLETED')
       OR source_reversal_of IS NOT NULL
       OR source_type IS DISTINCT FROM NEW.document_type
       OR source_branch_id IS DISTINCT FROM NEW.branch_id THEN
        RAISE EXCEPTION USING
            ERRCODE = 'check_violation',
            MESSAGE = 'Backorder must link to an eligible source of the same type and branch';
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.ensure_inventory_document_quantity_posting_for_tenant(
    target_schema TEXT,
    target_company_id INTEGER
) RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    expected_schema TEXT := format('c_%s', target_company_id);
    document_table REGCLASS;
    ledger_table REGCLASS;
    movement_table REGCLASS;
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_schema IS NULL OR target_schema <> expected_schema THEN
        RAISE EXCEPTION 'target_schema must equal %', expected_schema;
    END IF;

    PERFORM public.ensure_inventory_document_lifecycle_for_tenant(
        target_schema,
        target_company_id
    );

    document_table := to_regclass(format('%I.inventory_document', target_schema));
    ledger_table := to_regclass(format('%I.inventory_stock_ledger', target_schema));
    movement_table := to_regclass(format('%I.inventory_stock_movement', target_schema));
    IF document_table IS NULL
       OR ledger_table IS NULL
       OR movement_table IS NULL
       OR to_regclass(format('%I.inventory_branch_stock_balance', target_schema)) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % is missing stock-posting prerequisites', target_schema;
    END IF;

    EXECUTE format('
        ALTER TABLE %I.inventory_document
            ADD COLUMN IF NOT EXISTS backorder_of_document_id BIGINT,
            ADD COLUMN IF NOT EXISTS completed_by VARCHAR(120),
            ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS reversed_by VARCHAR(120),
            ADD COLUMN IF NOT EXISTS reversed_at TIMESTAMPTZ
    ', target_schema);

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = document_table
          AND conname = 'inventory_document_backorder_fk'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_document
                ADD CONSTRAINT inventory_document_backorder_fk
                FOREIGN KEY (company_id, backorder_of_document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        ', target_schema, target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = document_table
          AND conname = 'inventory_document_backorder_self_ck'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_document
                ADD CONSTRAINT inventory_document_backorder_self_ck
                CHECK (
                    backorder_of_document_id IS NULL
                    OR backorder_of_document_id <> document_id
                )
        ', target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = document_table
          AND conname = 'inventory_document_completion_actor_ck'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_document
                ADD CONSTRAINT inventory_document_completion_actor_ck
                CHECK (
                    (
                        status IN (''COMPLETED'', ''REVERSED'')
                        AND completed_by IS NOT NULL
                        AND completed_at IS NOT NULL
                    )
                    OR (
                        status NOT IN (''COMPLETED'', ''REVERSED'')
                        AND completed_by IS NULL
                        AND completed_at IS NULL
                    )
                )
        ', target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = document_table
          AND conname = 'inventory_document_reversal_actor_ck'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_document
                ADD CONSTRAINT inventory_document_reversal_actor_ck
                CHECK (
                    (
                        status = ''REVERSED''
                        AND reversed_by IS NOT NULL
                        AND reversed_at IS NOT NULL
                    )
                    OR (
                        status <> ''REVERSED''
                        AND reversed_by IS NULL
                        AND reversed_at IS NULL
                    )
                )
        ', target_schema);
    END IF;

    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_document (company_id, backorder_of_document_id)
            WHERE backorder_of_document_id IS NOT NULL
    ', 'ux_' || target_schema || '_inventory_document_backorder', target_schema);

    EXECUTE format('
        DROP TRIGGER IF EXISTS inventory_document_backorder_guard
        ON %I.inventory_document
    ', target_schema);
    EXECUTE format('
        CREATE TRIGGER inventory_document_backorder_guard
        BEFORE INSERT OR UPDATE ON %I.inventory_document
        FOR EACH ROW EXECUTE FUNCTION public.inventory_document_validate_backorder()
    ', target_schema);

    EXECUTE format('
        ALTER TABLE %I.inventory_branch_stock_balance
            ALTER COLUMN quantity TYPE NUMERIC(19, 6)
                USING quantity::NUMERIC(19, 6),
            ALTER COLUMN reserved_qty TYPE NUMERIC(19, 6)
                USING reserved_qty::NUMERIC(19, 6)
    ', target_schema);
    EXECUTE format('
        ALTER TABLE %I.inventory_stock_ledger
            ALTER COLUMN quantity_delta TYPE NUMERIC(19, 6)
                USING quantity_delta::NUMERIC(19, 6),
            ADD COLUMN IF NOT EXISTS inventory_document_id BIGINT,
            ADD COLUMN IF NOT EXISTS inventory_document_line_id BIGINT
    ', target_schema);
    EXECUTE format('
        ALTER TABLE %I.inventory_stock_movement
            ALTER COLUMN quantity_delta TYPE NUMERIC(19, 6)
                USING quantity_delta::NUMERIC(19, 6),
            ADD COLUMN IF NOT EXISTS inventory_document_id BIGINT,
            ADD COLUMN IF NOT EXISTS inventory_document_line_id BIGINT
    ', target_schema);

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = ledger_table
          AND conname = 'inventory_stock_ledger_document_fk'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_stock_ledger
                ADD CONSTRAINT inventory_stock_ledger_document_fk
                FOREIGN KEY (company_id, inventory_document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        ', target_schema, target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = ledger_table
          AND conname = 'inventory_stock_ledger_document_line_fk'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_stock_ledger
                ADD CONSTRAINT inventory_stock_ledger_document_line_fk
                FOREIGN KEY (company_id, inventory_document_line_id)
                REFERENCES %I.inventory_document_line (company_id, document_line_id)
        ', target_schema, target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = movement_table
          AND conname = 'inventory_stock_movement_document_fk'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_stock_movement
                ADD CONSTRAINT inventory_stock_movement_document_fk
                FOREIGN KEY (company_id, inventory_document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        ', target_schema, target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = movement_table
          AND conname = 'inventory_stock_movement_document_line_fk'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_stock_movement
                ADD CONSTRAINT inventory_stock_movement_document_line_fk
                FOREIGN KEY (company_id, inventory_document_line_id)
                REFERENCES %I.inventory_document_line (company_id, document_line_id)
        ', target_schema, target_schema);
    END IF;

    EXECUTE format('
        CREATE INDEX IF NOT EXISTS %I
            ON %I.inventory_stock_ledger
                (company_id, inventory_document_id, inventory_document_line_id)
            WHERE inventory_document_id IS NOT NULL
    ', 'idx_' || target_schema || '_inventory_stock_ledger_document', target_schema);
    EXECUTE format('
        CREATE INDEX IF NOT EXISTS %I
            ON %I.inventory_stock_movement
                (company_id, inventory_document_id, inventory_document_line_id)
            WHERE inventory_document_id IS NOT NULL
    ', 'idx_' || target_schema || '_inventory_stock_movement_document', target_schema);

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = target_schema
          AND table_name = 'inventory_document'
          AND column_name = 'backorder_of_document_id'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgrelid = to_regclass(format('%I.inventory_document', target_schema))
          AND tgname = 'inventory_document_backorder_guard'
          AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = to_regclass(format('%I.inventory_stock_movement', target_schema))
          AND conname = 'inventory_stock_movement_document_line_fk'
    ) THEN
        RAISE EXCEPTION 'Tenant schema % has incomplete quantity-posting shape', target_schema;
    END IF;

    INSERT INTO public.inventory_tenant_schema_version (
        company_id, schema_name, inventory_foundation_version, verified_at
    ) VALUES (target_company_id, target_schema, 189, NOW())
    ON CONFLICT (company_id) DO UPDATE
    SET schema_name = EXCLUDED.schema_name,
        inventory_foundation_version = GREATEST(
            public.inventory_tenant_schema_version.inventory_foundation_version,
            EXCLUDED.inventory_foundation_version
        ),
        verified_at = EXCLUDED.verified_at;
END;
$$;

INSERT INTO public.platform_capabilities (
    capability_key, module_id, resource, action, scope_type, status, description
) VALUES
    ('inventory.operation.complete', 'inventory', 'operation', 'complete', 'branch', 'active',
     'Complete quantity-tracked inventory operations and post stock.'),
    ('inventory.operation.reverse', 'inventory', 'operation', 'reverse', 'branch', 'active',
     'Create linked inverse documents for completed inventory operations.')
ON CONFLICT (capability_key) DO UPDATE
SET module_id = EXCLUDED.module_id,
    resource = EXCLUDED.resource,
    action = EXCLUDED.action,
    scope_type = EXCLUDED.scope_type,
    status = EXCLUDED.status,
    description = EXCLUDED.description,
    updated_at = NOW();

INSERT INTO public.role_grants (
    role_id, capability_key, scope_type, grant_mode, grant_version
)
SELECT role_id, capability_key, scope_type, 'allow', 'v1'
FROM (VALUES
    ('Owner', 'company'),
    ('BranchManager', 'branch')
) AS role_scope(role_id, scope_type)
CROSS JOIN (VALUES
    ('inventory.operation.complete'),
    ('inventory.operation.reverse')
) AS capability(capability_key)
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode,
    grant_version = EXCLUDED.grant_version;

INSERT INTO public.role_grants (
    role_id, capability_key, scope_type, grant_mode, grant_version
) VALUES (
    'InventoryClerk', 'inventory.operation.complete', 'branch', 'allow', 'v1'
)
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode,
    grant_version = EXCLUDED.grant_version;

DO $$
DECLARE
    company_record RECORD;
    target_schema TEXT;
BEGIN
    FOR company_record IN SELECT id FROM public."Company" ORDER BY id LOOP
        target_schema := format('c_%s', company_record.id);
        IF to_regnamespace(target_schema) IS NOT NULL
           AND to_regclass(format('%I.inventory_product', target_schema)) IS NOT NULL THEN
            PERFORM public.ensure_inventory_document_quantity_posting_for_tenant(
                target_schema,
                company_record.id
            );
        END IF;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.inventory_document_quantity_posting_drift()
RETURNS TABLE (company_id INTEGER, schema_name TEXT, missing_object TEXT)
LANGUAGE sql STABLE AS $$
    SELECT company.id,
           format('c_%s', company.id),
           required.object_name
    FROM public."Company" company
    CROSS JOIN (VALUES
        ('column:inventory_document.backorder_of_document_id'),
        ('column:inventory_document.completed_at'),
        ('column:inventory_stock_ledger.inventory_document_id'),
        ('column:inventory_stock_movement.inventory_document_id'),
        ('trigger:inventory_document_backorder_guard')
    ) AS required(object_name)
    WHERE to_regnamespace(format('c_%s', company.id)) IS NOT NULL
      AND CASE required.object_name
          WHEN 'column:inventory_document.backorder_of_document_id' THEN NOT EXISTS (
              SELECT 1 FROM information_schema.columns
              WHERE table_schema = format('c_%s', company.id)
                AND table_name = 'inventory_document'
                AND column_name = 'backorder_of_document_id'
          )
          WHEN 'column:inventory_document.completed_at' THEN NOT EXISTS (
              SELECT 1 FROM information_schema.columns
              WHERE table_schema = format('c_%s', company.id)
                AND table_name = 'inventory_document'
                AND column_name = 'completed_at'
          )
          WHEN 'column:inventory_stock_ledger.inventory_document_id' THEN NOT EXISTS (
              SELECT 1 FROM information_schema.columns
              WHERE table_schema = format('c_%s', company.id)
                AND table_name = 'inventory_stock_ledger'
                AND column_name = 'inventory_document_id'
          )
          WHEN 'column:inventory_stock_movement.inventory_document_id' THEN NOT EXISTS (
              SELECT 1 FROM information_schema.columns
              WHERE table_schema = format('c_%s', company.id)
                AND table_name = 'inventory_stock_movement'
                AND column_name = 'inventory_document_id'
          )
          ELSE NOT EXISTS (
              SELECT 1 FROM pg_trigger
              WHERE tgrelid = to_regclass(format(
                        '%I.inventory_document', format('c_%s', company.id)
                    ))
                AND tgname = 'inventory_document_backorder_guard'
                AND NOT tgisinternal
          )
      END
    ORDER BY company.id, required.object_name;
$$;
