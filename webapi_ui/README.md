# WebAPI Data Access download page

A web page for people who want OMOP data in their notebook without writing
code to fetch it. It talks to the [WebAPI Data Access plugin](../webapi_plugin/README.md)
through the plugin's Python client. WebAPI itself is not modified.

The user:

1. pastes their WebAPI API key (optionally remembered on the server),
2. picks one of the data sources they can read,
3. chooses **who** (the people in one cohort, the recommended default,
   picked from a list of Atlas's cohorts showing each one's number, name
   and number of people on the chosen source, or everyone in the source)
   and **what**, in one of two formats:
   - **Simple: one table of events** (recommended). Everything recorded for
     each person in one table, one row per event, sorted by person and date,
     with names instead of codes, in the client's `person_events` columns.
     The user ticks categories in plain words (diagnoses, medications, lab
     results...). The page explains why this format is suggested and compares
     it with the full format.
   - **Full: the OMOP tables.** The original CDM tables with every column,
     plus vocabulary and cohort tables if wanted, with concept names on
     request.
   An advanced, folded-away choice sets how the data travels from WebAPI:
   **Arrow** (the default) or **JSON**, with the trade-offs explained.
   Before downloading, the page shows how many people the download covers
   and, once the user has downloaded from that source before, its likely
   size and duration.
4. clicks **Download** and follows the progress: a bar, each table's rows
   and state, a timestamped log, automatic retries, and errors in red that
   explain what to do,
5. copies the one line that opens the data in **Python**, **R** or
   **Julia** (clearly labelled tabs, with a copy button). By default the
   line reads **on demand**: nothing is loaded until the user asks for some
   rows or columns, so memory stays small even for a large download. The
   alternative, **Load everything**, gives ready data frames in one line, for
   small downloads. The page explains the difference.

## Inside JupyterLab

A JupyterLab extension, shipped in the same package, adds the page to
JupyterLab without making it a main-area tab, since it is a tool you use
for a moment:

- **A launcher tile**, "Download OMOP data" (under *Other*), also in the
  **File** menu and the **command palette**. It slides the page in from
  the right, over whatever is open. **Escape**, the **×** button or a click
  outside sends it back. Closing only hides it: the page keeps its state and a
  download keeps running.
- **Insert into notebook.** With a notebook open, the page shows the line
  in that notebook's language (Python, R or Julia) and a button that puts
  it into the notebook: into the current cell if it is empty, else into a new
  cell below. If the user picks another language's tab, the button is
  turned off and the page explains why.
- **A status bar item** while a download runs (`⬇ OMOP download 45 %`).
  At the end it shows `✓ OMOP data ready` in green or
  `✗ OMOP download failed` in red, until clicked. Clicking it opens the drawer.
  It also picks up a download started before JupyterLab was reloaded.

Inside the drawer, the page uses a compact layout (the drawer shows the
title) and follows JupyterLab's language unless the user chose one in the
page. The page and the extension talk by `postMessage`, same origin only.

It works with JupyterLab 4 and Notebook 7. Notebook 7 has no launcher
and no status bar, so there the drawer opens from the File menu and the
command palette. The page also still works on its own at `data-access/`.

