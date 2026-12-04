ALTER TABLE problem ADD COLUMN catalog_topics jsonb
    CHECK (catalog_topics IS NULL OR (
        jsonb_typeof(catalog_topics) = 'object'
        AND jsonb_typeof(catalog_topics->'concepts') IS NOT DISTINCT FROM 'array'
        AND jsonb_typeof(catalog_topics->'categories') IS NOT DISTINCT FROM 'array'
    ));
