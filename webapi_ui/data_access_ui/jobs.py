"""
Downloads started from the page: OMOP tables from the WebAPI Data Access plugin to
Parquet files on disk, ONE file per table, so that a notebook in any language
reads them back with a single line.

Everything here runs inside the user's own Jupyter server, as that user: the
files land in the client's private download folder (webapi_data_access's
"kept" folder, readable only by the user) and stay there until deleted from
the page or by hand.

This module uses a few internals of webapi_data_access (the batch iterator,
the request helper, the download folder): both live in this repository and
are tested together (tests/test_jobs.py runs against the client's fake plugin).
"""

import contextlib
import json
import logging
import math
import os
import re
import secrets
import shutil
import threading
import time
from collections.abc import Iterator
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

import pyarrow as pa
import pyarrow.parquet as pq

import webapi_data_access as wb

# Tables the plugin serves per person, through person-data (see the plugin
# README). Every other table (vocabulary, cohort, care_site...) is read page by page.
PERSON_TABLES = frozenset({
    "person", "observation_period", "visit_occurrence", "visit_detail",
    "condition_occurrence", "drug_exposure", "procedure_occurrence",
    "device_exposure", "measurement", "observation", "death", "note", "note_nlp",
    "specimen", "payer_plan_period", "drug_era", "dose_era", "condition_era", "episode",
})

EVENTS = "events"  # the one table of the simple format
DEFAULT_KEEP_DAYS = 30  # the page's downloads are deleted after this many days (0: never)
PAGE_SIZE = 100_000  # rows per request for non-person tables (the plugin allows up to 250,000)
UI_MARKER = "data_access_ui"  # in download.json: this download was made by the page
TABLE_NAME = re.compile(r"^[a-z][a-z0-9_]{0,62}$")  # also safe as a file name
_DOWNLOAD_NAME = re.compile(r"^[A-Za-z0-9_-]{1,200}$")
_PARTS = ".parts"  # batches are written here first, then merged into one file per table
_ROW_GROUP_ROWS = 65_536


class Cancelled(Exception):
    """The user cancelled the download."""


class JobRunning(Exception):
    """A download is already running in this Jupyter server."""


# ---------------------------------------------------------------------- errors

def classify(exc: BaseException) -> tuple[str, str]:
    """
    An error as (code, detail). The page shows a translated message for the
    code, and the detail as is.
    """
    detail = str(exc)
    status = re.search(r"WebAPI Data Access error \((\d{3})\)", detail)
    if status:
        code = int(status.group(1))
        return {401: "bad_key", 403: "forbidden", 404: "not_found", 429: "busy",
                400: "bad_request"}.get(code, "server" if code >= 500 else "unknown"), detail
    if isinstance(exc, wb.WebApiDataAccessError):
        # "... failed: <connection error>" after the retries, else a response cut short.
        return ("network" if " failed: " in detail else "server"), detail
    if isinstance(exc, ValueError) and "No API key" in detail:
        return "no_key", ""
    if isinstance(exc, ValueError) and "TOML" in detail:
        return "config", detail
    if isinstance(exc, OSError):
        return "disk", detail
    return "unknown", f"{type(exc).__name__}: {detail}"


# ---------------------------------------------------------------------- one download

