"""
A web page to download OMOP data through the WebAPI Data Access plugin, for
people who do not want to write code to do it. It is a Jupyter server
extension: each user's own Jupyter server serves it at <base_url>data-access/,
so downloads run as that user and land where their notebooks can read them.
"""


def _jupyter_server_extension_points() -> list[dict[str, str]]:
    return [{"module": "data_access_ui"}]


def _load_jupyter_server_extension(serverapp) -> None:
    from .handlers import setup_handlers
    from .jobs import DEFAULT_KEEP_DAYS

    # How long the page's downloads stay on disk, set by an administrator in a
    # Jupyter config file: c.DataAccessUI.keep_days = 30 (0 keeps them forever).
    section = serverapp.config.get("DataAccessUI") or {}
    keep_days = section.get("keep_days", DEFAULT_KEEP_DAYS)
    if isinstance(keep_days, bool) or not isinstance(keep_days, int) or keep_days < 0:
        serverapp.log.warning("WebAPI Data Access UI: DataAccessUI.keep_days must be a whole number "
                              "of days, 0 or more; using %d", DEFAULT_KEEP_DAYS)
        keep_days = DEFAULT_KEEP_DAYS
    path = setup_handlers(serverapp.web_app, keep_days)
    serverapp.log.info("WebAPI Data Access UI: page at %s; downloads kept %s", path,
                       f"{keep_days} days" if keep_days else "until deleted")
