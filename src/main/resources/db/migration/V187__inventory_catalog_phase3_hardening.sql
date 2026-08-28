-- Phase 3 hardening is kept in a separate Flyway step so environments that
-- validated the initial V186 rollout receive the final uniqueness guarantees.

CREATE OR REPLACE FUNCTION public.ensure_inventory_catalog_phase3_hardening_for_tenant(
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
    IF to_regclass(format('%I.inventory_product_barcode', target_schema)) IS NULL
       OR to_regclass(format('%I.inventory_product_attachment', target_schema)) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % is missing the Phase 3 catalog aggregate', target_schema;
    END IF;

    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_barcode (LOWER(barcode))
            WHERE is_active
    ', 'ux_' || target_schema || '_product_barcode_ci', target_schema);

    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_attachment (product_id)
            WHERE attachment_type = ''IMAGE'' AND is_primary
    ', 'ux_' || target_schema || '_product_primary_image', target_schema);

    INSERT INTO public.inventory_tenant_schema_version (
        company_id, schema_name, inventory_foundation_version, verified_at
    ) VALUES (
        target_company_id, target_schema, 187, NOW()
    )
    ON CONFLICT (company_id) DO UPDATE
    SET schema_name = EXCLUDED.schema_name,
        inventory_foundation_version = GREATEST(
            public.inventory_tenant_schema_version.inventory_foundation_version,
            EXCLUDED.inventory_foundation_version
        ),
        verified_at = EXCLUDED.verified_at;
END;
$$;

DO $$
DECLARE
    company_record RECORD;
    target_schema TEXT;
BEGIN
    FOR company_record IN SELECT id FROM public."Company" ORDER BY id LOOP
        target_schema := format('c_%s', company_record.id);
        IF to_regnamespace(target_schema) IS NOT NULL
           AND to_regclass(format('%I.inventory_product_barcode', target_schema)) IS NOT NULL THEN
            PERFORM public.ensure_inventory_catalog_phase3_hardening_for_tenant(
                target_schema,
                company_record.id
            );
        END IF;
    END LOOP;
END $$;