class Job:
    """A download in progress (or finished): its state, read by the page every second or so."""

    def __init__(self, source: str, tables: list[str], cohort_id: int | None, readable: bool,
                 *, events: bool = False, include: list[str] | None = None) -> None:
        """
        events=False: the OMOP tables named in `tables`, one file each.
        events=True: the simple format, one table "events" (the client's
        person_events), with the categories in `include` (None: the client's default).
        """
        self.id = secrets.token_hex(8)
        self.source = source
        self.cohort_id = cohort_id
        self.readable = readable
        self.events = events
        self.include = include
        self.status = "running"  # running, done, failed, cancelled
        if events:
            tables = [EVENTS]
        self.tables = {name: {"name": name, "person": events or name in PERSON_TABLES,
                              "status": "waiting", "rows": 0} for name in tables}
        self.persons: int | None = None
        self.batches_total: int | None = None
        self.batches_done = 0
        self.path: Path | None = None
        self.size: int | None = None  # bytes on disk, once done
        self.error: dict[str, str] | None = None
        self.started = time.time()
        self.finished: float | None = None
        self._events: list[dict[str, Any]] = []
        self._lock = threading.Lock()
        self._cancel = threading.Event()

    # Called from the download thread ------------------------------------

    def emit(self, level: str, message: str, /, **params: Any) -> None:
        """A line of the page's log: level is info, warn or error; message names the text."""
        with self._lock:
            self._events.append({"time": time.time(), "level": level, "code": message, "params": params})

    def set_table(self, name: str, status: str | None = None, add_rows: int = 0) -> None:
        with self._lock:
            table = self.tables[name]
            if status:
                table["status"] = status
            table["rows"] += add_rows

    def batch_done(self) -> None:
        with self._lock:
            self.batches_done += 1

    def check_cancel(self) -> None:
        if self._cancel.is_set():
            raise Cancelled

    def end(self, status: str, error: dict[str, str] | None = None) -> None:
        with self._lock:
            self.status = status
            self.error = error
            self.finished = time.time()
            for table in self.tables.values():
                if table["status"] in ("waiting", "running", "writing"):
                    table["status"] = "failed" if status == "failed" else "cancelled"

    # Called from the page -----------------------------------------------

    def cancel(self) -> None:
        if self.status == "running" and not self._cancel.is_set():
            self._cancel.set()
            self.emit("warn", "cancelling")

    @property
    def running(self) -> bool:
        return self.status == "running"

    def snapshot(self, since: int = 0) -> dict[str, Any]:
        """The state for the page, with the log lines from number `since` on."""
        with self._lock:
            tables = [dict(t) for t in self.tables.values()]
            # Progress: one step per batch of persons, plus one per other table.
            shared = [t for t in tables if not t["person"]]
            person_part = any(t["person"] for t in tables)
            total = len(shared) + (self.batches_total or 0)
            if person_part and self.batches_total is None:
                progress = None  # still counting the persons
            elif self.status == "done":
                progress = 1.0
            else:
                done = self.batches_done + sum(t["status"] in ("done", "absent", "writing") for t in shared)
                progress = done / total if total else 0.0
            return {
                "id": self.id, "status": self.status, "source": self.source,
                "kind": "events" if self.events else "tables",
                "cohort_id": self.cohort_id, "persons": self.persons,
                "progress": progress, "tables": tables,
                "events": self._events[since:], "event_count": len(self._events),
                "path": str(self.path) if self.path and self.status == "done" else None,
                "files": sorted(t["name"] for t in tables if t["status"] == "done"),
                "size": self.size if self.status == "done" else None,
                "error": self.error,
                "seconds": (self.finished or time.time()) - self.started,
            }


class _ClientLog(logging.Handler):
    """Forwards the client's warnings to the page's log: retries, or Arrow refused by the server."""

    def __init__(self, job: Job) -> None:
        super().__init__(logging.WARNING)
        self.job = job

    def emit(self, record: logging.LogRecord) -> None:
        message = record.getMessage()
        if "answered in JSON" in message:
            self.job.emit("warn", "json_fallback")
        else:
            self.job.emit("warn", "retry", detail=message)


