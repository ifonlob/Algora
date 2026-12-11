ALTER TABLE study ADD COLUMN personal_title text CHECK (length(personal_title) BETWEEN 1 AND 300);

INSERT INTO study(problem_id,version,work,favorite,notes,private_statement,personal_title)
SELECT id,gen_random_uuid(),'NEW',false,'','',title FROM problem WHERE personal_only
ON CONFLICT(problem_id) DO UPDATE SET personal_title=excluded.personal_title;
