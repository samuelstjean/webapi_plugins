"""Client for the WebAPI Data Access plugin. Python 3.12+; needs requests, pandas and pyarrow.

The API key is never written in a notebook or script. Set it once, either in
the WEBAPI_API_KEY environment variable or in a personal config file,
~/.config/webapi_data_access.toml (readable only by you: chmod 600):

    api_key = "your key"
    base_url = "https://your-server/WebAPI"     # optional

The simplest use, no OMOP knowledge needed:

    from webapi_data_access import load

    events = load(cohort=42, include=["diagnoses", "medications", "labs"])

``load`` returns a pandas DataFrame (Arrow-backed types), one row per event (a diagnosis, a drug,
a lab result, a visit...), with codes replaced by names. See
``person_events`` for its columns and ``CATEGORIES`` for what ``include``
accepts.

For more data than fits in memory, download it to disk instead, then read
back only what you need with pyarrow (or pandas):

    import pandas as pd
    import pyarrow.dataset as ds
    from webapi_data_access import download

    data = download(cohort=42)          # Parquet files on disk
    events = data.dataset()             # opened, nothing loaded yet
    bp = events.to_table(filter=ds.field("concept") == "Systolic blood pressure")
    bp = bp.to_pandas(types_mapper=pd.ArrowDtype)   # as a pandas DataFrame, if wanted

Downloads last until the Python session ends (kernel shutdown or restart),
unless kept with keep=True. See ``Download``.

For more control, open a connection:

    with WebApiDataAccessConnection() as client:
        events = client.person_events("MY_SOURCE", cohort_id=42, include="all")
        data = client.person_data("MY_SOURCE", [101, 102], human_readable=True)
        concepts = client.table("MY_SOURCE", "concept", max_rows=10_000)

How it works: person ids are split into batches (``batch_size``) and the
batches are fetched in parallel (``max_workers``). Each batch is one request
returning every requested person-level table for those persons, plus the
names of the concepts used in those rows. Data travels in Apache Arrow when
the server supports it (``transfer="auto"``), in JSON otherwise; results are
the same either way. With ``show_progress``, a progress bar is shown while
fetching, then a one-line summary of where the time went; the same figures
are kept in ``last_timing``.

Failed requests (network errors, timeouts, 429 "too many requests", 5xx, a
response cut short) are retried ``retries`` times, waiting longer each time
(plus a random fraction of a second, so parallel workers do not all retry at
the same instant); each retry is logged as a warning by the
"webapi_data_access" logger. The plugin allows 4 concurrent requests per user
by default, so keep max_workers at 4 or below unless your administrator raised
that limit.
"""

import atexit
import itertools
import json
import logging
import os
import random
import secrets
import shutil
import sys
import threading
import time
import tomllib
from collections.abc import Callable, Iterable, Iterator, Sequence
from concurrent.futures import FIRST_COMPLETED, Future, ThreadPoolExecutor, wait
from contextlib import contextmanager
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any, Literal
from urllib.parse import quote

import pandas as pd
import pyarrow as pa
import pyarrow.compute as pc
import pyarrow.dataset as pads
import pyarrow.parquet as pq
import requests

try:
    from tqdm.auto import tqdm
except ImportError:  # progress bars are optional
    tqdm = None

# Limits enforced by the plugin.
MAX_BATCH_SIZE = 5_000
MAX_CONCEPT_IDS = 10_000

# Responses worth retrying: rate-limited, or a server/proxy failure.
_RETRY_STATUSES = {429, 500, 502, 503, 504}

ARROW_MEDIA_TYPE = "application/vnd.apache.arrow.stream"
_TABLE_KEY = b"data_access.table"  # schema metadata naming the table of an Arrow stream
_CONCEPTS_TABLE = "concepts"

# Parquet row groups are the unit read from disk at once: small ones let
# filtered reads of a download skip what they do not need.
_ROW_GROUP_ROWS = 65_536

log = logging.getLogger("webapi_data_access")

DEFAULT_BASE_URL = "https://omop.vital.quebec/WebAPI"
API_KEY_ENV = "WEBAPI_API_KEY"
BASE_URL_ENV = "WEBAPI_URL"
CONFIG_ENV = "WEBAPI_DATA_ACCESS_CONFIG"  # path of the config file, to use another one
DATA_DIR_ENV = "WEBAPI_DATA_ACCESS_DATA_DIR"  # where downloads go
DEFAULT_CONFIG_FILE = Path.home() / ".config" / "webapi_data_access.toml"

type Transfer = Literal["auto", "arrow", "json"]
type Tables = dict[str, pa.Table]
type Concepts = dict[int, str]

# Columns of person_events(), with their types.
EVENT_SCHEMA = pa.schema([
    ("person_id", pa.int64()),
    ("gender", pa.string()),
    ("year_of_birth", pa.int64()),
    ("domain", pa.string()),
    ("concept", pa.string()),
    ("concept_id", pa.int64()),
    ("start_date", pa.date32()),
    ("end_date", pa.date32()),
    ("value_number", pa.float64()),
    ("value_text", pa.string()),
    ("unit", pa.string()),
    ("type", pa.string()),
    ("source_value", pa.string()),
    ("visit_occurrence_id", pa.int64()),
])
EVENT_COLUMNS = EVENT_SCHEMA.names

