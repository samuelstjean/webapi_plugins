"""
End to end, in a real browser: JupyterLab and Notebook 7 with the extension
installed, against the fake plugin, down to running the inserted line in a
real kernel.

Slow (about a minute and a half) and needs more than the other tests, so each
test is skipped, with the reason, when something is missing:

    pip install ./webapi_ui[browser]     # Playwright, and the extension itself
    playwright install chromium          # or chromium-headless-shell
    pip install jupyterlab-language-pack-fr-FR   # for the French test only

Run only these with: pytest -m browser; skip them with: pytest -m "not browser".
"""

import importlib.util
import json
import os
import socket
import subprocess
import sys
import time
from contextlib import contextmanager
from pathlib import Path

import pytest

from conftest import FakePluginWithTables

pytestmark = pytest.mark.browser

playwright_api = pytest.importorskip("playwright.sync_api", reason="Playwright is not installed")
expect = playwright_api.expect

LABEXTENSION = Path(sys.prefix, "share", "jupyter", "labextensions", "data-access-ui")
TITLE_EN, TITLE_FR = "Download OMOP data", "Télécharger des données OMOP"


# These tests start their own Jupyter servers. pytest-jupyter's automatic
# fixtures (an event loop closed after each test, a server cleanup) are for an
# in-process server, and would close Playwright's own event loop: turned off here.
@pytest.fixture(autouse=True)
def jp_asyncio_loop():
    yield None


@pytest.fixture(autouse=True)
def jp_server_cleanup():
    yield


def _require(module, what):
    if importlib.util.find_spec(module) is None:
        pytest.skip(f"{what} is not installed")


@pytest.fixture(scope="module")
def browser():
    if not LABEXTENSION.is_dir():
        pytest.skip(f"the extension is not installed in this environment ({LABEXTENSION}): "
                    "pip install ./webapi_ui")
    with playwright_api.sync_playwright() as pw:
        try:
            chromium = pw.chromium.launch()
        except Exception as exc:  # no browser downloaded, or it cannot run here
            pytest.skip(f"Chromium cannot start: {str(exc).splitlines()[0]}")
        yield chromium
        chromium.close()


@pytest.fixture
def fake_plugin():
    with FakePluginWithTables() as plugin:
        yield plugin


def _free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@contextmanager
def jupyter(app, home, fake, french=False):
    """A Jupyter server (jupyterlab or notebook) of its own, with a Python notebook to insert into."""
    (home / "analysis.ipynb").write_text(json.dumps({
        "cells": [{"cell_type": "code", "source": "", "metadata": {}, "outputs": [],
                   "execution_count": None}],
        "metadata": {"kernelspec": {"name": "python3", "display_name": "Python 3",
                                    "language": "python"},
                     "language_info": {"name": "python"}},
        "nbformat": 4, "nbformat_minor": 5}))
    settings = home / "settings" / "@jupyterlab"
    news = settings / "apputils-extension"  # no "news" pop-up over the status bar
    news.mkdir(parents=True)
    (news / "notification.jupyterlab-settings").write_text(json.dumps({"fetchNews": "false"}))
    if french:
        (settings / "translation-extension").mkdir()
        (settings / "translation-extension" / "plugin.jupyterlab-settings").write_text(
            json.dumps({"locale": "fr_FR"}))
    env = {**os.environ, "WEBAPI_URL": fake.base_url, "WEBAPI_DATA_ACCESS_DATA_DIR": str(home / "data"),
           "WEBAPI_DATA_ACCESS_CONFIG": str(home / "config.toml"),
           "JUPYTER_CONFIG_DIR": str(home / "jupyter-config"),
           "JUPYTER_RUNTIME_DIR": str(home / "jupyter-runtime"),
           "JUPYTERLAB_WORKSPACES_DIR": str(home / "workspaces"),
           "JUPYTERLAB_SETTINGS_DIR": str(home / "settings")}
    env.pop("WEBAPI_API_KEY", None)
    port = _free_port()
    log = open(home / "server.log", "w")
    process = subprocess.Popen(
        [sys.executable, "-m", app, f"--port={port}", "--no-browser",
         "--IdentityProvider.token=test", f"--ServerApp.root_dir={home}"],
        env=env, stdout=subprocess.DEVNULL, stderr=log)
    try:
        deadline = time.time() + 60
        while True:
            try:
                socket.create_connection(("127.0.0.1", port), 0.2).close()
                break
            except OSError:
                if process.poll() is not None or time.time() > deadline:
                    pytest.fail(f"{app} did not start:\n{(home / 'server.log').read_text()[-2000:]}")
                time.sleep(0.2)
        yield f"http://127.0.0.1:{port}"
    finally:
        process.terminate()
        process.wait(15)
        log.close()


def _page(browser):
    page = browser.new_page(viewport={"width": 1400, "height": 900})
    page.errors = []
    page.on("pageerror", lambda e: page.errors.append(e.stack or str(e)))
    return page


