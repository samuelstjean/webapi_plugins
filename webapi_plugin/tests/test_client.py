"""Tests of the Python client against the fake plugin (no WebAPI needed)."""

import datetime
import logging
import os

import pandas as pd
import pytest

import webapi_data_access as wb
from webapi_data_access import EVENT_COLUMNS, WebApiDataAccessConnection, load

ARROW = wb.ARROW_MEDIA_TYPE


def tables_requested(fake):
    return fake.last_body()["tables"]


def last_content_type_asked(fake):
    return fake.requests[-1][3].get("Accept", "")


# ---------------------------------------------------------------- transfer format

def test_auto_asks_for_arrow_and_json_asks_for_json(connect, fake):
    connect().person_data("SRC", [1])
    assert ARROW in last_content_type_asked(fake)
    connect(transfer="json").person_data("SRC", [1])
    assert ARROW not in last_content_type_asked(fake)


def test_arrow_and_json_give_the_same_results(connect):
    via_arrow = connect(transfer="auto").person_events("SRC", cohort_id=7, include="all")
    via_json = connect(transfer="json").person_events("SRC", cohort_id=7, include="all")
    pd.testing.assert_frame_equal(via_arrow, via_json)

    raw_arrow = connect(transfer="auto").person_data("SRC", [1, 2], human_readable=True)
    raw_json = connect(transfer="json").person_data("SRC", [1, 2], human_readable=True)
    for name in raw_arrow:
        pd.testing.assert_frame_equal(raw_arrow[name], raw_json[name], check_dtype=False)


def test_server_without_arrow_falls_back_to_json(connect, fake, caplog):
    fake.arrow = False
    events = connect(transfer="auto").person_events("SRC", [1])
    assert len(events) > 0
    assert caplog.records == []  # auto: silent

    connect(transfer="arrow").person_events("SRC", [1])
    assert "answered in JSON" in caplog.text  # arrow asked explicitly: say why it is slower


def test_unknown_transfer_is_refused(connect):
    with pytest.raises(ValueError, match="transfer must be"):
        connect(transfer="parquet")


# ---------------------------------------------------------------- person data

def test_person_data_returns_dataframes_with_real_types(client):
    data = client.person_data("SRC", [1, 2])

    m = data["measurement"]
    assert isinstance(m, pd.DataFrame)
    assert str(m["person_id"].dtype) == "int64[pyarrow]"
    assert str(m["measurement_date"].dtype) == "date32[day][pyarrow]"
    assert m.loc[m["person_id"] == 1, "value_as_number"].item() == 141.0
    assert m["value_as_concept_id"].isna().all()


def test_human_readable_replaces_concept_ids_by_names(client):
    data = client.person_data("SRC", [1], human_readable=True)

    assert list(data["person"].columns) == ["person_id", "gender_concept", "year_of_birth"]
    assert data["person"].iloc[0].tolist() == [1, "MALE", 1961]
    m = data["measurement"].iloc[0]
    assert m["measurement_concept"] == "Systolic blood pressure"
    assert m["unit_concept"] == "millimeter mercury column"
    assert pd.isna(m["value_as_concept"])


def test_person_events_is_one_flat_sorted_table(client, fake):
    events = client.person_events("SRC", cohort_id=7)

    assert list(events.columns) == EVENT_COLUMNS
    assert tables_requested(fake)[0] == "person"
    # 3 cohort members x (observation period, condition, drug, measurement)
    assert len(events) == 12
    assert events["person_id"].is_monotonic_increasing
    p1 = events[events["person_id"] == 1]
    assert p1["domain"].tolist() == ["observation_period", "condition", "drug", "measurement"]
    sbp = p1[p1["domain"] == "measurement"].iloc[0]
    assert (sbp["value_number"], sbp["value_text"], sbp["unit"], sbp["type"], sbp["gender"]) == \
        (141.0, "141", "millimeter mercury column", "EHR", "MALE")
    assert sbp["start_date"] == datetime.date(2019, 2, 4)
    drug = p1[p1["domain"] == "drug"].iloc[0]
    # quantity is the amount dispensed: no unit
    assert (drug["value_number"], drug["visit_occurrence_id"]) == (180.0, 401)
    assert pd.isna(drug["unit"])


def test_person_events_types(client):
    events = client.person_events("SRC", [1])
    assert str(events["person_id"].dtype) == "int64[pyarrow]"
    assert str(events["start_date"].dtype) == "date32[day][pyarrow]"
    assert str(events["value_number"].dtype) == "double[pyarrow]"


def test_person_events_leaves_out_notes_and_eras_by_default(client, fake):
    client.person_events("SRC", [1])
    assert "note" not in tables_requested(fake)
    assert "drug_era" not in tables_requested(fake)

    events = client.person_events("SRC", [1], include="all")
    assert "note" in tables_requested(fake)
    assert "drug_era" in tables_requested(fake)
    note = events[events["domain"] == "note"].iloc[0]
    assert note["value_text"] == "note of 1"


def test_person_events_of_no_one_is_empty(client):
    events = client.person_events("SRC", [])
    assert events.empty
    assert list(events.columns) == EVENT_COLUMNS


def test_table_pages_and_human_readable(client):
    table = client.table("SRC", "concept_relationship", human_readable=True)
    assert isinstance(table, pd.DataFrame)
    assert len(table) == 2
    # concept_id_1 does not end in _concept_id: left as is
    assert list(table.columns) == ["concept_id_1", "concept_id_2", "relationship_id"]
    assert len(client.table("SRC", "concept_relationship", page_size=1)) == 2