# How each OMOP table becomes rows of person_events(). Columns ending in
# _concept_id are replaced by the concept's name. "number" and "text" list
# candidate columns: the first non-null one is used. Columns missing on a CDM
# version are treated as null.
_EVENT_SPECS: dict[str, dict[str, Any]] = {
    "observation_period": {
        "domain": "observation_period", "concept": None,
        "start": "observation_period_start_date", "end": "observation_period_end_date",
        "type": "period_type_concept_id",
    },
    "visit_occurrence": {
        "domain": "visit", "concept": "visit_concept_id",
        "start": "visit_start_date", "end": "visit_end_date",
        "type": "visit_type_concept_id", "source": "visit_source_value",
    },
    "visit_detail": {
        "domain": "visit_detail", "concept": "visit_detail_concept_id",
        "start": "visit_detail_start_date", "end": "visit_detail_end_date",
        "type": "visit_detail_type_concept_id", "source": "visit_detail_source_value",
    },
    "condition_occurrence": {
        "domain": "condition", "concept": "condition_concept_id",
        "start": "condition_start_date", "end": "condition_end_date",
        "text": ["condition_status_concept_id"],
        "type": "condition_type_concept_id", "source": "condition_source_value",
    },
    "drug_exposure": {
        "domain": "drug", "concept": "drug_concept_id",
        "start": "drug_exposure_start_date", "end": "drug_exposure_end_date",
        # quantity is the amount dispensed (e.g. 180 tablets), not a dose: no unit.
        "number": ["quantity"],
        "type": "drug_type_concept_id", "source": "drug_source_value",
    },
    "procedure_occurrence": {
        "domain": "procedure", "concept": "procedure_concept_id",
        "start": "procedure_date", "end": "procedure_end_date",
        "number": ["quantity"],
        "type": "procedure_type_concept_id", "source": "procedure_source_value",
    },
    "device_exposure": {
        "domain": "device", "concept": "device_concept_id",
        "start": "device_exposure_start_date", "end": "device_exposure_end_date",
        "number": ["quantity"], "unit": "unit_concept_id",
        "type": "device_type_concept_id", "source": "device_source_value",
    },
    "measurement": {
        "domain": "measurement", "concept": "measurement_concept_id",
        "start": "measurement_date",
        "number": ["value_as_number"], "text": ["value_as_concept_id", "value_source_value"],
        "unit": "unit_concept_id",
        "type": "measurement_type_concept_id", "source": "measurement_source_value",
    },
    "observation": {
        "domain": "observation", "concept": "observation_concept_id",
        "start": "observation_date",
        "number": ["value_as_number"], "text": ["value_as_string", "value_as_concept_id"],
        "unit": "unit_concept_id",
        "type": "observation_type_concept_id", "source": "observation_source_value",
    },
    "specimen": {
        "domain": "specimen", "concept": "specimen_concept_id",
        "start": "specimen_date",
        "number": ["quantity"], "unit": "unit_concept_id",
        "type": "specimen_type_concept_id", "source": "specimen_source_value",
    },
    "death": {
        "domain": "death", "concept": "cause_concept_id",
        "start": "death_date",
        "type": "death_type_concept_id", "source": "cause_source_value",
    },
    "note": {
        "domain": "note", "concept": "note_class_concept_id",
        "start": "note_date",
        "text": ["note_text"],
        "type": "note_type_concept_id", "source": "note_source_value",
    },
    "payer_plan_period": {
        "domain": "payer_plan", "concept": "payer_concept_id",
        "start": "payer_plan_period_start_date", "end": "payer_plan_period_end_date",
        "source": "payer_source_value",
    },
    "episode": {
        "domain": "episode", "concept": "episode_concept_id",
        "start": "episode_start_date", "end": "episode_end_date",
        "text": ["episode_object_concept_id"],
        "type": "episode_type_concept_id", "source": "episode_source_value",
    },
    # Eras are summaries derived from the tables above (opt-in, see _OPT_IN_CATEGORIES).
    "condition_era": {
        "domain": "condition_era", "concept": "condition_concept_id",
        "start": "condition_era_start_date", "end": "condition_era_end_date",
        "number": ["condition_occurrence_count"],
    },
    "drug_era": {
        "domain": "drug_era", "concept": "drug_concept_id",
        "start": "drug_era_start_date", "end": "drug_era_end_date",
        "number": ["drug_exposure_count"],
    },
    "dose_era": {
        "domain": "dose_era", "concept": "drug_concept_id",
        "start": "dose_era_start_date", "end": "dose_era_end_date",
        "number": ["dose_value"], "unit": "unit_concept_id",
    },
}

# What person_events(include=...) and load(include=...) accept: one category
# per OMOP table, named by the "domain" column of the result.
CATEGORIES: dict[str, str] = {spec["domain"]: table for table, spec in _EVENT_SPECS.items()}

# Categories left out unless asked for: note text is often larger than all the
# rest together, and eras are summaries derived from conditions and drugs.
_OPT_IN_CATEGORIES = {"note", "condition_era", "drug_era", "dose_era"}

# Everyday words for the categories. Plurals ending in "s" and spaces for
# underscores are accepted too ("observation periods").
_CATEGORY_ALIASES = {
    "diagnosis": "condition", "diagnoses": "condition",
    "medication": "drug", "medications": "drug", "prescriptions": "drug",
    "lab": "measurement", "lab results": "measurement", "vital signs": "measurement",
    "insurance": "payer_plan",
}


class WebApiDataAccessError(RuntimeError):
    """Raised when the WebAPI Data Access plugin returns an error or an unreadable response."""


class _IncompleteResponse(WebApiDataAccessError):
    """The response was cut short; the server failed while streaming it."""