def run_job(job: Job, client: wb.WebApiDataAccessConnection) -> None:
    """Run a download to the end. Never raises: the outcome is in job.status."""
    client_log = _ClientLog(job)
    wb.log.addHandler(client_log)
    folder: Path | None = None
    try:
        target = wb.DownloadFolder.create(job.source, keep=True, folder=None)
        folder = target.path
        job.path = folder
        parts = folder / _PARTS
        job.emit("info", "start", source=job.source, count=len(job.tables), cohort=job.cohort_id,
                 transfer="json" if client.transfer == "json" else "arrow")

        if job.events:
            _fetch_events(job, client, parts)
        else:
            person = [name for name, t in job.tables.items() if t["person"]]
            if person:
                _fetch_person_tables(job, client, person, parts)
            for name, table in job.tables.items():
                if not table["person"]:
                    _fetch_shared_table(job, client, name, parts)

        job.check_cancel()
        job.emit("info", "writing")
        for name in job.tables:
            if (parts / name).is_dir():
                job.set_table(name, "writing")
                _merge(parts / name, folder / f"{name}.parquet")
                job.set_table(name, "done")
            else:
                job.set_table(name, "absent")
                job.emit("warn", "table_absent", table=name)
        shutil.rmtree(parts, ignore_errors=True)

        rows = sum(t["rows"] for t in job.tables.values())
        files = sorted(name for name, t in job.tables.items() if t["status"] == "done")
        seconds = round(time.time() - job.started, 1)
        target.finish({UI_MARKER: True, "source": job.source, "cohort_id": job.cohort_id,
                       "kind": "events" if job.events else "tables", "include": job.include,
                       "tables": files, "readable": job.readable, "rows": rows,
                       "persons": job.persons, "seconds": seconds,
                       "transfer": "json" if client.transfer == "json" else "arrow"})
        size = job.size = sum(f.stat().st_size for f in folder.glob("*.parquet"))
        person_files = [folder / f"{name}.parquet" for name in files
                        if job.tables[name]["person"]]
        _record_rates(job, sum(f.stat().st_size for f in person_files), seconds)
        job.emit("info", "done", rows=rows, seconds=seconds, bytes=size)
        job.end("done")
    except Cancelled:
        _remove(folder)
        job.emit("warn", "cancelled")
        job.end("cancelled")
    except Exception as exc:  # shown to the user; the server log gets the traceback
        logging.getLogger(__name__).exception("WebAPI Data Access UI: download failed")
        _remove(folder)
        code, detail = classify(exc)
        job.emit("error", "error", code=code, detail=detail)
        job.end("failed", {"code": code, "detail": detail})
    finally:
        wb.log.removeHandler(client_log)
        client.close()


def _person_ids(job: Job, client: wb.WebApiDataAccessConnection) -> list[int]:
    """The persons to fetch: the cohort's members, or everyone."""
    ids = client.person_ids(job.source, job.cohort_id)
    with job._lock:
        job.persons = len(ids)
        job.batches_total = math.ceil(len(ids) / client.batch_size)
    job.emit("info", "persons", count=len(ids), cohort=job.cohort_id)
    if not ids:
        job.emit("warn", "no_persons")
    return ids


def _fetch_events(job: Job, client: wb.WebApiDataAccessConnection, parts: Path) -> None:
    """The simple format: every event of the persons, one flat table (the client's person_events)."""
    ids = _person_ids(job, client)
    if not ids:
        return
    job.set_table(EVENTS, "running")
    batches = client.iter_events(job.source, ids, None, job.include)
    with contextlib.closing(batches):
        for position, events in batches:
            job.check_cancel()
            _write_part(parts, EVENTS, wb.sort_events(events), position)
            job.set_table(EVENTS, add_rows=events.num_rows)
            job.batch_done()


def _fetch_person_tables(job: Job, client: wb.WebApiDataAccessConnection,
                         tables: list[str], parts: Path) -> None:
    """Person-level tables, batch of persons by batch, in parallel (the client's person-data)."""
    ids = _person_ids(job, client)
    if not ids:
        return
    for name in tables:
        job.set_table(name, "running")
    batches = client.iter_raw_batches(job.source, ids, None, tables)
    with contextlib.closing(batches):  # on cancel or error: stop the requests not yet started
        for position, batch, concepts in batches:
            job.check_cancel()
            for name, table in batch.items():
                if name not in job.tables:
                    continue
                if job.readable:
                    table = wb.humanize(table, concepts)
                _write_part(parts, name, table, position)
                job.set_table(name, add_rows=table.num_rows)
            job.batch_done()


def _fetch_shared_table(job: Job, client: wb.WebApiDataAccessConnection, name: str, parts: Path) -> None:
    """A table that is not per person (vocabulary, cohort...), page by page."""
    job.check_cancel()
    job.set_table(name, "running")
    pages = client.iter_table_pages(job.source, name, page_size=PAGE_SIZE)
    with contextlib.closing(pages):
        for position, page in enumerate(pages):
            job.check_cancel()
            _write_part(parts, name, page, position)
            job.set_table(name, add_rows=page.num_rows)
    job.set_table(name, "writing" if (parts / name).is_dir() else "absent")


def _write_part(parts: Path, name: str, table: pa.Table, position: int) -> None:
    """One batch, as its own file; empty batches only when there is nothing else yet."""
    folder = parts / name
    if table.num_rows == 0 and folder.is_dir():
        return
    folder.mkdir(parents=True, exist_ok=True)
    pq.write_table(table, folder / f"part-{position:06d}.parquet", compression="zstd")


