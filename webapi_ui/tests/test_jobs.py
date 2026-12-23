"""Downloads, the downloads list and the saved key, against the fake plugin."""

import json
import os
import stat
from datetime import datetime, timedelta

import pyarrow as pa
import pyarrow.parquet as pq
import pytest

import webapi_data_access as wb
from conftest import wait_for
from data_access_ui import jobs


def start(connect, tables, cohort_id=None, readable=False, **format_):
    return jobs.JobManager().start(connect(), "SRC", tables, cohort_id, readable, **format_)


def test_download_writes_one_parquet_file_per_table(connect):
    job = wait_for(start(connect, ["person", "measurement", "concept_relationship"], cohort_id=42))
    snapshot = job.snapshot()

    assert snapshot["status"] == "done", snapshot["error"]
    assert snapshot["progress"] == 1.0
    assert snapshot["persons"] == 3
    folder = job.path
    assert folder.parent == wb.data_dir() / "kept"
    assert sorted(p.name for p in folder.glob("*.parquet")) == [
        "concept_relationship.parquet", "measurement.parquet", "person.parquet"]
    assert not (folder / ".parts").exists()
    assert (folder / ".gitignore").read_text() == "*\n"
    if os.name == "posix":
        assert stat.S_IMODE(folder.stat().st_mode) == 0o700

    person = pq.read_table(folder / "person.parquet")
    assert sorted(person["person_id"].to_pylist()) == [1, 2, 3]
    assert person.schema.field("person_id").type == pa.int64()
    assert pq.read_table(folder / "concept_relationship.parquet").num_rows == 2
    rows = {t["name"]: t["rows"] for t in snapshot["tables"]}
    assert rows == {"person": 3, "measurement": 3, "concept_relationship": 2}
    assert snapshot["path"] == str(folder)
    assert snapshot["files"] == ["concept_relationship", "measurement", "person"]

    codes = [event["code"] for event in snapshot["events"]]
    assert codes[0] == "start" and codes[-1] == "done"
    assert "persons" in codes

    info = json.loads((folder / "download.json").read_text())
    assert info[jobs.UI_MARKER] is True and info["keep"] is True
    assert info["tables"] == ["concept_relationship", "measurement", "person"]


def test_simple_format_writes_one_events_table(connect):
    job = wait_for(start(connect, [], cohort_id=42, events=True,
                         include=["condition", "drug", "measurement"]))
    snapshot = job.snapshot()
    assert snapshot["status"] == "done", snapshot["error"]
    assert snapshot["kind"] == "events"
    assert snapshot["files"] == ["events"]
    assert sorted(p.name for p in job.path.glob("*.parquet")) == ["events.parquet"]

    events = pq.read_table(job.path / "events.parquet")
    assert events.schema == wb.EVENT_SCHEMA
    assert set(events["domain"].to_pylist()) == {"condition", "drug", "measurement"}
    assert "Type 2 diabetes mellitus" in events["concept"].to_pylist()
    # Sorted by person (batches are merged in person order, each sorted).
    assert events["person_id"].to_pylist() == sorted(events["person_id"].to_pylist())
    assert snapshot["tables"] == [{"name": "events", "person": True, "status": "done",
                                   "rows": events.num_rows}]
    info = json.loads((job.path / "download.json").read_text())
    assert info["kind"] == "events" and info["include"] == ["condition", "drug", "measurement"]
    assert jobs.list_downloads()[0]["kind"] == "events"


def test_simple_format_default_categories(connect):
    job = wait_for(start(connect, [], cohort_id=1, events=True, include=None))
    domains = set(pq.read_table(job.path / "events.parquet")["domain"].to_pylist())
    assert "note" not in domains  # opt-in only
    assert {"condition", "measurement"} <= domains
    defaults = {c["name"] for c in jobs.categories() if c["default"]}
    assert "note" not in defaults and "condition" in defaults
    assert {c["name"] for c in jobs.categories()} == set(wb.CATEGORIES)


def test_events_are_read_incrementally(connect):
    job = wait_for(start(connect, ["person"], cohort_id=1))
    everything = job.snapshot()["events"]
    assert job.snapshot(since=len(everything) - 1)["events"] == everything[-1:]
    assert job.snapshot(since=len(everything))["events"] == []


def test_readable_names_replace_concept_ids(connect):
    job = wait_for(start(connect, ["person"], cohort_id=1, readable=True))
    person = pq.read_table(job.path / "person.parquet")
    assert "gender_concept_id" not in person.column_names
    assert set(person["gender_concept"].to_pylist()) == {"MALE", "FEMALE"}


