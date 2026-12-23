"""The page and its API, inside a real Jupyter server (pytest-jupyter), against the fake plugin."""

import asyncio
import json

import pytest

pytest.importorskip("pytest_jupyter")
from tornado.httpclient import HTTPClientError  # noqa: E402

import webapi_data_access as wb  # noqa: E402


@pytest.fixture
def jp_server_config():
    return {"ServerApp": {"jpserver_extensions": {"data_access_ui": True}}}


@pytest.fixture(autouse=True)
def server_is_fake(fake, monkeypatch):
    monkeypatch.setenv(wb.BASE_URL_ENV, fake.base_url)


async def call(jp_fetch, method, *path, body=None, **kwargs):
    if body is not None:
        kwargs["body"] = json.dumps(body)
    elif method in ("POST", "DELETE"):
        kwargs["allow_nonstandard_methods"] = True
    response = await jp_fetch("data-access", *path, method=method, **kwargs)
    return json.loads(response.body) if response.body else None


async def error_of(coroutine):
    with pytest.raises(HTTPClientError) as caught:
        await coroutine
    return caught.value.code, json.loads(caught.value.response.body)["error"]["code"]


async def test_page_and_assets(jp_fetch):
    with pytest.raises(HTTPClientError) as caught:  # /data-access -> /data-access/
        await jp_fetch("data-access", follow_redirects=False)
    assert caught.value.code == 301
    assert caught.value.response.headers["Location"].endswith("/data-access/")

    page = await jp_fetch("data-access/")
    html = page.body.decode()
    assert "{{xsrf}}" not in html
    assert 'name="xsrf-token"' in html
    script = await jp_fetch("data-access", "static", "app.js")
    assert b"I18N" in script.body
    font = await jp_fetch("data-access", "static", "vital", "fonts", "inter", "inter-latin-wght.woff2")
    assert font.headers["Content-Type"] == "font/woff2"
    assert font.body[:4] == b"wOF2"
    for path in (["index.html"], ["vital", "fonts", "inter", "OFL.txt"], ["..", "handlers.py"]):
        with pytest.raises(HTTPClientError) as caught:
            await jp_fetch("data-access", "static", *path)
        assert caught.value.code == 404


async def test_state(jp_fetch, fake):
    state = await call(jp_fetch, "GET", "api", "state")
    assert state["server"] == fake.base_url
    assert state["key"] is None
    assert state["job"] is None


async def test_sources_tables_and_download(jp_fetch, config_file):
    sources = await call(jp_fetch, "POST", "api", "sources", body={"api_key": "k", "remember": True})
    assert sources == [{"key": "SRC", "name": "SRC"}]
    assert wb.read_config()["api_key"] == "k"  # remembered once accepted

    # The saved key is used when the field is left empty.
    tables = await call(jp_fetch, "POST", "api", "tables", body={"source": "SRC"})
    assert {"name": "person", "person": True} in tables["cdm"]
    assert tables["vocabulary"] == [{"name": "concept_relationship", "person": False}]

    job = await call(jp_fetch, "POST", "api", "jobs",
                     body={"source": "SRC", "tables": ["person", "concept_relationship"], "cohort_id": 3})
    for _ in range(500):
        snapshot = await call(jp_fetch, "GET", "api", "jobs", job["id"])
        if snapshot["status"] != "running":
            break
        await asyncio.sleep(0.02)
    assert snapshot["status"] == "done", snapshot["error"]
    assert snapshot["files"] == ["concept_relationship", "person"]

    downloads = await call(jp_fetch, "GET", "api", "downloads")
    assert [d["path"] for d in downloads] == [snapshot["path"]]
    name = downloads[0]["name"]
    await call(jp_fetch, "DELETE", "api", "downloads", name)
    assert await call(jp_fetch, "GET", "api", "downloads") == []

    await call(jp_fetch, "DELETE", "api", "key")
    assert "api_key" not in wb.read_config()


async def test_errors_carry_a_code(jp_fetch, fake):
    assert await error_of(call(jp_fetch, "POST", "api", "sources", body={})) == (400, "no_key")
    fake.fail("sources", ["403"])
    assert await error_of(call(jp_fetch, "POST", "api", "sources", body={"api_key": "k"})) == (502, "forbidden")
    bad = {"api_key": "k", "source": "SRC", "tables": ["../etc"]}
    assert await error_of(call(jp_fetch, "POST", "api", "jobs", body=bad)) == (400, "invalid")
    bad = {"api_key": "k", "source": "SRC", "tables": ["person"], "cohort_id": "x"}
    assert await error_of(call(jp_fetch, "POST", "api", "jobs", body=bad)) == (400, "invalid")
    bad = {"api_key": "k", "source": "SRC", "format": "events", "include": ["nonsense"]}
    assert await error_of(call(jp_fetch, "POST", "api", "jobs", body=bad)) == (400, "invalid")
    bad = {"api_key": "k", "source": "SRC", "format": "csv", "tables": ["person"]}
    assert await error_of(call(jp_fetch, "POST", "api", "jobs", body=bad)) == (400, "invalid")