@dataclass
class WebApiDataAccessConnection:
    """
    A connection to the WebAPI Data Access plugin. With no arguments, the API key and the
    server URL come from the environment (WEBAPI_API_KEY, WEBAPI_URL) or from
    the config file (see the module documentation), never from the notebook.

    transfer: "auto" (Arrow if the server supports it, else JSON), "arrow" (the
    same, but warns when the server answers JSON) or "json". Results do not
    depend on it; Arrow is faster.
    """

    # Kept out of repr(), so displaying the connection in a notebook does not
    # print the key. Prefer leaving it out: see the module documentation.
    api_key: str | None = field(default=None, repr=False)
    base_url: str | None = None
    # (connect, read): seconds to connect, then the longest wait for the next
    # bytes of a response. The server flushes after each table and stops any
    # single query after 300 s, so a longer silence means a hung request.
    timeout: float | tuple[float, float] = (10, 360)
    retries: int = 3
    max_workers: int = 4
    batch_size: int = 500
    show_progress: bool = True
    transfer: Transfer = "auto"

    _local: threading.local = field(default_factory=threading.local, init=False, repr=False)
    _sessions: list[requests.Session] = field(default_factory=list, init=False, repr=False)
    _sessions_lock: threading.Lock = field(default_factory=threading.Lock, init=False, repr=False)
    _stats: "_Stats | None" = field(default=None, init=False, repr=False)
    _warned_json: bool = field(default=False, init=False, repr=False)
    # Figures of the last data call (person_events, person_data, download...).
    last_timing: dict[str, Any] = field(default_factory=dict, init=False, repr=False)

    def __post_init__(self) -> None:
        if not self.api_key or not self.base_url:
            config = read_config()
            self.api_key = self.api_key or os.environ.get(API_KEY_ENV) or config.get("api_key")
            self.base_url = (self.base_url or os.environ.get(BASE_URL_ENV)
                             or config.get("base_url") or DEFAULT_BASE_URL)
        self.base_url = self.base_url.rstrip("/")
        if not self.api_key:
            raise ValueError(
                f"No API key found. Set the {API_KEY_ENV} environment variable, or put "
                f'api_key = "..." in {config_path()} (readable only by you: chmod 600). '
                "Do not write the key in a notebook."
            )
        if self.max_workers < 1:
            raise ValueError("max_workers must be at least 1.")
        if self.retries < 0:
            raise ValueError("retries must be zero or greater.")
        if not 1 <= self.batch_size <= MAX_BATCH_SIZE:
            raise ValueError(f"batch_size must be between 1 and {MAX_BATCH_SIZE}.")
        if self.transfer not in ("auto", "arrow", "json"):
            raise ValueError('transfer must be "auto", "arrow" or "json".')

    # ------------------------------------------------------------------ discovery

    def sources(self) -> list[dict[str, Any]]:
        """Sources whose data you can read."""
        return self._get_json("sources")

    def tables(self, source_key: str) -> dict[str, list[str]]:
        """Tables present on a source: {"cdm": [...], "vocabulary": [...], "results": [...]}."""
        return self._get_json(f"{quote(source_key, safe='')}/tables")

    def person_ids(self, source_key: str, cohort_id: int | None = None) -> list[int]:
        """Every person id in the CDM, or the members of a generated cohort."""
        params = {"cohortId": cohort_id} if cohort_id is not None else None
        return self._get_json(f"{quote(source_key, safe='')}/person-ids", params=params)

    def cohort_counts(self, source_key: str) -> dict[str, Any]:
        """
        How many persons the source holds, and how many each cohort generated
        on it holds: {"persons": 120000, "cohorts": {42: 1284, ...}}. A cohort
        never generated on this source is absent. Counts only.
        """
        answer = self._get_json(f"{quote(source_key, safe='')}/cohort-counts")
        return {"persons": int(answer["persons"]),
                "cohorts": {int(c["id"]): int(c["persons"]) for c in answer.get("cohorts", [])}}

    def concept_names(self, source_key: str, concept_ids: Iterable[int]) -> Concepts:
        """Names of the given concept ids."""
        path = f"{quote(source_key, safe='')}/concepts"
        names: Concepts = {}
        for chunk in itertools.batched(sorted(set(concept_ids)), MAX_CONCEPT_IDS):
            answer = self._request("POST", path, _parse_json, json=chunk,
                                   headers={"Accept": "application/json"})
            names.update({int(k): v for k, v in answer.items()})
        return names

    # ------------------------------------------------------------------ person data, in memory

    def person_events(
        self,
        source_key: str,
        person_ids: Iterable[int] | None = None,
        *,
        cohort_id: int | None = None,
        include: str | Iterable[str] | None = None,
    ) -> pd.DataFrame:
        """
        Everything recorded for the given persons (or a cohort, or every
        person) as ONE flat table, one row per event, sorted by person and
        date. No OMOP knowledge needed: codes are already replaced by names.

        Columns (EVENT_COLUMNS):
          person_id, gender, year_of_birth  who
          domain        what kind of event: visit, condition, drug, procedure,
                        measurement, observation, device, specimen, death,
                        note, observation_period, payer_plan, episode
          concept       what it is, e.g. "Type 2 diabetes mellitus"
          concept_id    the OMOP code for it, to group or join on
          start_date, end_date
          value_number  a number: a lab result, a drug quantity, ...
          value_text    a value in words: a coded result ("Positive"), an
                        answer, a note's text, ...
          unit          the unit of value_number, e.g. "millimeter mercury column"
          type          where the record comes from, e.g. "EHR"
          source_value  the original code or text in the source system
          visit_occurrence_id  the visit the event belongs to, if any

        Columns that do not apply to a domain are empty (<NA>).

        include chooses the categories (domains) to fetch, e.g.
        ["diagnoses", "medications", "labs"]; see CATEGORIES. By default,
        everything except notes and eras (summaries derived from conditions
        and drugs); "all" fetches everything.
        """
        with self._measure(source_key):
            parts = [events for _, events in self.iter_events(source_key, person_ids, cohort_id, include)]
            with self._timed("processing_s"):
                events = pa.concat_tables(parts) if parts else EVENT_SCHEMA.empty_table()
                return sort_events(events).to_pandas(types_mapper=pd.ArrowDtype)

    def person_data(
        self,
        source_key: str,
        person_ids: Iterable[int] | None = None,
        *,
        cohort_id: int | None = None,
        tables: Sequence[str] | None = None,
        human_readable: bool = False,
    ) -> dict[str, pd.DataFrame]:
        """
        The person-level OMOP tables of the given persons (or a cohort, or
        every person), as {table name: DataFrame}. Rows are not in any
        particular order.

        With human_readable, every x_concept_id column becomes x_concept and
        holds the concept's name instead of its id ("gender_concept": "MALE").
        """
        parts: dict[str, list[pa.Table]] = {}
        with self._measure(source_key):
            for _, batch, concepts in self.iter_raw_batches(source_key, person_ids, cohort_id, tables):
                with self._timed("processing_s"):
                    for name, table in batch.items():
                        parts.setdefault(name, []).append(
                            humanize(table, concepts) if human_readable else table)
            with self._timed("processing_s"):
                return {name: _concat(pieces).to_pandas(types_mapper=pd.ArrowDtype) for name, pieces in parts.items()}

    # ------------------------------------------------------------------ person data, to disk

    def download(
        self,
        source_key: str,
        person_ids: Iterable[int] | None = None,
        *,
        cohort_id: int | None = None,
        include: str | Iterable[str] | None = None,
        keep: bool = False,
        folder: str | Path | None = None,
    ) -> "Download":
        """
        Like person_events, but written to Parquet files on disk as the data
        arrives, so it never has to fit in memory. Returns a Download to read
        it back from; see Download for keep and folder.
        """
        with DownloadFolder.create(source_key, keep, folder) as target, self._measure(source_key):
            for position, events in self.iter_events(source_key, person_ids, cohort_id, include):
                with self._timed("processing_s"):
                    target.write("events", sort_events(events), position)
            target.write("events", EVENT_SCHEMA.empty_table())  # so an empty result is readable
        return target.finish({"source": source_key, "cohort_id": cohort_id, "kind": "events"})

    def download_tables(
        self,
        source_key: str,
        person_ids: Iterable[int] | None = None,
        *,
        cohort_id: int | None = None,
        tables: Sequence[str] | None = None,
        human_readable: bool = False,
        keep: bool = False,
        folder: str | Path | None = None,
    ) -> "Download":
        """
        Like person_data, but each OMOP table is written to Parquet files on
        disk as the data arrives. Open one with data.dataset("measurement").
        """
        with DownloadFolder.create(source_key, keep, folder) as target, self._measure(source_key):
            for position, batch, concepts in self.iter_raw_batches(source_key, person_ids, cohort_id, tables):
                with self._timed("processing_s"):
                    for name, table in batch.items():
                        target.write(name, humanize(table, concepts) if human_readable else table, position)
        return target.finish({"source": source_key, "cohort_id": cohort_id, "kind": "tables"})

    # ------------------------------------------------------------------ shared tables

    def table(
        self,
        source_key: str,
        table_name: str,
        *,
        max_rows: int | None = None,
        page_size: int = 100_000,
        human_readable: bool = False,
    ) -> pd.DataFrame:
        """
        Any allowlisted table (vocabulary, care_site, ...), read page by page.
        For person-level data, person_data is much faster. human_readable works
        as in person_data.
        """
        pages: list[pa.Table] = []
        progress = self._progress(max_rows, f"{source_key}.{table_name}", "row")
        try:
            for page in self.iter_table_pages(source_key, table_name, max_rows=max_rows,
                                              page_size=page_size):
                pages.append(page)
                progress.update(page.num_rows)
        finally:
            progress.close()

        if not pages:
            return pd.DataFrame()
        result = _concat(pages)
        if human_readable:
            ids: set[int] = set()
            for name in result.column_names:
                if name.endswith("_concept_id"):
                    ids.update(i for i in pc.unique(result[name]).to_pylist() if i is not None)
            result = humanize(result, self.concept_names(source_key, ids))
        return result.to_pandas(types_mapper=pd.ArrowDtype)

    def iter_table_pages(
        self,
        source_key: str,
        table_name: str,
        *,
        max_rows: int | None = None,
        page_size: int = 100_000,
    ) -> Iterator[pa.Table]:
        """
        An allowlisted table one page at a time, as Arrow tables, in a stable
        order: to process or store a table larger than memory. Nothing is
        yielded for a table absent from the source.
        """
        path = f"{quote(source_key, safe='')}/tables/{quote(table_name, safe='')}"
        offset = 0
        while max_rows is None or offset < max_rows:
            limit = page_size if max_rows is None else min(page_size, max_rows - offset)
            tables, _ = self._request("GET", path, self._parse_tables,
                                      params={"limit": limit, "offset": offset},
                                      headers=self._accept_tables())
            page = next(iter(tables.values()), None)
            if page is None or (page.num_rows == 0 and offset > 0):
                return  # an empty page only for an empty table, to give its columns
            yield page
            offset += page.num_rows
            if page.num_rows < limit:
                return

    # ------------------------------------------------------------------ WebAPI itself

    def cohort_definitions(self) -> list[dict[str, Any]]:
        """
        The cohort definitions defined in WebAPI (Atlas), as [{"id": ..., "name": ...}],
        by id. This is WebAPI's own /cohortdefinition endpoint, not the
        plugin's: it needs the ordinary permission to list cohort definitions.
        """
        answer = self._request("GET", "cohortdefinition", _parse_json,
                               headers={"Accept": "application/json"}, plugin=False)
        return sorted(({"id": int(c["id"]), "name": c.get("name") or ""} for c in answer
                       if isinstance(c, dict) and "id" in c), key=lambda c: c["id"])

    # ------------------------------------------------------------------ plumbing

    def close(self) -> None:
        """Close every HTTP session opened by this connection, worker threads' included."""
        with self._sessions_lock:
            sessions, self._sessions = self._sessions, []
        for session in sessions:
            session.close()
        self._local = threading.local()

    def __enter__(self) -> "WebApiDataAccessConnection":
        return self

    def __exit__(self, *exc_info: object) -> None:
        self.close()

    def iter_events(
        self,
        source_key: str,
        person_ids: Iterable[int] | None,
        cohort_id: int | None,
        include: str | Iterable[str] | None,
    ) -> Iterator[tuple[int, pa.Table]]:
        """person_events rows, one flattened batch of persons at a time: (batch position, rows)."""
        categories = resolve_categories(include)
        tables = [t for t, spec in _EVENT_SPECS.items() if spec["domain"] in categories]
        for position, batch, concepts in self.iter_raw_batches(
                source_key, person_ids, cohort_id, ["person", *tables]):
            with self._timed("processing_s"):
                events = _flatten(batch, concepts)
            yield position, events

    def iter_raw_batches(
        self,
        source_key: str,
        person_ids: Iterable[int] | None,
        cohort_id: int | None,
        tables: Sequence[str] | None,
    ) -> Iterator[tuple[int, Tables, Concepts]]:
        """
        The plugin's person-data, one batch of persons at a time as it
        completes, as (batch position, tables, concept names).
        """
        if person_ids is not None and cohort_id is not None:
            raise ValueError("Give person_ids or cohort_id, not both.")
        with self._measure(source_key) as stats:
            ids = (
                list(dict.fromkeys(int(i) for i in person_ids))
                if person_ids is not None
                else self.person_ids(source_key, cohort_id)
            )
            stats.add(persons=len(ids))
            batches = list(enumerate(itertools.batched(ids, self.batch_size)))
            path = f"{quote(source_key, safe='')}/person-data"

            def fetch(item: tuple[int, tuple[int, ...]]) -> tuple[int, Tables, Concepts]:
                position, batch = item
                body = {"personIds": batch, "tables": list(tables or []), "conceptNames": True}
                tables_, concepts = self._request("POST", path, self._parse_tables, json=body,
                                                  headers=self._accept_tables())
                return position, tables_, concepts

            progress = self._progress(len(batches), f"{source_key}: {len(ids)} persons", "batch")
            try:
                for result in self._parallel(fetch, batches):
                    stats.add(rows=sum(t.num_rows for t in result[1].values()))
                    progress.update(1)
                    yield result
            finally:
                progress.close()

    @property
    def _session(self) -> requests.Session:
        # requests.Session is not thread-safe: one per thread.
        session = getattr(self._local, "session", None)
        if session is None:
            session = requests.Session()
            # requests already sends "Accept-Encoding: gzip" and decompresses the response.
            session.headers["X-API-KEY"] = self.api_key
            self._local.session = session
            with self._sessions_lock:
                self._sessions.append(session)
        return session

    def _accept_tables(self) -> dict[str, str]:
        if self.transfer == "json":
            return {"Accept": "application/json"}
        return {"Accept": f"{ARROW_MEDIA_TYPE}, application/json;q=0.5"}

    def _get_json(self, path: str, params: dict[str, Any] | None = None) -> Any:
        return self._request("GET", path, _parse_json, params=params,
                             headers={"Accept": "application/json"})

    def _parse_tables(self, response: requests.Response) -> tuple[Tables, Concepts]:
        """Tables and concept names from a table or person-data response, Arrow or JSON."""
        if response.headers.get("Content-Type", "").startswith(ARROW_MEDIA_TYPE):
            return _parse_arrow(response.content)
        if self.transfer == "arrow" and not self._warned_json:
            self._warned_json = True
            log.warning("The server answered in JSON, not Arrow: Arrow is disabled on the server "
                        "(see the plugin README). Results are the same, only slower.")
        return _parse_json_tables(_parse_json(response))

    def _request(self, method: str, path: str, parse: Callable[[requests.Response], Any],
                 plugin: bool = True, **kwargs: Any) -> Any:
        """
        Send a request and parse its response, retrying failures that may be
        temporary. path is under the plugin's /data-access/, or under WebAPI's
        root with plugin=False.
        """
        url = f"{self.base_url}/data-access/{path}" if plugin else f"{self.base_url}/{path}"
        stats = self._stats or _Stats()  # figures outside a measured call are dropped
        for attempt in range(self.retries + 1):
            retry_after = None
            try:
                start = time.perf_counter()
                response = self._session.request(method, url, timeout=self.timeout, **kwargs)
                received = time.perf_counter()
                stats.add(requests=1, waiting_s=received - start, bytes=len(response.content))
                if response.status_code not in _RETRY_STATUSES:
                    if not response.ok:
                        raise WebApiDataAccessError(_error_message(response))
                    payload = parse(response)
                    stats.add(parsing_s=time.perf_counter() - received)
                    return payload
                error: Exception = WebApiDataAccessError(_error_message(response))
                retry_after = response.headers.get("Retry-After")
            except (
                requests.ConnectionError,
                requests.Timeout,
                requests.exceptions.ChunkedEncodingError,
                requests.exceptions.ContentDecodingError,
                _IncompleteResponse,
            ) as exc:
                error = exc

            if attempt == self.retries:
                if isinstance(error, WebApiDataAccessError):
                    raise error
                raise WebApiDataAccessError(f"{method} {path} failed: {error}") from error

            delay = min(60.0, 2.0 ** attempt) + random.uniform(0, 1)
            if retry_after and retry_after.isdigit():
                delay = max(delay, float(retry_after))
            log.warning("%s %s failed (%s); retry %d/%d in %.0f s",
                        method, path, error, attempt + 1, self.retries, delay)
            stats.add(retries=1)
            time.sleep(delay)

    @contextmanager
    def _measure(self, source_key: str) -> Iterator["_Stats"]:
        """
        Collect timing figures for one public call. Nested calls add to the
        outermost one, which publishes them in last_timing and, with
        show_progress, prints a summary.
        """
        if self._stats is not None:
            yield self._stats
            return
        stats = self._stats = _Stats()
        start = time.perf_counter()
        try:
            yield stats
        finally:
            self._stats = None
            self.last_timing = stats.as_dict(total_s=time.perf_counter() - start)
        if self.show_progress:
            print(_timing_summary(source_key, self.last_timing), file=sys.stderr)

    @contextmanager
    def _timed(self, name: str) -> Iterator[None]:
        start = time.perf_counter()
        try:
            yield
        finally:
            if self._stats is not None:
                self._stats.add(**{name: time.perf_counter() - start})

    def _parallel[T, R](self, fn: Callable[[T], R], items: Sequence[T]) -> Iterator[R]:
        """Run fn over items on the thread pool, at most max_workers * 2 in flight."""
        todo = iter(items)
        with ThreadPoolExecutor(max_workers=self.max_workers) as pool:
            pending: set[Future[R]] = {
                pool.submit(fn, item) for item in itertools.islice(todo, self.max_workers * 2)
            }
            try:
                while pending:
                    done, pending = wait(pending, return_when=FIRST_COMPLETED)
                    for future in done:
                        yield future.result()
                        for item in itertools.islice(todo, 1):
                            pending.add(pool.submit(fn, item))
            finally:
                for future in pending:
                    future.cancel()

    def _progress(self, total: int | None, desc: str, unit: str) -> Any:
        if tqdm is None or not self.show_progress:
            return _NoProgress()
        return tqdm(total=total, desc=desc, unit=f" {unit}")


