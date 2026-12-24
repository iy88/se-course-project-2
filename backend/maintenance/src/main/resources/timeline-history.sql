-- Run as the cluster administrator in the target database after V12, in one transaction.
CREATE OR REPLACE FUNCTION project2_maintenance.timeline_history() RETURNS text
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog
AS $$ SELECT pg_read_file('pg_wal/' ||
    left(pg_walfile_name(pg_current_wal_flush_lsn()), 8) || '.history') $$;
REVOKE ALL ON FUNCTION project2_maintenance.timeline_history() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION project2_maintenance.timeline_history() TO pg_database_owner;
