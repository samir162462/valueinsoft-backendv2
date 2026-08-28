CREATE OR REPLACE FUNCTION public.ensure_serialized_inventory_unit_template_overrides_for_tenant(
    target_schema TEXT
) RETURNS VOID
LANGUAGE plpgsql
AS $$
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    IF to_regclass(format('%I.inventory_product_unit', target_schema)) IS NULL THEN
        RAISE NOTICE 'Skipping serialized unit template overrides for %, inventory_product_unit does not exist', target_schema;
        RETURN;
    END IF;

    EXECUTE format('
        ALTER TABLE %I.inventory_product_unit
            ADD COLUMN IF NOT EXISTS template_key_override VARCHAR(80),
            ADD COLUMN IF NOT EXISTS attribute_overrides JSONB NOT NULL DEFAULT ''{}''::jsonb,
            ADD COLUMN IF NOT EXISTS template_override_updated_by VARCHAR(320),
            ADD COLUMN IF NOT EXISTS template_override_updated_at TIMESTAMP
    ', target_schema);

    EXECUTE format('
        UPDATE %I.inventory_product_unit
           SET attribute_overrides = ''{}''::jsonb
         WHERE attribute_overrides IS NULL
            OR jsonb_typeof(attribute_overrides) <> ''object''
    ', target_schema);

    IF NOT EXISTS (
        SELECT 1
          FROM pg_constraint
         WHERE conrelid = to_regclass(format('%I.inventory_product_unit', target_schema))
           AND conname = 'inventory_product_unit_attribute_overrides_object_ck'
    ) THEN
        EXECUTE format('
            ALTER TABLE %I.inventory_product_unit
                ADD CONSTRAINT inventory_product_unit_attribute_overrides_object_ck
                CHECK (jsonb_typeof(attribute_overrides) = ''object'')
        ', target_schema);
    END IF;

    EXECUTE format('
        CREATE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_unit (company_id, product_id, template_key_override)
            WHERE template_key_override IS NOT NULL
    ', 'idx_' || target_schema || '_product_unit_template_override', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_unit_template_audit (
            audit_id BIGSERIAL PRIMARY KEY,
            company_id BIGINT NOT NULL,
            branch_id BIGINT NOT NULL,
            product_id BIGINT NOT NULL,
            product_unit_id BIGINT NOT NULL,
            old_template_key_override VARCHAR(80),
            new_template_key_override VARCHAR(80),
            old_attribute_overrides JSONB NOT NULL DEFAULT ''{}''::jsonb,
            new_attribute_overrides JSONB NOT NULL DEFAULT ''{}''::jsonb,
            actor_name VARCHAR(320) NOT NULL,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        )
    ', target_schema);

    EXECUTE format('
        CREATE INDEX IF NOT EXISTS %I
            ON %I.inventory_unit_template_audit (product_unit_id, created_at DESC)
    ', 'idx_' || target_schema || '_unit_template_audit_unit', target_schema);
END;
$$;

DO $$
DECLARE
    company_record RECORD;
    schema_name TEXT;
BEGIN
    FOR company_record IN SELECT id FROM public."Company" ORDER BY id LOOP
        schema_name := 'c_' || company_record.id;
        IF to_regnamespace(schema_name) IS NOT NULL THEN
            PERFORM public.ensure_serialized_inventory_unit_template_overrides_for_tenant(schema_name);
        END IF;
    END LOOP;
END;
$$;