# ---------------------------------------------------------------------- module-level shortcuts

def load(
    cohort: int | None = None,
    *,
    persons: Iterable[int] | None = None,
    include: str | Iterable[str] | None = None,
    source: str | None = None,
    **connection_options: Any,
) -> pd.DataFrame:
    """
    Everything recorded for a cohort (or the given persons) as one flat
    DataFrame, one row per event, codes replaced by names. See person_events
    for the columns.

        events = load(cohort=42, include=["diagnoses", "medications", "labs"])

    include: what to fetch, in plain words; see CATEGORIES. By default
    everything except notes and eras; "all" for everything.
    source: the data source's key. Can be left out when you have access to
    only one source.
    connection_options: passed on to WebApiDataAccessConnection (max_workers, ...).
    The API key is read from the environment or the config file, never given
    here.
    """
    with _connect_for(cohort, persons, connection_options) as client:
        return client.person_events(_pick_source(client, source), persons,
                                    cohort_id=cohort, include=include)


def download(
    cohort: int | None = None,
    *,
    persons: Iterable[int] | None = None,
    include: str | Iterable[str] | None = None,
    source: str | None = None,
    keep: bool = False,
    folder: str | Path | None = None,
    **connection_options: Any,
) -> "Download":
    """
    Like load(), but the data is written to Parquet files on disk as it
    arrives, so it never has to fit in memory. Read back what you need:

        data = download(cohort=42)
        events = data.dataset()     # a pyarrow dataset: nothing loaded yet
        bp = events.to_table(filter=ds.field("concept") == "Systolic blood pressure")

    The files are deleted when the Python session ends, unless keep=True.
    See Download.
    """
    with _connect_for(cohort, persons, connection_options) as client:
        return client.download(_pick_source(client, source), persons, cohort_id=cohort,
                               include=include, keep=keep, folder=folder)