The page is in English and French (switch at the top right; the choice is
remembered, and the browser's language is the default). It uses Vital's
visual identity: fonts, colours and logo, from `vitalstyle/vital.css`.

## How it runs

The page is a **Jupyter server extension**. Each user's own Jupyter server
(spawned by JupyterHub) serves it at `<base_url>data-access/`. So:

- it is reached on the JupyterHub machine, with one link for everyone:
  **`https://<hub>/hub/user-redirect/data-access/`**, which JupyterHub sends
  to each user's own server (and starts it if needed);
- it requires the user's Jupyter login, and requests that change something
  need Jupyter's XSRF token, which the page sends;
- downloads run **as that user** and land in their private folder on the
  server, where their notebooks read them. Nothing is installed or stored
  on the user's computer;
- no new dependency: `jupyter_server` is already there, and the download
  code is the plugin's Python client.

### Where the files go

Each download is a folder under the client's download folder for kept
downloads, `~/.cache/webapi_data_access/kept/` (or `data_dir` from the
client's config, see the plugin README). The folder is readable only by its
user and holds **one Parquet file per table** (`events.parquet`, or
`person.parquet`, `measurement.parquet`...). One file per table keeps the
notebook line short in every language. Batches are written as they arrive,
then merged a row group at a time, so memory stays small.

Unlike the client's own downloads, they are not deleted when a Python
session ends, since a notebook has to read them later. They stay until the
user deletes them in the page's **Your downloads** list, or until they are
**30 days old**: older ones are deleted when the page is opened or a
download starts, so patient data does not pile up on the server. The page
shows each download's deletion date and reminds users that the files hold
patient-level data. Downloads made in notebooks with the client are never
touched. An administrator sets the delay in a Jupyter config file of the
single-user environment (for example
`etc/jupyter/jupyter_server_config.d/data_access_ui_keep.json`):

```json
{"DataAccessUI": {"keep_days": 30}}
```

`0` keeps downloads until users delete them. The server's log says which
delay is in force at startup.

### The notebook code

The page gives a few short lines per language, with comments in the page's
language, ending with a line that shows the data, so running the cell shows
something at once. The code tabs follow the open notebook's language.

**On demand** (the default) opens the files without loading them: rows and
columns are read only when the user asks, so a download larger than the
kernel's memory still works. For the simple format, in Python:

```python
import pandas as pd
import pyarrow.dataset as ds

# Open the events without loading them: rows are read only when you ask.
events = ds.dataset("…/events.parquet")

# Then load only what you need, for example the lab results, in either form:
# - as an Arrow table:
#   labs = events.to_table(filter=ds.field("domain") == "measurement")
# - or as a pandas DataFrame (light: it shares the Arrow memory, no copy):
#   labs = events.to_table(filter=ds.field("domain") == "measurement").to_pandas(types_mapper=pd.ArrowDtype)

# Show the first rows:
events.head(10).to_pandas()
```

`types_mapper=pd.ArrowDtype` makes pandas use Arrow's memory instead of
copying it, so the DataFrame costs no more than the Arrow table. A plain
`.to_pandas()` works too, but copies the data.

| Language | Opens the data with | Then | Packages (on the server) |
|---|---|---|---|
| Python | `pyarrow.dataset.dataset(...)` | `to_table(filter=..., columns=...)` for an Arrow table, then `.to_pandas(types_mapper=pd.ArrowDtype)` for a pandas DataFrame | pyarrow, pandas |
| R | `arrow::open_dataset(...)` | dplyr verbs, then `collect()` for a data frame | arrow, dplyr |
| Julia | a DuckDB view per table | SQL, then `DataFrame(...)` for the result only | DuckDB, DataFrames |

Python and R use Arrow, R with dplyr, the usual lazy way in R. Julia uses
DuckDB: Julia's own Parquet reader, Parquet2, reads columns lazily but cannot
filter rows without loading whole columns.

**Load everything** loads data frames at once: pandas in Python
(`pd.read_parquet`, which needs pyarrow), `arrow::read_parquet` in R, and
Parquet2 with DataFrames in Julia.

For the full format, the code opens (or loads) every table of the download
into `data`: a dict in Python (`data["person"]`), a named list in R
(`data$person`), and in Julia one DuckDB view per table (`person`) on demand,
or a `Dict` (`data["person"]`) when loading everything. Install all these
packages in the users' kernels: users do not install anything themselves.
`data-access-ui-check` lists what is missing.

### The API key

The key typed in the page is only sent to WebAPI and is never part of the
notebook line. If the user ticks **Remember**, it is written to the
client's config file (`~/.config/webapi_data_access.toml`, mode 600) once
WebAPI has accepted it. A key already there, or in `WEBAPI_API_KEY`, is used
when the field is left empty, and the page offers to forget a saved key.
Rewriting the config file keeps its other settings but not its comments. A
config file with settings that are not plain text is never overwritten.

The WebAPI URL is the client's: `WEBAPI_URL`, the config file's `base_url`,
or the client's default. The page shows it but does not let users change it.

## Install

In the Python environment that runs the users' Jupyter servers (the
single-user environment), from the folder above this one:

```sh
pip install ./webapi_plugin ./webapi_ui
```

This turns the extension on: pip puts
`etc/jupyter/jupyter_server_config.d/data_access_ui.json` in the
environment. Then restart the users' servers (in JupyterHub's admin page,
or they restart on their own once culled). Check that a server's log shows

```
WebAPI Data Access UI: page at /user/<name>/data-access/
```

and that `jupyter server extension list` shows `data_access_ui` enabled, and
`jupyter labextension list` shows `data-access-ui` enabled. Users see the
tile after reloading JupyterLab.
If the extension was installed without its config file (for example with
`pip install --target`), enable it with
`jupyter server extension enable --sys-prefix data_access_ui`.

### Check the installation

Run this in the single-user environment, as any user:

```sh
data-access-ui-check
```

