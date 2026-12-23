# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Scope

Our additions to OHDSI WebAPI (Java 21, Spring Boot 3, PostgreSQL), kept outside its repository (`../webapi`), in three folders:

- `webapi_plugin/`: **WebAPI Data Access**, a WebAPI plugin (Java) plus its Python client `webapi_data_access.py`. It gives row-level OMOP CDM data to users holding the `DATA_ACCESS` permission.
- `webapi_ui/`: **data-access-ui**, a no-code download page for JupyterLab / Notebook 7 on the JupyterHub server, built on the client.
- `webApiLogin/`: an R package that logs in to the database through the plugin, for Achilles, DQD and other OHDSI packages. `juno/achilles` holds a built copy (`R CMD build`).

**Never modify WebAPI core** (`../webapi`): the user runs their own WebAPI build. CDM sources are PostgreSQL only (no SqlRender or dialect work).

## Rules

- **No root, ever**: no sudo or system package managers, and no system-wide pip or npm installs. Install only under the user's home, in virtual environments or project folders. A local test JupyterHub lives in `~/jupyterhub-local/` (start it with `~/jupyterhub-local/start.sh`, at http://127.0.0.1:8000).
- **Never** run `rm -rf *` or any wildcard or recursive delete, and delete nothing unless the user asks.
- **Don't commit**: the user commits manually.
- **Don't rebuild or redeploy the Java jar** unless a Java change needs it; the user does it.
- **Never put the API key in code or notebooks**: it comes from `WEBAPI_API_KEY` or `~/.config/webapi_data_access.toml` (chmod 600).
- **Keep the client a lightweight data fetcher**: it only fetches and stores. Don't add statistics or analysis helpers, or homemade copies of pandas/pyarrow features: people analyse in the notebook. Use official APIs, e.g. `to_pandas(types_mapper=pd.ArrowDtype)`.
- **Read data on demand by default** (lazy). Generated notebook code uses Arrow datasets in Python (showing both an Arrow-table and a pandas example), `arrow::open_dataset` + dplyr in R, and DuckDB views in Julia. Loading everything is opt-in.
- Prefer the standard library. The client's dependencies are only requests, pandas and pyarrow (tqdm optional).
- Discuss library or design changes with the user before making them.
- On this machine the Bash sandbox fails to start (a seccomp "setgroups … Permission denied" error); rerun such commands with the sandbox disabled.

## Commands

The Java build uses the root Maven wrapper from `webapi_plugin/` (offline works once dependencies are cached):

```sh
cd webapi_plugin
../mvnw -B package              # Java tests + target/data-access-plugin-1.0.0.jar (ignore original-*.jar)
../mvnw -B -q -o package        # the same, offline
../mvnw -B test -Dtest=TableResponseWriterTest
```

Python: use a venv with both packages installed (`pip install -e "./webapi_plugin[test]" "./webapi_ui[test,browser]"`, then `playwright install chromium` for the browser tests):

```sh
cd webapi_plugin && python -m pytest                                  # client, against tests/fake_server.py
python -m pytest tests/test_download.py::test_dataset_reads_only_what_is_asked
cd webapi_ui && python -m pytest                                      # page; browser tests skip if Playwright/Chromium is missing
python -m pytest -m "not browser"                                     # without the ~40 s browser tests
data-access-ui-check [--no-kernels]                                  # admin check: install, WebAPI plugin, kernel packages
```

JupyterLab extension (only after changing `webapi_ui/labextension/src/` or `style/`; needs Node 20+ and `jlpm` from JupyterLab):

```sh
cd webapi_ui/labextension && jlpm install && jlpm build   # writes ../data_access_ui/labextension/ (committed)
```

To try the page on the local hub, `pip install --force-reinstall --no-deps ./webapi_plugin ./webapi_ui` into `~/jupyterhub-local/venv`, then restart the user's server.

## Architecture