def test_iter_table_pages(client, fake):
    pages = list(client.iter_table_pages("SRC", "concept_relationship", page_size=1))
    assert sum(p.num_rows for p in pages) == 2
    assert all(p.num_rows for p in pages)  # no empty page at the end
    assert pages[0].column_names == ["concept_id_1", "concept_id_2", "relationship_id"]
    offsets = [path.split("offset=")[1].split("&")[0] for _, path, _, _ in fake.requests
               if "/tables/" in path]
    assert offsets[:2] == ["0", "2"]  # the next page starts after the rows received


def test_cohort_definitions_come_from_webapi_itself(client, fake):
    assert client.cohort_definitions() == [{"id": 7, "name": "Hypertension, adults"},
                                           {"id": 42, "name": "Type 2 diabetes"}]
    method, path, _, headers = fake.requests[-1]
    assert (method, path) == ("GET", "/WebAPI/cohortdefinition")  # not under /data-access/
    assert headers["X-API-KEY"] == "k"


def test_cohort_counts(client, fake):
    assert client.cohort_counts("SRC") == {"persons": 3, "cohorts": {42: 3}}
    assert fake.requests[-1][1] == "/WebAPI/data-access/SRC/cohort-counts"


def test_timing_is_recorded(client):
    client.person_events("SRC", [1, 2, 3])
    timing = client.last_timing
    assert (timing["persons"], timing["requests"]) == (3, 2)  # 2 batches of 2
    assert timing["rows"] > 0
    assert timing["bytes"] > 0

    client.person_data("SRC", [1])
    assert (client.last_timing["persons"], client.last_timing["requests"]) == (1, 1)


# ---------------------------------------------------------------- categories

def test_default_categories_are_everything_but_notes_and_eras():
    assert wb.resolve_categories(None) == \
        set(wb.CATEGORIES) - {"note", "condition_era", "drug_era", "dose_era"}


def test_categories_accept_everyday_words_plurals_and_any_case():
    words = ["Diagnoses", "medications", "lab results", "Observation periods", "visits", "labs"]
    assert wb.resolve_categories(words) == \
        {"condition", "drug", "measurement", "observation_period", "visit"}


def test_all_categories():
    assert wb.resolve_categories("all") == set(wb.CATEGORIES)


def test_unknown_category_lists_the_choices():
    with pytest.raises(ValueError, match="Unknown category 'genome'. Known: all, "):
        wb.resolve_categories(["genome"])


# ---------------------------------------------------------------- API key

@pytest.fixture
def write_config(config_file, fake):
    def write(mode):
        config_file.write_text(f'api_key = "secret-from-file"\nbase_url = "{fake.base_url}/"\n')
        config_file.chmod(mode)
    return write


def test_no_key_anywhere_explains_where_to_put_it(fake):
    with pytest.raises(ValueError) as error:
        WebApiDataAccessConnection(base_url=fake.base_url)
    assert wb.API_KEY_ENV in str(error.value)
    assert "notebook" in str(error.value)


def test_key_and_url_from_config_file(write_config, fake, caplog):
    write_config(0o600)
    connection = WebApiDataAccessConnection()
    assert connection.api_key == "secret-from-file"
    assert connection.base_url == fake.base_url
    assert caplog.records == []


@pytest.mark.skipif(os.name != "posix", reason="file permissions are POSIX only")
def test_warns_when_config_file_is_readable_by_others(write_config, caplog):
    write_config(0o644)
    with caplog.at_level(logging.WARNING, logger="webapi_data_access"):
        WebApiDataAccessConnection()
    assert "chmod 600" in caplog.text


def test_environment_variable_wins_over_config_file(write_config, monkeypatch):
    write_config(0o600)
    monkeypatch.setenv(wb.API_KEY_ENV, "secret-from-env")
    assert WebApiDataAccessConnection().api_key == "secret-from-env"


def test_key_never_shown_when_displaying_the_connection(connect):
    assert "secret" not in repr(connect(api_key="secret"))


def test_load_and_download_refuse_a_key_in_code():
    with pytest.raises(ValueError, match="Do not pass the API key in code"):
        load(cohort=7, api_key="x")
    with pytest.raises(ValueError, match="Do not pass the API key in code"):
        wb.download(cohort=7, api_key="x")


# ---------------------------------------------------------------- load()

@pytest.mark.usefixtures("key_in_environment")
def test_load_with_plain_words(fake, capsys):
    events = load(cohort=7, include=["diagnoses", "labs"], batch_size=2)

    assert isinstance(events, pd.DataFrame)
    assert sorted(tables_requested(fake)) == ["condition_occurrence", "measurement", "person"]
    assert set(events["domain"]) == {"condition", "measurement"}
    summary = capsys.readouterr().err.strip().splitlines()[-1]
    assert summary.startswith("SRC: 3 persons,")


@pytest.mark.usefixtures("key_in_environment")
def test_load_needs_a_source_when_several_are_readable(fake):
    fake.sources.append("OTHER")
    with pytest.raises(ValueError, match=r"Choose a source with source=\.\.\.; yours: SRC, OTHER"):
        load(cohort=7, show_progress=False)


@pytest.mark.usefixtures("key_in_environment")
def test_load_needs_a_cohort_or_persons():
    with pytest.raises(ValueError, match="cohort"):
        load()
