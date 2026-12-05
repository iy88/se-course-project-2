\pset pager off

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_catalog.pg_available_extensions WHERE name = 'vector'
    ) THEN
        RAISE EXCEPTION '当前 PostgreSQL 找不到 vector 扩展'
            USING HINT = '在本机 Homebrew PostgreSQL 环境中先运行 brew install pgvector。';
    END IF;

    -- Keep concurrent executions from both trying to create the database.
    PERFORM pg_catalog.pg_advisory_lock(pg_catalog.hashtext('project2.rag-mvp.database-init'));
END
$$;

-- CREATE DATABASE must run outside a transaction block.
SELECT 'CREATE DATABASE project2_rag_lucene'
WHERE NOT EXISTS (
    SELECT 1 FROM pg_catalog.pg_database WHERE datname = 'project2_rag_lucene'
)
\gexec

-- Reconnecting releases the maintenance database lock and keeps the same login.
\connect project2_rag_lucene

BEGIN;
SELECT pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext('project2.rag-mvp.database-init')) AS init_lock \gset
SET LOCAL search_path = pg_catalog, public;
CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;

SELECT current_database() AS database, extversion AS pgvector_version,
       '[1,2,3]'::vector <-> '[1,2,4]'::vector AS test_distance
FROM pg_catalog.pg_extension
WHERE extname = 'vector';
COMMIT;
