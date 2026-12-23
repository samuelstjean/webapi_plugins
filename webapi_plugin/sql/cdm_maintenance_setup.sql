-- WebAPI Data Access: database logins for maintenance jobs (Achilles, DQD, AresIndexer).
-- Run per CDM database, as a superuser (or the database owner), with psql. It
-- can be run again, e.g. to add another WebAPI account (webapi=) or a database:
--
--   psql -d synthea10 -v cdm=cdm -v vocab=vocab -v results=results \
--        -v webapi=webapi -f cdm_maintenance_setup.sql
--
--   cdm, vocab, results  the source's schemas (vocab may equal cdm)
--   webapi               the database account WebAPI uses for this source
\set ON_ERROR_STOP on
BEGIN;

-- 1. The group role, created once per server. It never logs in itself: the
--    logins WebAPI issues act as it.
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'cdm_maintenance') THEN
    CREATE ROLE cdm_maintenance NOLOGIN;
  END IF;
END
$$;

-- 2. Read the CDM and the vocabulary.
SELECT current_database() AS db \gset
GRANT CONNECT, TEMPORARY ON DATABASE :"db" TO cdm_maintenance;
GRANT USAGE ON SCHEMA :"cdm", :"vocab" TO cdm_maintenance;
GRANT SELECT ON ALL TABLES IN SCHEMA :"cdm", :"vocab" TO cdm_maintenance;

-- 3. Create its own tables in the results schema. Tables it creates belong to
--    it, so it can drop and recreate them; WebAPI's own tables there (cohorts,
--    ...) stay out of its reach.
GRANT USAGE, CREATE ON SCHEMA :"results" TO cdm_maintenance;

-- 5. WebAPI keeps reading Achilles' results (Atlas's data source reports),
--    including tables recreated by later runs.
GRANT USAGE ON SCHEMA :"results" TO :"webapi";
GRANT SELECT ON ALL TABLES IN SCHEMA :"results" TO :"webapi";
ALTER DEFAULT PRIVILEGES FOR ROLE cdm_maintenance IN SCHEMA :"results"
  GRANT SELECT ON TABLES TO :"webapi";

-- 6. WebAPI's account creates and drops the logins. It may add members to
--    cdm_maintenance, but does not get its rights (PostgreSQL 16 and later;
--    on 15 and earlier, use: GRANT cdm_maintenance TO <webapi> WITH ADMIN OPTION).
ALTER ROLE :"webapi" CREATEROLE;
GRANT cdm_maintenance TO :"webapi" WITH ADMIN OPTION, INHERIT FALSE, SET FALSE;

COMMIT;
