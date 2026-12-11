-- R-604: valoración explícita del repaso. Hecho de la sesión de repaso
-- (no evidencia de dominio): nullable, solo se rellena al cerrar un repaso
-- con código; las filas existentes quedan null (sin backfill ni deducción).
ALTER TABLE practice_session
    ADD COLUMN review_rating text
        CHECK (review_rating IN ('AGAIN', 'HARD', 'GOOD', 'EASY'));
