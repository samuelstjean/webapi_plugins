"""Shared pytest fixtures: a fake plugin, and an environment free of real API keys and data."""

import sys
from pathlib import Path

import pytest

# Make webapi_data_access (one folder up) importable from the tests.
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import webapi_data_access as wb  # noqa: E402
from fake_server import FakePlugin  # noqa: E402


@pytest.fixture(autouse=True)
def clean_environment(monkeypatch, tmp_path):
    """
    Ignore any real API key, URL or config file of the machine running the
    tests, and keep downloads in the test's own temporary folder.
    """
    for name in (wb.API_KEY_ENV, wb.BASE_URL_ENV):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv(wb.CONFIG_ENV, str(tmp_path / "webapi_data_access.toml"))
    monkeypatch.setenv(wb.DATA_DIR_ENV, str(tmp_path / "data"))
    monkeypatch.setattr(wb.DownloadFolder, "_session_dir", None)


@pytest.fixture
def config_file(tmp_path):
    """Path of the config file the client reads; absent unless a test writes it."""
    return tmp_path / "webapi_data_access.toml"


@pytest.fixture
def data_dir(tmp_path):
    """Where downloads go during the test."""
    return tmp_path / "data"


@pytest.fixture
def fake():
    with FakePlugin() as plugin:
        yield plugin


@pytest.fixture(params=["arrow", "json"])
def transfer(request):
    """Run the test once over Arrow and once over JSON."""
    return request.param


@pytest.fixture
def connect(fake):
    """connect(**options): a connection to the fake plugin, closed after the test."""
    opened = []

    def open_connection(**options):
        options = {"api_key": "k", "base_url": fake.base_url, "batch_size": 2,
                   "show_progress": False, **options}
        connection = wb.WebApiDataAccessConnection(**options)
        opened.append(connection)
        return connection

    yield open_connection
    for connection in opened:
        connection.close()


@pytest.fixture
def client(connect, transfer):
    """A connection using the transfer format of the current run (see transfer)."""
    return connect(transfer="auto" if transfer == "arrow" else "json")


@pytest.fixture
def key_in_environment(fake, monkeypatch):
    """For load() and download(), which read the key from the environment."""
    monkeypatch.setenv(wb.API_KEY_ENV, "k")
    monkeypatch.setenv(wb.BASE_URL_ENV, fake.base_url)
