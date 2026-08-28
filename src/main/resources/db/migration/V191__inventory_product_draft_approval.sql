-- Inventory Phase 5A: server-side product/receipt drafts and branch maker-checker policy.
-- All schema changes remain additive and Flyway-owned.

ALTER TABLE public.branch_setting_values
    ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;

INSERT INTO public.branch_setting_groups (
    group_key, display_name, description, active, sort_order
) VALUES (
    'inventory', 'Inventory',
    'Branch-level inventory thresholds, workflow controls, and inventory workspace behavior.',
    TRUE, 35
)
ON CONFLICT (group_key) DO UPDATE
SET display_name = EXCLUDED.display_name,
    description = EXCLUDED.description,
    active = EXCLUDED.active,
    sort_order = EXCLUDED.sort_order,
    updated_at = NOW();

INSERT INTO public.branch_setting_definitions (
    group_key, setting_key, display_name, description, value_type, field_type,
    default_value_json, options_json, validation_json, active, sort_order
) VALUES (
    'inventory',
    'inventory.receiptWorkflowMode',
    'Product and receipt workflow',
    'Controls whether product creation and stock receipts require a distinct checker before posting.',
    'enum',
    'select',
    '"MAKER_CHECKER"'::jsonb,
    '[{"value":"MAKER_CHECKER","label":"Maker-checker approval"},{"value":"DIRECT_POST","label":"Direct post"}]'::jsonb,
    '{}'::jsonb,
    TRUE,
    100
)
ON CONFLICT (setting_key) DO UPDATE
SET group_key = EXCLUDED.group_key,
    display_name = EXCLUDED.display_name,
    description = EXCLUDED.description,
    value_type = EXCLUDED.value_type,
    field_type = EXCLUDED.field_type,
    default_value_json = EXCLUDED.default_value_json,
    options_json = EXCLUDED.options_json,
    validation_json = EXCLUDED.validation_json,
    active = EXCLUDED.active,
    sort_order = EXCLUDED.sort_order,
    updated_at = NOW();

CREATE TABLE IF NOT EXISTS public.inventory_draft_policy_audit (
    audit_id BIGSERIAL PRIMARY KEY,
    company_id INTEGER NOT NULL,
    branch_id INTEGER NOT NULL,
    setting_key VARCHAR(150) NOT NULL DEFAULT 'inventory.receiptWorkflowMode',
    old_value_json JSONB NOT NULL,
    new_value_json JSONB NOT NULL,
    previous_version BIGINT NOT NULL,
    new_version BIGINT NOT NULL,
    actor_user_id INTEGER NOT NULL,
    actor_name VARCHAR(120) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT inventory_draft_policy_audit_company_branch_fk
        FOREIGN KEY (company_id, branch_id)
        REFERENCES public."Branch" ("companyId", "branchId"),
    CONSTRAINT inventory_draft_policy_audit_actor_fk
        FOREIGN KEY (actor_user_id) REFERENCES public.users (id),
    CONSTRAINT inventory_draft_policy_audit_version_ck
        CHECK (previous_version >= 0 AND new_version = previous_version + 1),
    CONSTRAINT inventory_draft_policy_audit_reason_ck
        CHECK (length(btrim(reason)) BETWEEN 1 AND 500)
);

CREATE INDEX IF NOT EXISTS idx_inventory_draft_policy_audit_branch
    ON public.inventory_draft_policy_audit (company_id, branch_id, created_at DESC, audit_id DESC);

CREATE OR REPLACE FUNCTION public.inventory_draft_append_only()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Inventory draft audit history is append-only';
END;
$$;

