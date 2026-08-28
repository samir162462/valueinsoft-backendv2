-- Inventory Phase 3: market-grade product/catalog aggregate.
-- All tenant DDL is owned by this migration and exposed through one bootstrap
-- function so companies created after V186 receive the identical schema.

CREATE OR REPLACE FUNCTION public.inventory_catalog_prevent_unsafe_archive()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    stock_quantity NUMERIC := 0;
BEGIN
    IF NEW.lifecycle_status = 'ARCHIVED'
       AND OLD.lifecycle_status IS DISTINCT FROM 'ARCHIVED'
       AND COALESCE(current_setting('app.inventory_allow_stock_archive', TRUE), 'off') <> 'on'
       AND to_regclass(format('%I.inventory_branch_stock_balance', TG_TABLE_SCHEMA)) IS NOT NULL THEN
        EXECUTE format(
            'SELECT COALESCE(SUM(quantity), 0) + COALESCE(SUM(reserved_qty), 0)
               FROM %I.inventory_branch_stock_balance
              WHERE product_id = $1',
            TG_TABLE_SCHEMA
        )
        INTO stock_quantity
        USING NEW.product_id;

        IF stock_quantity <> 0 THEN
            RAISE EXCEPTION USING
                ERRCODE = 'check_violation',
                MESSAGE = 'Product with unresolved stock cannot be archived',
                DETAIL = format('product_id=%s unresolved_quantity=%s', NEW.product_id, stock_quantity),
                HINT = 'Use the explicit force-with-stock workflow with a reason.';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

