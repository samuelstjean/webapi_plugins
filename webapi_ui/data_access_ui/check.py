"""
data-access-ui-check: for administrators, on the JupyterHub machine, in the
single-user environment. Checks that the page can work for users: the
extension is installed, WebAPI and the plugin answer, and each Python, R and
Julia kernel has the packages the page's notebook lines use. Exits with 1 if
something is missing, so it can run after an upgrade or in a deployment script.

    data-access-ui-check                 # everything
    data-access-ui-check --no-kernels    # skip starting the kernels (faster)

Each kernel is started once, as the user running the command, and asked which
packages it can find; nothing is installed or changed.
"""

import argparse
import queue
import sys
from dataclasses import dataclass
from pathlib import Path

from . import jobs

# Packages the notebook lines use, by kernel language: on demand, then "load everything".
NEEDS = {
    "python": ["pyarrow", "pandas"],
    "r": ["arrow", "dplyr"],
    "julia": ["DuckDB", "DataFrames", "Parquet2"],
}
INSTALL = {
    "python": "pip install {names}  (or conda install {names}), in the kernel's environment",
    "r": 'install.packages(c({quoted})), in R, for every user (site library)',
    "julia": 'using Pkg; Pkg.add([{quoted}]), in the shared Julia depot (JULIA_DEPOT_PATH)',
}
# Code that prints the missing packages on one line, after a marker.
MARKER = "PACKAGES_MISSING:"
PROBES = {
    "python": 'import importlib.util as _u; print("{marker}" + ",".join(m for m in {names!r} '
              'if _u.find_spec(m) is None))',
    "r": 'cat("{marker}", paste(Filter(function(p) !nzchar(system.file(package = p)), '
         'c({quoted})), collapse = ","), "\\n", sep = "")',
    "julia": 'println("{marker}", join(filter(p -> Base.find_package(p) === nothing, '
             '[{quoted}]), ","))',
}


@dataclass
class Result:
    ok: bool | None  # None: a warning, not a failure
    what: str
    detail: str = ""


def check_installation() -> list[Result]:
    prefix = Path(sys.prefix)
    config = prefix / "etc" / "jupyter" / "jupyter_server_config.d" / "data_access_ui.json"
    lab = prefix / "share" / "jupyter" / "labextensions" / "data-access-ui" / "package.json"
    return [
        Result(config.is_file(), "page turned on for Jupyter servers",
               str(config) if config.is_file() else
               f"{config} missing: jupyter server extension enable --sys-prefix data_access_ui"),
        Result(lab.is_file(), "JupyterLab extension (tile, drawer, status bar)",
               str(lab.parent) if lab.is_file() else f"{lab.parent} missing: pip install ./webapi_ui again"),
    ]


def check_webapi() -> list[Result]:
    """WebAPI and the plugin answer. No API key: a refusal (401, 403) proves the plugin is there."""
    import requests

    url = jobs.server_url()
    try:
        response = requests.get(f"{url}/data-access/sources", timeout=15,
                                headers={"Accept": "application/json"})
    except requests.RequestException as exc:
        return [Result(False, f"WebAPI at {url}", f"cannot be reached: {exc}")]
    if response.status_code in (200, 401, 403):
        return [Result(True, f"WebAPI and the WebAPI Data Access plugin at {url}")]
    if response.status_code == 404:
        return [Result(False, f"WebAPI Data Access plugin at {url}",
                       "WebAPI answers but the plugin does not (404): is it installed? "
                       "Is the URL right (it ends in /WebAPI)?")]
    return [Result(False, f"WebAPI at {url}", f"answered {response.status_code}")]


def _probe(kernel_name: str, code: str, timeout: float) -> str:
    """Run code in a fresh kernel and return what it printed."""
    from jupyter_client.manager import start_new_kernel

    manager, client = start_new_kernel(kernel_name=kernel_name, startup_timeout=timeout)
    output: list[str] = []
    try:
        def hook(message):
            content = message.get("content", {})
            if message.get("msg_type") == "stream":
                output.append(content.get("text", ""))
            elif message.get("msg_type") == "error":
                output.append("\n".join(content.get("traceback", [])))
        client.execute_interactive(code, timeout=timeout, output_hook=hook)
    except (TimeoutError, queue.Empty):
        output.append("(no answer in time)")
    finally:
        client.stop_channels()
        manager.shutdown_kernel(now=True)
    return "".join(output)


def check_kernels(timeout: float = 120) -> list[Result]:
    from jupyter_client.kernelspec import KernelSpecManager

    specs = KernelSpecManager().get_all_specs()
    results = []
    seen = set()
    for name, info in sorted(specs.items()):
        spec = info["spec"]
        language = (spec.get("language") or "").lower()
        label = f"kernel {spec.get('display_name') or name} ({name})"
        if language not in NEEDS:
            results.append(Result(None, label, f"language {language or '?'}: the page gives no line for it"))
            continue
        seen.add(language)
        names = NEEDS[language]
        quoted = ", ".join(f'"{n}"' for n in names)
        code = PROBES[language].format(marker=MARKER, names=names, quoted=quoted)
        try:
            printed = _probe(name, code, timeout)
        except Exception as exc:  # the kernel does not start: say so, check the others
            results.append(Result(False, label, f"does not start: {exc}"))
            continue
        line = next((part for part in printed.splitlines() if part.startswith(MARKER)), None)
        if line is None:
            results.append(Result(False, label, "could not check its packages:\n" + printed.strip()[-500:]))
            continue
        missing = [n for n in line[len(MARKER):].strip().split(",") if n]
        if missing:
            install = INSTALL[language].format(names=" ".join(missing),
                                              quoted=", ".join(f'"{n}"' for n in missing))
            results.append(Result(False, label, f"missing {', '.join(missing)}. Install: {install}"))
        else:
            results.append(Result(True, label, ", ".join(names)))
    for language in NEEDS:
        if language not in seen:
            results.append(Result(None, f"no {language.capitalize() if language != 'r' else 'R'} kernel",
                                  "users of that language cannot run the page's lines here"))
    return results


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="data-access-ui-check", description=__doc__.split("\n\n")[0],
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--no-kernels", action="store_true", help="do not start the kernels")
    parser.add_argument("--timeout", type=float, default=120,
                        help="seconds to wait for each kernel (default 120)")
    options = parser.parse_args(argv)

    results = check_installation() + check_webapi()
    if not options.no_kernels:
        print("Starting each kernel to check its packages…", flush=True)
        results += check_kernels(options.timeout)
    for result in results:
        mark = {True: "OK  ", False: "FAIL", None: "NOTE"}[result.ok]
        print(f"{mark}  {result.what}")
        if result.detail:
            for line in result.detail.splitlines():
                print(f"      {line}")
    failed = sum(r.ok is False for r in results)
    print(f"\n{failed} problem(s) found." if failed else "\nEverything the page needs is here.")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