def open_download(folder: str | Path) -> "Download":
    """Open a download kept with keep=True, in a later session."""
    return Download(Path(folder).expanduser())


def _connect_for(cohort: int | None, persons: Iterable[int] | None,
                 connection_options: dict[str, Any]) -> WebApiDataAccessConnection:
    if "api_key" in connection_options:
        raise ValueError(
            f"Do not pass the API key in code: set the {API_KEY_ENV} environment "
            f"variable or put it in {config_path()}."
        )
    if cohort is None and persons is None:
        raise ValueError("Give a cohort id (cohort=42) or a list of person ids (persons=[...]).")
    return WebApiDataAccessConnection(**connection_options)


def _pick_source(client: WebApiDataAccessConnection, source: str | None) -> str:
    if source is not None:
        return source
    available = client.sources()
    if len(available) != 1:
        keys = ", ".join(s["sourceKey"] for s in available) or "none"
        raise ValueError(f"Choose a source with source=...; yours: {keys}.")
    return available[0]["sourceKey"]


# ---------------------------------------------------------------------- downloads on disk

class Download:
    """
    Data downloaded to disk as Parquet files. Open a table with dataset(): a
    pyarrow dataset, read only when and as far as you ask.

        events = data.dataset()                                  # nothing loaded yet
        events.head(10)                                          # the first rows
        labs = events.to_table(filter=ds.field("domain") == "measurement",
                               columns=["person_id", "concept", "value_number"])
        labs.to_pandas(types_mapper=pd.ArrowDtype)               # as pandas, without a copy

    A download made by download() has a single table, "events" (the
    person_events columns); one made by download_tables() has one table per
    OMOP table: name it, e.g. data.dataset("measurement").

    Lifetime: unless downloaded with keep=True, the files are deleted when the
    Python session ends (kernel shutdown or restart). If the session crashed,
    they are deleted the next time a download starts. Downloads with keep=True
    stay until data.delete(); reopen them with open_download(path). The files
    hold patient-level data: they are created readable only by you; keep them
    on this machine.
    """

    def __init__(self, path: Path) -> None:
        self.path = path
        try:
            self.info = json.loads((path / DownloadFolder.INFO_FILE).read_text())
        except FileNotFoundError:
            raise ValueError(f"{path} is not a WebAPI Data Access download.") from None

    @property
    def tables(self) -> list[str]:
        """The tables in this download."""
        return sorted(p.name for p in self.path.iterdir() if p.is_dir())

    @property
    def kept(self) -> bool:
        return bool(self.info.get("keep"))

    def delete(self) -> None:
        """Delete the downloaded files now."""
        shutil.rmtree(self.path, ignore_errors=True)

    def __repr__(self) -> str:
        if not self.path.exists():
            return f"Download({str(self.path)!r}, deleted)"
        size = sum(f.stat().st_size for f in self.path.rglob("*.parquet"))
        lifetime = "kept" if self.kept else "deleted when this session ends"
        return f"Download({str(self.path)!r}, tables={self.tables}, {size / 1e6:,.1f} MB, {lifetime})"

    def dataset(self, table: str | None = None) -> pads.Dataset:
        """
        A table of this download as a pyarrow dataset: nothing is read until
        you ask (to_table, head, to_batches, count_rows...). table may be left
        out when the download has a single table.
        """
        if not self.path.exists():
            raise ValueError(f"{self.path} was deleted.")
        tables = self.tables
        if table is None:
            if len(tables) != 1:
                raise ValueError(f"Choose a table: {', '.join(tables)}.")
            table = tables[0]
        elif table not in tables:
            raise ValueError(f"No table {table!r} in this download; it has: {', '.join(tables)}.")
        files = sorted(str(f) for f in (self.path / table).glob("*.parquet"))
        # Parts written from JSON can differ slightly in type (an all-empty
        # column, integers vs decimals): read them all with a common schema.
        schema = pa.unify_schemas([pq.read_schema(f) for f in files], promote_options="permissive")
        return pads.dataset(files, schema=schema, format="parquet")


