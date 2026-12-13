-- Solo para la base desechable del banco de integración.
BEGIN;
CREATE TEMP TABLE chronology_cases (scenario text, base integer, provisional boolean) ON COMMIT DROP;
INSERT INTO chronology_cases VALUES
    ('anterior', 990000, false), ('posterior', 990010, false),
    ('empate', 990020, false), ('solapado', 990030, false),
    ('múltiples', 990040, false), ('caducado', 990050, false),
    ('provisional', 990060, true), ('infraestructura', 990070, false),
    ('permutado', 990080, false), ('un solo reto', 990090, false),
    ('práctica caducada', 990100, false), ('otro reto', 990110, false);

INSERT INTO problem(id, title, pedagogy, reviewed_source)
SELECT base+slot, 'Reto sintético R-503',
       jsonb_build_object('id',base+slot,'level',1,'concepts',jsonb_build_array('R503: ' || scenario)),
       CASE WHEN provisional AND slot=2 THEN repeat('b',64) ELSE repeat('a',64) END
FROM chronology_cases CROSS JOIN generate_series(1,2) AS slot;

INSERT INTO problem_source(problem_id, fingerprint, metadata)
SELECT base+slot, repeat('a',64), '{}' FROM chronology_cases CROSS JOIN generate_series(1,2) AS slot;
INSERT INTO test_case(problem_id, origin, name, stdin, expected, source_version, validation)
SELECT base+slot, 'PUBLIC', 'Muestra sintética', '', 'salida', repeat('a',64), 'Referencia sintética'
FROM chronology_cases CROSS JOIN generate_series(1,2) AS slot;

WITH schedule(scenario, slot, kind, day, minute, outcome) AS (VALUES
    ('anterior',           1, 'repaso',   10,  0, 'MATCH'),
    ('posterior',          1, 'repaso',    3,  0, 'MATCH'),
    ('empate',             1, 'repaso',    5,  3, 'MATCH'),
    ('solapado',           1, 'repaso',    5,  1, 'MATCH'),
    ('múltiples',          1, 'repaso',   10,  0, 'MATCH'),
    ('múltiples',          1, 'repaso',    3,  0, 'MATCH'),
    ('múltiples',          1, 'repaso',    2,  0, 'MATCH'),
    ('múltiples',          1, 'práctica',  1,  0, 'MATCH'),
    ('caducado',           1, 'repaso',   61,  0, 'MATCH'),
    ('provisional',        2, 'repaso',    3,  0, 'MATCH'),
    ('infraestructura',   1, 'repaso',    3,  0, 'SERVICE_ERROR'),
    ('permutado',          1, 'repaso',    3,  0, 'MATCH'),
    ('un solo reto',       1, 'práctica',  4,  0, 'MATCH'),
    ('práctica caducada',  1, 'repaso',    3,  0, 'MATCH'),
    ('otro reto',          1, 'repaso',    6,  0, 'MATCH')
    UNION ALL
    SELECT scenario, 1, 'práctica',
           CASE WHEN scenario='práctica caducada' THEN 61 ELSE 5 END, 0, 'MATCH' FROM chronology_cases
    UNION ALL
    SELECT scenario, 2, 'práctica', CASE WHEN scenario='otro reto' THEN 7 ELSE 4 END, 0, 'MATCH'
    FROM chronology_cases WHERE scenario<>'un solo reto'
), fixture AS MATERIALIZED (
    SELECT gen_random_uuid() AS revision_id, gen_random_uuid() AS execution_id,
           base+slot AS problem_id, scenario, kind='repaso' AS review, outcome,
           now()-make_interval(days=>day)+make_interval(mins=>minute) AS started_at
    FROM schedule JOIN chronology_cases USING (scenario)
), revisions AS (
    INSERT INTO revision(id,problem_id,code,name,kind,language,created_at)
    SELECT revision_id,problem_id,revision_id::text,'Sintética','RUN','JAVA',started_at FROM fixture
), executions AS (
    INSERT INTO execution(id,problem_id,revision_id,source_version,request_hash,state,comparator,created_at,finished_at)
    SELECT execution_id,problem_id,revision_id,repeat('a',64),'fixture',
           CASE WHEN outcome='SERVICE_ERROR' THEN 'FAILED' ELSE 'DONE' END,
           'lf-exacto-v1',started_at,started_at+interval '2 minutes'
    FROM fixture
), cases AS (
    INSERT INTO execution_case(problem_id,execution_id,test_id,position,result)
    SELECT f.problem_id,f.execution_id,t.id,0,jsonb_build_object('outcome',f.outcome)
    FROM fixture f JOIN test_case t USING (problem_id)
)
INSERT INTO practice_session(problem_id,revision_id,goal,minutes,review,reflection,autonomous,started_at,finished_at)
SELECT problem_id,revision_id,'',25,review,'Reflexión sintética de más de veinticinco caracteres',true,
       started_at,started_at+interval '3 minutes'
FROM fixture ORDER BY scenario, CASE WHEN scenario='permutado' THEN -1 ELSE 1 END * extract(epoch FROM started_at);
COMMIT;