async def test_cohort_list(jp_fetch, fake):
    answer = await call(jp_fetch, "POST", "api", "cohorts", body={"api_key": "k", "source": "SRC"})
    # Cohort 7 is defined in Atlas but not generated on SRC: 0 people.
    assert answer == {"cohorts": [{"id": 7, "name": "Hypertension, adults", "persons": 0},
                                  {"id": 42, "name": "Type 2 diabetes", "persons": 3}],
                      "counted": True, "persons": 3, "basis": {}}
    assert await error_of(call(jp_fetch, "POST", "api", "cohorts", body={})) == (400, "no_key")

    # A plugin without the counts (older version): the list still comes, uncounted.
    fake.fail("cohort-counts", ["404"])
    answer = await call(jp_fetch, "POST", "api", "cohorts", body={"api_key": "k", "source": "SRC"})
    assert answer["counted"] is False and answer["persons"] is None
    assert [c["persons"] for c in answer["cohorts"]] == [None, None]


async def test_estimate_basis_comes_from_the_last_download(jp_fetch):
    job = await call(jp_fetch, "POST", "api", "jobs",
                     body={"api_key": "k", "source": "SRC", "format": "events",
                           "include": ["drug", "measurement"], "cohort_id": 42})
    for _ in range(500):
        snapshot = await call(jp_fetch, "GET", "api", "jobs", job["id"])
        if snapshot["status"] != "running":
            break
        await asyncio.sleep(0.02)
    assert snapshot["status"] == "done", snapshot["error"]
    answer = await call(jp_fetch, "POST", "api", "cohorts", body={"api_key": "k", "source": "SRC"})
    basis = answer["basis"]["events"]
    assert basis["persons"] == 3 and basis["bytes"] > 0 and basis["seconds"] >= 0
    assert "tables" not in answer["basis"]


async def test_transfer_format_is_checked(jp_fetch):
    bad = {"api_key": "k", "source": "SRC", "tables": ["person"], "transfer": "xml"}
    assert await error_of(call(jp_fetch, "POST", "api", "jobs", body=bad)) == (400, "invalid")
    job = await call(jp_fetch, "POST", "api", "jobs",
                     body={"api_key": "k", "source": "SRC", "tables": ["person"], "transfer": "json"})
    for _ in range(500):
        snapshot = await call(jp_fetch, "GET", "api", "jobs", job["id"])
        if snapshot["status"] != "running":
            break
        await asyncio.sleep(0.02)
    assert snapshot["status"] == "done", snapshot["error"]
    assert snapshot["events"][0]["params"]["transfer"] == "json"
    assert snapshot["size"] > 0


async def test_keep_days_default(jp_fetch):
    state = await call(jp_fetch, "GET", "api", "state")
    assert state["keep_days"] == 30


async def test_simple_format_download(jp_fetch):
    state = await call(jp_fetch, "GET", "api", "state")
    assert {"name": "note", "default": False} in state["categories"]
    job = await call(jp_fetch, "POST", "api", "jobs",
                     body={"api_key": "k", "source": "SRC", "format": "events",
                           "include": ["drug", "measurement"], "cohort_id": 3})
    for _ in range(500):
        snapshot = await call(jp_fetch, "GET", "api", "jobs", job["id"])
        if snapshot["status"] != "running":
            break
        await asyncio.sleep(0.02)
    assert snapshot["status"] == "done", snapshot["error"]
    assert snapshot["kind"] == "events" and snapshot["files"] == ["events"]


class TestKeepDaysSetting:
    @pytest.fixture
    def jp_server_config(self):
        return {"ServerApp": {"jpserver_extensions": {"data_access_ui": True}},
                "DataAccessUI": {"keep_days": 0}}

    async def test_an_administrator_can_keep_downloads_forever(self, jp_fetch):
        state = await call(jp_fetch, "GET", "api", "state")
        assert state["keep_days"] == 0


class TestUnderJupyterHub:
    """JupyterHub forbids framing on every page of a user's server; the drawer needs this page framed."""

    @pytest.fixture
    def jp_server_config(self):
        return {"ServerApp": {"jpserver_extensions": {"data_access_ui": True},
                              "tornado_settings": {"headers": {
                                  "Content-Security-Policy": "frame-ancestors 'none'; report-uri /hub/security/csp-report"}}}}

    async def test_the_page_may_be_framed_by_its_own_server_only(self, jp_fetch):
        page = await jp_fetch("data-access/")
        policy = page.headers["Content-Security-Policy"]
        assert policy.startswith("frame-ancestors 'self'")
        assert "'none'" not in policy
        assert "report-uri /hub/security/csp-report" in policy  # the rest is kept
        # The page's static files load without the login cookie (JupyterHub
        # ignores it on the CORS requests browsers use for fonts); the page and
        # its API still need the login.
        for path in (["static", "vital", "fonts", "inter", "inter-latin-wght.woff2"], ["static", "app.js"]):
            asset = await jp_fetch("data-access", *path, headers={"Authorization": ""})
            assert asset.code == 200
        with pytest.raises(HTTPClientError) as refused:
            await jp_fetch("data-access/", headers={"Authorization": ""}, follow_redirects=False)
        assert refused.value.code in (302, 403)
        with pytest.raises(HTTPClientError) as refused:
            await jp_fetch("data-access", "api", "state", headers={"Authorization": ""})
        assert refused.value.code == 403
        # Everything else keeps JupyterHub's policy.
        state = await jp_fetch("data-access", "api", "state")
        assert "frame-ancestors 'none'" in state.headers["Content-Security-Policy"]