**The data path.** The plugin's endpoints live under `/data-access`. They list sources and tables, give `person-data` for a batch of person ids (all requested person-level tables plus the names of the concepts used), page through allowlisted shared tables, and give cohort person counts. The client splits person ids into batches, fetches them in parallel with retries, and turns them into pandas DataFrames. It can also write them to Parquet on disk (`download`, `download_tables`), returning a `Download` whose `dataset()` is a pyarrow dataset. The "events" format (`person_events`, `_flatten`) merges the OMOP tables into one flat table, one row per event, with concept names, as defined by `_EVENT_SPECS` and `EVENT_SCHEMA`.

**Arrow with JSON fallback.** `ArrowTableResponseWriter` sends one Arrow IPC stream per table, back to back, with the table's name in the schema metadata. The client's `_parse_arrow` reads them in turn. `JsonTableResponseWriter` is the fallback; `_table_from_json` gives it the same Arrow types. Results must be identical either way, and most Python tests run twice, once per transfer, through a parametrized fixture. Arrow needs the JVM flag `--add-opens=java.base/java.nio=ALL-UNNAMED` on WebAPI (the user adds it). `tests/test_java_arrow.py` reads `target/arrow-person-data.bin`, written by the Java tests, so it only runs after `../mvnw test`.

**The plugin and WebAPI.** `DataAccessPlugin` is a Spring Boot auto-configuration, registered in `META-INF/spring/...AutoConfiguration.imports`, and dropped into WebAPI as a jar. Spring dependencies are `provided`. WebAPI classes such as `AuthorizationService` are reached by **reflection**, so the plugin compiles without WebAPI. Endpoints use `@PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(...)")`. `PatientDataGuard` also requires `DATA_ACCESS` for WebAPI's own patient profiles and cohort samples. `CustomSqlGuard` disables custom SQL analyses for everyone (the README says why). Both stop WebAPI from starting if they cannot find what they guard; new user-facing messages go in `src/main/resources/messages/`, in English and French. `NewEndpointWarning` only logs endpoints missing from `src/main/resources/known-endpoints.txt`, for a person to review; never add lines there just to silence it. Arrow is bundled and its helper libraries are shaded into `org.ohdsi.webapi.dataaccess.shaded`. Keep `spring-boot.version` in `webapi_plugin/pom.xml` equal to WebAPI's.

**The download page.**
- `data_access_ui/` is a Jupyter **server** extension (Tornado handlers in `handlers.py`, under `<base_url>/data-access/`). It serves a static page (`static/index.html`, `app.js`, `style.css`) and a JSON API.
- `jobs.py` runs each download in a background thread through the client's public functions. It writes merged Parquet files under the client's `data_dir()`, plus a `download.json`. It also deletes old downloads (`keep_days`) and records rates for the size estimate.
- The separate JupyterLab extension (`labextension/src/index.ts`) only adds the launcher tile, File-menu and palette commands, and a status bar item. It opens the page **in an iframe in a slide-in drawer**, never a main tab, and inserts the generated code into the active notebook.
- Under JupyterHub, `PageHandler` relaxes the CSP to `frame-ancestors 'self'`, and static assets are unauthenticated: the hub ignores cookies on CORS font requests.
- `app.js` holds the whole UI logic and both languages: the `I18N.en` and `I18N.fr` blocks must have the same keys. It also builds the per-language notebook code (`snippet`, `lazyLines`, `eagerLines`).

**The contract between the two packages.** The page calls client functions that are public on purpose: `iter_raw_batches`, `iter_events`, `iter_table_pages`, `DownloadFolder`, `humanize`, `sort_events`, `resolve_categories`, `cohort_definitions`, `cohort_counts`, `read_config`, `config_path`, `data_dir`. Changing one means updating `webapi_ui` in the same change. `webapi_ui/tests` reuse `webapi_plugin/tests/fake_server.py`; extend that fake when adding endpoints.
