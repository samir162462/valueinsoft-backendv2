-- Ready-onboarding defaults for the built-in Mobile Shop and Car Workshop packages.
-- Existing branch category snapshots and product data are intentionally not overwritten.

INSERT INTO public.company_templates (
    template_id, display_name, business_type, status, config_version, description
)
VALUES (
    'workshop_retail_service',
    'Workshop Retail and Service',
    'workshop_service',
    'active',
    'v1',
    'Branch-based workshop setup using the existing POS, inventory, client, and finance modules.'
)
ON CONFLICT (template_id) DO UPDATE
SET display_name = EXCLUDED.display_name,
    business_type = EXCLUDED.business_type,
    status = EXCLUDED.status,
    config_version = EXCLUDED.config_version,
    description = EXCLUDED.description,
    updated_at = NOW();

INSERT INTO public.company_template_module_defaults (
    template_id, module_id, enabled, recommended, mode, notes
)
VALUES
    ('workshop_retail_service', 'pos', TRUE, TRUE, 'standard', 'Workshop parts and services use the existing POS.'),
    ('workshop_retail_service', 'inventory', TRUE, TRUE, 'full', 'Parts, accessories, and consumables use the existing inventory module.'),
    ('workshop_retail_service', 'clients', TRUE, TRUE, 'standard', 'Workshop intake uses existing client records.'),
    ('workshop_retail_service', 'finance', TRUE, TRUE, 'standard', 'Workshop sales and expenses use existing finance workflows.')
ON CONFLICT (template_id, module_id) DO UPDATE
SET enabled = EXCLUDED.enabled,
    recommended = EXCLUDED.recommended,
    mode = EXCLUDED.mode,
    notes = EXCLUDED.notes,
    updated_at = NOW();

INSERT INTO public.company_template_workflow_defaults (
    template_id, flag_key, flag_value, notes
)
VALUES
    ('workshop_retail_service', 'branch_active_required', 'true'::jsonb, 'Workshop operations require an active branch.'),
    ('workshop_retail_service', 'shift_tracking_enabled', 'true'::jsonb, 'Workshop POS uses the existing shift lifecycle.'),
    ('workshop_retail_service', 'appointment_flow_enabled', 'true'::jsonb, 'Existing service scheduling may be used by workshops.')
ON CONFLICT (template_id, flag_key) DO UPDATE
SET flag_value = EXCLUDED.flag_value,
    notes = EXCLUDED.notes,
    updated_at = NOW();

UPDATE public.business_packages
SET default_template_id = CASE
        WHEN package_id = 'car_workshop' THEN 'workshop_retail_service'
        ELSE default_template_id
    END,
    config_version = 'v2',
    updated_at = NOW()
WHERE package_id IN ('mobile_shop', 'car_workshop');

-- Preserve tenant choices while repairing the old automatically assigned workshop default.
UPDATE public.tenants
SET template_id = 'workshop_retail_service',
    config_version = 'v2',
    updated_at = NOW()
WHERE business_package_id = 'car_workshop'
  AND template_id = 'service_office';

WITH group_seed(package_id, group_key, display_name, display_order) AS (
    VALUES
        ('mobile_shop', 'mobile_devices', 'Mobile devices', 10),
        ('mobile_shop', 'mobile_accessories', 'Mobile accessories and parts', 20),
        ('mobile_shop', 'mobile_services', 'Mobile services', 30),
        ('car_workshop', 'workshop_services', 'Workshop services', 10),
        ('car_workshop', 'car_parts', 'Car parts and consumables', 20),
        ('car_workshop', 'car_accessories', 'Car accessories', 30)
)
INSERT INTO public.business_package_groups (
    package_id, group_key, display_name, status, display_order
)
SELECT package_id, group_key, display_name, 'active', display_order
FROM group_seed
ON CONFLICT (package_id, group_key) DO UPDATE
SET display_name = EXCLUDED.display_name,
    status = EXCLUDED.status,
    display_order = EXCLUDED.display_order,
    updated_at = NOW();

