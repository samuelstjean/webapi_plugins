"""
The page and its JSON API, served by the user's own Jupyter server under
<base_url>data-access/ (on JupyterHub: /user/<name>/data-access/). Every handler
requires the Jupyter login; requests that change something also need
Jupyter's XSRF token, which the page sends.
"""

import asyncio
import html
import json
import logging
from collections.abc import Callable
from pathlib import Path
from typing import Any

from jupyter_server.auth.decorator import allow_unauthenticated
from jupyter_server.base.handlers import APIHandler, JupyterHandler
from jupyter_server.utils import url_path_join
from tornado import web

import webapi_data_access as wb

from . import jobs

STATIC = Path(__file__).parent / "static"
# The only files served from static/ (no other path can be asked for), with their type.
ASSETS = {
    "app.js": "text/javascript; charset=utf-8",
    "style.css": "text/css; charset=utf-8",
    # Vital visual identity: fonts under the SIL OFL 1.1 (see their OFL.txt).
    "vital/vital-logo.png": "image/png",
    "vital/favicon.ico": "image/x-icon",
    "vital/fonts/inter/inter-latin-wght.woff2": "font/woff2",
    "vital/fonts/fraunces/fraunces-latin-opsz-wght.woff2": "font/woff2",
}
ROUTE = "data-access"
_JOBS = "data_access_ui_jobs"  # key of the JobManager in the Tornado settings
_KEEP_DAYS = "data_access_ui_keep_days"  # days the page's downloads are kept (0: forever)

# HTTP status for each error code the page knows.
_STATUS = {"no_key": 400, "invalid": 400, "job_running": 409, "bad_key": 502, "forbidden": 502,
           "not_found": 502, "busy": 502, "bad_request": 502, "server": 502, "network": 502,
           "config": 500, "disk": 500, "unknown": 500}


class PageHandler(JupyterHandler):
    @property
    def content_security_policy(self) -> str:
        """
        JupyterLab shows this page in its drawer, a frame: let pages of this
        same server frame it, and nothing else. JupyterHub forbids all framing
        by default (frame-ancestors 'none'), which would leave the drawer empty;
        the rest of the configured policy is kept.
        """
        directives = [d.strip() for d in super().content_security_policy.split(";")]
        kept = [d for d in directives if d and not d.startswith("frame-ancestors")]
        return "; ".join(["frame-ancestors 'self'", *kept])

    @web.authenticated
    def get(self) -> None:
        page = (STATIC / "index.html").read_text(encoding="utf-8")
        page = page.replace("{{xsrf}}", html.escape(self.xsrf_token.decode()))
        self.set_header("Content-Type", "text/html; charset=utf-8")
        self.set_header("Cache-Control", "no-store")
        self.finish(page)


class AssetHandler(JupyterHandler):
    """
    The page's script, styles, fonts and logo: public files, with no data in
    them, served without login like Jupyter's own static files. Under
    JupyterHub this is needed: browsers fetch fonts in CORS mode, and JupyterHub
    ignores the login cookie on such requests, so a login check would answer
    with a redirect to the login page instead of the font.
    """

    @allow_unauthenticated
    def get(self, name: str) -> None:
        if name not in ASSETS:
            raise web.HTTPError(404)
        self.set_header("Content-Type", ASSETS[name])
        # Fonts and images never change; the script and styles may, with an upgrade.
        cache = "max-age=604800" if name.startswith("vital/") else "no-cache"
        self.set_header("Cache-Control", cache)
        self.finish((STATIC / name).read_bytes())


