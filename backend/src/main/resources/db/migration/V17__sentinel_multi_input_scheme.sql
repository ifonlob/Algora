-- Esquema de entrada SENTINEL_MULTI (centinela de dos valores): el CHECK de
-- study.input_scheme de V1 admite el nuevo valor. Aditiva sobre V16,
-- siguiendo el patrón de V9 para sustituir un CHECK acotado: se localiza la
-- restricción vigente que menciona input_scheme, se elimina y se recrea con
-- la lista ampliada, conservando el resto de columnas y valores. Las copias
-- v1-v5 sin este valor restauran igual; una copia con SENTINEL_MULTI solo
-- es restaurable en una BD migrada a V17 o posterior.
DO $$
DECLARE c text;
BEGIN
    SELECT conname INTO c
    FROM pg_constraint
    WHERE conrelid = 'study'::regclass AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%input_scheme%';
    IF c IS NOT NULL THEN
        EXECUTE 'ALTER TABLE study DROP CONSTRAINT ' || quote_ident(c);
    END IF;
END $$;
ALTER TABLE study
    ADD CONSTRAINT study_input_scheme_check
    CHECK (input_scheme IN ('GENERIC', 'COUNT', 'SENTINEL', 'SENTINEL_MULTI', 'EOF', 'SINGLE'));
