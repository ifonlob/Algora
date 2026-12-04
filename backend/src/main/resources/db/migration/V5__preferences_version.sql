ALTER TABLE workspace ADD COLUMN preferences_version uuid NOT NULL DEFAULT gen_random_uuid();