CREATE OR REPLACE FUNCTION public.inventory_product_draft_guard()
RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Inventory product drafts cannot be deleted';
    END IF;

    IF OLD.status IN ('COMPLETED', 'REJECTED', 'CANCELLED') THEN
        RAISE EXCEPTION 'Terminal inventory product drafts are immutable';
    END IF;

    IF NEW.company_id IS DISTINCT FROM OLD.company_id
       OR NEW.branch_id IS DISTINCT FROM OLD.branch_id
       OR NEW.draft_number IS DISTINCT FROM OLD.draft_number
       OR NEW.draft_kind IS DISTINCT FROM OLD.draft_kind
       OR NEW.source_idempotency_key IS DISTINCT FROM OLD.source_idempotency_key
       OR NEW.maker_user_id IS DISTINCT FROM OLD.maker_user_id
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'Inventory product draft identity is immutable';
    END IF;

    IF OLD.status <> 'DRAFT' AND (
        NEW.payload_schema_version IS DISTINCT FROM OLD.payload_schema_version
        OR NEW.payload IS DISTINCT FROM OLD.payload
        OR NEW.payload_hash IS DISTINCT FROM OLD.payload_hash
        OR NEW.workflow_mode IS DISTINCT FROM OLD.workflow_mode
    ) THEN
        RAISE EXCEPTION 'Submitted inventory product draft content is immutable';
    END IF;

    IF NEW.version <> OLD.version + 1 THEN
        RAISE EXCEPTION 'Inventory product draft version must advance exactly once';
    END IF;

    IF NOT (
        (OLD.status = 'DRAFT' AND NEW.status IN ('DRAFT', 'PENDING_APPROVAL', 'CANCELLED'))
        OR (OLD.status = 'PENDING_APPROVAL' AND NEW.status IN
            ('DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'COMPLETED', 'REJECTED', 'CANCELLED'))
        OR (OLD.status = 'APPROVED' AND NEW.status IN ('APPROVED', 'IN_PROGRESS', 'COMPLETED'))
        OR (OLD.status = 'IN_PROGRESS' AND NEW.status IN ('IN_PROGRESS', 'COMPLETED'))
    ) THEN
        RAISE EXCEPTION 'Invalid inventory product draft lifecycle transition: % -> %',
            OLD.status, NEW.status;
    END IF;

    IF NEW.workflow_mode = 'MAKER_CHECKER'
       AND NEW.approved_by_user_id IS NOT NULL
       AND NEW.approved_by_user_id = NEW.maker_user_id THEN
        RAISE EXCEPTION 'Maker-checker inventory drafts require a distinct approver';
    END IF;

    IF NEW.rejected_by_user_id IS NOT NULL
       AND NEW.rejected_by_user_id = NEW.maker_user_id THEN
        RAISE EXCEPTION 'Inventory product draft maker cannot reject as checker';
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS inventory_draft_policy_audit_append_only
    ON public.inventory_draft_policy_audit;
CREATE TRIGGER inventory_draft_policy_audit_append_only
    BEFORE UPDATE OR DELETE ON public.inventory_draft_policy_audit
    FOR EACH ROW EXECUTE FUNCTION public.inventory_draft_append_only();

CREATE OR REPLACE FUNCTION public.ensure_inventory_product_draft_approval_for_tenant(
    target_schema TEXT,
    target_company_id INTEGER
) RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    expected_schema TEXT := format('c_%s', target_company_id);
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

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft (
            draft_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            branch_id INTEGER NOT NULL,
            draft_number VARCHAR(80) NOT NULL,
            draft_kind VARCHAR(40) NOT NULL,
            status VARCHAR(32) NOT NULL DEFAULT ''DRAFT'',
            payload_schema_version INTEGER NOT NULL DEFAULT 1,
            payload JSONB NOT NULL,
            payload_hash VARCHAR(128) NOT NULL,
            workflow_mode VARCHAR(32) NOT NULL DEFAULT ''MAKER_CHECKER'',
            source_idempotency_key VARCHAR(160) NOT NULL,
            maker_user_id INTEGER NOT NULL,
            maker_name VARCHAR(120) NOT NULL,
            submitted_by_user_id INTEGER,
            submitted_by_name VARCHAR(120),
            submitted_at TIMESTAMPTZ,
            approved_by_user_id INTEGER,
            approved_by_name VARCHAR(120),
            approved_at TIMESTAMPTZ,
            rejected_by_user_id INTEGER,
            rejected_by_name VARCHAR(120),
            rejected_at TIMESTAMPTZ,
            rejection_reason VARCHAR(500),
            cancelled_by_user_id INTEGER,
            cancelled_by_name VARCHAR(120),
            cancelled_at TIMESTAMPTZ,
            cancellation_reason VARCHAR(500),
            completed_at TIMESTAMPTZ,
            completion_snapshot JSONB,
            result_payload JSONB,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            version BIGINT NOT NULL DEFAULT 0,
            CONSTRAINT inventory_product_draft_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_kind_ck CHECK (draft_kind IN (
                ''CATALOG_PRODUCT'', ''PRODUCT_RECEIPT_NEW'',
                ''PRODUCT_RECEIPT_EXISTING'', ''PRODUCT_IMPORT''
            )),
            CONSTRAINT inventory_product_draft_status_ck CHECK (status IN (
                ''DRAFT'', ''PENDING_APPROVAL'', ''APPROVED'', ''IN_PROGRESS'',
                ''COMPLETED'', ''REJECTED'', ''CANCELLED''
            )),
            CONSTRAINT inventory_product_draft_workflow_ck
                CHECK (workflow_mode IN (''MAKER_CHECKER'', ''DIRECT_POST'')),
            CONSTRAINT inventory_product_draft_payload_ck
                CHECK (jsonb_typeof(payload) = ''object''),
            CONSTRAINT inventory_product_draft_version_ck CHECK (version >= 0),
            CONSTRAINT inventory_product_draft_hash_ck CHECK (length(btrim(payload_hash)) > 0),
            CONSTRAINT inventory_product_draft_key_ck CHECK (length(btrim(source_idempotency_key)) > 0),
            CONSTRAINT inventory_product_draft_rejection_ck CHECK (
                (status = ''REJECTED'' AND rejected_by_user_id IS NOT NULL
                    AND rejected_at IS NOT NULL
                    AND length(btrim(rejection_reason)) BETWEEN 1 AND 500)
                OR status <> ''REJECTED''
            ),
            CONSTRAINT inventory_product_draft_completion_ck CHECK (
                (status = ''COMPLETED'' AND completed_at IS NOT NULL
                    AND completion_snapshot IS NOT NULL
                    AND jsonb_typeof(completion_snapshot) = ''object'')
                OR (status <> ''COMPLETED'' AND completed_at IS NULL)
            ),
            CONSTRAINT inventory_product_draft_number_uk
                UNIQUE (company_id, branch_id, draft_number),
            CONSTRAINT inventory_product_draft_company_id_uk
                UNIQUE (company_id, draft_id),
            CONSTRAINT inventory_product_draft_source_key_uk
                UNIQUE (company_id, branch_id, source_idempotency_key),
            CONSTRAINT inventory_product_draft_company_fk
                FOREIGN KEY (company_id) REFERENCES public."Company" (id),
            CONSTRAINT inventory_product_draft_branch_fk
                FOREIGN KEY (company_id, branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_product_draft_maker_fk
                FOREIGN KEY (maker_user_id) REFERENCES public.users (id),
            CONSTRAINT inventory_product_draft_submitter_fk
                FOREIGN KEY (submitted_by_user_id) REFERENCES public.users (id),
            CONSTRAINT inventory_product_draft_approver_fk
                FOREIGN KEY (approved_by_user_id) REFERENCES public.users (id),
            CONSTRAINT inventory_product_draft_rejector_fk
                FOREIGN KEY (rejected_by_user_id) REFERENCES public.users (id),
            CONSTRAINT inventory_product_draft_canceller_fk
                FOREIGN KEY (cancelled_by_user_id) REFERENCES public.users (id)
        )
    ', target_schema, target_company_id, target_company_id);

    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product_draft
        (company_id, branch_id, status, submitted_at, draft_id)',
        'idx_' || target_schema || '_product_draft_approval_queue', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product_draft
        (company_id, branch_id, maker_user_id, updated_at DESC, draft_id DESC)',
        'idx_' || target_schema || '_product_draft_maker', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product_draft
        (company_id, branch_id, draft_kind, created_at DESC, draft_id DESC)',
        'idx_' || target_schema || '_product_draft_kind', target_schema);
    EXECUTE format('DROP TRIGGER IF EXISTS inventory_product_draft_guard
        ON %I.inventory_product_draft', target_schema);
    EXECUTE format('CREATE TRIGGER inventory_product_draft_guard
        BEFORE UPDATE OR DELETE ON %I.inventory_product_draft
        FOR EACH ROW EXECUTE FUNCTION public.inventory_product_draft_guard()', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft_identifier (
            reservation_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            draft_id BIGINT NOT NULL,
            identifier_type VARCHAR(20) NOT NULL,
            normalized_value VARCHAR(255) NOT NULL,
            active BOOLEAN NOT NULL DEFAULT TRUE,
            released_at TIMESTAMPTZ,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_product_draft_identifier_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_identifier_type_ck
                CHECK (identifier_type IN (''SKU'', ''BARCODE'', ''SERIAL'', ''IMEI'')),
            CONSTRAINT inventory_product_draft_identifier_value_ck
                CHECK (length(btrim(normalized_value)) > 0),
            CONSTRAINT inventory_product_draft_identifier_release_ck
                CHECK ((active AND released_at IS NULL) OR (NOT active AND released_at IS NOT NULL)),
            CONSTRAINT inventory_product_draft_identifier_draft_fk
                FOREIGN KEY (company_id, draft_id)
                REFERENCES %I.inventory_product_draft (company_id, draft_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I
        ON %I.inventory_product_draft_identifier
            (company_id, identifier_type, normalized_value)
        WHERE active',
        'ux_' || target_schema || '_product_draft_identifier_active', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product_draft_identifier
        (company_id, draft_id, active)',
        'idx_' || target_schema || '_product_draft_identifier_document', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_document_product_draft (
            product_draft_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            draft_id BIGINT NOT NULL,
            payload_version BIGINT NOT NULL,
            product_payload JSONB NOT NULL,
            normalized_name TEXT,
            normalized_sku TEXT,
            normalized_barcode TEXT,
            schema_version INTEGER NOT NULL DEFAULT 1,
            request_hash VARCHAR(128) NOT NULL,
            validation_state VARCHAR(20) NOT NULL DEFAULT ''VALID'',
            validation_issues JSONB NOT NULL DEFAULT ''[]''::jsonb,
            final_product_id BIGINT,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_document_product_draft_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_document_product_draft_payload_ck CHECK (jsonb_typeof(product_payload) = ''object''),
            CONSTRAINT inventory_document_product_draft_validation_ck CHECK (validation_state IN (''VALID'',''INVALID'',''PENDING'')),
            CONSTRAINT inventory_document_product_draft_issues_ck CHECK (jsonb_typeof(validation_issues) = ''array''),
            CONSTRAINT inventory_document_product_draft_version_uk UNIQUE (company_id,draft_id,payload_version),
            CONSTRAINT inventory_document_product_draft_header_fk FOREIGN KEY (company_id,draft_id)
                REFERENCES %I.inventory_product_draft (company_id,draft_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_document_product_draft
        (company_id, normalized_sku, normalized_barcode)',
        'idx_' || target_schema || '_document_product_draft_identifiers', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft_receipt_detail (
            receipt_detail_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            draft_id BIGINT NOT NULL,
            payload_version BIGINT NOT NULL,
            acquisition_source VARCHAR(24), supplier_id BIGINT, client_id BIGINT,
            condition_code VARCHAR(20), condition_notes VARCHAR(255),
            quantity NUMERIC(19,6), unit_cost NUMERIC(19,6),
            payment_option VARCHAR(20), payment_method VARCHAR(40), paid_amount NUMERIC(19,6),
            currency_code VARCHAR(3) NOT NULL DEFAULT ''EGP'', reference_number VARCHAR(80),
            supporting_references JSONB NOT NULL DEFAULT ''{}''::jsonb,
            CONSTRAINT inventory_product_draft_receipt_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_receipt_source_ck CHECK (acquisition_source IS NULL OR acquisition_source IN (''SUPPLIER'',''CLIENT_TRADE_IN'')),
            CONSTRAINT inventory_product_draft_receipt_amount_ck CHECK (COALESCE(quantity,0) >= 0 AND COALESCE(unit_cost,0) >= 0 AND COALESCE(paid_amount,0) >= 0),
            CONSTRAINT inventory_product_draft_receipt_refs_ck CHECK (jsonb_typeof(supporting_references) = ''object''),
            CONSTRAINT inventory_product_draft_receipt_version_uk UNIQUE (company_id,draft_id,payload_version),
            CONSTRAINT inventory_product_draft_receipt_header_fk FOREIGN KEY (company_id,draft_id)
                REFERENCES %I.inventory_product_draft (company_id,draft_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft_serial (
            staged_serial_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            draft_id BIGINT NOT NULL, payload_version BIGINT NOT NULL, line_number INTEGER NOT NULL,
            identifier_type VARCHAR(10) NOT NULL, identifier_value TEXT NOT NULL,
            normalized_identifier TEXT NOT NULL, condition_code VARCHAR(20),
            metadata JSONB NOT NULL DEFAULT ''{}''::jsonb,
            active BOOLEAN NOT NULL DEFAULT TRUE, released_at TIMESTAMPTZ,
            CONSTRAINT inventory_product_draft_serial_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_serial_type_ck CHECK (identifier_type IN (''SERIAL'',''IMEI'')),
            CONSTRAINT inventory_product_draft_serial_value_ck CHECK (length(btrim(normalized_identifier)) > 0),
            CONSTRAINT inventory_product_draft_serial_release_ck CHECK ((active AND released_at IS NULL) OR (NOT active AND released_at IS NOT NULL)),
            CONSTRAINT inventory_product_draft_serial_metadata_ck CHECK (jsonb_typeof(metadata) = ''object''),
            CONSTRAINT inventory_product_draft_serial_header_fk FOREIGN KEY (company_id,draft_id)
                REFERENCES %I.inventory_product_draft (company_id,draft_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I ON %I.inventory_product_draft_serial
        (company_id,identifier_type,normalized_identifier) WHERE active',
        'ux_' || target_schema || '_product_draft_serial_active', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft_import_item (
            import_item_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            draft_id BIGINT NOT NULL, payload_version BIGINT NOT NULL,
            item_ordinal INTEGER NOT NULL, source_row_id BIGINT,
            item_snapshot JSONB NOT NULL, item_hash VARCHAR(128) NOT NULL,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_product_draft_import_item_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_import_item_snapshot_ck CHECK (jsonb_typeof(item_snapshot) = ''object''),
            CONSTRAINT inventory_product_draft_import_item_ordinal_uk UNIQUE (company_id,draft_id,payload_version,item_ordinal),
            CONSTRAINT inventory_product_draft_import_item_header_fk FOREIGN KEY (company_id,draft_id)
                REFERENCES %I.inventory_product_draft (company_id,draft_id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft_activity (
            activity_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            draft_id BIGINT NOT NULL,
            event_type VARCHAR(40) NOT NULL,
            from_status VARCHAR(32),
            to_status VARCHAR(32),
            actor_user_id INTEGER NOT NULL,
            actor_name VARCHAR(120) NOT NULL,
            reason VARCHAR(500),
            metadata JSONB NOT NULL DEFAULT ''{}''::jsonb,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_product_draft_activity_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_activity_metadata_ck
                CHECK (jsonb_typeof(metadata) = ''object''),
            CONSTRAINT inventory_product_draft_activity_draft_fk
                FOREIGN KEY (company_id, draft_id)
                REFERENCES %I.inventory_product_draft (company_id, draft_id),
            CONSTRAINT inventory_product_draft_activity_actor_fk
                FOREIGN KEY (actor_user_id) REFERENCES public.users (id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product_draft_activity
        (company_id, draft_id, created_at, activity_id)',
        'idx_' || target_schema || '_product_draft_activity', target_schema);
    EXECUTE format('DROP TRIGGER IF EXISTS inventory_product_draft_activity_append_only
        ON %I.inventory_product_draft_activity', target_schema);
    EXECUTE format('CREATE TRIGGER inventory_product_draft_activity_append_only
        BEFORE UPDATE OR DELETE ON %I.inventory_product_draft_activity
        FOR EACH ROW EXECUTE FUNCTION public.inventory_draft_append_only()', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_draft_command (
            command_id BIGSERIAL PRIMARY KEY,
            company_id INTEGER NOT NULL DEFAULT %s,
            branch_id INTEGER NOT NULL,
            draft_id BIGINT,
            command_type VARCHAR(24) NOT NULL,
            idempotency_key VARCHAR(160) NOT NULL,
            request_hash VARCHAR(128) NOT NULL,
            status VARCHAR(20) NOT NULL DEFAULT ''PENDING'',
            response_payload JSONB,
            actor_user_id INTEGER NOT NULL,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            completed_at TIMESTAMPTZ,
            CONSTRAINT inventory_product_draft_command_company_ck CHECK (company_id = %s),
            CONSTRAINT inventory_product_draft_command_type_ck CHECK (command_type IN (
                ''CREATE'', ''EDIT'', ''SUBMIT'', ''WITHDRAW'', ''APPROVE'',
                ''REJECT'', ''CANCEL'', ''CLONE''
            )),
            CONSTRAINT inventory_product_draft_command_status_ck
                CHECK (status IN (''PENDING'', ''COMPLETED'')),
            CONSTRAINT inventory_product_draft_command_company_branch_fk
                FOREIGN KEY (company_id, branch_id)
                REFERENCES public."Branch" ("companyId", "branchId"),
            CONSTRAINT inventory_product_draft_command_draft_fk
                FOREIGN KEY (company_id, draft_id)
                REFERENCES %I.inventory_product_draft (company_id, draft_id),
            CONSTRAINT inventory_product_draft_command_actor_fk
                FOREIGN KEY (actor_user_id) REFERENCES public.users (id)
        )
    ', target_schema, target_company_id, target_company_id, target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS %I
        ON %I.inventory_product_draft_command
            (company_id, branch_id, command_type, idempotency_key)',
        'ux_' || target_schema || '_product_draft_command_key', target_schema);

    IF to_regclass(format('%I.inventory_product_draft', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_draft_activity', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_draft_command', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_draft_identifier', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_document_product_draft', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_draft_receipt_detail', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_draft_serial', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_draft_import_item', target_schema)) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % is missing product draft approval tables', target_schema;
    END IF;
END;
$$;

INSERT INTO public.platform_capabilities (
    capability_key, module_id, resource, action, scope_type, status, description
) VALUES
    ('inventory.draft.read', 'inventory', 'draft', 'read', 'branch', 'active', 'View product and receipt drafts.'),
    ('inventory.draft.create', 'inventory', 'draft', 'create', 'branch', 'active', 'Create product and receipt drafts.'),
    ('inventory.draft.edit', 'inventory', 'draft', 'edit', 'branch', 'active', 'Edit owned product and receipt drafts.'),
    ('inventory.draft.submit', 'inventory', 'draft', 'submit', 'branch', 'active', 'Submit product and receipt drafts for approval.'),
    ('inventory.draft.cancel', 'inventory', 'draft', 'cancel', 'branch', 'active', 'Withdraw or cancel product and receipt drafts.'),
    ('inventory.draft.approve', 'inventory', 'draft', 'approve', 'branch', 'active', 'Approve and post product and receipt drafts.'),
    ('inventory.draft.reject', 'inventory', 'draft', 'reject', 'branch', 'active', 'Reject product and receipt drafts with a reason.'),
    ('inventory.draft.policy.manage', 'inventory', 'draft_policy', 'manage', 'company', 'active', 'Manage the sensitive product and receipt workflow policy.')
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
WHERE capability_key LIKE 'inventory.draft.%'
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
SELECT 'BranchManager', capability_key, 'branch', 'allow', 'v1'
FROM public.platform_capabilities
WHERE capability_key IN (
    'inventory.draft.read', 'inventory.draft.create', 'inventory.draft.edit',
    'inventory.draft.submit', 'inventory.draft.cancel',
    'inventory.draft.approve', 'inventory.draft.reject'
)
ON CONFLICT (role_id, capability_key, scope_type) DO UPDATE
SET grant_mode = EXCLUDED.grant_mode, grant_version = EXCLUDED.grant_version;

INSERT INTO public.role_grants (role_id, capability_key, scope_type, grant_mode, grant_version)
SELECT 'InventoryClerk', capability_key, 'branch', 'allow', 'v1'
FROM public.platform_capabilities
WHERE capability_key IN (
    'inventory.draft.read', 'inventory.draft.create', 'inventory.draft.edit',
    'inventory.draft.submit', 'inventory.draft.cancel'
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
        IF to_regnamespace(target_schema) IS NOT NULL THEN
            PERFORM public.ensure_inventory_product_draft_approval_for_tenant(
                target_schema, company_record.id
            );
        END IF;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.inventory_product_draft_approval_drift()
RETURNS TABLE (company_id INTEGER, schema_name TEXT, missing_object TEXT)
LANGUAGE sql STABLE AS $$
    SELECT company.id,
           format('c_%s', company.id),
           required.object_name
    FROM public."Company" company
    CROSS JOIN (VALUES
        ('table:inventory_product_draft'),
        ('table:inventory_product_draft_activity'),
        ('table:inventory_product_draft_command'),
        ('table:inventory_product_draft_identifier'),
        ('table:inventory_document_product_draft'),
        ('table:inventory_product_draft_receipt_detail'),
        ('table:inventory_product_draft_serial'),
        ('table:inventory_product_draft_import_item')
    ) AS required(object_name)
    WHERE to_regnamespace(format('c_%s', company.id)) IS NOT NULL
      AND CASE required.object_name
          WHEN 'table:inventory_product_draft' THEN
              to_regclass(format('%I.inventory_product_draft', format('c_%s', company.id))) IS NULL
          WHEN 'table:inventory_product_draft_activity' THEN
              to_regclass(format('%I.inventory_product_draft_activity', format('c_%s', company.id))) IS NULL
          WHEN 'table:inventory_product_draft_command' THEN
              to_regclass(format('%I.inventory_product_draft_command', format('c_%s', company.id))) IS NULL
          WHEN 'table:inventory_product_draft_identifier' THEN
              to_regclass(format('%I.inventory_product_draft_identifier', format('c_%s', company.id))) IS NULL
          WHEN 'table:inventory_document_product_draft' THEN
              to_regclass(format('%I.inventory_document_product_draft', format('c_%s', company.id))) IS NULL
          WHEN 'table:inventory_product_draft_receipt_detail' THEN
              to_regclass(format('%I.inventory_product_draft_receipt_detail', format('c_%s', company.id))) IS NULL
          WHEN 'table:inventory_product_draft_serial' THEN
              to_regclass(format('%I.inventory_product_draft_serial', format('c_%s', company.id))) IS NULL
          ELSE
              to_regclass(format('%I.inventory_product_draft_import_item', format('c_%s', company.id))) IS NULL
      END
    ORDER BY company.id, required.object_name;
$$;
