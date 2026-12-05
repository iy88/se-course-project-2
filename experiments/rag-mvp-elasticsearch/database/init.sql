\pset pager off

SELECT pg_catalog.pg_advisory_lock(pg_catalog.hashtext('project2.rag-mvp.database-init')) AS init_lock \gset

-- CREATE DATABASE must run outside a transaction block.
SELECT 'CREATE DATABASE project2_rag_es'
WHERE NOT EXISTS (
    SELECT 1 FROM pg_catalog.pg_database WHERE datname = 'project2_rag_es'
)
\gexec

-- Reconnecting releases the maintenance database lock and keeps the same login.
\connect project2_rag_es
SELECT current_database() AS database;