def _merge(parts: Path, out: Path) -> None:
    """
    Merge a table's batches into one Parquet file, a row group at a time (memory
    stays small). Batches that arrived in JSON can differ slightly in type (an
    all-empty column, integers vs decimals): every batch is cast to a common
    schema, and columns empty everywhere become text, which every reader handles.
    """
    files = sorted(parts.glob("*.parquet"))
    schema = pa.unify_schemas([pq.read_schema(f) for f in files], promote_options="permissive")
    schema = pa.schema([f.with_type(pa.string()) if pa.types.is_null(f.type) else f for f in schema])
    temporary = out.with_name(out.name + ".tmp")
    with pq.ParquetWriter(temporary, schema, compression="zstd") as writer:
        for file in files:
            parquet = pq.ParquetFile(file)
            for i in range(parquet.num_row_groups):
                group = parquet.read_row_group(i)
                arrays = [group[f.name].cast(f.type) if f.name in group.column_names
                          else pa.nulls(group.num_rows, f.type) for f in schema]
                writer.write_table(pa.table(arrays, schema=schema), row_group_size=_ROW_GROUP_ROWS)
            if parquet.num_row_groups == 0:
                writer.write_table(schema.empty_table())
    temporary.replace(out)


# ---------------------------------------------------------------------- estimates

def _stats_path() -> Path:
    return wb.data_dir() / "data_access_ui_stats.json"


def estimate_basis(source: str) -> dict[str, Any]:
    """
    For the size and time estimate shown before a download: the last download
    from this source in each format, {"events": {"persons", "bytes", "seconds",
    "date"}, "tables": {...}}. Kept apart from the downloads, so it outlives them.
    """
    try:
        stats = json.loads(_stats_path().read_text())
    except (OSError, ValueError):
        return {}
    basis = stats.get(source) if isinstance(stats, dict) else None
    return basis if isinstance(basis, dict) else {}


def _record_rates(job: Job, person_bytes: int, seconds: float) -> None:
    """Remember a finished download's figures; an estimate is never worth failing a download."""
    if not job.persons:
        return
    try:
        path = _stats_path()
        try:
            stats = json.loads(path.read_text())
            stats = stats if isinstance(stats, dict) else {}
        except (OSError, ValueError):
            stats = {}
        stats.setdefault(job.source, {})["events" if job.events else "tables"] = {
            "persons": job.persons, "bytes": person_bytes, "seconds": seconds,
            "date": datetime.now().isoformat(timespec="seconds")}
        path.parent.mkdir(parents=True, exist_ok=True)
        temporary = path.with_name(path.name + ".tmp")
        temporary.write_text(json.dumps(stats))
        temporary.replace(path)
    except OSError:
        logging.getLogger(__name__).warning("WebAPI Data Access UI: could not record the download's figures",
                                            exc_info=True)


def _remove(folder: Path | None) -> None:
    if folder is not None:
        shutil.rmtree(folder, ignore_errors=True)


class JobManager:
    """The downloads of this Jupyter server (one user): one at a time."""

    def __init__(self) -> None:
        self._jobs: dict[str, Job] = {}
        self._lock = threading.Lock()

    def start(self, client: wb.WebApiDataAccessConnection, source: str, tables: list[str],
              cohort_id: int | None, readable: bool, **format_: Any) -> Job:
        """Start a download in the background; format_ is Job's events and include."""
        with self._lock:
            if any(job.running for job in self._jobs.values()):
                client.close()
                raise JobRunning
            job = Job(source, tables, cohort_id, readable, **format_)
            self._jobs[job.id] = job
        threading.Thread(target=run_job, args=(job, client), name=f"data-access-ui-{job.id}",
                         daemon=True).start()
        return job

    def get(self, job_id: str) -> Job | None:
        return self._jobs.get(job_id)

    def running(self) -> Job | None:
        return next((job for job in self._jobs.values() if job.running), None)


def categories() -> list[dict[str, Any]]:
    """The simple format's categories, and whether the client includes each by default."""
    default = wb.resolve_categories(None)
    return [{"name": name, "default": name in default} for name in wb.CATEGORIES]


# ---------------------------------------------------------------------- downloads on disk

def downloads_dir() -> Path:
    return wb.data_dir() / "kept"


