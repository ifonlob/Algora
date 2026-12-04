ALTER TABLE problem ADD COLUMN personal_only boolean NOT NULL DEFAULT false;

ALTER TABLE study ADD COLUMN classification_source_version text;
ALTER TABLE study ADD FOREIGN KEY (problem_id, classification_source_version) REFERENCES problem_source;

ALTER TABLE test_case ADD COLUMN validated_for text;
ALTER TABLE test_case ADD FOREIGN KEY (problem_id, validated_for) REFERENCES problem_source;

UPDATE study st SET classification_source_version=s.fingerprint FROM problem_source s
WHERE st.problem_id=s.problem_id AND s.current AND st.classification IS NOT NULL;
UPDATE test_case t SET validated_for=s.fingerprint FROM problem_source s
WHERE t.problem_id=s.problem_id AND s.current AND t.origin='VALIDATED';