class _Api(APIHandler):
    """JSON in, JSON out; errors as {"error": {"code": ..., "detail": ...}}."""

    @property
    def manager(self) -> jobs.JobManager:
        return self.settings[_JOBS]

    @property
    def keep_days(self) -> int:
        return self.settings.get(_KEEP_DAYS, jobs.DEFAULT_KEEP_DAYS)

    def body(self) -> dict[str, Any]:
        try:
            body = json.loads(self.request.body or b"{}")
        except ValueError:
            raise _Invalid("the request body is not JSON") from None
        if not isinstance(body, dict):
            raise _Invalid("the request body must be a JSON object")
        return body

    def reply(self, payload: Any, status: int = 200) -> None:
        self.set_status(status)
        self.finish(json.dumps(payload))

    def fail(self, code: str, detail: str = "") -> None:
        self.reply({"error": {"code": code, "detail": detail}}, _STATUS.get(code, 500))

    async def run(self, work: Callable[[], Any]) -> None:
        """Run blocking work (network, disk) off the event loop, and reply with its result."""
        try:
            result = await asyncio.get_running_loop().run_in_executor(None, work)
        except _Invalid as exc:
            return self.fail("invalid", str(exc))
        except jobs.JobRunning:
            return self.fail("job_running")
        except Exception as exc:
            code, detail = jobs.classify(exc)
            if code == "unknown":
                self.log.exception("WebAPI Data Access UI: unexpected error")
            return self.fail(code, detail)
        self.reply(result)


class _Invalid(Exception):
    """A request the page should never send."""


def _connect(body: dict[str, Any], transfer: str = "arrow") -> wb.WebApiDataAccessConnection:
    """
    A connection with the key typed in the page, else the one in the environment
    or config file. transfer "arrow" asks for Arrow and accepts JSON if the
    server has Arrow turned off (the page's log then says so).
    """
    key = body.get("api_key")
    if key is not None and not isinstance(key, str):
        raise _Invalid("api_key must be text")
    return wb.WebApiDataAccessConnection(api_key=(key or "").strip() or None, show_progress=False,
                                    transfer=transfer)


def _source(body: dict[str, Any]) -> str:
    source = body.get("source")
    if not isinstance(source, str) or not source or len(source) > 200:
        raise _Invalid("choose a source")
    return source


class StateHandler(_Api):
    @web.authenticated
    async def get(self) -> None:
        def work() -> dict[str, Any]:
            jobs.remove_expired(self.keep_days)
            running = self.manager.running()
            return {"key": jobs.key_location(), "config_file": str(wb.config_path()),
                    "server": jobs.server_url(), "folder": str(jobs.downloads_dir()),
                    "categories": jobs.categories(), "keep_days": self.keep_days,
                    "job": running.id if running else None}
        await self.run(work)


class KeyHandler(_Api):
    @web.authenticated
    async def delete(self) -> None:
        await self.run(lambda: jobs.forget_api_key() or {"ok": True})


class SourcesHandler(_Api):
    @web.authenticated
    async def post(self) -> None:
        body = self.body() if self.request.body else {}

        def work() -> list[dict[str, str]]:
            with _connect(body) as client:
                sources = client.sources()
            # Remember the key only once the server has accepted it.
            if body.get("remember") and (body.get("api_key") or "").strip():
                jobs.save_api_key(body["api_key"].strip())
            return [{"key": s["sourceKey"], "name": s.get("sourceName") or s["sourceKey"]}
                    for s in sources]
        await self.run(work)


class CohortsHandler(_Api):
    """
    Atlas's cohorts, with how many people each holds on the chosen source, the
    source's own number of people, and the figures for the size estimate.
    """

    @web.authenticated
    async def post(self) -> None:
        body = self.body() if self.request.body else {}

        def work() -> dict[str, Any]:
            source = _source(body) if body.get("source") is not None else None
            with _connect(body) as client:
                cohorts = client.cohort_definitions()
                counts = None
                if source:
                    try:
                        counts = client.cohort_counts(source)
                    except wb.WebApiDataAccessError:  # an older plugin, say: the list without counts
                        logging.getLogger(__name__).info(
                            "WebAPI Data Access UI: no cohort counts for %s", source, exc_info=True)
            persons = counts["cohorts"] if counts else {}
            return {"cohorts": [{**c, "persons": persons.get(c["id"], 0) if counts else None}
                                for c in cohorts],
                    "counted": counts is not None,
                    "persons": counts["persons"] if counts else None,
                    "basis": jobs.estimate_basis(source) if source else {}}
        await self.run(work)


