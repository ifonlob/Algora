-- R-204: lotes revisables de muestras. Modo BATCH aditivo sobre V1-V8:
-- el CHECK de mode admite 'BATCH' y batch_ids persiste la lista explícita
-- y acotada de fichas del lote (import_job no forma parte de la copia v3).
DO $$
DECLARE c text;
BEGIN
    SELECT conname INTO c
    FROM pg_constraint
    WHERE conrelid = 'import_job'::regclass AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%mode%';
    IF c IS NOT NULL THEN
        EXECUTE 'ALTER TABLE import_job DROP CONSTRAINT ' || quote_ident(c);
    END IF;
END $$;
ALTER TABLE import_job
    ADD CONSTRAINT import_job_mode_check
    CHECK (mode IN ('STARTER', 'CATALOG', 'PROBLEM', 'VOLUME', 'BATCH'));
ALTER TABLE import_job ADD COLUMN batch_ids jsonb;
ALTER TABLE import_job
    ADD CONSTRAINT import_job_batch_ids_check
    CHECK ((mode = 'BATCH') = (batch_ids IS NOT NULL)
           AND (batch_ids IS NULL OR jsonb_typeof(batch_ids) = 'array'));