WITH category_seed(package_id, group_key, category_key, display_name, display_order) AS (
    VALUES
        ('mobile_shop', 'mobile_devices', 'smartphones', 'Smartphones', 10),
        ('mobile_shop', 'mobile_devices', 'tablets', 'Tablets', 20),
        ('mobile_shop', 'mobile_devices', 'wearables', 'Wearables', 30),
        ('mobile_shop', 'mobile_accessories', 'accessories', 'Accessories', 10),
        ('mobile_shop', 'mobile_accessories', 'spare_parts', 'Spare parts', 20),
        ('mobile_shop', 'mobile_services', 'repair_services', 'Repair services', 10),
        ('mobile_shop', 'mobile_services', 'software_services', 'Software services', 20),
        ('car_workshop', 'workshop_services', 'maintenance_services', 'Maintenance services', 10),
        ('car_workshop', 'workshop_services', 'diagnostics', 'Diagnostics', 20),
        ('car_workshop', 'workshop_services', 'repair_services', 'Repair services', 30),
        ('car_workshop', 'car_parts', 'replacement_parts', 'Replacement parts', 10),
        ('car_workshop', 'car_parts', 'fluids_and_consumables', 'Fluids and consumables', 20),
        ('car_workshop', 'car_accessories', 'interior_accessories', 'Interior accessories', 10),
        ('car_workshop', 'car_accessories', 'exterior_accessories', 'Exterior accessories', 20),
        ('car_workshop', 'car_accessories', 'safety_and_electronics', 'Safety and electronics', 30)
)
INSERT INTO public.business_package_categories (
    group_id, category_key, display_name, status, display_order
)
SELECT groups.group_id, seed.category_key, seed.display_name, 'active', seed.display_order
FROM category_seed seed
JOIN public.business_package_groups groups
  ON groups.package_id = seed.package_id
 AND groups.group_key = seed.group_key
ON CONFLICT (group_id, category_key) DO UPDATE
SET display_name = EXCLUDED.display_name,
    status = EXCLUDED.status,
    display_order = EXCLUDED.display_order,
    updated_at = NOW();

WITH subcategory_seed(package_id, category_key, subcategory_key, display_name, display_order) AS (
    VALUES
        ('mobile_shop', 'accessories', 'chargers', 'Chargers', 10),
        ('mobile_shop', 'accessories', 'cables', 'Cables', 20),
        ('mobile_shop', 'accessories', 'power_banks', 'Power banks', 30),
        ('mobile_shop', 'accessories', 'cases', 'Cases', 40),
        ('mobile_shop', 'accessories', 'screen_protectors', 'Screen protectors', 50),
        ('mobile_shop', 'accessories', 'audio', 'Audio accessories', 60),
        ('mobile_shop', 'spare_parts', 'screens', 'Screens', 10),
        ('mobile_shop', 'spare_parts', 'batteries', 'Batteries', 20),
        ('mobile_shop', 'spare_parts', 'charging_ports', 'Charging ports', 30),
        ('mobile_shop', 'spare_parts', 'cameras', 'Cameras', 40),
        ('mobile_shop', 'spare_parts', 'internal_parts', 'Internal parts', 50),
        ('car_workshop', 'maintenance_services', 'oil_change', 'Oil change', 10),
        ('car_workshop', 'maintenance_services', 'brake_service', 'Brake service', 20),
        ('car_workshop', 'maintenance_services', 'tire_and_wheel_service', 'Tire and wheel service', 30),
        ('car_workshop', 'maintenance_services', 'air_conditioning_service', 'Air conditioning service', 40),
        ('car_workshop', 'diagnostics', 'engine_scan', 'Engine scan', 10),
        ('car_workshop', 'diagnostics', 'electrical_diagnostics', 'Electrical diagnostics', 20),
        ('car_workshop', 'repair_services', 'engine_and_electrical_repair', 'Engine and electrical repair', 10),
        ('car_workshop', 'repair_services', 'brakes_and_suspension_repair', 'Brakes and suspension repair', 20),
        ('car_workshop', 'repair_services', 'body_and_exterior_work', 'Body and exterior work', 30),
        ('car_workshop', 'replacement_parts', 'engine_parts', 'Engine parts', 10),
        ('car_workshop', 'replacement_parts', 'filters', 'Filters', 20),
        ('car_workshop', 'replacement_parts', 'braking', 'Braking', 30),
        ('car_workshop', 'replacement_parts', 'steering_and_suspension', 'Steering and suspension', 40),
        ('car_workshop', 'replacement_parts', 'cooling', 'Cooling', 50),
        ('car_workshop', 'replacement_parts', 'electrical_and_lighting', 'Electrical and lighting', 60),
        ('car_workshop', 'replacement_parts', 'transmission_and_drivetrain', 'Transmission and drivetrain', 70),
        ('car_workshop', 'replacement_parts', 'exhaust', 'Exhaust', 80),
        ('car_workshop', 'replacement_parts', 'hvac', 'HVAC', 90),
        ('car_workshop', 'replacement_parts', 'tires_and_wheels', 'Tires and wheels', 100),
        ('car_workshop', 'replacement_parts', 'body_mirrors_and_glass', 'Body, mirrors, and glass', 110),
        ('car_workshop', 'fluids_and_consumables', 'engine_oil', 'Engine oil', 10),
        ('car_workshop', 'fluids_and_consumables', 'coolant', 'Coolant', 20),
        ('car_workshop', 'fluids_and_consumables', 'brake_and_transmission_fluids', 'Brake and transmission fluids', 30),
        ('car_workshop', 'fluids_and_consumables', 'cleaners_and_additives', 'Cleaners and additives', 40),
        ('car_workshop', 'fluids_and_consumables', 'workshop_supplies', 'Workshop supplies', 50),
        ('car_workshop', 'interior_accessories', 'seat_covers', 'Seat covers', 10),
        ('car_workshop', 'interior_accessories', 'floor_mats', 'Floor mats', 20),
        ('car_workshop', 'exterior_accessories', 'lights', 'Lights', 10),
        ('car_workshop', 'exterior_accessories', 'mirrors', 'Mirrors', 20),
        ('car_workshop', 'safety_and_electronics', 'safety_accessories', 'Safety accessories', 10),
        ('car_workshop', 'safety_and_electronics', 'vehicle_electronics', 'Vehicle electronics', 20)
)
INSERT INTO public.business_package_subcategories (
    category_id, subcategory_key, display_name, status, display_order
)
SELECT categories.category_id, seed.subcategory_key, seed.display_name, 'active', seed.display_order
FROM subcategory_seed seed
JOIN public.business_package_groups groups ON groups.package_id = seed.package_id
JOIN public.business_package_categories categories
  ON categories.group_id = groups.group_id
 AND categories.category_key = seed.category_key
