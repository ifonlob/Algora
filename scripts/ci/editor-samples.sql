-- Synthetic samples, only for fresh test databases with the importer disabled.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
    IF current_database() NOT IN ('editor_flow', 'editor_resume', 'editor_switch')
        OR EXISTS (SELECT FROM problem_source) OR EXISTS (SELECT FROM draft)
        OR EXISTS (SELECT FROM study) THEN
        RAISE EXCEPTION 'Se necesita una base desechable recién creada';
    END IF;
END $$;

CREATE TEMP TABLE examples (id int PRIMARY KEY, input text, output text) ON COMMIT DROP;
INSERT INTO examples VALUES
    (116, E'2\n', E'Hola mundo.\nHola mundo.\n'),
    (117, E'1\nSoy Ana\n', E'Hola, Ana.\n'),
    (155, E'3 4\n0 0\n', E'14\n'),
    (217, E'1\n2\n0\n', E'IZQUIERDA\nDERECHA\n'),
    (595, E'3\n306\n116\n595\n', E'3\n1\n5\n');
INSERT INTO problem_source (problem_id, fingerprint, metadata)
    SELECT id, encode(sha256(convert_to(input || output, 'UTF8')), 'hex'), '{"fixture":true}'
    FROM examples;
INSERT INTO test_case (problem_id,origin,name,stdin,expected,source_version,validation)
    SELECT id,'PUBLIC','Muestra pública',input,output,fingerprint,'Ejemplo sintético de prueba'
    FROM examples JOIN problem_source ON problem_id=id;
UPDATE problem SET reviewed_source=fingerprint, checked_at=now()
    FROM problem_source WHERE problem.id=problem_id;
INSERT INTO study (problem_id,version,work,favorite,notes,review_at,private_statement)
    SELECT 217,gen_random_uuid(),'REVIEW',false,'',CURRENT_DATE,''
    WHERE current_database()='editor_switch';
COMMIT;
