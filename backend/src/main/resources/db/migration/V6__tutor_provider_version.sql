-- Un trabajo nunca puede usar otra configuración que la confirmada al solicitarlo.
ALTER TABLE tutoring ADD COLUMN provider_version uuid;