CREATE OR REPLACE FUNCTION public.ensure_inventory_catalog_phase3_for_tenant(
    target_schema TEXT,
    target_company_id INTEGER
) RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    expected_schema TEXT := format('c_%s', target_company_id);
    product_table REGCLASS;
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

    product_table := to_regclass(format('%I.inventory_product', target_schema));
    IF product_table IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % is missing inventory_product', target_schema;
    END IF;

    -- Widen legacy fields before backfilling the bilingual catalog data.
    EXECUTE format('ALTER TABLE %I.inventory_product ALTER COLUMN product_name TYPE VARCHAR(240)', target_schema);
    EXECUTE format('ALTER TABLE %I.inventory_product ALTER COLUMN company_name TYPE VARCHAR(120)', target_schema);
    EXECUTE format('ALTER TABLE %I.inventory_product ALTER COLUMN product_type TYPE VARCHAR(40)', target_schema);
    EXECUTE format('ALTER TABLE %I.inventory_product ALTER COLUMN description TYPE TEXT', target_schema);

    EXECUTE format('
        ALTER TABLE %I.inventory_product
            ADD COLUMN IF NOT EXISTS item_type VARCHAR(20) NOT NULL DEFAULT ''PRODUCT'',
            ADD COLUMN IF NOT EXISTS name_ar VARCHAR(240),
            ADD COLUMN IF NOT EXISTS name_en VARCHAR(240),
            ADD COLUMN IF NOT EXISTS description_ar TEXT,
            ADD COLUMN IF NOT EXISTS description_en TEXT,
            ADD COLUMN IF NOT EXISTS lifecycle_status VARCHAR(20) NOT NULL DEFAULT ''ACTIVE'',
            ADD COLUMN IF NOT EXISTS brand_id BIGINT,
            ADD COLUMN IF NOT EXISTS variant_parent_product_id BIGINT,
            ADD COLUMN IF NOT EXISTS variant_attributes JSONB NOT NULL DEFAULT ''{}''::jsonb,
            ADD COLUMN IF NOT EXISTS custom_fields JSONB NOT NULL DEFAULT ''{}''::jsonb,
            ADD COLUMN IF NOT EXISTS composition_type VARCHAR(20) NOT NULL DEFAULT ''STANDARD'',
            ADD COLUMN IF NOT EXISTS track_inventory BOOLEAN NOT NULL DEFAULT TRUE,
            ADD COLUMN IF NOT EXISTS is_sellable BOOLEAN NOT NULL DEFAULT TRUE,
            ADD COLUMN IF NOT EXISTS is_purchasable BOOLEAN NOT NULL DEFAULT TRUE,
            ADD COLUMN IF NOT EXISTS lifecycle_reason VARCHAR(500),
            ADD COLUMN IF NOT EXISTS lifecycle_changed_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS lifecycle_changed_by VARCHAR(120),
            ADD COLUMN IF NOT EXISTS catalog_version BIGINT NOT NULL DEFAULT 1
    ', target_schema);

    -- V131 only altered branch-product tables that already existed at that
    -- point in time. Repair tenants where V149 created the assortment later.
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_branch_product (
            branch_id INTEGER NOT NULL,
            product_id BIGINT NOT NULL,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            reorder_level NUMERIC(19, 4),
            default_supplier_id INTEGER,
            assigned_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            assigned_by VARCHAR(100),
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            PRIMARY KEY (branch_id, product_id),
            CONSTRAINT inventory_branch_product_reorder_level_chk
                CHECK (reorder_level IS NULL OR reorder_level >= 0),
            CONSTRAINT inventory_branch_product_branch_fk
                FOREIGN KEY (branch_id) REFERENCES public."Branch" ("branchId"),
            CONSTRAINT inventory_branch_product_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id)
        )
    ', target_schema, target_schema);
    EXECUTE format('
        ALTER TABLE %I.inventory_branch_product
            ADD COLUMN IF NOT EXISTS group_key VARCHAR(80),
            ADD COLUMN IF NOT EXISTS category_key VARCHAR(80),
            ADD COLUMN IF NOT EXISTS subcategory_key VARCHAR(80),
            ADD COLUMN IF NOT EXISTS group_name VARCHAR(100),
            ADD COLUMN IF NOT EXISTS category_name VARCHAR(100),
            ADD COLUMN IF NOT EXISTS subcategory_name VARCHAR(100),
            ADD COLUMN IF NOT EXISTS brand VARCHAR(100),
            ADD COLUMN IF NOT EXISTS model VARCHAR(100),
            ADD COLUMN IF NOT EXISTS manufacturer VARCHAR(100),
            ADD COLUMN IF NOT EXISTS taxonomy_version INTEGER
    ', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS %I ON %I.inventory_branch_product (branch_id, group_key, category_key, subcategory_key)',
        'idx_' || target_schema || '_ibp_classification',
        target_schema
    );

    EXECUTE format('
        UPDATE %I.inventory_product
           SET name_en = COALESCE(NULLIF(name_en, ''''), product_name),
               description_en = COALESCE(description_en, description),
               item_type = CASE
                   WHEN UPPER(COALESCE(product_type, '''')) = ''SERVICE'' THEN ''SERVICE''
                   WHEN UPPER(COALESCE(product_type, '''')) IN (''CONSUMABLE'', ''CONSUMABLES'') THEN ''CONSUMABLE''
                   WHEN UPPER(COALESCE(product_type, '''')) IN (''NON_STOCK'', ''NON-STOCK'') THEN ''NON_STOCK''
                   ELSE item_type
               END,
               track_inventory = CASE
                   WHEN UPPER(COALESCE(product_type, '''')) IN (''SERVICE'', ''NON_STOCK'', ''NON-STOCK'') THEN FALSE
                   ELSE track_inventory
               END
    ', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_brand (
            brand_id BIGSERIAL PRIMARY KEY,
            brand_key VARCHAR(80) NOT NULL,
            name_ar VARCHAR(160),
            name_en VARCHAR(160),
            description_ar TEXT,
            description_en TEXT,
            logo_url TEXT,
            website_url TEXT,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_brand_name_ck
                CHECK (NULLIF(BTRIM(name_ar), '''') IS NOT NULL OR NULLIF(BTRIM(name_en), '''') IS NOT NULL),
            CONSTRAINT inventory_brand_key_uk UNIQUE (brand_key)
        )
    ', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_tag (
            tag_id BIGSERIAL PRIMARY KEY,
            tag_key VARCHAR(80) NOT NULL,
            name_ar VARCHAR(120),
            name_en VARCHAR(120),
            color VARCHAR(20),
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_tag_name_ck
                CHECK (NULLIF(BTRIM(name_ar), '''') IS NOT NULL OR NULLIF(BTRIM(name_en), '''') IS NOT NULL),
            CONSTRAINT inventory_tag_key_uk UNIQUE (tag_key)
        )
    ', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_tag (
            product_id BIGINT NOT NULL,
            tag_id BIGINT NOT NULL,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            PRIMARY KEY (product_id, tag_id),
            CONSTRAINT inventory_product_tag_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_tag_tag_fk
                FOREIGN KEY (tag_id) REFERENCES %I.inventory_tag (tag_id) ON DELETE CASCADE
        )
    ', target_schema, target_schema, target_schema);

    -- Product-specific UOM definitions are separate from inventory_product_unit,
    -- which represents serialized physical stock units.
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_uom_option (
            product_uom_id BIGSERIAL PRIMARY KEY,
            product_id BIGINT NOT NULL,
            uom_code VARCHAR(20) NOT NULL,
            usage_type VARCHAR(20) NOT NULL DEFAULT ''BOTH'',
            factor_to_base NUMERIC(19, 6) NOT NULL,
            sale_price NUMERIC(19, 4),
            purchase_price NUMERIC(19, 4),
            is_default_sale BOOLEAN NOT NULL DEFAULT FALSE,
            is_default_purchase BOOLEAN NOT NULL DEFAULT FALSE,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_product_uom_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_uom_unit_fk
                FOREIGN KEY (uom_code) REFERENCES %I.inventory_uom_unit (uom_code),
            CONSTRAINT inventory_product_uom_usage_ck
                CHECK (usage_type IN (''SALE'', ''PURCHASE'', ''BOTH'')),
            CONSTRAINT inventory_product_uom_factor_ck CHECK (factor_to_base > 0),
            CONSTRAINT inventory_product_uom_prices_ck CHECK (
                (sale_price IS NULL OR sale_price >= 0) AND
                (purchase_price IS NULL OR purchase_price >= 0)
            ),
            CONSTRAINT inventory_product_uom_product_code_uk UNIQUE (product_id, uom_code)
        )
    ', target_schema, target_schema, target_schema);

    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_uom_option (product_id)
            WHERE is_default_sale AND is_active
    ', 'ux_' || target_schema || '_product_uom_default_sale', target_schema);
    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_uom_option (product_id)
            WHERE is_default_purchase AND is_active
    ', 'ux_' || target_schema || '_product_uom_default_purchase', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_barcode (
            product_barcode_id BIGSERIAL PRIMARY KEY,
            product_id BIGINT NOT NULL,
            uom_code VARCHAR(20),
            barcode VARCHAR(120) NOT NULL,
            barcode_type VARCHAR(20) NOT NULL DEFAULT ''EAN13'',
            is_primary BOOLEAN NOT NULL DEFAULT FALSE,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_product_barcode_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_barcode_uom_fk
                FOREIGN KEY (uom_code) REFERENCES %I.inventory_uom_unit (uom_code),
            CONSTRAINT inventory_product_barcode_type_ck
                CHECK (barcode_type IN (''EAN13'', ''EAN8'', ''UPC'', ''CODE128'', ''QR'', ''INTERNAL'')),
            CONSTRAINT inventory_product_barcode_value_uk UNIQUE (barcode)
        )
    ', target_schema, target_schema, target_schema);
    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_barcode (product_id)
            WHERE is_primary AND is_active
    ', 'ux_' || target_schema || '_product_barcode_primary', target_schema);
    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_barcode (LOWER(barcode))
            WHERE is_active
    ', 'ux_' || target_schema || '_product_barcode_ci', target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_attachment (
            attachment_id BIGSERIAL PRIMARY KEY,
            product_id BIGINT NOT NULL,
            attachment_type VARCHAR(20) NOT NULL,
            file_name VARCHAR(255) NOT NULL,
            file_url TEXT NOT NULL,
            mime_type VARCHAR(120),
            expires_on DATE,
            is_primary BOOLEAN NOT NULL DEFAULT FALSE,
            sort_order INTEGER NOT NULL DEFAULT 0,
            created_by VARCHAR(120),
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_product_attachment_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_attachment_type_ck
                CHECK (attachment_type IN (''IMAGE'', ''DOCUMENT'', ''CERTIFICATE''))
        )
    ', target_schema, target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_relation (
            product_id BIGINT NOT NULL,
            related_product_id BIGINT NOT NULL,
            relation_type VARCHAR(20) NOT NULL,
            priority INTEGER NOT NULL DEFAULT 0,
            note VARCHAR(500),
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            PRIMARY KEY (product_id, related_product_id, relation_type),
            CONSTRAINT inventory_product_relation_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_relation_related_fk
                FOREIGN KEY (related_product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_relation_type_ck
                CHECK (relation_type IN (''SUBSTITUTE'', ''ALTERNATIVE'')),
            CONSTRAINT inventory_product_relation_self_ck CHECK (product_id <> related_product_id)
        )
    ', target_schema, target_schema, target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_product_component (
            parent_product_id BIGINT NOT NULL,
            component_product_id BIGINT NOT NULL,
            quantity NUMERIC(19, 6) NOT NULL,
            uom_code VARCHAR(20),
            is_optional BOOLEAN NOT NULL DEFAULT FALSE,
            sort_order INTEGER NOT NULL DEFAULT 0,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            PRIMARY KEY (parent_product_id, component_product_id),
            CONSTRAINT inventory_product_component_parent_fk
                FOREIGN KEY (parent_product_id) REFERENCES %I.inventory_product (product_id) ON DELETE CASCADE,
            CONSTRAINT inventory_product_component_item_fk
                FOREIGN KEY (component_product_id) REFERENCES %I.inventory_product (product_id),
            CONSTRAINT inventory_product_component_uom_fk
                FOREIGN KEY (uom_code) REFERENCES %I.inventory_uom_unit (uom_code),
            CONSTRAINT inventory_product_component_quantity_ck CHECK (quantity > 0),
            CONSTRAINT inventory_product_component_self_ck CHECK (parent_product_id <> component_product_id)
        )
    ', target_schema, target_schema, target_schema, target_schema);

    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.inventory_catalog_audit (
            audit_id BIGSERIAL PRIMARY KEY,
            product_id BIGINT,
            action VARCHAR(40) NOT NULL,
            actor_name VARCHAR(120) NOT NULL,
            reason VARCHAR(500),
            before_snapshot JSONB,
            after_snapshot JSONB,
            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
            CONSTRAINT inventory_catalog_audit_product_fk
                FOREIGN KEY (product_id) REFERENCES %I.inventory_product (product_id) ON DELETE SET NULL
        )
    ', target_schema, target_schema);

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = product_table AND conname = 'inventory_product_item_type_ck'
    ) THEN
        EXECUTE format('ALTER TABLE %I.inventory_product ADD CONSTRAINT inventory_product_item_type_ck CHECK (item_type IN (''PRODUCT'', ''SERVICE'', ''CONSUMABLE'', ''NON_STOCK''))', target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = product_table AND conname = 'inventory_product_lifecycle_ck'
    ) THEN
        EXECUTE format('ALTER TABLE %I.inventory_product ADD CONSTRAINT inventory_product_lifecycle_ck CHECK (lifecycle_status IN (''DRAFT'', ''ACTIVE'', ''DISCONTINUED'', ''ARCHIVED''))', target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = product_table AND conname = 'inventory_product_composition_ck'
    ) THEN
        EXECUTE format('ALTER TABLE %I.inventory_product ADD CONSTRAINT inventory_product_composition_ck CHECK (composition_type IN (''STANDARD'', ''BUNDLE'', ''KIT'', ''COMPOSITE''))', target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = product_table AND conname = 'inventory_product_bilingual_name_ck'
    ) THEN
        EXECUTE format('ALTER TABLE %I.inventory_product ADD CONSTRAINT inventory_product_bilingual_name_ck CHECK (NULLIF(BTRIM(name_ar), '''') IS NOT NULL OR NULLIF(BTRIM(name_en), '''') IS NOT NULL)', target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = product_table AND conname = 'inventory_product_brand_fk'
    ) THEN
        EXECUTE format('ALTER TABLE %I.inventory_product ADD CONSTRAINT inventory_product_brand_fk FOREIGN KEY (brand_id) REFERENCES %I.inventory_brand (brand_id)', target_schema, target_schema);
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid = product_table AND conname = 'inventory_product_variant_parent_fk'
    ) THEN
        EXECUTE format('ALTER TABLE %I.inventory_product ADD CONSTRAINT inventory_product_variant_parent_fk FOREIGN KEY (variant_parent_product_id) REFERENCES %I.inventory_product (product_id)', target_schema, target_schema);
    END IF;

    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product (lifecycle_status, item_type, product_id DESC)', 'idx_' || target_schema || '_product_lifecycle_type', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product (brand_id, product_id DESC)', 'idx_' || target_schema || '_product_brand', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product (variant_parent_product_id, product_id)', 'idx_' || target_schema || '_product_variant_parent', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product USING GIN (variant_attributes)', 'idx_' || target_schema || '_product_variant_attributes', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product USING GIN (custom_fields)', 'idx_' || target_schema || '_product_custom_fields', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_product_attachment (product_id, attachment_type, sort_order)', 'idx_' || target_schema || '_product_attachment', target_schema);
    EXECUTE format('
        CREATE UNIQUE INDEX IF NOT EXISTS %I
            ON %I.inventory_product_attachment (product_id)
            WHERE attachment_type = ''IMAGE'' AND is_primary
    ', 'ux_' || target_schema || '_product_primary_image', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS %I ON %I.inventory_catalog_audit (product_id, created_at DESC)', 'idx_' || target_schema || '_catalog_audit_product', target_schema);

    -- Preserve legacy single-value fields as the primary entries.
    IF to_regclass(format('%I.inventory_branch_product', target_schema)) IS NOT NULL THEN
        EXECUTE format('
            INSERT INTO %I.inventory_brand (brand_key, name_en)
            SELECT ''brand_'' || SUBSTRING(MD5(LOWER(BTRIM(brand))), 1, 16), MIN(BTRIM(brand))
              FROM %I.inventory_branch_product
             WHERE NULLIF(BTRIM(brand), '''') IS NOT NULL
             GROUP BY LOWER(BTRIM(brand))
            ON CONFLICT (brand_key) DO NOTHING
        ', target_schema, target_schema);
        EXECUTE format('
            WITH product_brand AS (
                SELECT product_id, MIN(LOWER(BTRIM(brand))) AS normalized_brand
                  FROM %I.inventory_branch_product
                 WHERE NULLIF(BTRIM(brand), '''') IS NOT NULL
                 GROUP BY product_id
            )
            UPDATE %I.inventory_product product
               SET brand_id = brand.brand_id
              FROM product_brand source
              JOIN %I.inventory_brand brand
                ON brand.brand_key = ''brand_'' || SUBSTRING(MD5(source.normalized_brand), 1, 16)
             WHERE product.product_id = source.product_id
               AND product.brand_id IS NULL
        ', target_schema, target_schema, target_schema);
    END IF;
    EXECUTE format('
        INSERT INTO %I.inventory_product_barcode (product_id, uom_code, barcode, barcode_type, is_primary)
        SELECT product_id, base_uom_code, BTRIM(barcode), ''INTERNAL'', TRUE
          FROM %I.inventory_product
         WHERE NULLIF(BTRIM(barcode), '''') IS NOT NULL
        ON CONFLICT (barcode) DO NOTHING
    ', target_schema, target_schema);
    EXECUTE format('
        INSERT INTO %I.inventory_product_uom_option
            (product_id, uom_code, usage_type, factor_to_base, sale_price, purchase_price, is_default_sale, is_default_purchase)
        SELECT product_id, base_uom_code, ''BOTH'', 1,
               retail_price::NUMERIC(19,4), buying_price::NUMERIC(19,4), TRUE, TRUE
          FROM %I.inventory_product
        ON CONFLICT (product_id, uom_code) DO NOTHING
    ', target_schema, target_schema);

    EXECUTE format('DROP TRIGGER IF EXISTS inventory_catalog_archive_guard ON %I.inventory_product', target_schema);
    EXECUTE format('
        CREATE TRIGGER inventory_catalog_archive_guard
        BEFORE UPDATE OF lifecycle_status ON %I.inventory_product
        FOR EACH ROW EXECUTE FUNCTION public.inventory_catalog_prevent_unsafe_archive()
    ', target_schema);

    INSERT INTO public.inventory_tenant_schema_version (
        company_id, schema_name, inventory_foundation_version, verified_at
    ) VALUES (
        target_company_id, target_schema, 186, NOW()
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
           AND to_regclass(format('%I.inventory_product', target_schema)) IS NOT NULL THEN
            PERFORM public.ensure_inventory_catalog_phase3_for_tenant(target_schema, company_record.id);
        END IF;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.inventory_catalog_phase3_drift()
RETURNS TABLE (
    company_id INTEGER,
    schema_name TEXT,
    missing_object TEXT
)
LANGUAGE sql
STABLE
AS $$
    SELECT
        company.id,
        format('c_%s', company.id),
        required.object_name
    FROM public."Company" company
    CROSS JOIN (
        VALUES
            ('inventory_brand'),
            ('inventory_tag'),
            ('inventory_product_tag'),
            ('inventory_product_uom_option'),
            ('inventory_product_barcode'),
            ('inventory_product_attachment'),
            ('inventory_product_relation'),
            ('inventory_product_component'),
            ('inventory_catalog_audit')
    ) AS required(object_name)
    WHERE to_regnamespace(format('c_%s', company.id)) IS NOT NULL
      AND to_regclass(format('%I.%I', format('c_%s', company.id), required.object_name)) IS NULL
    ORDER BY company.id, required.object_name;
$$;