ON CONFLICT (category_id, subcategory_key) DO UPDATE
SET display_name = EXCLUDED.display_name,
    status = EXCLUDED.status,
    display_order = EXCLUDED.display_order,
    updated_at = NOW();

INSERT INTO public.inventory_business_line (business_line_key, display_name, is_active)
VALUES ('AUTO', 'Automotive Parts and Service', TRUE)
ON CONFLICT (business_line_key) DO UPDATE
SET display_name = EXCLUDED.display_name,
    is_active = EXCLUDED.is_active,
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO public.inventory_product_template (
    business_line_key, template_key, display_name, major_key,
    supports_serial, supports_batch, supports_expiry, supports_weight, is_system, is_active
)
VALUES
    ('AUTO', 'auto_part', 'Automotive Part', 'Car Parts', FALSE, FALSE, FALSE, FALSE, TRUE, TRUE),
    ('AUTO', 'auto_consumable', 'Automotive Consumable', 'Consumables', FALSE, TRUE, TRUE, FALSE, TRUE, TRUE),
    ('AUTO', 'auto_accessory', 'Automotive Accessory', 'Car Accessories', FALSE, FALSE, FALSE, FALSE, TRUE, TRUE),
    ('MOBILE', 'mobile_spare_part', 'Mobile Spare Part', 'Spare Parts', FALSE, FALSE, FALSE, FALSE, TRUE, TRUE)
ON CONFLICT (template_key) DO UPDATE
SET business_line_key = EXCLUDED.business_line_key,
    display_name = EXCLUDED.display_name,
    major_key = EXCLUDED.major_key,
    supports_serial = EXCLUDED.supports_serial,
    supports_batch = EXCLUDED.supports_batch,
    supports_expiry = EXCLUDED.supports_expiry,
    supports_weight = EXCLUDED.supports_weight,
    is_system = EXCLUDED.is_system,
    is_active = EXCLUDED.is_active,
    updated_at = CURRENT_TIMESTAMP;