def test_tables_missing_from_the_cdm_are_reported_not_written(connect):
    job = wait_for(start(connect, ["person", "episode"], cohort_id=1))
    states = {t["name"]: t["status"] for t in job.snapshot()["tables"]}
    assert states == {"person": "done", "episode": "absent"}
    assert not (job.path / "episode.parquet").exists()
    assert any(e["code"] == "table_absent" and e["params"]["table"] == "episode"
               for e in job.snapshot()["events"])


def test_empty_tables_still_get_a_readable_file(connect):
    job = wait_for(start(connect, ["death"], cohort_id=1))
    death = pq.read_table(job.path / "death.parquet")
    assert death.num_rows == 0
    assert "death_date" in death.column_names


def test_access_refused_fails_clearly_and_leaves_nothing(connect, fake):
    fake.fail("person-ids", ["403"])
    job = wait_for(start(connect, ["person"], cohort_id=1))
    snapshot = job.snapshot()
    assert snapshot["status"] == "failed"
    assert snapshot["error"]["code"] == "forbidden"
    assert snapshot["events"][-1]["level"] == "error"
    assert snapshot["tables"][0]["status"] == "failed"
    assert snapshot["path"] is None
    assert not job.path.exists()


def test_retries_show_in_the_log_and_the_download_succeeds(connect, fake):
    fake.fail("person-data", ["503"])
    job = wait_for(start(connect, ["person"], cohort_id=1))
    snapshot = job.snapshot()
    assert snapshot["status"] == "done"
    assert any(e["code"] == "retry" for e in snapshot["events"])


def test_cancel_deletes_partial_files(connect):
    job = jobs.Job("SRC", ["person"], 1, False)
    job.cancel()
    jobs.run_job(job, connect())
    assert job.status == "cancelled"
    assert not job.path.exists()
    assert [e["code"] for e in job.snapshot()["events"]][-1] == "cancelled"


def test_one_download_at_a_time(connect):
    manager = jobs.JobManager()
    first = manager.start(connect(), "SRC", ["person"], 1, False)
    if first.running:
        with pytest.raises(jobs.JobRunning):
            manager.start(connect(), "SRC", ["person"], 1, False)
    wait_for(first)
    wait_for(manager.start(connect(), "SRC", ["person"], 1, False))


def test_merge_unifies_types_that_differ_between_batches(tmp_path):
    parts = tmp_path / "parts"
    parts.mkdir()
    pq.write_table(pa.table({"id": pa.array([1], pa.int32()), "x": pa.nulls(1)}), parts / "part-000000.parquet")
    pq.write_table(pa.table({"id": pa.array([2], pa.int64()), "x": pa.nulls(1)}), parts / "part-000001.parquet")
    pq.write_table(pa.table({"id": pa.array([3], pa.int64()), "x": pa.array(["a"])}), parts / "part-000002.parquet")
    pq.write_table(pa.table({"id": pa.array([4], pa.int64()), "y": pa.nulls(1)}), parts / "part-000003.parquet")
    jobs._merge(parts, tmp_path / "out.parquet")
    table = pq.read_table(tmp_path / "out.parquet")
    assert table.schema.field("id").type == pa.int64()
    assert table.schema.field("x").type == pa.string()
    assert table.schema.field("y").type == pa.string()  # empty everywhere: text
    assert table["id"].to_pylist() == [1, 2, 3, 4]
    assert table["x"].to_pylist() == [None, None, "a", None]


@pytest.mark.parametrize(("error", "code"), [
    (wb.WebApiDataAccessError("WebAPI Data Access error (401): no"), "bad_key"),
    (wb.WebApiDataAccessError("WebAPI Data Access error (403): no"), "forbidden"),
    (wb.WebApiDataAccessError("WebAPI Data Access error (429): busy"), "busy"),
    (wb.WebApiDataAccessError("WebAPI Data Access error (503): down"), "server"),
    (wb.WebApiDataAccessError("GET sources failed: connection refused"), "network"),
    (wb.WebApiDataAccessError("WebAPI Data Access returned incomplete JSON"), "server"),
    (ValueError("No API key found. Set ..."), "no_key"),
    (OSError(28, "No space left on device"), "disk"),
    (RuntimeError("?"), "unknown"),
])
def test_errors_are_classified(error, code):
    assert jobs.classify(error)[0] == code


# ---------------------------------------------------------------------- downloads on disk

