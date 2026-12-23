# WebAPI Data Access plugin

Gives row-level OMOP CDM data to WebAPI users who hold the `DATA_ACCESS`
permission, so they can pull a cohort's raw data into Python (or HADES / R)
without direct database credentials.

- **The plugin** (`src/`): a Spring Boot auto-configuration that adds REST
  endpoints under `/data-access` to a running WebAPI 3.x. WebAPI's own code
  is not modified. It sends data in Apache Arrow (fast) or JSON.
- **A guard on WebAPI's own patient-level pages**: patient profiles and cohort
  samples in Atlas also require `DATA_ACCESS` (see
  [Individual patients in Atlas](#individual-patients-in-atlas)).
- **The Python client** (`webapi_data_access.py`): fetches the data in
  parallel into pandas DataFrames, or to Parquet files on disk for data
  larger than memory. Python 3.12+; needs `requests`, `pandas` and `pyarrow`
  (`tqdm` for progress bars, if installed).

PostgreSQL CDM sources only.

## Build

Requires a JDK 21 or later (the jar targets Java 21). Maven need not be
installed: from this folder, use the Maven wrapper in the folder above (a copy
of WebAPI's), which downloads the Maven version WebAPI pins on first use:

```sh
../mvnw -B package
```

This runs the Java tests, then produces `target/data-access-plugin-1.0.0.jar`
(about 2.5 MB). The Spring dependencies are `provided` (WebAPI supplies them
at runtime), and WebAPI's own classes are reached by reflection, so the
plugin compiles without WebAPI on the classpath.

Apache Arrow, which WebAPI does not ship, is bundled into the jar. Its helper
libraries flatbuffers and commons-codec are renamed into
`org.ohdsi.webapi.dataaccess.shaded` so they cannot clash with WebAPI's;
Arrow's uses of Jackson and SLF4J go to WebAPI's own copies. Ignore the
`original-data-access-plugin-1.0.0.jar` Maven also leaves in `target/`: it
lacks Arrow.

When you upgrade WebAPI, keep `spring-boot.version` in `pom.xml` equal to
WebAPI's `spring.boot.version` (and `spring.version` to the Spring Framework
version it uses). To upgrade Arrow, change `arrow.version` and
run the tests: they exercise every column type through Arrow.

## Install

The jar only needs to be on WebAPI's classpath; Spring Boot finds it through
`META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
Any of these works:

- **Executable WebAPI jar** (WebAPI is packaged with the `ZIP` layout, so it
  honours `loader.path`): copy the plugin jar to a folder and start WebAPI
  with `-Dloader.path=/opt/webapi/plugins` (or the `LOADER_PATH` environment
  variable).
- **WAR deployment**: copy the jar into `WEB-INF/lib`.
- **Your own WebAPI build**: add the plugin as a dependency.

### Make WebAPI refuse to start without the plugin

Without the jar, WebAPI starts normally and the endpoints this plugin protects
are open again. Set this environment variable for WebAPI, in the same place as
its database settings:

```
SPRING_MAIN_SOURCES=org.ohdsi.webapi.dataaccess.RequiredAtStartup
```

Spring Boot then loads that class, which is in the plugin's jar, at every
start. If the jar is missing or `loader.path` points to the wrong folder,
WebAPI stops within seconds. The console only says `Application run failed`;
the reason is in `logs/webapi-full.log`:
`Invalid source 'org.ohdsi.webapi.dataaccess.RequiredAtStartup'`.

The setting must stay in WebAPI's configuration to protect anything: a server
set up without it starts without the plugin as before.

### JVM option for Arrow

Add this option to the command that starts WebAPI's JVM (next to the
`--add-opens` options WebAPI already needs):

```
--add-opens=java.base/java.nio=ALL-UNNAMED
```

For example `java --add-opens=java.base/java.nio=ALL-UNNAMED ... -jar WebAPI.jar`,
or in `JAVA_OPTS` / `JDK_JAVA_OPTIONS`, or `CATALINA_OPTS` for Tomcat.

Why: Arrow keeps its data outside the Java heap and reads a private field of
`java.nio.Buffer` to hand it to the network; since Java 17, Java blocks that
unless this option opens the package. It grants nothing else. A future Arrow
release (an `arrow-memory-ffm` module, Java 22+) is expected to remove the
need for it.

**If the option is missing, nothing breaks:** at startup the plugin checks
that Arrow works, and if not it logs

```
WebAPI Data Access: Arrow transfer disabled, answering in JSON only. Start WebAPI with the JVM option --add-opens=java.base/java.nio=ALL-UNNAMED to enable it ...
```

and answers every request in JSON, which is slower for large downloads but
gives the same data. With the option, it logs
`WebAPI Data Access: Arrow transfer enabled.`

On Java 24 and later, the JVM also prints a one-time warning that
`sun.misc.Unsafe` methods "will be removed in a future release", naming
Arrow's `MemoryUtil`. It is harmless for now; the same future Arrow release
addresses it.

### Check

After a restart, `GET /WebAPI/data-access/sources` should answer 403 for a
user without `DATA_ACCESS` (instead of 404), and the WebAPI log should show
one of the two Arrow lines above.

## Individual patients in Atlas

WebAPI itself shows individual patients to anyone who can read a source. With
this plugin installed, that also takes the `DATA_ACCESS` permission, in Atlas
and through the API alike (`PatientDataGuard`):

| In Atlas | WebAPI endpoints |
|---|---|
| Profiles page | `/{sourceKey}/person/{personId}` |
| Samples of a cohort | everything under `/cohortsample` |

Anyone else gets a 403 that says so, in French or English: the language chosen
in Atlas (its `User-Language` header), else the client's `Accept-Language`,
else English. The texts are in `src/main/resources/messages/`. Atlas shows
them after its own "HTTP 403:".

WebAPI's own checks still apply: `DATA_ACCESS` alone opens no source or
cohort. Administrators (`*`) pass. Aggregate reports are not affected, and may
still show small counts.

- **There is no setting to turn this off.** Without the plugin's jar, these
  endpoints are open again: have WebAPI
  [refuse to start without it](#make-webapi-refuse-to-start-without-the-plugin),
  and repeat the check below after each deployment.
- **WebAPI refuses to start** if an upgrade moved or renamed these endpoints
  ("cannot protect individual patient data" in the log), rather than run
  without the protection. Update the guard for that version.
- The optional GIS module (`atlasgis.enabled`) is not covered: check what it
  shows before enabling it.

**Check after a deployment**, with the API key of an ordinary user who can read
the source `CDM`. This must print 403, not 200 or 500:

```sh
curl -s -o /dev/null -w '%{http_code}\n' -H "X-API-KEY: $KEY" $WEBAPI/CDM/person/1
```

## Custom SQL analyses are disabled

The plugin refuses custom SQL feature analyses to **everyone, administrators
and `DATA_ACCESS` holders included** (`CustomSqlGuard`). There is no setting to
allow them.

**What they are for.** Atlas lets users write their own feature analysis in SQL
(type `CUSTOM_FE`) when the built-in and criteria analyses do not cover what
they want to count. It is saved, added to a characterization, and runs with it
on a source.

**What they could do.** WebAPI pastes the SQL into a larger query and runs it with the
source's own database account, `webapi_sa` in our setup, whoever the user is:

| Risk | Status |
|---|---|
| List patients one by one instead of counting them: the results show whatever text the SQL selects | seen in a test: "patient 12 born 1950" |
| Show patient data in the error message of a failed run | seen in a test |
| Change someone else's SQL through a characterization's parameters, which are pasted into it as they are | read in WebAPI's code |
| Read other sources: all share `webapi_sa`, and WebAPI only checks access to the source the analysis runs on | follows from the database grants, not tested |
| Change or delete what `webapi_sa` can write, such as WebAPI's results tables | same |
| Use `webapi_sa`'s right to create database logins to gain more access | same |

**Why disabled rather than restricted.** Requiring `DATA_ACCESS` would settle
who sees patients, but not the last three risks. Searching the SQL for forbidden
schema names is not safe, since SQL can build a name from pieces. Nobody needs
the feature for now.

| Refused, with a 403 | WebAPI endpoints |
|---|---|
| Create, edit or copy a custom SQL analysis | `POST /feature-analysis`, `PUT /feature-analysis/{id}`, `GET /feature-analysis/{id}/copy` |
| Create, import, change or run a characterization that contains one | `/cohort-characterization`, `/cohort-characterization/import`, `/cohort-characterization/{id}`, `/cohort-characterization/{id}/generation/{sourceKey}` |
| See the results of an earlier run that contained one | under `/cohort-characterization/generation/{id}`, and the demographics report under `/cohortdefinition` |

The error message of such a run is replaced by an explanation. Built-in and
criteria analyses work as before; these endpoints refuse only custom SQL. Atlas
still shows its custom SQL editor: saving is what fails. Existing custom
analyses can be read and deleted. A characterization that contains one can no
longer be changed: make a new one without it.

**Not covered:** Trex (`/trexsql/*`) has its own endpoints for SQL, which this
plugin does not check. Keep it disabled.

As for patient data above, WebAPI refuses to start if an upgrade changed these
endpoints, and without the plugin's jar custom SQL is open again, unless WebAPI
[refuses to start without it](#make-webapi-refuse-to-start-without-the-plugin).

**To allow them again**, first settle access across sources, in one of two ways:
- one database account **and** one maintenance group per source, so PostgreSQL
  itself refuses the other sources; or
- in the plugin, require `DATA_ACCESS` plus read access to every source that
  shares the same database and account. Simpler, but it does not limit what the
  SQL can change.

## New endpoints: a warning to check them

The two protections above only cover the endpoints they know. A WebAPI upgrade,
another plugin or a changed setting can add new ones, so at each start the
plugin compares WebAPI's endpoints with `src/main/resources/known-endpoints.txt`
and logs those that are not in it (`NewEndpointWarning`):

```
WebAPI Data Access: 1 endpoint(s) not reviewed yet. They are NOT blocked. Check that they do not show individual patients or run users' SQL, then add these lines to the plugin's known-endpoints.txt:
GET /{}/patients/{}  # PatientController.list
```

It only warns: the endpoints work, and WebAPI starts. When it appears, usually
after an upgrade:

1. Look at what each endpoint returns. The class and method are after the `#`.
2. If one shows individual patients or runs users' SQL, protect it in
   `PatientDataGuard` or `CustomSqlGuard`, or do not deploy that version yet.
3. Add the lines to `known-endpoints.txt`, then rebuild and redeploy the jar.
   The warning comes back at each start until then.

With nothing new, the log says `WebAPI Data Access: no new WebAPI endpoints.`

What it does not see: a listed endpoint that starts returning more than before,
and unusual ways of answering requests, such as servlet filters. The first list
is what WebAPI 3.0.2-SNAPSHOT offered on 2026-12-23, not an endpoint by
endpoint review.

## Grant access

A user needs **both**:

1. the `DATA_ACCESS` permission, through one of their roles, and
2. READ access to each source they will read from.

Users with the global `*` permission (admins) also pass check 1, but still
need check 2: source access is granted explicitly per source.

### 1. Create the permission (once)

WebAPI has no API to create permissions, so insert it in the WebAPI database
(replace `webapi` with your WebAPI schema):

```sql
insert into webapi.sec_permission (id, value, description)
values (nextval('webapi.sec_permission_sequence'), 'DATA_ACCESS',
        'Read row-level CDM data through the WebAPI Data Access plugin');
```

The name is a single segment on purpose. Permissions match as
colon-separated wildcards, so a name such as `read:rawdata` would be implied
by the broad `read` permission that ordinary users have. `DATA_ACCESS` is
implied only by itself and `*`.

### 2. Give it to a role

Use Atlas or the API, not SQL: both clear WebAPI's permission cache
immediately. That cache never expires on its own, so a grant made in SQL
only takes effect after WebAPI restarts.

**In Atlas** (as an administrator):

1. Open **Configuration** (the gear icon in the top bar), then the
   **Permissions** tab.
2. Click **New Role** and create a dedicated role, for example `data_access`.
3. Select the role. In its **Permissions** tab, select `DATA_ACCESS` and click
   **Save Changes**.
4. In its **Users** tab, select the users to grant and click **Save Changes**.

**Through the API:**

```sh
# $TOKEN is an admin's login token. An admin API key works too:
# use -H "X-API-KEY: $KEY" instead of the Authorization header.

# Find the ids
curl -H "Authorization: Bearer $TOKEN" $WEBAPI/permission   # id of DATA_ACCESS
curl -H "Authorization: Bearer $TOKEN" $WEBAPI/role         # id of the role

curl -X PUT -H "Authorization: Bearer $TOKEN" \
     "$WEBAPI/role/$ROLE_ID/permissions?permissionIds=$PERMISSION_ID"
```

This needs the `admin:security` permission. Then add the users to the role
(in Atlas, or with `PUT /role/{roleId}/users/{userIds}`, ids joined with `+`).

### 3. Give the role READ access to sources

Once per source.

**In Atlas:** open **Configuration**, then the **Data Sources** tab. On the
source's row, click the lock icon (**Configure access**), choose the role
under **Add READ access to role**, and click **Add**.

**Through the API:**

```sh
curl -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
     -d '{"accessType": "READ"}' \
     "$WEBAPI/access/SOURCE/$SOURCE_ID/role/$ROLE_ID"
```

## Configuration

Optional properties, set in WebAPI's configuration like any Spring property:

| Property | Default | Meaning |
|---|---|---|
| `data-access.max-concurrent-requests-per-user` | `4` | Data requests one user may run at once. More get `429 Too Many Requests` (the Python client retries them). |
| `data-access.max-concurrent-requests` | `32` | Data requests running at once across all users. More get `429` and are retried, so extra users share the slots rather than being refused. At the default per-user limit, 32 lets 8 users download at full speed at once. |
| `data-access.arrow-enabled` | `true` | Answer in Arrow to clients that ask for it. Set to `false` to always answer JSON (no startup warning then). |
| `data-access.db-credentials.enabled` | `true` | Issue short-lived database logins to `DB_MAINTENANCE` holders, for Achilles / DQD (see [Database logins for R / HADES](#database-logins-for-r--hades)). Nobody gets one until an administrator grants `DB_MAINTENANCE`. Set to `false` to stop issuing logins at once (the endpoint then answers 404). |
| `data-access.db-credentials.ttl-minutes` | `60` | How long a login can open **new** connections. Running sessions are never cut, and DatabaseConnector fetches a new login when needed, so a short value suits long Achilles runs too. |
| `data-access.db-credentials.group-role` | `cdm_maintenance` | The NOLOGIN role the logins join, which holds the grants. |
| `data-access.db-credentials.connection-limit` | `16` | Connections one login may hold at once (DQD opens one per thread). |
| `data-access.db-credentials.public-host`, `.public-port` | WebAPI's own | Where R reaches the database, when that differs from the host and port in WebAPI's JDBC URL. |
| `data-access.db-credentials.sslmode` | `verify-full` | The PostgreSQL `sslmode` clients must use. |

Each running request holds one connection to the CDM database, so the
source's connection pool needs room for `max-concurrent-requests` on top of
WebAPI's normal use.

Fixed limits: up to 5,000 persons per `person-data` request, 250,000 rows per
table page (100,000 by default), 10,000 concept ids per `concepts` request.
Queries time out after 60 seconds (`person-data`: 300 seconds). All queries
run in a read-only transaction and are read 10,000 rows at a time. Arrow
responses together use at most 1 GiB of memory outside the Java heap.

### Audit log

Each table, person-id and person-data request writes one line, whether it
succeeds, fails or is refused, to the logger
`org.ohdsi.webapi.dataaccess.audit` at INFO level:

```
user=jdoe action=person-data source=CDM persons=500 tables=all format=arrow rows=81234 ms=5321 outcome=ok
user=jdoe action=person-ids source=CDM cohort=42 format=json rows=1830 ms=210 outcome=ok
user=jdoe action=person-data source=CDM persons=500 tables=all format=arrow rows=0 ms=0 outcome=429
user=mroe action=person-data source=CDM outcome=403
user=jdoe action=db-credentials source=CDM role=wda_jdoe_k3x9q2ab expiresAt=2026-12-17T22:00:00Z
user=jdoe action=db-credentials source=CDM ttl=60m rows=1 ms=41 outcome=ok
user=system action=db-credentials-drop server=db.example.org:5432 role=wda_jdoe_k3x9q2ab
user=mroe action=atlas-person source=CDM method=GET outcome=403
user=jdoe action=atlas-cohortsample source=CDM method=GET outcome=ok
user=mroe action=atlas-custom-sql source=- method=POST outcome=403
```

The two `atlas-` actions are patient profiles and cohort samples opened in
Atlas or through WebAPI's API (see [Individual patients in Atlas](#individual-patients-in-atlas)).
They do not say which patient.

Requests WebAPI refuses for lack of permission (`outcome=403`) are logged too,
for every endpoint. A database login is logged with its role name and expiry,
never its password, and again when the cleanup drops it. The cleanup names
the PostgreSQL server, not a source: logins belong to the server, and one
pass there drops the expired logins issued for all of its sources.

`format` is how the data was sent. `person-ids` is always JSON. For table
data, `format=json` from the Python client (which asks for Arrow by default)
means Arrow is off on the server: check the startup log line under Install.

Make sure INFO is enabled for it (`logging.level.org.ohdsi.webapi.dataaccess.audit=INFO`).
To keep it in its own file, add a dedicated appender for that logger in your
Logback configuration.

## HTTP API

All endpoints live under `/WebAPI/data-access` and use WebAPI's normal
authentication. Every endpoint requires `DATA_ACCESS`, except `/sources`
(`DATA_ACCESS` or `DB_MAINTENANCE`) and `db-credentials` (`DB_MAINTENANCE`);
all but `/sources` also require READ access to `{sourceKey}`.

| Method and path | Returns |
|---|---|
| `GET /sources` | The sources the caller can read, with their `cdmSchema`, `vocabSchema` (the CDM one if unset) and `resultsSchema`. Lists no data. |
| `GET /{sourceKey}/tables` | The allowlisted tables present, grouped as `cdm`, `vocabulary`, `results`. |
| `GET /{sourceKey}/tables/{table}?limit=&offset=` | One page of any allowlisted table, in a stable order. |
| `GET /{sourceKey}/person-ids[?cohortId=]` | Every person id, or the members of a generated cohort. |
| `GET /{sourceKey}/cohort-counts` | How many persons the source holds, and how many each cohort generated on it holds: `{"persons": N, "cohorts": [{"id": 42, "persons": 1284}]}`. Counts only. |
| `POST /{sourceKey}/person-data` | Every person-level table for up to 5,000 persons. Body: `{"personIds": [...], "tables": [...] (optional), "conceptNames": true (optional)}`. |
| `POST /{sourceKey}/concepts` | Names of up to 10,000 concept ids. |
| `POST /{sourceKey}/db-credentials` | Needs `DB_MAINTENANCE`, not `DATA_ACCESS`. A short-lived database login for Achilles / DQD: `{"host", "port", "database", "user", "password", "expiresAt", "cdmSchema", "vocabSchema", "resultsSchema", "sslmode"}`, sent with `Cache-Control: no-store`. 404 when `data-access.db-credentials.enabled=false`. See [Database logins for R / HADES](#database-logins-for-r--hades). |

### Response formats

Table data (`tables/{table}` and `person-data`) comes in one of two formats.
The **client chooses** with the HTTP `Accept` header; the server answers in
Arrow only if Arrow is enabled and working (see Install), and says which
format it used in `Content-Type`:

| Format | Asked with | Layout |
|---|---|---|
| Arrow | `Accept: application/vnd.apache.arrow.stream` | Arrow IPC streams one after the other, one per table; each stream's schema metadata names its table under `data_access.table`. `person-data` ends with a stream named `concepts` (concept_id, concept_name). |
| JSON | anything else | A table is `{"columns": [...], "rows": [[...], ...]}`, dates as ISO-8601 strings. `person-data` is `{"tables": {name: table}, "concepts": {"id": "name"}}`. |

Arrow column types: integers stay int32/int64, NUMERIC and floating point
become float64 (NaN and infinity become null, as in JSON), DATE becomes
date32, TIMESTAMP timestamp[us], TIMESTAMPTZ timestamp[us, UTC], booleans
stay booleans, everything else is text.

The other endpoints always answer JSON. Responses are gzip-compressed when
the client accepts it, and `person-data` is sent table by table as it is read.

Person-level tables: `person`, `observation_period`, `visit_occurrence`,
`visit_detail`, `condition_occurrence`, `drug_exposure`,
`procedure_occurrence`, `device_exposure`, `measurement`, `observation`,
`death`, `note`, `note_nlp`, `specimen`, `payer_plan_period`, `drug_era`,
`dose_era`, `condition_era`, `episode`. Tables missing from a CDM (for
example `episode` in CDM 5.3) are skipped.

Only allowlisted tables can be read: the CDM, vocabulary, and the `cohort` and
`cohort_definition` results tables. Table names are never taken from the
request into SQL unchecked.

## Database logins for R / HADES

Achilles, DataQualityDashboard and the other HADES packages run SQL through
DatabaseConnector, which normally needs a database user and password. With
this feature, users connect with their **WebAPI API key** instead: the
patched DatabaseConnector exchanges it at `POST /{sourceKey}/db-credentials`
for a short-lived PostgreSQL login made for them, then connects as usual.

It is a drop-in replacement. The HADES packages and existing scripts are
unchanged: a `user` and `password` they pass are discarded unread, and
PostgreSQL connections never fall back to a password.

**Who gets a login:** maintenance jobs, not analysts. It needs the
`DB_MAINTENANCE` permission and READ access to the source. That permission
is separate from `DATA_ACCESS`, and neither implies the other:
- a `DATA_ACCESS` user (an analyst using the downloads) gets 403 here and
  never runs SQL against the database;
- a maintenance account with only `DB_MAINTENANCE` cannot use the download
  endpoints.

Anyone else gets 403, and no login is created. Usually the only holder is a
service account (see [A service account for nightly runs](#a-service-account-for-nightly-runs)).

**What a login is:** a role `wda_<user>_<random>` that is a member of
`cdm_maintenance` (the group role) and does everything as that role. It can open
new connections for `ttl-minutes`, at most `connection-limit` at once.
Sessions already open go on after that, so a long Achilles run is not cut.
Tables it creates belong to `cdm_maintenance`, so they outlive the login. Every
15 minutes the plugin drops expired logins that have no session left.

**The password:**
- It is 32 random bytes, sent once in the HTTPS response, and not kept
  anywhere by the plugin.
- The role is created with a SCRAM-SHA-256 verifier computed in the plugin,
  so the clear password never reaches PostgreSQL, even with statement logging
  on.
- WebAPI's own database account never leaves the server.

### Prepare the database (per CDM database, as an administrator)

Run [`sql/cdm_maintenance_setup.sql`](sql/cdm_maintenance_setup.sql) as a
superuser, with the source's schemas and accounts. It can be run again: for
each CDM database, and for each database user WebAPI's sources connect with
(`webapi=`). That user is the one in each source's connection in WebAPI
(`SELECT source_key, username FROM webapi.source`), not necessarily WebAPI's
own; without these rights it gets "permission denied to create role".

```sh
psql -d synthea10 -v cdm=cdm -v vocab=vocab -v results=results \
     -v webapi=webapi -f sql/cdm_maintenance_setup.sql
```

In one transaction, it:
1. **Creates `cdm_maintenance`**, the group role the logins act as, which never logs in itself.
2. **Lets it read the CDM and vocabulary**, and create temporary tables.
3. **Lets it create its own tables in `results`.** It owns them, so Achilles can drop and recreate them. WebAPI's own tables there (cohorts, ...) stay out of its reach.
4. **Keeps WebAPI reading Achilles' results**, for Atlas's data source reports, including tables recreated by later runs (`ALTER DEFAULT PRIVILEGES`).
5. **Lets WebAPI's account create and drop the logins** (`CREATEROLE`, and `ADMIN` on `cdm_maintenance` without its rights), so it needs no superuser. On PostgreSQL 15 and earlier, edit the `GRANT` line as its comment says.

The script was tested on PostgreSQL 17. On a copy of a typical layout, the
issued login could:
- read the CDM, and drop and recreate the old Achilles tables;
- **not** write the CDM, touch WebAPI's tables or create roles.

WebAPI's account still read the recreated tables, and dropped the login during
cleanup, but could not act as `cdm_maintenance`. While the login is being
created, PostgreSQL prints a harmless `NOTICE: permission will be denied to
set role "cdm_maintenance"`. It refers to WebAPI's account, not the login.

In `pg_hba.conf`, accept these logins only over SSL with SCRAM, and only from
the machines that run R (for example the JupyterHub server):

```
hostssl  synthea10  +cdm_maintenance  10.0.0.0/24  scram-sha-256
```

The server needs a certificate the clients trust, for the default
`sslmode=verify-full`. Then restart WebAPI with the new jar; the log shows
`WebAPI Data Access: database logins enabled (...)`.

### Create the DB_MAINTENANCE permission (once)

As for `DATA_ACCESS` (see Grant access), in the WebAPI database:

```sql
insert into webapi.sec_permission (id, value, description)
values (nextval('webapi.sec_permission_sequence'), 'DB_MAINTENANCE',
        'Short-lived database logins for Achilles / DQD through the WebAPI Data Access plugin');
```

Then give it to a dedicated role (e.g. `db_maintenance`), and give that role
READ access to the sources, in Atlas or through the API, as described under
Grant access.

### A service account for nightly runs

Achilles and DQD are not people: give a scheduled job its own WebAPI account,
with no password anywhere.

[`sql/webapi_maintenance_account.sql`](sql/webapi_maintenance_account.sql)
does steps 1 and 2 in one go, in WebAPI's database. It also creates the
`DB_MAINTENANCE` permission and the `db_maintenance` role, and gives that role
READ on the source. It can be run again safely, and stops without changing
anything if the source key is wrong. Restart WebAPI afterwards: grants made in
SQL only take effect then.

```sh
psql -d <webapi database> -v schema=webapi -v source_key=SYNTHEA10 \
     -v account=svc-achilles -f sql/webapi_maintenance_account.sql
```

Or step by step:

1. **Create the account** in WebAPI's user table only. It has no password
   there (passwords live in the login providers), so it cannot log in:

   ```sql
   insert into webapi.sec_user (id, login, name, origin)
   values (nextval('webapi.sec_user_sequence'), 'svc-achilles', 'Achilles / DQD nightly run', 'SYSTEM');
   ```

2. **Add it to the `db_maintenance` role**, and to nothing else.
3. **Mint its API key as an administrator**, through run-as (needs `admin:run-as`):

   ```sh
   JWT=$(curl -s -X POST "$WEBAPI/user/runas?login=svc-achilles" -H "Authorization: Bearer $ADMIN_JWT" | jq -r .jwt)
   curl -s -X POST "$WEBAPI/user/apikeys" -H "Authorization: Bearer $JWT" \
        -H "Content-Type: application/json" -d '{"name": "nightly", "expiresInDays": 365}'
   ```

   The answer's `rawKey` is shown only this once.
4. **Store the key** in `~/.config/webapi_data_access.toml` (chmod 600) of
   the Unix user the cron job runs as, with `source_key` set.
5. **Revoke or rotate it** with `DELETE /user/apikeys/{id}`, as that account.
   Every login it obtains is audited as `user=svc-achilles`.

**Every source, every night:** give the account READ on each source (run
`webapi_maintenance_account.sql` once per source key; it only adds what is
missing), then loop in R. A source granted later joins the run with no script
change:

```r
sources <- DatabaseConnector::listWebApiSources()
for (i in seq_len(nrow(sources))) {
  s <- sources[i, ]
  Sys.setenv(WEBAPI_SOURCE_KEY = s$sourceKey)
  cd <- DatabaseConnector::createConnectionDetails(dbms = "postgresql")  # host and database from WebAPI
  tryCatch(
    Achilles::achilles(cd, cdmDatabaseSchema = s$cdmSchema, resultsDatabaseSchema = s$resultsSchema,
                       vocabDatabaseSchema = s$vocabSchema, sourceName = s$sourceName, cdmVersion = "5.4"),
    error = function(e) message(s$sourceKey, " failed: ", conditionMessage(e))
  )
}
```

Each source's CDM database needs `cdm_maintenance_setup.sql` too.

**Tables from an earlier setup:** Achilles drops and recreates its tables,
which only their owner may do. If an older Achilles/DQD account made them,
hand them over once, as a superuser in that database:
`REASSIGN OWNED BY <old account> TO cdm_maintenance;` then
`ALTER ROLE <old account> NOLOGIN;` so its password stops working.
For a new installation, `~/projets/sql_setup` sets up everything this
section describes.

### Use it from R

1. **Install** the patched DatabaseConnector.
2. **Set the API key** the way the Python client reads it: `WEBAPI_API_KEY`, or `api_key` in `~/.config/webapi_data_access.toml`.
3. **Set the source** with `WEBAPI_SOURCE_KEY` (or `source_key`) when the key can read more than one source. `listWebApiSources()` lists them with their schemas, so a nightly job can run on each one (see below).

Existing scripts then run as they are. A user and password in the script are ignored, and the connection message names the WebAPI login used:

```
Ignoring the user and password in the connection details: PostgreSQL connections use a WebAPI database login.
Connecting using PostgreSQL driver with a WebAPI database login (wda_jdoe_k3x9q2ab, source CDM, valid for new connections until ...)
```

## Python client

Install it with pip, from the folder above `webapi_plugin/`:

```sh
pip install ./webapi_plugin              # requests, pandas and pyarrow come with it
pip install "./webapi_plugin[progress]"  # also tqdm, for progress bars
```

or straight from your git server, without cloning:
`pip install "git+https://your-git-server/your-repo.git#subdirectory=webapi_plugin"`.
This installs only the client (`webapi_data_access`), with Python 3.12 or
later and at least requests 2.32.3, pandas 2.3.3 and pyarrow 22, the oldest
versions the tests were run with; pip upgrades older ones. Copying
`webapi_data_access.py` next to a notebook also works, if those packages are
installed.

### Set up your API key (once)

The key is never written in a notebook or script, where it could be shared or
published by mistake. Put it in a personal config file,
`~/.config/webapi_data_access.toml`:

```toml
api_key = "your key"
base_url = "https://your-server/WebAPI"     # optional
data_dir = "/path/with/space"               # optional: where downloads go, see below
```

and make it readable only by you: `chmod 600 ~/.config/webapi_data_access.toml`
(the client warns if other users can read it). Alternatively, set the
`WEBAPI_API_KEY` (and `WEBAPI_URL`, `WEBAPI_DATA_ACCESS_DATA_DIR`) environment
variables, which take precedence over the file. `WEBAPI_DATA_ACCESS_CONFIG` points
to a config file elsewhere.

### Get data without knowing OMOP

```python
from webapi_data_access import load

events = load(cohort=42, include=["diagnoses", "medications", "labs"])
```

`events` is a pandas DataFrame with one row per event, sorted by person and
date, codes already replaced by names. Its columns use pandas' Arrow-backed
types (`int64[pyarrow]`, `string[pyarrow]`, `date32[pyarrow]`): they keep
integers as integers when values are missing and use less memory:

| Column | Meaning |
|---|---|
| `person_id`, `gender`, `year_of_birth` | Who |
| `domain` | The category of the event (see below) |
| `concept`, `concept_id` | What it is, e.g. "Type 2 diabetes mellitus", and its OMOP code |
| `start_date`, `end_date` | When (pandas dates) |
| `value_number` | A number: a lab result, a drug quantity, ... |
| `value_text` | A value in words: a coded result ("Positive"), an answer, a note's text, ... |
| `unit` | The unit of `value_number`, e.g. "millimeter mercury column" |
| `type` | Where the record comes from, e.g. "EHR" |
| `source_value` | The original code or text in the source system |
| `visit_occurrence_id` | The visit the event belongs to, if any |

Empty values show as `<NA>` (or `NaN` / `NaT`); integer columns stay integers.

`include` takes these categories, or `"all"`:

| Category | Also accepted | Contents |
|---|---|---|
| `condition` | diagnosis, diagnoses | Diagnoses, symptoms |
| `drug` | medication(s), prescriptions | Prescriptions, dispensings, administrations |
| `measurement` | lab, labs, lab results, vital signs | Lab results, vital signs |
| `procedure` | | Procedures |
| `observation` | | Other clinical facts |
| `visit`, `visit_detail` | | Hospital stays, appointments |
| `device`, `specimen`, `death`, `episode` | | |
| `observation_period` | | Periods the person is covered by the data |
| `payer_plan` | insurance | Insurance coverage periods |
| `note` | | Clinical notes, full text (often large) |
| `condition_era`, `drug_era`, `dose_era` | | Summaries derived from conditions and drugs |

Without `include`, everything except notes and eras is loaded. Plurals work
(`"procedures"`). Instead of a cohort, `persons=[101, 102]` loads given
persons. `source="MY_SOURCE"` is needed only if you can read several sources.

### More data than memory: download to disk

`download()` takes the same arguments as `load()`, but writes the data to
Parquet files on disk as it arrives, so memory use stays small however much
data there is. The client only fetches and stores: `data.dataset()` opens the
files as a [pyarrow dataset](https://arrow.apache.org/docs/python/dataset.html),
and you read back only what you need, with pyarrow or pandas:

```python
import pandas as pd
import pyarrow.dataset as ds
from webapi_data_access import download

data = download(cohort=42)
events = data.dataset()                  # opened, nothing loaded yet

events.head(10)                          # a look at the first rows
labs = events.to_table(filter=ds.field("domain") == "measurement",
                       columns=["person_id", "concept", "value_number"])
labs = labs.to_pandas(types_mapper=pd.ArrowDtype)   # as pandas, sharing Arrow's memory
```

Only the matching rows and the requested columns are read from disk; filter
first. `types_mapper=pd.ArrowDtype` gives a pandas DataFrame without copying
the data. For computations over more rows than fit in memory, read a piece at
a time with `events.to_batches(...)`.

**Where the files go and how long they stay.** Downloads hold patient-level
data, so by default they last only as long as the Python session:

- They go in a folder readable only by you, under
  `~/.cache/webapi_data_access/` (or `data_dir`, see above): not in the
  notebook's folder, so they cannot be shared or committed with it. A
  `.gitignore` in each download guards against that too.
- When the session ends normally (kernel shutdown or restart, script end),
  they are deleted.
- If the session crashed or was killed, nothing could delete them then: the
  next download, in any session, deletes them (on Linux and macOS).
- Closing the browser tab does not end the session: the kernel keeps
  running, and so do the files, until the kernel stops (JupyterHub usually
  stops idle kernels after a while).

To keep a download across sessions, pass `keep=True` (it goes under
`~/.cache/webapi_data_access/kept/`, or `folder=` a new or empty folder of
your choice), reopen it later with `open_download(path)`, and delete it with
`data.delete()` when done. Make sure the disk has room: Parquet is compact,
but a large cohort can still take gigabytes.

For the OMOP tables themselves rather than the flat events, use
`client.download_tables(...)` (see below) and name the table when opening it:
`data.dataset("measurement")`.

### Full control

```python
from webapi_data_access import WebApiDataAccessConnection

with WebApiDataAccessConnection() as client:   # key and URL from the config file
    print(client.sources())

    events = client.person_events("MY_SOURCE", cohort_id=42, include="all")

    # The OMOP tables themselves, as {table name: DataFrame},
    # concept ids replaced by their names
    tables = client.person_data("MY_SOURCE", [101, 102], human_readable=True)
    persons = tables["person"]

    # The same, to disk
    data = client.download_tables("MY_SOURCE", cohort_id=42)

    # Shared tables, page by page
    concepts = client.table("MY_SOURCE", "concept", max_rows=10_000)

    # The same, one Arrow page at a time, for tables larger than memory
    for page in client.iter_table_pages("MY_SOURCE", "concept"):
        ...

    # The cohort definitions of Atlas, [{"id": 42, "name": "..."}], from
    # WebAPI itself (needs the ordinary permission to list them)
    cohorts = client.cohort_definitions()

    # How many people the source, and each cohort generated on it, holds:
    # {"persons": 120000, "cohorts": {42: 1284, ...}}
    counts = client.cohort_counts("MY_SOURCE")
```

The download page (`../webapi_ui`) also uses lower-level parts of the
client: `iter_raw_batches`, `iter_events`, `DownloadFolder`, `humanize`,
`sort_events`, `resolve_categories`, `read_config`, `config_path` and
`data_dir`. They are public, without a leading underscore, so a change to
them is a visible change of the client's API: keep them working, or update
the page in the same change.

Connection options (all optional; `load()` and `download()` accept them too):

| Option | Default | Meaning |
|---|---|---|
| `transfer` | `"auto"` | `"auto"`: Arrow if the server supports it, JSON otherwise. `"json"`: always JSON. `"arrow"`: like auto, but warns if the server answers JSON. Results are the same either way. |
| `base_url` | config file, `WEBAPI_URL`, else `https://omop.vital.quebec/WebAPI` | WebAPI's URL, ending in `/WebAPI`. |
| `max_workers` | `4` | Requests run in parallel. Keep it at or below the server's per-user limit. |
| `batch_size` | `500` | Persons per request (at most 5,000). |
| `timeout` | `(10, 360)` | Seconds to connect, and seconds without receiving any data before giving up. |
| `retries` | `3` | Retries for network errors, timeouts, 429, 5xx and cut-short responses, with growing waits. Other errors (400, 403, 404) fail at once. |
| `show_progress` | `True` | Progress bar (if `tqdm` is installed) and a timing summary. |

### Arrow or JSON: who decides

Arrow is the default and needs nothing from users. The format is decided
per request between the two sides:

- **Python** asks for Arrow (`transfer="auto"`, the default) or not
  (`transfer="json"`, e.g. to troubleshoot):
  `load(cohort=42, transfer="json")`.
- **The server** answers Arrow only if `data-access.arrow-enabled` is true
  (the default) and the JVM option is in place; otherwise JSON.

So an administrator can switch Arrow off for everyone, and a user can switch
it off for themselves; neither changes the results. (Parquet is not a
transfer format: it is only how `download()` stores data on disk, whatever
format it arrived in. `load()` keeps everything in memory and writes no
files.) Arrow is much faster to
read for large downloads (about 25 times on 200,000 rows), for about the same
amount of data on the network.

### Where the time goes

After each fetch, a summary line like this is printed:

```
CDM: 1,000 persons, 812,345 rows received in 41.2 s. 3 requests (0 retried), 96.1 MB.
Server and download 150.3 s (added up over the parallel requests), reading responses 0.4 s, processing 1.1 s.
```

The same figures are in `client.last_timing`. If reading and processing are
a small part of the total, the time is spent in the database: check that the
CDM tables have an index on `person_id`, and compare with the `ms=` figures
of the audit log.

Retries are logged as warnings by the `webapi_data_access` logger.

## Tests

**Java** (the response writers, both formats, every column type, on an
in-memory H2 database): `../mvnw -B test`, also run by `package`. Maven runs
them with the Arrow JVM option.

**Python** (the client, against a fake plugin in `tests/fake_server.py`, so
no WebAPI or database is needed):

```sh
pip install -e "./[test]"     # from this folder: the client, its dependencies, and pytest
python -m pytest
```

Data tests run twice, over Arrow and over JSON, and check both give the same
results. Download tests include ending real Python sessions, to check the
cleanup. `tests/test_java_arrow.py` reads the Arrow file the Java tests
leave in `target/`, so it checks the client against the plugin's real
output; it is skipped until the Java tests have run. The fixtures in
`tests/conftest.py` make sure the tests never pick up a real API key, config
file or download folder from your machine.

`DbCredentialIssuerTest` checks the database-login parts that need no
database: role names, passwords, the SCRAM verifier (against an independent
implementation), settings, the endpoint, and that `db-credentials` keeps the
same `@PreAuthorize` rule as `person-data`. The issuer's SQL was checked
by hand against PostgreSQL 17 (logins, grants, expiry, cleanup, nothing in
the server log). The fake plugin also answers `db-credentials`, for the
patched DatabaseConnector's tests.

`PatientDataGuardTest` and `CustomSqlGuardTest` run the guards in a small Spring application, with
stand-ins for WebAPI's classes: every guarded endpoint with and without the
permission (custom SQL: refused with every permission), both languages, the audit lines, and the refusal to start.

None of these covers the plugin's SQL against PostgreSQL or its WebAPI
integration (permissions, sources): that needs a running WebAPI with a
PostgreSQL CDM.