INSERT INTO public.inventory_attribute_definition (
    business_line_key, attribute_key, display_name, data_type,
    is_required, is_filterable, is_searchable, field_schema
)
VALUES
    ('AUTO', 'brand', 'Brand / Manufacturer', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('AUTO', 'manufacturerPartNumber', 'Manufacturer Part Number', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('AUTO', 'gtin', 'Barcode / GTIN', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('AUTO', 'oemReference', 'OEM Reference', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('AUTO', 'condition', 'Condition', 'TEXT', FALSE, TRUE, FALSE, '{"control":"text"}'::jsonb),
    ('AUTO', 'warranty', 'Warranty', 'TEXT', FALSE, FALSE, FALSE, '{"control":"text"}'::jsonb),
    ('AUTO', 'compatibleMake', 'Compatible Make', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('AUTO', 'compatibleModel', 'Compatible Model', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('AUTO', 'compatibleYear', 'Compatible Year', 'TEXT', FALSE, TRUE, FALSE, '{"control":"text"}'::jsonb),
    ('AUTO', 'compatibleEngine', 'Compatible Engine', 'TEXT', FALSE, TRUE, FALSE, '{"control":"text"}'::jsonb),
    ('AUTO', 'packSize', 'Pack Size', 'TEXT', FALSE, FALSE, FALSE, '{"control":"text"}'::jsonb),
    ('MOBILE', 'manufacturerPartNumber', 'Manufacturer Part Number', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('MOBILE', 'compatibleModel', 'Compatible Device Model', 'TEXT', FALSE, TRUE, TRUE, '{"control":"text"}'::jsonb),
    ('MOBILE', 'condition', 'Condition', 'TEXT', FALSE, TRUE, FALSE, '{"control":"text"}'::jsonb)
ON CONFLICT (business_line_key, attribute_key) DO UPDATE
SET display_name = EXCLUDED.display_name,
    data_type = EXCLUDED.data_type,
    is_required = EXCLUDED.is_required,
    is_filterable = EXCLUDED.is_filterable,
    is_searchable = EXCLUDED.is_searchable,
    field_schema = EXCLUDED.field_schema,
    updated_at = CURRENT_TIMESTAMP;

WITH template_attribute_seed(template_key, attribute_key, display_order, is_required, group_key) AS (
    VALUES
        ('auto_part', 'brand', 10, FALSE, 'identity'),
        ('auto_part', 'manufacturerPartNumber', 20, FALSE, 'identity'),
        ('auto_part', 'gtin', 30, FALSE, 'identity'),
        ('auto_part', 'oemReference', 40, FALSE, 'identity'),
        ('auto_part', 'condition', 50, FALSE, 'commercial'),
        ('auto_part', 'warranty', 60, FALSE, 'commercial'),
        ('auto_part', 'compatibleMake', 70, FALSE, 'compatibility'),
        ('auto_part', 'compatibleModel', 80, FALSE, 'compatibility'),
        ('auto_part', 'compatibleYear', 90, FALSE, 'compatibility'),
        ('auto_part', 'compatibleEngine', 100, FALSE, 'compatibility'),
        ('auto_consumable', 'brand', 10, FALSE, 'identity'),
        ('auto_consumable', 'manufacturerPartNumber', 20, FALSE, 'identity'),
        ('auto_consumable', 'gtin', 30, FALSE, 'identity'),
        ('auto_consumable', 'packSize', 40, FALSE, 'commercial'),
        ('auto_accessory', 'brand', 10, FALSE, 'identity'),
        ('auto_accessory', 'manufacturerPartNumber', 20, FALSE, 'identity'),
        ('auto_accessory', 'gtin', 30, FALSE, 'identity'),
        ('auto_accessory', 'condition', 40, FALSE, 'commercial'),
        ('auto_accessory', 'warranty', 50, FALSE, 'commercial'),
        ('auto_accessory', 'compatibleMake', 60, FALSE, 'compatibility'),
        ('auto_accessory', 'compatibleModel', 70, FALSE, 'compatibility'),
        ('auto_accessory', 'compatibleYear', 80, FALSE, 'compatibility'),
        ('mobile_spare_part', 'manufacturer', 10, FALSE, 'identity'),
        ('mobile_spare_part', 'manufacturerPartNumber', 20, FALSE, 'identity'),
        ('mobile_spare_part', 'compatibleModel', 30, FALSE, 'compatibility'),
        ('mobile_spare_part', 'condition', 40, FALSE, 'commercial'),
        ('mobile_spare_part', 'warranty', 50, FALSE, 'commercial')
)
INSERT INTO public.inventory_template_attribute (
    template_id, attribute_id, display_order, is_required, group_key, default_value_jsonb
)
SELECT template.template_id,
       attribute.attribute_id,
       seed.display_order,
       seed.is_required,
       seed.group_key,
       NULL::jsonb
FROM template_attribute_seed seed
JOIN public.inventory_product_template template ON template.template_key = seed.template_key
JOIN public.inventory_attribute_definition attribute
  ON attribute.business_line_key = template.business_line_key
 AND attribute.attribute_key = seed.attribute_key
ON CONFLICT (template_id, attribute_id) DO UPDATE
SET display_order = EXCLUDED.display_order,
    is_required = EXCLUDED.is_required,
    group_key = EXCLUDED.group_key,
    default_value_jsonb = EXCLUDED.default_value_jsonb;

-- Synchronize reference metadata into existing tenant schemas without touching products.
DO $$
DECLARE
    schema_name TEXT;
BEGIN
    FOR schema_name IN
        SELECT nspname
        FROM pg_namespace
        WHERE nspname ~ '^c_[0-9]+$'
        ORDER BY nspname
    LOOP
        IF to_regclass(schema_name || '.inventory_product_template') IS NULL
           OR to_regclass(schema_name || '.inventory_attribute_definition') IS NULL
           OR to_regclass(schema_name || '.inventory_template_attribute') IS NULL THEN
            CONTINUE;
        END IF;

        EXECUTE format($sync$
            INSERT INTO %I.inventory_product_template (
                business_line_key, template_key, display_name, major_key,
                supports_serial, supports_batch, supports_expiry, supports_weight,
                is_system, is_active, created_at, updated_at
            )
            SELECT business_line_key, template_key, display_name, major_key,
                   supports_serial, supports_batch, supports_expiry, supports_weight,
                   is_system, is_active, created_at, updated_at
            FROM public.inventory_product_template
            WHERE template_key IN ('auto_part', 'auto_consumable', 'auto_accessory', 'mobile_spare_part')
            ON CONFLICT (template_key) DO UPDATE
            SET business_line_key = EXCLUDED.business_line_key,
                display_name = EXCLUDED.display_name,
                major_key = EXCLUDED.major_key,
                supports_serial = EXCLUDED.supports_serial,
                supports_batch = EXCLUDED.supports_batch,
                supports_expiry = EXCLUDED.supports_expiry,
                supports_weight = EXCLUDED.supports_weight,
                is_system = EXCLUDED.is_system,
                is_active = EXCLUDED.is_active,
                updated_at = CURRENT_TIMESTAMP
        $sync$, schema_name);

        EXECUTE format($sync$
            INSERT INTO %I.inventory_attribute_definition (
                business_line_key, attribute_key, display_name, data_type,
                is_required, is_filterable, is_searchable, field_schema, created_at, updated_at
            )
            SELECT business_line_key, attribute_key, display_name, data_type,
                   is_required, is_filterable, is_searchable, field_schema, created_at, updated_at
            FROM public.inventory_attribute_definition
            WHERE business_line_key IN ('AUTO', 'MOBILE')
              AND attribute_key IN (
                  'brand', 'manufacturer', 'manufacturerPartNumber', 'gtin', 'oemReference',
                  'condition', 'warranty', 'compatibleMake', 'compatibleModel',
                  'compatibleYear', 'compatibleEngine', 'packSize'
              )
            ON CONFLICT (business_line_key, attribute_key) DO UPDATE
            SET display_name = EXCLUDED.display_name,
                data_type = EXCLUDED.data_type,
                is_required = EXCLUDED.is_required,
                is_filterable = EXCLUDED.is_filterable,
                is_searchable = EXCLUDED.is_searchable,
                field_schema = EXCLUDED.field_schema,
                updated_at = CURRENT_TIMESTAMP
        $sync$, schema_name);

        EXECUTE format($sync$
            INSERT INTO %I.inventory_template_attribute (
                template_id, attribute_id, display_order, is_required, group_key, default_value_jsonb
            )
            SELECT target_template.template_id,
                   target_attribute.attribute_id,
                   source.display_order,
                   source.is_required,
                   source.group_key,
                   source.default_value_jsonb
            FROM public.inventory_template_attribute source
            JOIN public.inventory_product_template source_template
              ON source_template.template_id = source.template_id
            JOIN public.inventory_attribute_definition source_attribute
              ON source_attribute.attribute_id = source.attribute_id
            JOIN %I.inventory_product_template target_template
              ON target_template.template_key = source_template.template_key
            JOIN %I.inventory_attribute_definition target_attribute
              ON target_attribute.business_line_key = source_attribute.business_line_key
             AND target_attribute.attribute_key = source_attribute.attribute_key
            WHERE source_template.template_key IN ('auto_part', 'auto_consumable', 'auto_accessory', 'mobile_spare_part')
            ON CONFLICT (template_id, attribute_id) DO UPDATE
            SET display_order = EXCLUDED.display_order,
                is_required = EXCLUDED.is_required,
                group_key = EXCLUDED.group_key,
                default_value_jsonb = EXCLUDED.default_value_jsonb
        $sync$, schema_name, schema_name, schema_name);
    END LOOP;
END $$;