def _page_downloads() -> Iterator[tuple[Path, dict[str, Any]]]:
    base = downloads_dir()
    if base.is_dir():
        for folder in base.iterdir():
            info = _ui_info(folder)
            if info is not None:
                yield folder, info


def _expires(info: dict[str, Any], keep_days: int) -> datetime | None:
    """When a download is deleted automatically (None: never, or no date recorded)."""
    if keep_days <= 0:
        return None
    try:
        return datetime.fromisoformat(info["created"]) + timedelta(days=keep_days)
    except (KeyError, TypeError, ValueError):
        return None


def remove_expired(keep_days: int) -> list[str]:
    """
    Delete the page's downloads older than keep_days (0: keep them all), so
    patient data does not pile up on the server. Downloads made in notebooks
    are never touched. Returns the names deleted.
    """
    now = datetime.now()
    removed = []
    for folder, info in _page_downloads():
        expires = _expires(info, keep_days)
        if expires is not None and expires <= now:
            shutil.rmtree(folder, ignore_errors=True)
            removed.append(folder.name)
    if removed:
        logging.getLogger(__name__).info("WebAPI Data Access UI: deleted %d download(s) older than %d days",
                                         len(removed), keep_days)
    return removed


def list_downloads(keep_days: int = 0) -> list[dict[str, Any]]:
    """Downloads made by the page that are still on disk, newest first."""
    found = []
    for folder, info in _page_downloads():
        files = sorted(f.stem for f in folder.glob("*.parquet"))
        expires = _expires(info, keep_days)
        found.append({
            "name": folder.name, "path": str(folder), "source": info.get("source"),
            "kind": info.get("kind"),
            "cohort_id": info.get("cohort_id"), "created": info.get("created"),
            "expires": expires.isoformat(timespec="seconds") if expires else None,
            "tables": files, "rows": info.get("rows"),
            "size": sum(f.stat().st_size for f in folder.glob("*.parquet")),
        })
    return sorted(found, key=lambda d: d["created"] or "", reverse=True)


def delete_download(name: str) -> bool:
    """Delete a download made by the page. False if there is no such download."""
    if not _DOWNLOAD_NAME.match(name):
        return False
    folder = downloads_dir() / name
    if _ui_info(folder) is None:
        return False
    shutil.rmtree(folder)
    return True


def _ui_info(folder: Path) -> dict[str, Any] | None:
    try:
        info = json.loads((folder / wb.DownloadFolder.INFO_FILE).read_text())
    except (OSError, ValueError):
        return None
    return info if isinstance(info, dict) and info.get(UI_MARKER) else None


# ---------------------------------------------------------------------- API key in the config file

def key_location() -> str | None:
    """Where the client would find a key without the page: "env", "file" or None."""
    if os.environ.get(wb.API_KEY_ENV):
        return "env"
    return "file" if wb.read_config().get("api_key") else None


def server_url() -> str:
    """The WebAPI the client talks to (fixed by the administrator's or user's configuration)."""
    return (os.environ.get(wb.BASE_URL_ENV) or wb.read_config().get("base_url")
            or wb.DEFAULT_BASE_URL).rstrip("/")


def save_api_key(key: str) -> None:
    """Store the key in the client's config file, readable only by the user."""
    config = wb.read_config()
    config["api_key"] = key
    _write_config(config)


def forget_api_key() -> None:
    config = wb.read_config()
    if config.pop("api_key", None) is not None:
        _write_config(config)


def _write_config(config: dict[str, Any]) -> None:
    """
    Rewrite the config file. It only holds plain settings (strings); comments
    are not kept. Anything else is left alone rather than lost.
    """
    if not all(isinstance(v, str) for v in config.values()):
        raise ValueError(f"{wb.config_path()} holds settings other than plain text (TOML); "
                         "edit it by hand.")
    lines = []
    for key, value in config.items():
        name = key if re.fullmatch(r"[A-Za-z0-9_-]+", key) else json.dumps(key, ensure_ascii=False)
        # JSON string escapes are valid TOML basic-string escapes.
        lines.append(f"{name} = {json.dumps(value, ensure_ascii=False)}\n")
    path = wb.config_path()
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(path.name + ".tmp")
    descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as f:
        f.writelines(lines)
    if os.name == "posix":
        temporary.chmod(0o600)
    temporary.replace(path)
