ALTER TABLE draft ADD COLUMN language text NOT NULL DEFAULT 'JAVA'
    CHECK (language IN ('JAVA', 'C', 'CPP'));
ALTER TABLE draft DROP CONSTRAINT draft_pkey, ADD PRIMARY KEY (problem_id, language);

ALTER TABLE revision ADD COLUMN language text NOT NULL DEFAULT 'JAVA'
    CHECK (language IN ('JAVA', 'C', 'CPP'));