def test_downloads_are_listed_and_deleted(connect):
    job = wait_for(start(connect, ["person"], cohort_id=7))
    # A download made in a notebook (keep=True) is not the page's: not listed.
    with connect() as client:
        notebook = client.download_tables("SRC", cohort_id=7, keep=True)

    listed = jobs.list_downloads()
    assert [d["name"] for d in listed] == [job.path.name]
    assert listed[0]["tables"] == ["person"]
    assert listed[0]["cohort_id"] == 7
    assert listed[0]["size"] > 0

    assert jobs.delete_download(notebook.path.name) is False
    assert notebook.path.exists()
    assert jobs.delete_download("../data") is False
    assert jobs.delete_download(job.path.name) is True
    assert not job.path.exists()
    assert jobs.list_downloads() == []


def _age(folder, days):
    """Pretend a download was made days ago."""
    info_file = folder / wb.DownloadFolder.INFO_FILE
    info = json.loads(info_file.read_text())
    info["created"] = (datetime.now() - timedelta(days=days)).isoformat(timespec="seconds")
    info_file.write_text(json.dumps(info))


def test_old_downloads_are_deleted_automatically(connect):
    old = wait_for(start(connect, ["person"]))
    recent = wait_for(start(connect, ["person"]))
    _age(old.path, 31)
    _age(recent.path, 29)
    with connect() as client:  # a download made in a notebook is never touched
        notebook = client.download_tables("SRC", cohort_id=7, keep=True)
    _age(notebook.path, 400)

    listed = {d["name"]: d for d in jobs.list_downloads(keep_days=30)}
    assert listed[recent.path.name]["expires"].startswith(
        (datetime.now() + timedelta(days=1)).date().isoformat())
    assert jobs.list_downloads()[0]["expires"] is None  # 0: kept forever

    assert jobs.remove_expired(0) == []
    assert jobs.remove_expired(30) == [old.path.name]
    assert not old.path.exists()
    assert recent.path.exists() and notebook.path.exists()


def test_figures_are_recorded_for_estimates(connect):
    assert jobs.estimate_basis("SRC") == {}
    wait_for(start(connect, ["person", "concept_relationship"]))
    basis = jobs.estimate_basis("SRC")["tables"]
    assert basis["persons"] == 3
    # Only the person-level files count: shared tables do not grow with people.
    job = wait_for(start(connect, ["person"]))
    assert jobs.estimate_basis("SRC")["tables"]["bytes"] == (job.path / "person.parquet").stat().st_size
    info = json.loads((job.path / wb.DownloadFolder.INFO_FILE).read_text())
    assert info["persons"] == 3 and info["seconds"] >= 0
    # Shared tables alone: no people, nothing to learn from.
    wait_for(start(connect, ["concept_relationship"]))
    assert jobs.estimate_basis("SRC")["tables"]["bytes"] == (job.path / "person.parquet").stat().st_size
    assert jobs.estimate_basis("OTHER") == {}


def test_json_fallback_is_reported(connect, fake):
    fake.arrow = False  # the server has Arrow turned off
    job = wait_for(jobs.JobManager().start(connect(transfer="arrow"), "SRC", ["person"], None, False))
    assert job.status == "done"
    codes = [e["code"] for e in job.snapshot()["events"]]
    assert codes.count("json_fallback") == 1
    assert "retry" not in codes


def test_shared_tables_are_read_page_by_page(connect, monkeypatch):
    monkeypatch.setattr(jobs, "PAGE_SIZE", 1)
    job = wait_for(start(connect, ["concept_relationship"]))
    assert job.status == "done", job.error
    assert job.tables["concept_relationship"]["rows"] == 2
    assert len(pq.read_table(job.path / "concept_relationship.parquet")) == 2


# ---------------------------------------------------------------------- key in the config file

def test_save_and_forget_key_keep_other_settings(config_file):
    config_file.parent.mkdir(parents=True)
    config_file.write_text('base_url = "https://example.org/WebAPI"\n')
    jobs.save_api_key('se"cr\\et-é')
    assert wb.read_config() == {"base_url": "https://example.org/WebAPI", "api_key": 'se"cr\\et-é'}
    if os.name == "posix":
        assert stat.S_IMODE(config_file.stat().st_mode) == 0o600
    assert jobs.key_location() == "file"

    jobs.forget_api_key()
    assert wb.read_config() == {"base_url": "https://example.org/WebAPI"}
    assert jobs.key_location() is None


def test_key_in_environment_wins(monkeypatch):
    monkeypatch.setenv(wb.API_KEY_ENV, "k")
    assert jobs.key_location() == "env"


def test_config_with_other_value_types_is_not_overwritten(config_file):
    config_file.parent.mkdir(parents=True)
    config_file.write_text("max_workers = 4\n")
    with pytest.raises(ValueError):
        jobs.save_api_key("k")
    assert config_file.read_text() == "max_workers = 4\n"