class DownloadFolder:
    """Writes a download: one folder per table, one Parquet file per batch."""

    INFO_FILE = "download.json"
    _session_dir: Path | None = None
    _lock = threading.Lock()

    def __init__(self, path: Path, keep: bool) -> None:
        self.path = path
        self.keep = keep
        self.parts: dict[str, int] = {}

    @classmethod
    def create(cls, source_key: str, keep: bool, folder: str | Path | None) -> "DownloadFolder":
        stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
        name = f"{_safe_name(source_key)}-{stamp}-{secrets.token_hex(3)}"
        if folder is not None:
            path = Path(folder).expanduser()
            if path.exists() and any(path.iterdir()):
                raise ValueError(f"{path} is not empty: choose a new or empty folder.")
        elif keep:
            path = data_dir() / "kept" / name
        else:
            path = cls._session() / name
        _private_dir(path)
        # In case the folder is inside a git repository: never commit patient data.
        (path / ".gitignore").write_text("*\n")
        if folder is not None and not keep:
            atexit.register(shutil.rmtree, path, True)
        return cls(path, keep)

    def __enter__(self) -> "DownloadFolder":
        return self

    def __exit__(self, exc_type: type | None, *rest: object) -> None:
        if exc_type is not None:  # a failed download: do not leave half of it behind
            shutil.rmtree(self.path, ignore_errors=True)

    @classmethod
    def _session(cls) -> Path:
        """This process's folder for session-only downloads, removed when it exits."""
        with cls._lock:
            if cls._session_dir is None:
                base = data_dir()
                _remove_abandoned_sessions(base)
                cls._session_dir = base / f"session-{os.getpid()}-{secrets.token_hex(4)}"
                _private_dir(cls._session_dir)
                atexit.register(shutil.rmtree, cls._session_dir, True)
            return cls._session_dir

    def write(self, table: str, data: pa.Table, position: int | None = None) -> None:
        """
        Write one batch. Files are named by batch position, not arrival order,
        so reading them back in name order follows the order of the persons.
        """
        if data.num_rows == 0 and self.parts.get(table):
            return  # empty parts are only needed when there is nothing else
        self.parts[table] = self.parts.get(table, 0) + 1
        folder = self.path / table
        folder.mkdir(exist_ok=True)
        name = f"part-{position:06d}" if position is not None else "part-empty"
        pq.write_table(data, folder / f"{name}.parquet", compression="zstd",
                       row_group_size=_ROW_GROUP_ROWS)

    def finish(self, info: dict[str, Any]) -> Download:
        info = {**info, "keep": self.keep, "created": datetime.now().isoformat(timespec="seconds")}
        (self.path / self.INFO_FILE).write_text(json.dumps(info, indent=2))
        return Download(self.path)


