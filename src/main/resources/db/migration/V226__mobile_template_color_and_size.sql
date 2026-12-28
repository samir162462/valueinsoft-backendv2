-- Existing shops use tenant definitions. Public definitions seed newly provisioned shops.
DO $migration$
DECLARE
    target text;
BEGIN
    FOR target IN
        SELECT schemaname FROM pg_tables WHERE tablename = 'inventory_product_template'
          AND (schemaname = 'public' OR schemaname ~ '^c_[0-9]+$')
    LOOP
        EXECUTE format($sql$
            INSERT INTO %1$I.inventory_attribute_definition
                (business_line_key, attribute_key, display_name, data_type, is_filterable, is_searchable, field_schema)
            SELECT DISTINCT t.business_line_key, v.key, v.label, 'TEXT', true, true, '{"control":"text"}'::jsonb
            FROM %1$I.inventory_product_template t
            CROSS JOIN (VALUES ('color', 'Color'), ('size', 'Size')) v(key, label)
            WHERE t.template_key IN ('mobile_device', 'mobile_accessory')
            ON CONFLICT (business_line_key, attribute_key) DO NOTHING
        $sql$, target);
        EXECUTE format($sql$
            INSERT INTO %1$I.inventory_template_attribute
                (template_id, attribute_id, display_order, is_required, group_key)
            SELECT t.template_id, a.attribute_id, CASE a.attribute_key WHEN 'color' THEN 21 ELSE 22 END,
                   false, 'identity'
            FROM %1$I.inventory_product_template t
            JOIN %1$I.inventory_attribute_definition a USING (business_line_key)
            WHERE t.template_key IN ('mobile_device', 'mobile_accessory')
              -- Older schemas have no publication_state. Published versions expose
              -- these optional definitions at read time without editing their snapshot.
              AND (to_jsonb(t)->>'publication_state') IS DISTINCT FROM 'PUBLISHED'
              AND a.attribute_key IN ('color', 'size') AND a.data_type = 'TEXT'
              AND NOT EXISTS (
                  SELECT 1 FROM %1$I.inventory_template_attribute link
                  JOIN %1$I.inventory_attribute_definition prior USING (attribute_id)
                  WHERE link.template_id = t.template_id
                    AND replace(lower(prior.attribute_key), 'colour', 'color') = a.attribute_key
              )
            ON CONFLICT (template_id, attribute_id) DO NOTHING
        $sql$, target);
    END LOOP;
END
$migration$;
