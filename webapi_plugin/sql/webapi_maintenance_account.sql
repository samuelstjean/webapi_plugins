-- WebAPI Data Access: the DB_MAINTENANCE permission, a role holding it, and the
-- passwordless service account for nightly Achilles / DQD runs.
-- Run once in WebAPI's own database (not the CDM database), as an account
-- that may write WebAPI's tables. Safe to run again: every step skips what
-- already exists.
--
--   psql -d <webapi database> -v schema=webapi -v source_key=SYNTHEA10 \
--        -v account=svc-achilles -f webapi_maintenance_account.sql
--
--   schema      WebAPI's schema (often "webapi" or "ohdsi")
--   source_key  the CDM source the account may get database logins for
--   account     the service account's login (lower case)
--
-- WebAPI caches permissions and never refreshes them after direct SQL:
-- restart WebAPI afterwards. Then mint the account's API key with run-as
-- (see the plugin README, "A service account for nightly runs").
\set ON_ERROR_STOP on
SET search_path TO :"schema";

-- Stop here if the source key is wrong (step 3 would silently do nothing)
SELECT count(*) = 1 AS source_found FROM source WHERE source_key = :'source_key' \gset
\if :source_found
\else
  \echo 'No source with key' :'source_key' 'in WebAPI: check it under Configuration > Data Sources.'
  DO $$ BEGIN RAISE EXCEPTION 'unknown source key: nothing was changed'; END $$;
\endif

BEGIN;

-- 1. The permission (a single segment: only itself and '*' imply it)
INSERT INTO sec_permission (id, value, description)
SELECT nextval('sec_permission_sequence'), 'DB_MAINTENANCE',
       'Short-lived database logins for Achilles / DQD through the WebAPI Data Access plugin'
WHERE NOT EXISTS (SELECT 1 FROM sec_permission WHERE value = 'DB_MAINTENANCE');

-- 2. A role holding only that permission
INSERT INTO sec_role (id, name, system_role)
SELECT nextval('sec_role_sequence'), 'db_maintenance', false
WHERE NOT EXISTS (SELECT 1 FROM sec_role WHERE name = 'db_maintenance' AND system_role = false);

INSERT INTO sec_role_permission (id, role_id, permission_id)
SELECT nextval('sec_role_permission_sequence'), r.id, p.id
FROM sec_role r, sec_permission p
WHERE r.name = 'db_maintenance' AND r.system_role = false AND p.value = 'DB_MAINTENANCE'
  AND NOT EXISTS (SELECT 1 FROM sec_role_permission x WHERE x.role_id = r.id AND x.permission_id = p.id);

-- 3. READ access for that role on the source
INSERT INTO sec_source (role_id, source_id, access_type)
SELECT r.id, s.source_id, 'READ'
FROM sec_role r, source s
WHERE r.name = 'db_maintenance' AND r.system_role = false AND s.source_key = :'source_key'
  AND NOT EXISTS (SELECT 1 FROM sec_source x
                  WHERE x.role_id = r.id AND x.source_id = s.source_id AND x.access_type = 'READ');

-- 4. The service account. sec_user has no password column (passwords live in
--    the login providers), so this account cannot log in anywhere.
INSERT INTO sec_user (id, login, name, origin)
SELECT nextval('sec_user_sequence'), lower(:'account'), 'Achilles / DQD nightly run', 'SYSTEM'
WHERE NOT EXISTS (SELECT 1 FROM sec_user WHERE login = lower(:'account'));

-- 5. ... in that role, and in no other
INSERT INTO sec_user_role (id, user_id, role_id, origin)
SELECT nextval('sec_user_role_sequence'), u.id, r.id, 'SYSTEM'
FROM sec_user u, sec_role r
WHERE u.login = lower(:'account') AND r.name = 'db_maintenance' AND r.system_role = false
  AND NOT EXISTS (SELECT 1 FROM sec_user_role x WHERE x.user_id = u.id AND x.role_id = r.id);

-- Check: one row per step, and the source found
SELECT u.login, r.name AS role, p.value AS permission, s.source_key, ss.access_type
FROM sec_user u
JOIN sec_user_role ur ON ur.user_id = u.id
JOIN sec_role r ON r.id = ur.role_id
LEFT JOIN sec_role_permission rp ON rp.role_id = r.id
LEFT JOIN sec_permission p ON p.id = rp.permission_id
LEFT JOIN sec_source ss ON ss.role_id = r.id
LEFT JOIN source s ON s.source_id = ss.source_id
WHERE u.login = lower(:'account');

COMMIT;