def data_dir() -> Path:
    configured = os.environ.get(DATA_DIR_ENV) or read_config().get("data_dir")
    if configured:
        return Path(configured).expanduser()
    cache = Path(os.environ.get("XDG_CACHE_HOME") or Path.home() / ".cache")
    return cache / "webapi_data_access"


def _private_dir(path: Path) -> None:
    """Create path and any missing parents, readable only by this user."""
    path.mkdir(mode=0o700, parents=True, exist_ok=True)
    if os.name == "posix":
        path.chmod(0o700)


def _remove_abandoned_sessions(base: Path) -> None:
    """Delete session folders left by Python processes that no longer run (a crash, a kill)."""
    if os.name != "posix" or not base.exists():
        return  # on Windows, only the cleanup at exit applies
    for folder in base.glob("session-*"):
        try:
            pid = int(folder.name.split("-")[1])
        except (IndexError, ValueError):
            continue
        if not _process_running(pid):
            log.info("Deleting %s, left by a session that ended without cleaning up.", folder)
            shutil.rmtree(folder, ignore_errors=True)


def _process_running(pid: int) -> bool:
    try:
        os.kill(pid, 0)  # signal 0 only checks that the process exists
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def _safe_name(text: str) -> str:
    return "".join(c if c.isalnum() or c in "-_" else "_" for c in text) or "source"


# ---------------------------------------------------------------------- data conversion

def _parse_json(response: requests.Response) -> Any:
    try:
        return response.json()
    except ValueError as exc:
        # Responses are streamed: a server error after the first bytes leaves a truncated body.
        raise _IncompleteResponse(
            "WebAPI Data Access returned incomplete JSON; the query probably failed on the server "
            "(see the WebAPI log)."
        ) from exc


def _parse_arrow(body: bytes) -> tuple[Tables, Concepts]:
    """One Arrow stream per table, one after the other; see the plugin's ArrowTableResponseWriter."""
    tables: Tables = {}
    concepts: Concepts = {}
    reader = pa.BufferReader(body)
    try:
        while reader.tell() < reader.size():
            table = pa.ipc.open_stream(reader).read_all()
            name = (table.schema.metadata or {}).get(_TABLE_KEY, b"").decode()
            table = table.replace_schema_metadata(None)
            if name == _CONCEPTS_TABLE:
                concepts = dict(zip(table["concept_id"].to_pylist(), table["concept_name"].to_pylist()))
            else:
                tables[name] = table
    except (pa.ArrowInvalid, OSError) as exc:
        raise _IncompleteResponse(
            "WebAPI Data Access returned incomplete Arrow data; the query probably failed on the server "
            "(see the WebAPI log)."
        ) from exc
    return tables, concepts


def _parse_json_tables(payload: dict[str, Any]) -> tuple[Tables, Concepts]:
    """The JSON layout, as Arrow tables with the same types as the Arrow layout where possible."""
    if "columns" in payload:  # a single table
        return {"table": _table_from_json(payload)}, {}
    tables = {name: _table_from_json(t) for name, t in payload["tables"].items()}
    concepts = {int(k): v for k, v in payload.get("concepts", {}).items()}
    return tables, concepts


def _table_from_json(table: dict[str, list[Any]]) -> pa.Table:
    columns = table["columns"]
    values = list(zip(*table["rows"])) if table["rows"] else [() for _ in columns]
    arrays = []
    for name, column in zip(columns, values):
        array = pa.array(column)
        if pa.types.is_string(array.type) or pa.types.is_null(array.type):
            if name.endswith("_date"):
                array = array.cast(pa.date32())
            elif name.endswith("_datetime"):
                array = _cast_or_keep(array, pa.timestamp("us"))
        arrays.append(array)
    return pa.table(arrays, names=columns)


def _cast_or_keep(array: pa.Array, type_: pa.DataType) -> pa.Array:
    try:
        return array.cast(type_)
    except pa.ArrowInvalid:  # e.g. a time zone offset: keep the text
        return array


def _names(ids: pa.ChunkedArray | pa.Array, concepts: Concepts) -> pa.Array:
    """Concept ids replaced by their names (null when unknown)."""
    if not concepts or pa.types.is_null(ids.type):
        return pa.nulls(len(ids), pa.string())
    keys = pa.array(list(concepts.keys()), pa.int64())
    names = pa.array(list(concepts.values()), pa.string())
    return pc.take(names, pc.index_in(ids.cast(pa.int64()), value_set=keys))


