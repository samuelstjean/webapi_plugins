"""
Shared fixtures. The tests run against the client's fake plugin
(../webapi_plugin/tests/fake_server.py), extended with the /tables endpoint,
and never touch a real API key, config file or download folder.
"""

import sys
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parents[1]
PLUGIN = ROOT.parent / "webapi_plugin"
for folder in (ROOT, PLUGIN, PLUGIN / "tests"):
    sys.path.insert(0, str(folder))

import webapi_data_access as wb  # noqa: E402
from fake_server import FakePlugin  # noqa: E402

try:  # the handler tests need it; the others run without
    import pytest_jupyter  # noqa: F401
    pytest_plugins = ["pytest_jupyter.jupyter_server"]
except ImportError:
    pass

CDM_TABLES = ["person", "observation_period", "condition_occurrence", "measurement",
              "drug_exposure", "death", "note"]


class FakePluginWithTables(FakePlugin):
    """The fake plugin, also answering GET /{source}/tables."""

    def _answer(self, path, body, arrow):
        if path.split("?")[0].endswith("/tables"):
            import json
            groups = {"cdm": CDM_TABLES, "vocabulary": ["concept_relationship"], "results": []}
            return "application/json", json.dumps(groups).encode()
        return super()._answer(path, body, arrow)


@pytest.fixture(autouse=True)
def clean_environment(monkeypatch, tmp_path):
    for name in (wb.API_KEY_ENV, wb.BASE_URL_ENV):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv(wb.CONFIG_ENV, str(tmp_path / "config" / "webapi_data_access.toml"))
    monkeypatch.setenv(wb.DATA_DIR_ENV, str(tmp_path / "data"))
    # No waiting between retries (only the client's own view of the time module).
    monkeypatch.setattr(wb, "time", SimpleNamespace(perf_counter=time.perf_counter,
                                                    sleep=lambda seconds: None))


@pytest.fixture
def config_file(tmp_path):
    return tmp_path / "config" / "webapi_data_access.toml"


@pytest.fixture
def fake():
    with FakePluginWithTables() as plugin:
        yield plugin


@pytest.fixture(params=["arrow", "json"])
def transfer(request):
    return request.param


@pytest.fixture
def connect(fake, transfer):
    """connect(): a fresh connection to the fake plugin (a job closes it when done)."""
    def open_connection(**options):
        options = {"api_key": "k", "base_url": fake.base_url, "batch_size": 2,
                   "show_progress": False,
                   "transfer": "auto" if transfer == "arrow" else "json", **options}
        return wb.WebApiDataAccessConnection(**options)
    return open_connection


def wait_for(job, timeout=20):
    deadline = time.time() + timeout
    while job.running and time.time() < deadline:
        time.sleep(0.02)
    assert not job.running, "the job did not finish"
    return job
