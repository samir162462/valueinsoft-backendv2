-- Phase 5 inventory document lifecycle foundation.
-- Branch-based by design: no warehouse/location dependency is introduced.
-- Completion and reversal columns are reserved, but stock-posting commands are
-- intentionally delivered in a later increment.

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
           AND (to_jsonb(NEW) - ARRAY['status', 'updated_at', 'version']::TEXT[])
               IS NOT DISTINCT FROM
               (to_jsonb(OLD) - ARRAY['status', 'updated_at', 'version']::TEXT[]) THEN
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

CREATE OR REPLACE FUNCTION public.inventory_document_append_only()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Inventory document history is append-only';
END;
$$;

CREATE OR REPLACE FUNCTION public.inventory_document_protect_line()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
DECLARE
    old_parent_status TEXT;
    new_parent_status TEXT;
BEGIN
    IF TG_OP IN ('UPDATE', 'DELETE') THEN
        EXECUTE format(
            'SELECT status FROM %I.inventory_document WHERE document_id = $1',
            TG_TABLE_SCHEMA
        ) INTO old_parent_status USING OLD.document_id;

        IF old_parent_status IN ('COMPLETED', 'REVERSED') THEN
            RAISE EXCEPTION 'Completed inventory document lines are immutable';
        END IF;
    END IF;

    IF TG_OP IN ('INSERT', 'UPDATE') THEN
        EXECUTE format(
            'SELECT status FROM %I.inventory_document WHERE document_id = $1',
            TG_TABLE_SCHEMA
        ) INTO new_parent_status USING NEW.document_id;

        IF new_parent_status IN ('COMPLETED', 'REVERSED') THEN
            RAISE EXCEPTION 'Completed inventory document lines are immutable';
        END IF;
    END IF;

    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.inventory_document_validate_lifecycle()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    original_status TEXT;
    original_type TEXT;
    original_branch_id INTEGER;
    original_reversal_of BIGINT;
    completed_reversal_exists BOOLEAN;