It checks that the page and the JupyterLab extension are installed, that
WebAPI and the plugin answer at the configured URL, and that every Python,
R and Julia kernel has the packages the notebook lines use: pyarrow and
pandas; arrow and dplyr; DuckDB, DataFrames and Parquet2. It starts each
kernel once to ask, installs nothing, prints how to install what is
missing, and exits with 1 if anything is missing, so it can end a
deployment script. `--no-kernels` skips the kernels.

Users need the plugin's permissions to download anything: `DATA_ACCESS` and
READ access to the source (see the plugin README). Without them, the page
says so in plain words.

## Limits

- One download at a time per user; the page says so if a second one is
  started. Closing the tab does not stop a download. Reopening the page
  picks up the one in progress.
- A download keeps the Jupyter server busy, which counts as activity for
  JupyterHub's idle culler only while the page is open and polling.
- The cohort list comes from WebAPI's own `GET /cohortdefinition` (users
  need the ordinary permission to list cohort definitions), and the number
  of people in each from the plugin's `cohort-counts`, counted in the
  source's `cohort` table. Cohorts with no people on the chosen source are
  greyed out. With an older plugin without `cohort-counts`, the list comes
  without counts. If the list cannot be loaded at all, the page asks for
  the cohort number instead.
- The size and time estimate scales the user's last download from the same
  source, in the same format, to the new number of people, kept in
  `data_access_ui_stats.json` in the client's data folder. It is rough: a
  different choice of tables or categories, or a busier server, changes the
  real figures.
- Downloads follow the plugin's limits and settings (concurrent requests,
  Arrow or JSON). The client's retries show in the page's log.

## Files

| Path | What |
|---|---|
| `data_access_ui/__init__.py` | Jupyter extension entry point |
| `data_access_ui/handlers.py` | The page and its JSON API (`api/state`, `sources`, `cohorts`, `tables`, `jobs`, `downloads`, `key`) |
| `data_access_ui/jobs.py` | Downloads in a background thread, Parquet merging, downloads list and automatic deletion, size estimates, config file |
| `data_access_ui/check.py` | `data-access-ui-check`, the administrators' installation check |
| `data_access_ui/static/` | `index.html`, `app.js` (logic and both languages), `style.css`, `vital/` (fonts under the SIL OFL 1.1, logo, favicon) |
| `jupyter-config/data_access_ui.json` | Turns the server extension on at install |
| `labextension/` | Source of the JupyterLab extension (TypeScript): tile, drawer, insert, status item |
| `data_access_ui/labextension/` | Its built output, committed: what pip installs into `share/jupyter/labextensions/` |
| `install.json` | Tells `jupyter labextension list` the extension comes from this pip package |
| `tests/` | `test_jobs.py`, `test_handlers.py`, `test_check.py`; `test_browser.py` (end to end, skipped without Playwright) |

### Rebuilding the JupyterLab extension

Only needed after changing `labextension/src/` or `labextension/style/`;
installing never needs it. You need Node.js 20 or later and JupyterLab in the
Python environment (it provides `jlpm`, the package manager used here):

```sh
cd webapi_ui/labextension
jlpm install      # build tools, from yarn.lock (into node_modules/, not committed)
jlpm build        # writes ../data_access_ui/labextension/
```

Commit the rebuilt `data_access_ui/labextension/`. The build uses
`@jupyter/builder`, the builder for JupyterLab 4.7 and later. Keep the
`@jupyterlab/*` versions in `package.json` in step with the hub's JupyterLab.

To add a language, add a block to `I18N` at the top of `app.js` (with the
same keys as `en`) and a button in the header of `index.html`.

## Tests

Against the client's fake plugin (`../webapi_plugin/tests/fake_server.py`),
so no WebAPI or database is needed:

```sh
pip install ./webapi_plugin "./webapi_ui[test]"
cd webapi_ui && python -m pytest
```

`tests/test_jobs.py` covers downloads in both formats, over Arrow and
JSON, as well as cancelling, failures, retries, merging, the downloads list,
automatic deletion, the estimate's figures and the config file.
`tests/test_handlers.py` runs the page and its API in a real Jupyter server
(pytest-jupyter). `tests/test_check.py` runs the installation check,
including a real Python kernel.

`tests/test_browser.py` drives JupyterLab, JupyterLab in French and
Notebook 7 in a headless Chromium, with the extension installed, down to
running the inserted line in a real kernel (about 40 s). Each test is
skipped, with the reason, when something it needs is missing:

```sh
pip install "./webapi_ui[browser]" jupyterlab-language-pack-fr-FR
playwright install chromium
cd webapi_ui && python -m pytest -m browser       # only these
cd webapi_ui && python -m pytest -m "not browser" # all but these
```