class TablesHandler(_Api):
    @web.authenticated
    async def post(self) -> None:
        body = self.body()
        source = _source(body)

        def work() -> dict[str, list[dict[str, Any]]]:
            with _connect(body) as client:
                groups = client.tables(source)
            return {group: [{"name": name, "person": name in jobs.PERSON_TABLES}
                            for name in names if jobs.TABLE_NAME.match(name)]
                    for group, names in groups.items()}
        await self.run(work)


class JobsHandler(_Api):
    @web.authenticated
    async def post(self) -> None:
        body = self.body()

        def work() -> dict[str, str]:
            source = _source(body)
            cohort = body.get("cohort_id")
            if cohort is not None and (isinstance(cohort, bool) or not isinstance(cohort, int)
                                       or cohort < 0):
                raise _Invalid("the cohort id must be a whole number")
            if body.get("format") == "events":
                include = body.get("include")
                if (not isinstance(include, list) or not include
                        or not all(isinstance(c, str) and c in wb.CATEGORIES for c in include)):
                    raise _Invalid("choose at least one category")
                tables, options = [], {"events": True, "include": list(dict.fromkeys(include))}
            elif body.get("format", "tables") == "tables":
                tables = body.get("tables")
                if (not isinstance(tables, list) or not tables or len(tables) > 200
                        or not all(isinstance(t, str) and jobs.TABLE_NAME.match(t) for t in tables)):
                    raise _Invalid("choose at least one table")
                tables, options = list(dict.fromkeys(tables)), {}
            else:
                raise _Invalid("unknown format")
            transfer = body.get("transfer", "arrow")
            if transfer not in ("arrow", "json"):
                raise _Invalid("unknown transfer format")
            jobs.remove_expired(self.keep_days)
            client = _connect(body, transfer)
            job = self.manager.start(client, source, tables, cohort, bool(body.get("readable")),
                                     **options)
            return {"id": job.id}
        await self.run(work)


class JobHandler(_Api):
    def _job(self, job_id: str) -> jobs.Job:
        job = self.manager.get(job_id)
        if job is None:
            raise web.HTTPError(404)
        return job

    @web.authenticated
    def get(self, job_id: str) -> None:
        try:
            since = max(0, int(self.get_query_argument("since", "0")))
        except ValueError:
            since = 0
        self.reply(self._job(job_id).snapshot(since))

    @web.authenticated
    def delete(self, job_id: str) -> None:
        self._job(job_id).cancel()
        self.reply({"ok": True})


class DownloadsHandler(_Api):
    @web.authenticated
    async def get(self) -> None:
        await self.run(lambda: jobs.list_downloads(self.keep_days))


class DownloadHandler(_Api):
    @web.authenticated
    async def delete(self, name: str) -> None:
        running = self.manager.running()
        if running and running.path and running.path.name == name:
            return self.fail("job_running")

        def work() -> dict[str, bool]:
            if not jobs.delete_download(name):
                raise web.HTTPError(404)
            return {"ok": True}
        await self.run(work)


def setup_handlers(web_app: web.Application, keep_days: int = jobs.DEFAULT_KEEP_DAYS) -> str:
    """Add the page and its API to Jupyter's web application; returns the page's path."""
    base = url_path_join(web_app.settings["base_url"], ROUTE)
    web_app.settings[_JOBS] = jobs.JobManager()
    web_app.settings[_KEEP_DAYS] = keep_days
    api = url_path_join(base, "api")
    web_app.add_handlers(".*$", [
        (base, web.RedirectHandler, {"url": base + "/"}),
        (base + "/", PageHandler),
        (url_path_join(base, "static", r"([a-z0-9./-]+)"), AssetHandler),
        (url_path_join(api, "state"), StateHandler),
        (url_path_join(api, "key"), KeyHandler),
        (url_path_join(api, "sources"), SourcesHandler),
        (url_path_join(api, "cohorts"), CohortsHandler),
        (url_path_join(api, "tables"), TablesHandler),
        (url_path_join(api, "jobs"), JobsHandler),
        (url_path_join(api, "jobs", r"([0-9a-f]{16})"), JobHandler),
        (url_path_join(api, "downloads"), DownloadsHandler),
        (url_path_join(api, "downloads", r"([A-Za-z0-9_-]+)"), DownloadHandler),
    ])
    return base + "/"