def humanize(table: pa.Table, concepts: Concepts) -> pa.Table:
    """Replace every x_concept_id column by x_concept, holding the concept's name."""
    for i, name in enumerate(table.column_names):
        if name.endswith("_concept_id"):
            table = table.set_column(i, name.removesuffix("_id"), _names(table[name], concepts))
    return table


def _flatten(tables: Tables, concepts: Concepts) -> pa.Table:
    """One batch of OMOP tables as person_events rows (EVENT_SCHEMA)."""
    person = tables.get("person")
    if person is not None and person.num_rows:
        person_ids = person["person_id"].cast(pa.int64())
        genders = _names(person["gender_concept_id"], concepts)
        births = person["year_of_birth"].cast(pa.int64())
    else:
        person_ids = genders = births = None

    parts = []
    for table_name, spec in _EVENT_SPECS.items():
        table = tables.get(table_name)
        if table is None or table.num_rows == 0:
            continue
        n = table.num_rows

        def column(name: str | None, type_: pa.DataType) -> pa.Array:
            if name is None or name not in table.column_names:
                return pa.nulls(n, type_)
            if name.endswith("_concept_id") and type_ == pa.string():
                return _names(table[name], concepts)
            values = table[name]
            if pa.types.is_null(values.type):
                return pa.nulls(n, type_)
            return values.cast(type_)

        def first_of(names: list[str], type_: pa.DataType) -> pa.Array:
            candidates = [column(c, type_) for c in names]
            if not candidates:
                return pa.nulls(n, type_)
            return candidates[0] if len(candidates) == 1 else pc.coalesce(*candidates)

        ids = column("person_id", pa.int64())
        if person_ids is not None:
            where = pc.index_in(ids, value_set=person_ids)
            gender, birth = pc.take(genders, where), pc.take(births, where)
        else:
            gender, birth = pa.nulls(n, pa.string()), pa.nulls(n, pa.int64())

        parts.append(pa.table([
            ids, gender, birth,
            pa.array([spec["domain"]] * n, pa.string()),
            column(spec["concept"], pa.string()),
            column(spec["concept"], pa.int64()),
            column(spec.get("start"), pa.date32()),
            column(spec.get("end"), pa.date32()),
            first_of(spec.get("number", []), pa.float64()),
            first_of(spec.get("text", []), pa.string()),
            column(spec.get("unit"), pa.string()),
            column(spec.get("type"), pa.string()),
            column(spec.get("source"), pa.string()),
            column("visit_occurrence_id", pa.int64()),
        ], schema=EVENT_SCHEMA))

    return pa.concat_tables(parts) if parts else EVENT_SCHEMA.empty_table()


def sort_events(events: pa.Table) -> pa.Table:
    return events.sort_by([("person_id", "ascending"), ("start_date", "ascending"),
                           ("domain", "ascending")])


def _concat(tables: list[pa.Table]) -> pa.Table:
    # Batches read from JSON can differ slightly in type (an all-empty column): promote.
    return pa.concat_tables(tables, promote_options="permissive")


# ---------------------------------------------------------------------- timing

class _NoProgress:
    def update(self, n: int) -> None:
        pass

    def close(self) -> None:
        pass


class _Stats:
    """Counters shared by the worker threads of one call."""

    _FIELDS = ("persons", "rows", "requests", "retries", "bytes",
               "waiting_s", "parsing_s", "processing_s")

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self._values: dict[str, float] = dict.fromkeys(self._FIELDS, 0)

    def add(self, **amounts: float) -> None:
        with self._lock:
            for name, amount in amounts.items():
                self._values[name] += amount

    def as_dict(self, total_s: float) -> dict[str, Any]:
        with self._lock:
            return {"total_s": total_s, **self._values}


def _timing_summary(source_key: str, t: dict[str, Any]) -> str:
    """
    One line saying where the time went. waiting_s is summed over the parallel
    requests and covers the database and the download; reading the responses
    and processing them run in this Python process.
    """
    return (
        f"{source_key}: {t['persons']:,} persons, {t['rows']:,} rows received in {t['total_s']:.1f} s. "
        f"{t['requests']:,} requests ({t['retries']:,} retried), {t['bytes'] / 1e6:,.1f} MB. "
        f"Server and download {t['waiting_s']:.1f} s (added up over the parallel requests), "
        f"reading responses {t['parsing_s']:.1f} s, processing {t['processing_s']:.1f} s."
    )


# ---------------------------------------------------------------------- configuration

def config_path() -> Path:
    return Path(os.environ.get(CONFIG_ENV) or DEFAULT_CONFIG_FILE).expanduser()


def read_config() -> dict[str, Any]:
    """The config file's settings, or {} if there is none."""
    path = config_path()
    try:
        with path.open("rb") as f:
            config = tomllib.load(f)
    except FileNotFoundError:
        return {}
    except tomllib.TOMLDecodeError as exc:
        raise ValueError(f"{path} is not valid TOML: {exc}") from exc
    if os.name == "posix" and "api_key" in config and path.stat().st_mode & 0o077:
        log.warning("%s holds an API key but other users can read it; run: chmod 600 %s",
                    path, path)
    return config


def resolve_categories(include: str | Iterable[str] | None) -> set[str]:
    """The categories (domains) named by include; see CATEGORIES."""
    if include is None:
        return set(CATEGORIES) - _OPT_IN_CATEGORIES
    if isinstance(include, str):
        include = [include]
    lookup = {name.replace("_", " "): name for name in CATEGORIES} | _CATEGORY_ALIASES
    chosen: set[str] = set()
    for word in include:
        key = " ".join(word.lower().replace("_", " ").split())
        if key == "all":
            return set(CATEGORIES)
        name = lookup.get(key) or lookup.get(key.removesuffix("s"))
        if name is None:
            known = ", ".join(sorted({*CATEGORIES, *_CATEGORY_ALIASES}))
            raise ValueError(f"Unknown category {word!r}. Known: all, {known}.")
        chosen.add(name)
    return chosen


def _error_message(response: requests.Response) -> str:
    try:
        payload = response.json()
        message = payload.get("message", response.text) if isinstance(payload, dict) else response.text
    except ValueError:
        message = response.text
    return f"WebAPI Data Access error ({response.status_code}): {message}"