def _drawer(page):
    page.locator(".data-access-drawer.data-access-open").wait_for(timeout=5000)
    frame = page.frame_locator("iframe.data-access-drawer-frame")
    frame.locator("#api-key").wait_for(timeout=20000)
    return frame


def _download(frame, key="k"):
    """A simple-format download of cohort 42, chosen from the cohort list."""
    if key:
        frame.locator("#api-key").fill(key)
    frame.locator("#fetch-sources").click()
    frame.locator("#step-tables:not([hidden])").wait_for(timeout=20000)
    frame.locator("#cohort option[value='42']").wait_for(state="attached", timeout=20000)
    frame.locator("#cohort").select_option("42")
    frame.locator("#download").click()
    frame.locator("#step-code:not([hidden])").wait_for(timeout=30000)


def _run_inserted_line(page):
    """Run the inserted (on-demand) code, then count the events: 12 rows, 14 columns."""
    editor = page.locator(".jp-Notebook .jp-Cell").first.locator(".cm-content")
    assert "events = ds.dataset(" in editor.inner_text()
    page.keyboard.press("Shift+Enter")
    page.keyboard.type("events.to_table().shape")
    page.keyboard.press("Shift+Enter")
    page.locator(".jp-OutputArea-output", has_text="(12, 14)").wait_for(timeout=60000)


def test_jupyterlab(browser, fake_plugin, tmp_path):
    _require("jupyterlab", "JupyterLab")
    with jupyter("jupyterlab", tmp_path, fake_plugin) as base:
        page = _page(browser)
        page.goto(f"{base}/lab/tree/analysis.ipynb?token=test")
        page.wait_for_selector(".jp-Notebook .jp-Cell", timeout=60000)
        page.get_by_text("Python 3 (ipykernel) | Idle").wait_for(timeout=90000)

        # The launcher tile, in JupyterLab's own "Other" section
        page.locator("#jp-main-dock-panel .lm-TabBar-addButton:visible").first.click()
        tile = page.locator(".jp-LauncherCard:visible", has_text=TITLE_EN)
        tile.wait_for(timeout=20000)
        section = page.locator(".jp-Launcher-section:visible", has=tile)
        assert section.locator(".jp-Launcher-sectionTitle").inner_text().strip() == "Other"

        # A drawer over the launcher, which stays; compact page inside
        tile.click()
        frame = _drawer(page)
        assert page.locator(".jp-Launcher").count() >= 1
        assert frame.locator("body.embed").count() == 1

        # Escape closes it; reopened as it was
        frame.locator("#api-key").fill("k")
        frame.locator("#api-key").press("Escape")
        page.wait_for_timeout(400)
        assert page.locator(".data-access-drawer.data-access-open").count() == 0
        tile.click()
        frame = _drawer(page)
        assert frame.locator("#api-key").input_value() == "k"

        # Cohort list and transfer format
        frame.locator("#fetch-sources").click()
        frame.locator("#cohort option[value='42']").wait_for(state="attached", timeout=20000)
        # Counted on this source: 42 has people; 7 is greyed out, not generated here
        assert frame.locator("#cohort option[value='42']").inner_text() == "42 · Type 2 diabetes · 3 people"
        assert frame.locator("#cohort optgroup option[value='7']").is_disabled()
        assert frame.locator("input[name='transfer'][value='arrow']").is_checked()
        frame.locator("#cohort").select_option("42")
        assert frame.locator("#estimate").inner_text().startswith("3 people. After your first download")
        frame.locator("input[name='who'][value='all'] + span").click()
        assert frame.locator("#estimate").inner_text().startswith("3 people")
        frame.locator("input[name='who'][value='cohort'] + span").click()
        _download(frame, key=None)
        # The next download is estimated from this one
        expect(frame.locator("#estimate")).to_contain_text("about", timeout=10000)
        assert "judging by your download of" in frame.locator("#estimate").inner_text()

        # The code: Python picked from the notebook, on demand by default
        assert frame.locator("#tab-python[aria-selected='true']").count() == 1
        assert frame.locator("input[name='read'][value='lazy']").is_checked()
        code = frame.locator("#code")
        assert "ds.dataset(" in code.inner_text() and "to_pandas(types_mapper=pd.ArrowDtype)" in code.inner_text()
        assert code.inner_text().count("\n") >= 5  # several short lines, not one
        frame.locator("input[name='read'][value='eager'] + span").click()
        assert "pd.read_parquet" in code.inner_text()
        frame.locator("#tab-julia").click()
        assert "Parquet2" in code.inner_text() and "DuckDB" not in code.inner_text()
        frame.locator("input[name='read'][value='lazy'] + span").click()
        assert "using DuckDB" in code.inner_text()
        assert "30" in frame.locator("#downloads-keep").inner_text()
        assert "30" in frame.locator("#code-private").inner_text()

        # Insert: refused for another language, then into the notebook
        insert = frame.locator("#insert")
        assert insert.is_visible() and "analysis.ipynb" in insert.inner_text()
        assert insert.is_disabled() and "Python" in frame.locator("#insert-note").inner_text()
        frame.locator("#tab-python").click()
        insert.click()
        page.wait_for_timeout(600)
        assert page.locator(".data-access-drawer.data-access-open").count() == 0
        _run_inserted_line(page)

        # Status bar: ready, opens the drawer, then hides
        status = page.locator(".data-access-status")
        assert status.is_visible() and "ready" in status.inner_text()
        status.click()
        frame = _drawer(page)
        assert not status.is_visible()

        # A failure shows in the status bar; a click on the backdrop closes the drawer
        fake_plugin.fail("person-ids", ["403"])
        frame.locator("#download").click()
        frame.locator("#step-progress.failed").wait_for(timeout=30000)
        page.mouse.click(20, 450)
        page.wait_for_timeout(2500)
        assert page.locator(".data-access-drawer.data-access-open").count() == 0
        assert "failed" in status.inner_text()
        assert "data-access-failed" in (status.get_attribute("class") or "")
        assert page.errors == []


