"""
The client reading Arrow written by the plugin's own Java code: run the Java
tests first (../mvnw test), which leave target/arrow-person-data.bin.
"""

from pathlib import Path

import pandas as pd
import pytest

import webapi_data_access as wb

FIXTURE = Path(__file__).resolve().parents[1] / "target" / "arrow-person-data.bin"


@pytest.mark.skipif(not FIXTURE.exists(), reason="run the Java tests first: ../mvnw test")
def test_client_reads_the_plugins_arrow_output():
    tables, concepts = wb._parse_arrow(FIXTURE.read_bytes())

    assert list(tables) == ["measurement"]
    assert concepts == {3004249: "Systolic blood pressure"}

    m = tables["measurement"].to_pandas(types_mapper=pd.ArrowDtype)
    first = m.iloc[0]
    assert first["person_id"] == 101
    assert str(first["measurement_date"]) == "2019-02-04"
    assert str(first["measurement_datetime"]) == "2019-02-04 13:45:30.123456"
    assert str(first["recorded_at"]) == "2019-02-04 11:45:00+00:00"
    assert first["value_as_number"] == 142.5
    assert first["measurement_source_value"] == "SBP"
    assert m.iloc[1].isna().sum() == 8  # the second row is empty but for its ids

    events = wb._flatten({"measurement": tables["measurement"]}, concepts)
    assert events.column("concept").to_pylist()[0] == "Systolic blood pressure"
