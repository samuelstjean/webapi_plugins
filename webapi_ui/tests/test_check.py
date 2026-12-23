"""The administrators' check, against the fake plugin and the real Python kernel of this environment."""

import importlib.util

import pytest

import webapi_data_access as wb
from data_access_ui import check


@pytest.fixture(autouse=True)
def server_is_fake(fake, monkeypatch):
    monkeypatch.setenv(wb.BASE_URL_ENV, fake.base_url)


def test_webapi_and_plugin_answer(fake):
    assert [r.ok for r in check.check_webapi()] == [True]
    fake.fail("sources", ["404"])
    [result] = check.check_webapi()
    assert result.ok is False and "plugin does not" in result.detail


def test_webapi_unreachable(monkeypatch):
    monkeypatch.setenv(wb.BASE_URL_ENV, "http://127.0.0.1:9/WebAPI")
    [result] = check.check_webapi()
    assert result.ok is False and "cannot be reached" in result.detail


@pytest.mark.skipif(importlib.util.find_spec("ipykernel") is None, reason="ipykernel is not installed")
def test_kernel_packages_are_checked_in_the_kernel_itself(monkeypatch):
    monkeypatch.setitem(check.NEEDS, "python", ["pyarrow", "no_such_package"])  # pyarrow: found
    results = check.check_kernels(timeout=60)
    python = [r for r in results if r.what.startswith("kernel") and "python" in r.what.lower()]
    assert python, results
    assert all(r.ok is False and "missing no_such_package" in r.detail
               and "pip install no_such_package" in r.detail for r in python)
    assert "pyarrow" not in python[0].detail.split("Install")[0]  # found, so not listed as missing


def test_main_exit_code(fake, capsys):
    code = check.main(["--no-kernels"])
    printed = capsys.readouterr().out
    assert "WebAPI and the WebAPI Data Access plugin" in printed
    # The extension is installed in this environment, or not: the exit code says which.
    assert code == (0 if "FAIL" not in printed else 1)
    fake.fail("sources", ["404"])
    assert check.main(["--no-kernels"]) == 1