def test_jupyterlab_in_french(browser, fake_plugin, tmp_path):
    _require("jupyterlab", "JupyterLab")
    _require("jupyterlab_language_pack_fr_FR", "The French language pack (jupyterlab-language-pack-fr-FR)")
    with jupyter("jupyterlab", tmp_path, fake_plugin, french=True) as base:
        page = _page(browser)
        page.goto(f"{base}/lab?token=test")
        page.locator(".jp-Launcher").first.wait_for(timeout=60000)
        assert page.locator(".lm-MenuBar-itemLabel", has_text="Fichier").count() == 1
        tile = page.locator(".jp-LauncherCard:visible", has_text=TITLE_FR)
        section = page.locator(".jp-Launcher-section:visible", has=tile)
        assert section.locator(".jp-Launcher-sectionTitle").inner_text().strip() == "Autre"
        assert page.locator(".jp-Launcher-sectionTitle:visible", has_text="Other").count() == 0

        tile.click()
        frame = _drawer(page)
        page.wait_for_timeout(800)
        assert TITLE_FR in page.locator(".data-access-drawer-head h2").inner_text()
        assert page.locator(".data-access-drawer-close").get_attribute("aria-label") == "Fermer"
        assert "Votre clé" in frame.locator("#h-key").inner_text()
        _download(frame)
        page.keyboard.press("Escape")
        page.wait_for_timeout(2500)
        status = page.locator(".data-access-status")
        assert "Données OMOP prêtes" in status.inner_text()

        # The user's own choice in the page wins over JupyterLab's language, and is remembered
        status.click()
        frame = _drawer(page)
        frame.locator('[data-lang="en"]').click()
        assert "Your WebAPI" in frame.locator("#h-key").inner_text()
        page.reload()
        page.locator(".jp-Launcher").first.wait_for(timeout=60000)
        page.locator(".jp-LauncherCard:visible", has_text=TITLE_FR).click()
        frame = _drawer(page)
        page.wait_for_timeout(800)
        assert "Your WebAPI" in frame.locator("#h-key").inner_text()
        assert page.errors == []


def test_notebook_7(browser, fake_plugin, tmp_path):
    _require("notebook", "Notebook 7")
    with jupyter("notebook", tmp_path, fake_plugin) as base:
        page = _page(browser)

        # The file list page has no launcher: the File menu, and no notebook to insert into
        page.goto(f"{base}/tree?token=test")
        page.locator(".lm-MenuBar-itemLabel", has_text="File").wait_for(timeout=60000)
        page.locator(".lm-MenuBar-itemLabel", has_text="File").click()
        page.locator(".lm-Menu-itemLabel", has_text=TITLE_EN).click()
        frame = _drawer(page)
        _download(frame)
        assert not frame.locator("#insert").is_visible()

        # In a notebook: the download made above, "Show code", insert and run
        page.goto(f"{base}/notebooks/analysis.ipynb")
        page.locator(".jp-Notebook .jp-Cell").first.wait_for(timeout=60000)
        page.wait_for_function("() => document.body.innerText.includes('Idle') || document."
                               "querySelector('.jp-Notebook-ExecutionIndicator[data-status=\"idle\"]')",
                               timeout=90000)
        page.locator(".lm-MenuBar-itemLabel", has_text="File").click()
        page.locator(".lm-Menu-itemLabel", has_text=TITLE_EN).click()
        frame = _drawer(page)
        frame.locator("#downloads li button.secondary").first.click()
        frame.locator("#step-code:not([hidden])").wait_for(timeout=10000)
        insert = frame.locator("#insert")
        assert insert.is_visible() and "analysis.ipynb" in insert.inner_text()
        assert frame.locator("#tab-python[aria-selected='true']").count() == 1
        insert.click()
        page.wait_for_timeout(600)
        assert page.locator(".data-access-drawer.data-access-open").count() == 0
        _run_inserted_line(page)  # the cell has the focus: Shift+Enter runs it
        # Notebook 7.7 throws one error of its own ("reading 'schema'"), with or
        # without this extension: only errors from this extension's code count.
        assert [e for e in page.errors if "data-access-ui" in e] == []
