"""Tests of downloads to disk: writing, reading back, and cleanup."""

import os
import subprocess
import sys
import textwrap
from pathlib import Path

import pandas as pd
import pyarrow.dataset as ds
import pytest

import webapi_data_access as wb

TESTS = Path(__file__).resolve().parent


@pytest.fixture
def events(client):
    """The cohort's events in memory, to compare downloads with."""
    return client.person_events("SRC", cohort_id=7)


# ---------------------------------------------------------------- reading back

def read(data, table=None, **kwargs):
    """A download's table read back with pyarrow, as pandas: what users do."""
    return data.dataset(table).to_table(**kwargs).to_pandas(types_mapper=pd.ArrowDtype)


def test_download_reads_back_the_same_events(client, events):
    data = client.download("SRC", cohort_id=7)
    assert data.tables == ["events"]
    pd.testing.assert_frame_equal(read(data), events)


def test_dataset_reads_only_what_is_asked(client):
    data = client.download("SRC", cohort_id=7)
    events = data.dataset()
    assert events.count_rows(filter=ds.field("concept") == "Systolic blood pressure") == 3

    some = read(data, columns=["person_id", "value_number"],
                filter=ds.field("domain").isin(["drug", "measurement"]) & (ds.field("person_id") == 1))
    assert list(some.columns) == ["person_id", "value_number"]
    assert sorted(some["value_number"]) == [141.0, 180.0]
    assert events.head(5).num_rows == 5
    assert len(events.files) >= 2  # one Parquet file per batch of persons


def test_bad_table_name_explains_what_exists(client):
    data = client.download("SRC", [1])
    with pytest.raises(ValueError, match="No table 'measurement'.*events"):
        data.dataset("measurement")


def test_empty_download_is_readable(client):
    data = client.download("SRC", [])
    assert read(data).empty
    assert list(read(data).columns) == wb.EVENT_COLUMNS


def test_download_tables_keeps_each_omop_table(client):
    data = client.download_tables("SRC", cohort_id=7, tables=["person", "measurement"],
                                  human_readable=True)
    assert data.tables == ["measurement", "person"]
    with pytest.raises(ValueError, match="Choose a table: measurement, person"):
        data.dataset()
    m = read(data, "measurement", filter=ds.field("person_id") == 2)
    assert m["measurement_concept"].tolist() == ["Systolic blood pressure"]


@pytest.mark.usefixtures("key_in_environment")
def test_module_level_download(data_dir):
    data = wb.download(cohort=7, include=["labs"], show_progress=False)
    assert set(read(data)["domain"]) == {"measurement"}
    assert data.path.is_relative_to(data_dir)


# ---------------------------------------------------------------- where files go

def test_session_download_goes_in_a_private_session_folder(client, data_dir):
    data = client.download("SRC", [1])
    session = data.path.parent
    assert session.parent == data_dir
    assert session.name.startswith(f"session-{os.getpid()}-")
    assert not data.kept
    assert (data.path / ".gitignore").read_text() == "*\n"
    if os.name == "posix":
        assert data.path.stat().st_mode & 0o077 == 0
        assert session.stat().st_mode & 0o077 == 0
    assert "deleted when this session ends" in repr(data)


def test_kept_download_can_be_reopened_and_deleted(client, data_dir):
    data = client.download("SRC", [1], keep=True)
    assert data.path.parent == data_dir / "kept"
    assert data.kept

    again = wb.open_download(data.path)
    pd.testing.assert_frame_equal(read(again), read(data))

    again.delete()
    assert not data.path.exists()
    assert "deleted" in repr(data)


def test_chosen_folder_must_be_new_or_empty(client, tmp_path):
    used = tmp_path / "used"
    used.mkdir()
    (used / "precious.txt").write_text("do not touch")
    with pytest.raises(ValueError, match="not empty"):
        client.download("SRC", [1], folder=used)
    assert (used / "precious.txt").exists()

    data = client.download("SRC", [1], folder=tmp_path / "new", keep=True)
    assert data.path == tmp_path / "new"


def test_failed_download_leaves_nothing_behind(client, fake, data_dir):
    fake.fail("person-data", ["403"])
    with pytest.raises(wb.WebApiDataAccessError):
        client.download("SRC", [1])
    leftovers = [p for p in data_dir.rglob("*") if p.is_file()]
    assert leftovers == []


def test_open_download_refuses_other_folders(tmp_path):
    with pytest.raises(ValueError, match="not a WebAPI Data Access download"):
        wb.open_download(tmp_path)


# ---------------------------------------------------------------- cleanup at session end

def run_session(fake, data_dir, ending):
    """
    Run a separate Python session that downloads, then ends with `ending`;
    returns the download's path.
    """
    script = textwrap.dedent(f"""
        import os, sys
        sys.path[:0] = [{str(TESTS.parent)!r}]
        import webapi_data_access as wb
        data = wb.WebApiDataAccessConnection(api_key="k", base_url={fake.base_url!r},
                                        show_progress=False).download("SRC", [1])
        print(data.path, flush=True)
        {ending}
    """)
    env = {**os.environ, wb.DATA_DIR_ENV: str(data_dir)}
    result = subprocess.run([sys.executable, "-c", script], env=env, capture_output=True,
                            text=True, timeout=60)
    assert result.stdout, result.stderr
    return Path(result.stdout.strip())


def test_session_files_are_deleted_when_python_exits(fake, data_dir):
    path = run_session(fake, data_dir, "pass")
    assert not path.exists()
    assert not path.parent.exists()  # the session folder too


@pytest.mark.skipif(os.name != "posix", reason="leftovers are only swept on POSIX")
def test_crashed_session_files_are_deleted_by_the_next_download(fake, data_dir, client):
    path = run_session(fake, data_dir, "os._exit(1)")  # no cleanup, as after a crash
    assert path.exists()

    client.download("SRC", [1])
    assert not path.exists()


@pytest.mark.skipif(os.name != "posix", reason="leftovers are only swept on POSIX")
def test_running_sessions_are_left_alone(fake, data_dir, client):
    mine = client.download("SRC", [1])
    other_live = data_dir / f"session-{os.getppid()}-abcd"
    other_live.mkdir()
    wb.DownloadFolder._session_dir = None  # as if this were a new session
    client.download("SRC", [1])
    assert other_live.exists()
    assert mine.path.exists()