BEGIN
    IF TG_OP = 'INSERT' AND NEW.status <> 'DRAFT' THEN
        RAISE EXCEPTION USING
            ERRCODE = 'check_violation',
            MESSAGE = 'Inventory documents must be inserted as DRAFT';
    END IF;

    IF TG_OP = 'UPDATE'
       AND NEW.reversal_of_document_id IS DISTINCT FROM OLD.reversal_of_document_id THEN
        RAISE EXCEPTION USING
            ERRCODE = 'check_violation',
            MESSAGE = 'Inventory document reversal linkage is immutable';
    END IF;

    IF NEW.reversal_of_document_id IS NOT NULL THEN
        IF NEW.reversal_of_document_id = NEW.document_id THEN
            RAISE EXCEPTION USING
                ERRCODE = 'check_violation',
                MESSAGE = 'An inventory document cannot reverse itself';
        END IF;

        EXECUTE format(
            'SELECT status, document_type, branch_id, reversal_of_document_id
               FROM %I.inventory_document
              WHERE company_id = $1 AND document_id = $2
              FOR UPDATE',
            TG_TABLE_SCHEMA
        )
        INTO original_status, original_type, original_branch_id, original_reversal_of
        USING NEW.company_id, NEW.reversal_of_document_id;

        IF original_status IS NULL
           OR original_status <> 'COMPLETED'
           OR original_reversal_of IS NOT NULL
           OR original_type IS DISTINCT FROM NEW.document_type
           OR original_branch_id IS DISTINCT FROM NEW.branch_id THEN
            RAISE EXCEPTION USING
                ERRCODE = 'check_violation',
                MESSAGE = 'Reversal must link to an eligible completed original of the same type and branch';
        END IF;
    END IF;

    IF TG_OP = 'UPDATE' AND NEW.status IS DISTINCT FROM OLD.status THEN
        IF NOT (
            (OLD.status = 'DRAFT' AND NEW.status IN ('PENDING_APPROVAL', 'APPROVED', 'CANCELLED'))
            OR (OLD.status = 'PENDING_APPROVAL' AND NEW.status IN ('APPROVED', 'CANCELLED'))
            OR (OLD.status = 'APPROVED' AND NEW.status IN ('IN_PROGRESS', 'CANCELLED'))
            OR (OLD.status = 'IN_PROGRESS' AND NEW.status IN ('COMPLETED', 'CANCELLED'))
            OR (OLD.status = 'COMPLETED' AND NEW.status = 'REVERSED')
        ) THEN
            RAISE EXCEPTION USING
                ERRCODE = 'check_violation',
                MESSAGE = format(
                    'Invalid inventory document transition %s -> %s',
                    OLD.status,
                    NEW.status
                );
        END IF;

        IF OLD.status = 'COMPLETED' AND NEW.status = 'REVERSED' THEN
            EXECUTE format(
                'SELECT EXISTS (
                     SELECT 1
                       FROM %I.inventory_document
                      WHERE company_id = $1
                        AND reversal_of_document_id = $2
                        AND status = ''COMPLETED''
                 )',
                TG_TABLE_SCHEMA
            )
            INTO completed_reversal_exists
            USING OLD.company_id, OLD.document_id;

            IF NOT COALESCE(completed_reversal_exists, FALSE) THEN
                RAISE EXCEPTION USING
                    ERRCODE = 'check_violation',
                    MESSAGE = 'A completed linked reversal is required before marking the original REVERSED';
            END IF;
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.ensure_inventory_document_lifecycle_for_tenant(
    target_schema TEXT,
    target_company_id INTEGER
) RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    expected_schema TEXT := format('c_%s', target_company_id);
    required_name TEXT;
    required_object RECORD;
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_schema IS NULL OR target_schema <> expected_schema THEN
        RAISE EXCEPTION 'target_schema must equal %', expected_schema;
    END IF;
    IF to_regnamespace(target_schema) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % does not exist', target_schema;
    END IF;
    IF to_regclass(format('%I.inventory_product', target_schema)) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % is missing inventory_product', target_schema;
    END IF;

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_number_sequence (
            company_id INTEGER NOT NULL,
            branch_id INTEGER NOT NULL,
            document_type VARCHAR(32) NOT NULL,
            period_year INTEGER NOT NULL,
            last_number BIGINT NOT NULL DEFAULT 0,
            version BIGINT NOT NULL DEFAULT 0,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            PRIMARY KEY (company_id, branch_id, document_type, period_year),
            CONSTRAINT inventory_document_sequence_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_sequence_type_ck CHECK (document_type IN (
                ''RECEIPT'', ''DELIVERY'', ''INTERNAL_TRANSFER'', ''ADJUSTMENT'',
                ''COUNT_ADJUSTMENT'', ''DAMAGE_SCRAP'', ''SUPPLIER_RETURN'', ''CUSTOMER_RETURN''
            )),
            CONSTRAINT inventory_document_sequence_value_ck
                CHECK (period_year BETWEEN 2000 AND 9999 AND last_number >= 0 AND version >= 0),
            CONSTRAINT inventory_document_sequence_company_fk
                FOREIGN KEY (company_id) REFERENCES public."Company" (id),
            CONSTRAINT inventory_document_sequence_branch_fk
                FOREIGN KEY (company_id, branch_id)
                REFERENCES public."Branch" ("companyId", "branchId")
        )
    ', target_schema, target_company_id);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document (
            document_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            branch_id INTEGER NOT NULL,
            document_number VARCHAR(80) NOT NULL,
            document_type VARCHAR(32) NOT NULL,
            status VARCHAR(32) NOT NULL DEFAULT ''DRAFT'',
            approval_required BOOLEAN NOT NULL,
            source_branch_id INTEGER,
            destination_branch_id INTEGER,
            document_date DATE NOT NULL DEFAULT CURRENT_DATE,
            party_type VARCHAR(24),
            party_id BIGINT,
            currency_code CHAR(3) NOT NULL DEFAULT ''EGP'',
            notes VARCHAR(2000),
            completion_snapshot JSONB,
            reversal_of_document_id BIGINT,
            created_by VARCHAR(120) NOT NULL,
            submitted_by VARCHAR(120),
            submitted_at TIMESTAMPTZ,
            approved_by VARCHAR(120),
            approved_at TIMESTAMPTZ,
            started_by VARCHAR(120),
            started_at TIMESTAMPTZ,
            cancelled_by VARCHAR(120),
            cancelled_at TIMESTAMPTZ,
            cancellation_reason VARCHAR(500),
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            version BIGINT NOT NULL DEFAULT 0,
            CONSTRAINT inventory_document_company_document_uk UNIQUE (company_id, document_id),
            CONSTRAINT inventory_document_number_uk UNIQUE (company_id, branch_id, document_number),
            CONSTRAINT inventory_document_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_type_ck CHECK (document_type IN (
                ''RECEIPT'', ''DELIVERY'', ''INTERNAL_TRANSFER'', ''ADJUSTMENT'',
                ''COUNT_ADJUSTMENT'', ''DAMAGE_SCRAP'', ''SUPPLIER_RETURN'', ''CUSTOMER_RETURN''
            )),
            CONSTRAINT inventory_document_status_ck CHECK (status IN (
                ''DRAFT'', ''PENDING_APPROVAL'', ''APPROVED'', ''IN_PROGRESS'',
                ''COMPLETED'', ''CANCELLED'', ''REVERSED''
            )),
            CONSTRAINT inventory_document_version_ck CHECK (version >= 0),
            CONSTRAINT inventory_document_currency_ck CHECK (currency_code ~ ''^[A-Z]{3}$''),
            CONSTRAINT inventory_document_party_ck CHECK (
                (party_type IS NULL AND party_id IS NULL)
                OR (party_type IS NOT NULL AND party_id IS NOT NULL)
            ),
            CONSTRAINT inventory_document_reversal_self_ck CHECK (
                reversal_of_document_id IS NULL OR reversal_of_document_id <> document_id
            ),
            CONSTRAINT inventory_document_transfer_ck CHECK (
                (
                    document_type = ''INTERNAL_TRANSFER''
                    AND source_branch_id IS NOT NULL
                    AND destination_branch_id IS NOT NULL
                    AND source_branch_id <> destination_branch_id
                    AND source_branch_id = branch_id
                )
                OR (
                    document_type <> ''INTERNAL_TRANSFER''
                    AND source_branch_id IS NULL
                    AND destination_branch_id IS NULL
                )
            ),
            CONSTRAINT inventory_document_snapshot_status_ck CHECK (
                (
                    status IN (''COMPLETED'', ''REVERSED'')
                    AND completion_snapshot IS NOT NULL
                    AND jsonb_typeof(completion_snapshot) = ''object''
                )
                OR (
                    status NOT IN (''COMPLETED'', ''REVERSED'')
                    AND completion_snapshot IS NULL
                )
            ),
            CONSTRAINT inventory_document_company_fk
                FOREIGN KEY (company_id) REFERENCES public."Company" (id),
            CONSTRAINT inventory_document_branch_fk
                FOREIGN KEY (company_id, branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_document_source_branch_fk
                FOREIGN KEY (company_id, source_branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_document_destination_branch_fk
                FOREIGN KEY (company_id, destination_branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_document_reversal_fk
                FOREIGN KEY (company_id, reversal_of_document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);

    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I.inventory_document
        (company_id, reversal_of_document_id) WHERE reversal_of_document_id IS NOT NULL',
        'ux_' || target_schema || '_inventory_document_reversal', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document
        (company_id, branch_id, status, document_date DESC, document_id DESC)',
        'idx_' || target_schema || '_inventory_document_status', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document
        (company_id, branch_id, document_type, document_date DESC, document_id DESC)',
        'idx_' || target_schema || '_inventory_document_type', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document
        (company_id, branch_id, document_date DESC, document_id DESC)',
        'idx_' || target_schema || '_inventory_document_browse', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_line (
            document_line_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            document_id BIGINT NOT NULL,
            line_number INTEGER NOT NULL,
            product_id BIGINT NOT NULL,
            quantity_direction VARCHAR(12) NOT NULL,
            requested_quantity NUMERIC(19, 6) NOT NULL,
            processed_quantity NUMERIC(19, 6) NOT NULL DEFAULT 0,
            uom_code VARCHAR(20) NOT NULL DEFAULT ''PCS'',
            unit_cost NUMERIC(19, 4),
            reason_code VARCHAR(80),
            source_document_line_id BIGINT,
            metadata JSONB NOT NULL DEFAULT ''{}''::jsonb,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            version BIGINT NOT NULL DEFAULT 0,
            CONSTRAINT inventory_document_line_company_line_uk UNIQUE (company_id, document_line_id),
            CONSTRAINT inventory_document_line_number_uk UNIQUE (company_id, document_id, line_number),
            CONSTRAINT inventory_document_line_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_line_direction_ck CHECK (quantity_direction IN (''IN'', ''OUT'')),
            CONSTRAINT inventory_document_line_requested_ck CHECK (requested_quantity > 0),
            CONSTRAINT inventory_document_line_processed_ck
                CHECK (processed_quantity >= 0 AND processed_quantity <= requested_quantity),
            CONSTRAINT inventory_document_line_cost_ck CHECK (unit_cost IS NULL OR unit_cost >= 0),
            CONSTRAINT inventory_document_line_version_ck CHECK (version >= 0),
            CONSTRAINT inventory_document_line_document_fk
                FOREIGN KEY (company_id, document_id)
                REFERENCES %I.inventory_document (company_id, document_id) ON DELETE CASCADE,
            CONSTRAINT inventory_document_line_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id),
            CONSTRAINT inventory_document_line_source_fk
                FOREIGN KEY (company_id, source_document_line_id)
                REFERENCES %I.inventory_document_line (company_id, document_line_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_line
        (company_id, product_id, document_id)',
        'idx_' || target_schema || '_inventory_document_line_product', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_attachment (
            attachment_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            document_id BIGINT NOT NULL,
            attachment_type VARCHAR(24) NOT NULL DEFAULT ''DOCUMENT'',
            file_name VARCHAR(255) NOT NULL,
            file_url TEXT NOT NULL,
            mime_type VARCHAR(120),
            created_by VARCHAR(120) NOT NULL,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_document_attachment_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_attachment_type_ck
                CHECK (attachment_type IN (''DOCUMENT'', ''IMAGE'', ''CERTIFICATE'')),
            CONSTRAINT inventory_document_attachment_document_fk
                FOREIGN KEY (company_id, document_id)
                REFERENCES %I.inventory_document (company_id, document_id) ON DELETE CASCADE
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_attachment
        (company_id, document_id, created_at)',
        'idx_' || target_schema || '_inventory_document_attachment', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_approval (
            approval_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            document_id BIGINT NOT NULL,
            action VARCHAR(32) NOT NULL,
            from_status VARCHAR(32),
            to_status VARCHAR(32) NOT NULL,
            actor_name VARCHAR(120) NOT NULL,
            reason VARCHAR(500),
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_document_approval_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_approval_action_ck CHECK (action IN (
                ''SUBMITTED'', ''AUTO_APPROVED'', ''APPROVED'', ''REJECTED'', ''CANCELLED''
            )),
            CONSTRAINT inventory_document_approval_document_fk
                FOREIGN KEY (company_id, document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_approval
        (company_id, document_id, created_at, approval_id)',
        'idx_' || target_schema || '_inventory_document_approval', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_activity (
            activity_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            document_id BIGINT NOT NULL,
            event_type VARCHAR(40) NOT NULL,
            from_status VARCHAR(32),
            to_status VARCHAR(32),
            actor_name VARCHAR(120) NOT NULL,
            reason VARCHAR(500),
            metadata JSONB NOT NULL DEFAULT ''{}''::jsonb,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_document_activity_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_activity_document_fk
                FOREIGN KEY (company_id, document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_activity
        (company_id, document_id, created_at, activity_id)',
        'idx_' || target_schema || '_inventory_document_activity', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_command (
            command_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            branch_id INTEGER NOT NULL,
            document_id BIGINT,
            command_type VARCHAR(32) NOT NULL,
            idempotency_key VARCHAR(160) NOT NULL,
            request_hash VARCHAR(128) NOT NULL,
            status VARCHAR(20) NOT NULL DEFAULT ''PENDING'',
            response_payload JSONB,
            created_by VARCHAR(120) NOT NULL,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            completed_at TIMESTAMPTZ,
            CONSTRAINT inventory_document_command_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_command_type_ck CHECK (command_type IN (
                ''CREATE'', ''SUBMIT'', ''APPROVE'', ''START'', ''CANCEL'', ''COMPLETE'', ''REVERSE''
            )),
            CONSTRAINT inventory_document_command_status_ck CHECK (status IN (''PENDING'', ''COMPLETED'')),
            CONSTRAINT inventory_document_command_key_ck CHECK (btrim(idempotency_key) <> ''''),
            CONSTRAINT inventory_document_command_hash_ck CHECK (btrim(request_hash) <> ''''),
            CONSTRAINT inventory_document_command_company_fk
                FOREIGN KEY (company_id) REFERENCES public."Company" (id),
            CONSTRAINT inventory_document_command_branch_fk
                FOREIGN KEY (company_id, branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_document_command_document_fk
                FOREIGN KEY (company_id, document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I.inventory_document_command
        (company_id, branch_id, command_type, idempotency_key)',
        'ux_' || target_schema || '_inventory_document_command_key', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_command
        (company_id, document_id, created_at DESC)',
        'idx_' || target_schema || '_inventory_document_command_document', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_finance_outbox (
            outbox_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            branch_id INTEGER NOT NULL,
            document_id BIGINT NOT NULL,
            event_type VARCHAR(64) NOT NULL,
            idempotency_key VARCHAR(160) NOT NULL,
            payload JSONB NOT NULL,
            status VARCHAR(20) NOT NULL DEFAULT ''PENDING'',
            attempt_count INTEGER NOT NULL DEFAULT 0,
            next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            last_error TEXT,
            published_at TIMESTAMPTZ,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_document_outbox_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_outbox_status_ck CHECK (status IN (
                ''PENDING'', ''PROCESSING'', ''PUBLISHED'', ''FAILED'', ''CANCELLED''
            )),
            CONSTRAINT inventory_document_outbox_attempt_ck CHECK (attempt_count >= 0),
            CONSTRAINT inventory_document_outbox_payload_ck CHECK (jsonb_typeof(payload) = ''object''),
            CONSTRAINT inventory_document_outbox_company_fk
                FOREIGN KEY (company_id) REFERENCES public."Company" (id),
            CONSTRAINT inventory_document_outbox_branch_fk
                FOREIGN KEY (company_id, branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_document_outbox_document_fk
                FOREIGN KEY (company_id, document_id)
                REFERENCES %I.inventory_document (company_id, document_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I.inventory_document_finance_outbox
        (company_id, idempotency_key)',
        'ux_' || target_schema || '_inventory_document_outbox_key', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_finance_outbox
        (company_id, status, next_attempt_at, outbox_id)',
        'idx_' || target_schema || '_inventory_document_outbox_dispatch', target_schema);

    EXECUTE format('DROP TRIGGER IF EXISTS inventory_document_snapshot_guard ON %I.inventory_document',
        target_schema);
    EXECUTE format('DROP TRIGGER IF EXISTS inventory_document_lifecycle_guard ON %I.inventory_document',
        target_schema);
    EXECUTE format('CREATE TRIGGER inventory_document_lifecycle_guard
        BEFORE INSERT OR UPDATE ON %I.inventory_document
        FOR EACH ROW EXECUTE FUNCTION public.inventory_document_validate_lifecycle()', target_schema);
    EXECUTE format('CREATE TRIGGER inventory_document_snapshot_guard
        BEFORE UPDATE OR DELETE ON %I.inventory_document
        FOR EACH ROW EXECUTE FUNCTION public.inventory_document_protect_snapshot()', target_schema);

    EXECUTE format('DROP TRIGGER IF EXISTS inventory_document_line_completion_guard
        ON %I.inventory_document_line', target_schema);
    EXECUTE format('CREATE TRIGGER inventory_document_line_completion_guard
        BEFORE INSERT OR UPDATE OR DELETE ON %I.inventory_document_line
        FOR EACH ROW EXECUTE FUNCTION public.inventory_document_protect_line()', target_schema);

    EXECUTE format('DROP TRIGGER IF EXISTS inventory_document_approval_append_only
        ON %I.inventory_document_approval', target_schema);
    EXECUTE format('CREATE TRIGGER inventory_document_approval_append_only
        BEFORE UPDATE OR DELETE ON %I.inventory_document_approval
        FOR EACH ROW EXECUTE FUNCTION public.inventory_document_append_only()', target_schema);

    EXECUTE format('DROP TRIGGER IF EXISTS inventory_document_activity_append_only
        ON %I.inventory_document_activity', target_schema);
    EXECUTE format('CREATE TRIGGER inventory_document_activity_append_only
        BEFORE UPDATE OR DELETE ON %I.inventory_document_activity
        FOR EACH ROW EXECUTE FUNCTION public.inventory_document_append_only()', target_schema);

    IF to_regclass(format('%I.inventory_document', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_line', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_attachment', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_approval', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_activity', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_command', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_number_sequence', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_finance_outbox', target_schema)) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % is missing required inventory document tables', target_schema;
    END IF;

    FOR required_object IN
        SELECT *
        FROM (VALUES
            ('inventory_document', 'document_id'),
            ('inventory_document', 'document_type'),
            ('inventory_document', 'status'),
            ('inventory_document', 'approval_required'),
            ('inventory_document', 'completion_snapshot'),
            ('inventory_document', 'reversal_of_document_id'),
            ('inventory_document', 'version'),
            ('inventory_document_line', 'document_line_id'),
            ('inventory_document_line', 'product_id'),
            ('inventory_document_line', 'quantity_direction'),
            ('inventory_document_line', 'requested_quantity'),
            ('inventory_document_line', 'processed_quantity'),
            ('inventory_document_line', 'version'),
            ('inventory_document_command', 'idempotency_key'),
            ('inventory_document_command', 'request_hash'),
            ('inventory_document_command', 'response_payload'),
            ('inventory_document_finance_outbox', 'idempotency_key'),
            ('inventory_document_finance_outbox', 'payload')
        ) AS required(table_name, column_name)
    LOOP
        IF NOT EXISTS (
            SELECT 1
            FROM information_schema.columns
            WHERE table_schema = target_schema
              AND table_name = required_object.table_name
              AND column_name = required_object.column_name
        ) THEN
            RAISE EXCEPTION 'Tenant schema % is missing critical column %.%',
                target_schema, required_object.table_name, required_object.column_name;
        END IF;
    END LOOP;

    FOREACH required_name IN ARRAY ARRAY[
        'inventory_document_company_ck',
        'inventory_document_type_ck',
        'inventory_document_status_ck',
        'inventory_document_version_ck',
        'inventory_document_currency_ck',
        'inventory_document_party_ck',
        'inventory_document_reversal_self_ck',
        'inventory_document_transfer_ck',
        'inventory_document_snapshot_status_ck',
        'inventory_document_line_company_ck',
        'inventory_document_line_direction_ck',
        'inventory_document_line_requested_ck',
        'inventory_document_line_processed_ck',
        'inventory_document_line_cost_ck',
        'inventory_document_line_version_ck',
        'inventory_document_line_document_fk',
        'inventory_document_line_product_fk',
        'inventory_document_attachment_type_ck',
        'inventory_document_attachment_document_fk',
        'inventory_document_approval_action_ck',
        'inventory_document_approval_document_fk',
        'inventory_document_activity_document_fk',
        'inventory_document_command_type_ck',
        'inventory_document_command_status_ck',
        'inventory_document_command_key_ck',
        'inventory_document_command_hash_ck',
        'inventory_document_command_document_fk',
        'inventory_document_sequence_type_ck',
        'inventory_document_sequence_value_ck',
        'inventory_document_outbox_status_ck',
        'inventory_document_outbox_attempt_ck',
        'inventory_document_outbox_payload_ck',
        'inventory_document_outbox_document_fk'
    ]
    LOOP
        IF NOT EXISTS (
            SELECT 1
            FROM pg_constraint constraint_definition
            JOIN pg_class relation
              ON relation.oid = constraint_definition.conrelid
            JOIN pg_namespace namespace
              ON namespace.oid = relation.relnamespace
            WHERE namespace.nspname = target_schema
              AND constraint_definition.conname = required_name
        ) THEN
            RAISE EXCEPTION 'Tenant schema % is missing critical constraint %',
                target_schema, required_name;
        END IF;
    END LOOP;

    FOREACH required_name IN ARRAY ARRAY[
        'ux_' || target_schema || '_inventory_document_command_key',
        'ux_' || target_schema || '_inventory_document_outbox_key',
        'ux_' || target_schema || '_inventory_document_reversal',
        'idx_' || target_schema || '_inventory_document_browse'
    ]
    LOOP
        IF to_regclass(format('%I.%I', target_schema, required_name)) IS NULL THEN
            RAISE EXCEPTION 'Tenant schema % is missing critical index %',
                target_schema, required_name;
        END IF;
    END LOOP;

    FOREACH required_name IN ARRAY ARRAY[
        'inventory_document_lifecycle_guard',
        'inventory_document_snapshot_guard',
        'inventory_document_line_completion_guard',
        'inventory_document_approval_append_only',
        'inventory_document_activity_append_only'
    ]
    LOOP
        IF NOT EXISTS (
            SELECT 1
            FROM pg_trigger trigger_definition
            JOIN pg_class relation ON relation.oid = trigger_definition.tgrelid
            JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
            WHERE namespace.nspname = target_schema
              AND trigger_definition.tgname = required_name
              AND NOT trigger_definition.tgisinternal
        ) THEN
            RAISE EXCEPTION 'Tenant schema % is missing critical trigger %',
                target_schema, required_name;
        END IF;
    END LOOP;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = target_schema AND table_name = 'inventory_document'
          AND column_name = 'approval_required'
    ) OR NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = target_schema AND table_name = 'inventory_document'
          AND column_name = 'completion_snapshot'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = to_regclass(format('%I.inventory_document', target_schema))
          AND conname = 'inventory_document_snapshot_status_ck'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = to_regclass(format('%I.inventory_document', target_schema))
          AND conname = 'inventory_document_transfer_ck'
    ) OR to_regclass(format(
        '%I.%I', target_schema,
        'ux_' || target_schema || '_inventory_document_command_key'
    )) IS NULL OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgrelid = format('%I.inventory_document', target_schema)::regclass
          AND tgname = 'inventory_document_snapshot_guard' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgrelid = format('%I.inventory_document_line', target_schema)::regclass
          AND tgname = 'inventory_document_line_completion_guard' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgrelid = to_regclass(format('%I.inventory_document_approval', target_schema))
          AND tgname = 'inventory_document_approval_append_only' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgrelid = to_regclass(format('%I.inventory_document_activity', target_schema))
          AND tgname = 'inventory_document_activity_append_only' AND NOT tgisinternal
    ) THEN
        RAISE EXCEPTION 'Tenant schema % has incomplete inventory document lifecycle shape', target_schema;
    END IF;

    INSERT INTO public.inventory_tenant_schema_version (
        company_id, schema_name, inventory_foundation_version, verified_at
    ) VALUES (target_company_id, target_schema, 188, NOW())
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
    ('inventory.operation.read',    'inventory', 'operation', 'read',    'branch', 'active', 'View inventory operations and lifecycle activity.'),
    ('inventory.operation.create',  'inventory', 'operation', 'create',  'branch', 'active', 'Create draft inventory operations.'),
    ('inventory.operation.submit',  'inventory', 'operation', 'submit',  'branch', 'active', 'Submit draft inventory operations.'),
    ('inventory.operation.approve', 'inventory', 'operation', 'approve', 'branch', 'active', 'Approve inventory operations pending review.'),
    ('inventory.operation.start',   'inventory', 'operation', 'start',   'branch', 'active', 'Start approved inventory operations.'),
    ('inventory.operation.cancel',  'inventory', 'operation', 'cancel',  'branch', 'active', 'Cancel inventory operations before completion.')
ON CONFLICT (capability_key) DO UPDATE
SET module_id = EXCLUDED.module_id,
    resource = EXCLUDED.resource,
    action = EXCLUDED.action,
    scope_type = EXCLUDED.scope_type,
    status = EXCLUDED.status,
    description = EXCLUDED.description,
    updated_at = NOW();

INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
SELECT 'Owner', capability_key, 'company', 'allow', 'v1'
FROM public.platform_capabilities
WHERE capability_key LIKE 'inventory.operation.%'
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
SELECT 'BranchManager', capability_key, 'branch', 'allow', 'v1'
FROM public.platform_capabilities
WHERE capability_key LIKE 'inventory.operation.%'
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
SELECT 'InventoryClerk', capability_key, 'branch', 'allow', 'v1'
FROM public.platform_capabilities
WHERE capability_key IN (
    'inventory.operation.read', 'inventory.operation.create', 'inventory.operation.submit',
    'inventory.operation.start', 'inventory.operation.cancel'
)
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

DO $$
DECLARE
    company_record RECORD;
    target_schema TEXT;
BEGIN
    FOR company_record IN SELECT id FROM public."Company" ORDER BY id LOOP
        target_schema := format('c_%s', company_record.id);
        IF to_regnamespace(target_schema) IS NOT NULL
           AND to_regclass(format('%I.inventory_product', target_schema)) IS NOT NULL THEN
            PERFORM public.ensure_inventory_document_lifecycle_for_tenant(target_schema, company_record.id);
        END IF;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.inventory_document_phase5_drift()
RETURNS TABLE (company_id INTEGER, schema_name TEXT, missing_object TEXT)
LANGUAGE sql STABLE AS $$
    WITH tenant AS (
        SELECT company.id AS company_id, format('c_%s', company.id) AS schema_name
        FROM public."Company" company
    ), required_table(object_name) AS (VALUES
        ('inventory_document_number_sequence'),
        ('inventory_document'),
        ('inventory_document_line'),
        ('inventory_document_attachment'),
        ('inventory_document_approval'),
        ('inventory_document_activity'),
        ('inventory_document_command'),
        ('inventory_document_finance_outbox')
    ), issues AS (
        SELECT company_id, schema_name, 'tenant_schema'::TEXT AS missing_object
        FROM tenant
        WHERE to_regnamespace(schema_name) IS NULL
        UNION ALL
        SELECT company_id, schema_name, 'inventory_product'
        FROM tenant
        WHERE to_regnamespace(schema_name) IS NOT NULL
          AND to_regclass(format('%I.inventory_product', schema_name)) IS NULL
        UNION ALL
        SELECT tenant.company_id, tenant.schema_name, required_table.object_name
        FROM tenant CROSS JOIN required_table
        WHERE to_regnamespace(tenant.schema_name) IS NOT NULL
          AND to_regclass(format(
              '%I.%I', tenant.schema_name, required_table.object_name
          )) IS NULL
        UNION ALL
        SELECT tenant.company_id, tenant.schema_name, required.constraint_name
        FROM tenant
        CROSS JOIN (VALUES
            ('constraint:inventory_document_company_ck',
             'inventory_document_company_ck'),
            ('constraint:inventory_document_type_ck',
             'inventory_document_type_ck'),
            ('constraint:inventory_document_status_ck',
             'inventory_document_status_ck'),
            ('constraint:inventory_document_party_ck',
             'inventory_document_party_ck'),
            ('constraint:inventory_document_reversal_self_ck',
             'inventory_document_reversal_self_ck'),
            ('constraint:inventory_document_snapshot_status_ck',
             'inventory_document_snapshot_status_ck'),
            ('constraint:inventory_document_transfer_ck',
             'inventory_document_transfer_ck'),
            ('constraint:inventory_document_line_processed_ck',
             'inventory_document_line_processed_ck'),
            ('constraint:inventory_document_command_type_ck',
             'inventory_document_command_type_ck'),
            ('constraint:inventory_document_command_status_ck',
             'inventory_document_command_status_ck'),
            ('constraint:inventory_document_outbox_payload_ck',
             'inventory_document_outbox_payload_ck')
        ) AS required(constraint_name, database_name)
        WHERE to_regnamespace(tenant.schema_name) IS NOT NULL
          AND NOT EXISTS (
              SELECT 1 FROM pg_constraint
              JOIN pg_class relation ON relation.oid = pg_constraint.conrelid
              JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
              WHERE namespace.nspname = tenant.schema_name
                AND conname = required.database_name
          )
        UNION ALL
        SELECT company_id, schema_name, 'index:inventory_document_command_idempotency'
        FROM tenant
        WHERE to_regclass(format('%I.inventory_document_command', schema_name)) IS NOT NULL
          AND to_regclass(format(
              '%I.%I', schema_name,
              'ux_' || schema_name || '_inventory_document_command_key'
          )) IS NULL
        UNION ALL
        SELECT tenant.company_id, tenant.schema_name, required.trigger_name
        FROM tenant
        CROSS JOIN (VALUES
            ('trigger:inventory_document_lifecycle_guard',
             'inventory_document', 'inventory_document_lifecycle_guard'),
            ('trigger:inventory_document_snapshot_guard',
             'inventory_document', 'inventory_document_snapshot_guard'),
            ('trigger:inventory_document_line_completion_guard',
             'inventory_document_line', 'inventory_document_line_completion_guard'),
            ('trigger:inventory_document_approval_append_only',
             'inventory_document_approval', 'inventory_document_approval_append_only'),
            ('trigger:inventory_document_activity_append_only',
             'inventory_document_activity', 'inventory_document_activity_append_only')
        ) AS required(trigger_name, table_name, database_name)
        WHERE to_regclass(format(
                  '%I.%I', tenant.schema_name, required.table_name
              )) IS NOT NULL
          AND NOT EXISTS (
              SELECT 1 FROM pg_trigger
              WHERE tgrelid = to_regclass(format(
                        '%I.%I', tenant.schema_name, required.table_name
                    ))
                AND tgname = required.database_name
                AND NOT tgisinternal
          )
    )
    SELECT company_id, schema_name, missing_object
    FROM issues
    ORDER BY company_id, missing_object;
$$;
