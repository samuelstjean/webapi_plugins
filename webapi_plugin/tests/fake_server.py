"""
A fake WebAPI Data Access plugin for testing the Python client without WebAPI.

It serves a tiny made-up CDM in both of the plugin's formats: Arrow (one IPC
stream per table, named in the schema metadata, then a "concepts" stream) when
the client accepts it, JSON otherwise. Column types follow the plugin's
ArrowTableResponseWriter: BIGINT -> int64, INTEGER -> int32, NUMERIC -> float64,
DATE -> date32, text -> string. It can also fail on purpose (FakePlugin.fail).
"""

import datetime as dt
import gzip
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pyarrow as pa

ARROW = "application/vnd.apache.arrow.stream"

CONCEPTS = {
    8507: "MALE", 8532: "FEMALE", 32817: "EHR", 201826: "Type 2 diabetes mellitus",
    3004249: "Systolic blood pressure", 8876: "millimeter mercury column",
    0: "No matching concept", 1503297: "metformin",
    44814724: "Period covering healthcare encounters",
}

COHORT_MEMBERS = [1, 2, 3]

# WebAPI's own GET /cohortdefinition (not the plugin's), as WebAPI lists them.
COHORT_DEFINITIONS = [
    {"id": 42, "name": "Type 2 diabetes", "description": None, "createdBy": "jdoe"},
    {"id": 7, "name": "Hypertension, adults", "description": "", "createdBy": "jdoe"},
]

I32, I64, F64, DATE, STR = pa.int32(), pa.int64(), pa.float64(), pa.date32(), pa.string()


def _table(columns, rows):
    """columns: [(name, type)]; rows: lists of values."""
    names = [name for name, _ in columns]
    arrays = [pa.array([row[i] for row in rows], type_) for i, (_, type_) in enumerate(columns)]
    return pa.table(arrays, names=names)


def person_tables(ids):
    """Every person-level table of the fake CDM, for the given persons."""
    d = dt.date
    return {
        "person": _table(
            [("person_id", I64), ("gender_concept_id", I32), ("year_of_birth", I32)],
            [[i, 8507 if i % 2 else 8532, 1960 + i] for i in ids]),
        "observation_period": _table(
            [("observation_period_id", I64), ("person_id", I64), ("observation_period_start_date", DATE),
             ("observation_period_end_date", DATE), ("period_type_concept_id", I32)],
            [[i, i, d(2015, 1, 1), d(2024, 6, 30), 44814724] for i in ids]),
        "condition_occurrence": _table(
            [("condition_occurrence_id", I64), ("person_id", I64), ("condition_concept_id", I32),
             ("condition_start_date", DATE), ("condition_end_date", DATE),
             ("condition_type_concept_id", I32), ("condition_status_concept_id", I32),
             ("condition_source_value", STR), ("visit_occurrence_id", I64)],
            [[i, i, 201826, d(2018, 3, 12), None, 32817, None, "E11.9", 400 + i] for i in ids]),
        "measurement": _table(
            [("measurement_id", I64), ("person_id", I64), ("measurement_concept_id", I32),
             ("measurement_date", DATE), ("measurement_type_concept_id", I32),
             ("value_as_number", F64), ("value_as_concept_id", I32), ("unit_concept_id", I32),
             ("measurement_source_value", STR), ("value_source_value", STR),
             ("visit_occurrence_id", I64)],
            [[i, i, 3004249, d(2019, 2, 4), 32817, 140.0 + i, None, 8876, "SBP", str(140 + i), None]
             for i in ids]),
        "drug_exposure": _table(
            [("drug_exposure_id", I64), ("person_id", I64), ("drug_concept_id", I32),
             ("drug_exposure_start_date", DATE), ("drug_exposure_end_date", DATE),
             ("drug_type_concept_id", I32), ("quantity", F64), ("dose_unit_source_value", STR),
             ("drug_source_value", STR), ("visit_occurrence_id", I64)],
            [[i, i, 1503297, d(2018, 3, 12), d(2018, 6, 9), 32817, 180.0, "mg", "metformin 500mg", 400 + i]
             for i in ids]),
        "death": _table(
            [("person_id", I64), ("death_date", DATE), ("death_type_concept_id", I32),
             ("cause_concept_id", I32), ("cause_source_value", STR)],
            []),
        "note": _table(
            [("note_id", I64), ("person_id", I64), ("note_date", DATE), ("note_type_concept_id", I32),
             ("note_class_concept_id", I32), ("note_text", STR)],
            [[i, i, d(2020, 1, 1), 32817, 0, f"note of {i}"] for i in ids]),
    }


def other_tables():
    return {
        "concept_relationship": _table(
            [("concept_id_1", I32), ("concept_id_2", I32), ("relationship_id", STR)],
            [[201826, 8507, "Maps to"], [3004249, None, "Is a"]]),
    }


# ---------------------------------------------------------------- the two formats

def _json_value(value):
    return value.isoformat() if isinstance(value, (dt.date, dt.datetime)) else value


def table_json(table):
    columns = table.column_names
    return {"columns": columns,
            "rows": [[_json_value(row[c]) for c in columns] for row in table.to_pylist()]}


def arrow_streams(named_tables):
    """Arrow IPC streams one after the other, each naming its table in the schema metadata."""
    sink = pa.BufferOutputStream()
    for name, table in named_tables.items():
        table = table.replace_schema_metadata({"data_access.table": name})
        with pa.ipc.new_stream(sink, table.schema) as writer:
            writer.write_table(table, max_chunksize=2)  # several batches, as the plugin does
    return sink.getvalue().to_pybytes()


class FakePlugin:
    """
    Runs the fake plugin on a free local port, in a background thread.

        with FakePlugin() as fake:
            WebApiDataAccessConnection(api_key="k", base_url=fake.base_url)

    fake.requests lists (method, path, body, headers) of every request.
    fake.arrow = False makes it answer JSON only, like a plugin whose Arrow is off.
    fake.fail(name, ["503", "drop"]) makes the next requests whose path ends
    with name fail in those ways, in order, before answering normally:
    "503", "403", "429" (with Retry-After: 7), "truncated" (body cut short)
    or "drop" (connection closed without an answer).
    """

    def __init__(self, sources=("SRC",), api_key=None, db_credentials=None):
        self.sources = list(sources)
        # When set, requests without this X-API-KEY get 401, like WebAPI.
        self.api_key = api_key
        # What POST /{sourceKey}/db-credentials answers (a database login).
        self.db_credentials = db_credentials or {
            "host": "127.0.0.1", "port": 5432, "database": "cdm", "user": "wda_jdoe_abcd1234",
            "password": "fake-password", "expiresAt": "2099-01-01T00:00:00Z", "cdmSchema": "cdm",
            "vocabSchema": "cdm", "resultsSchema": "results", "sslmode": "disable"}
        self.arrow = True
        self.requests = []
        self.calls = {}
        self._failures = {}
        self._lock = threading.Lock()
        self._server = ThreadingHTTPServer(("127.0.0.1", 0), self._handler_class())
        self.base_url = f"http://127.0.0.1:{self._server.server_port}/WebAPI"

    def fail(self, name, modes):
        with self._lock:
            self._failures[name] = list(modes)
            self.calls[name] = 0

    def last_body(self):
        return self.requests[-1][2]

    def __enter__(self):
        threading.Thread(target=self._server.serve_forever, kwargs={"poll_interval": 0.05},
                         daemon=True).start()
        return self

    def __exit__(self, *exc_info):
        self._server.shutdown()
        self._server.server_close()

    # ------------------------------------------------------------------ serving

    def _next_failure(self, path):
        name = path.split("?")[0].rsplit("/", 1)[-1]
        with self._lock:
            self.calls[name] = self.calls.get(name, 0) + 1
            modes = self._failures.get(name)
            return modes.pop(0) if modes else None

    def _answer(self, path, body, arrow):
        """(content type, body bytes) for a successful request."""
        def as_json(payload):
            return "application/json", json.dumps(payload).encode()

        if path.split("?")[0].endswith("/WebAPI/cohortdefinition"):
            return as_json(COHORT_DEFINITIONS)
        if path.endswith("/sources"):
            return as_json([{"sourceKey": key, "sourceName": key, "cdmSchema": "cdm",
                             "vocabSchema": "cdm", "resultsSchema": "results"}
                            for key in self.sources])
        if "/person-ids" in path:
            return as_json(COHORT_MEMBERS)
        if path.endswith("/db-credentials"):
            return as_json(self.db_credentials)
        if path.endswith("/cohort-counts"):  # cohort 7 is defined in Atlas but not generated here
            return as_json({"persons": len(COHORT_MEMBERS),
                            "cohorts": [{"id": 42, "persons": len(COHORT_MEMBERS)}]})
        if path.endswith("/concepts"):
            return as_json({str(k): CONCEPTS[k] for k in body if k in CONCEPTS})
        if "/tables/" in path:
            name = path.split("?")[0].rsplit("/", 1)[-1]
            offset = int(path.split("offset=")[1].split("&")[0]) if "offset=" in path else 0
            table = other_tables()[name].slice(offset)
            if arrow:
                return ARROW, arrow_streams({name: table})
            return as_json(table_json(table))
        if path.endswith("/person-data"):
            wanted = body["tables"]
            tables = {name: t for name, t in person_tables(body["personIds"]).items()
                      if not wanted or name in wanted}
            ids = {value
                   for t in tables.values()
                   for column in t.column_names if column.endswith("_concept_id")
                   for value in t[column].to_pylist() if value is not None}
            concepts = {k: CONCEPTS[k] for k in sorted(ids) if k in CONCEPTS}
            if arrow:
                concept_table = pa.table({"concept_id": pa.array(list(concepts), I64),
                                          "concept_name": pa.array(list(concepts.values()), STR)})
                return ARROW, arrow_streams({**tables, "concepts": concept_table})
            return as_json({"tables": {name: table_json(t) for name, t in tables.items()},
                            "concepts": {str(k): v for k, v in concepts.items()}})
        # Anything else (used by the retry tests): a small JSON array.
        return as_json([1, 2, 3])

    def _handler_class(self):
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, status, content_type, data, headers=None):
                body = gzip.compress(data)
                self.send_response(status)
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Encoding", "gzip")
                self.send_header("Content-Length", str(len(body)))
                for key, value in (headers or {}).items():
                    self.send_header(key, value)
                self.end_headers()
                self.wfile.write(body)

            def error(self, status, message, headers=None):
                self.reply(status, "application/json", json.dumps({"message": message}).encode(), headers)

            def handle_request(self, method):
                body = None
                if method == "POST":
                    body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                with fake._lock:
                    fake.requests.append((method, self.path, body, dict(self.headers)))
                arrow = fake.arrow and ARROW in self.headers.get("Accept", "")
                if fake.api_key is not None and self.headers.get("X-API-KEY") != fake.api_key:
                    return self.error(401, "unauthorized")
                match fake._next_failure(self.path):
                    case "503":
                        return self.error(503, "down")
                    case "403":
                        return self.error(403, "forbidden")
                    case "404":
                        return self.error(404, "not found")
                    case "429":
                        return self.error(429, "too many requests", {"Retry-After": "7"})
                    case "truncated":
                        content_type, data = fake._answer(self.path, body, arrow)
                        return self.reply(200, content_type, data[:-10])
                    case "drop":
                        self.close_connection = True
                        self.connection.close()
                        return None
                content_type, data = fake._answer(self.path, body, arrow)
                return self.reply(200, content_type, data)

            def do_GET(self):
                self.handle_request("GET")

            def do_POST(self):
                self.handle_request("POST")

        return Handler
