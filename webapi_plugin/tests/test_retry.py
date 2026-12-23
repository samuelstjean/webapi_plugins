"""Tests of the client's retries against a fake plugin that fails on purpose."""

import pytest

import webapi_data_access as wb


@pytest.fixture
def waits(monkeypatch):
    """The waits between retries, recorded instead of slept."""
    recorded = []
    monkeypatch.setattr(wb.time, "sleep", recorded.append)
    return recorded


@pytest.fixture
def client(connect):
    return connect(retries=3)


def get(client, fake, name, failures):
    fake.fail(name, failures)
    return client._get_json(name)


def test_temporary_failures_are_retried(client, fake, waits):
    assert get(client, fake, "a", ["503", "429", "truncated"]) == [1, 2, 3]
    assert fake.calls["a"] == 4
    assert waits[1] >= 7  # honoured Retry-After: 7


def test_dropped_connections_are_retried(client, fake, waits):
    assert get(client, fake, "b", ["drop", "drop"]) == [1, 2, 3]
    assert fake.calls["b"] == 3


def test_cut_short_arrow_response_is_retried(client, fake, waits):
    fake.fail("person-data", ["truncated"])
    data = client.person_data("SRC", [1])
    assert fake.calls["person-data"] == 2
    assert len(data["person"]) == 1


def test_each_retry_is_logged(client, fake, waits, caplog):
    get(client, fake, "c", ["503"])
    assert "retry 1/3" in caplog.text


def test_waits_grow(client, fake, waits):
    with pytest.raises(wb.WebApiDataAccessError):
        get(client, fake, "d", ["503"] * 10)
    assert len(waits) == 3
    assert waits[0] < waits[1] < waits[2]


def test_gives_up_after_the_last_retry(client, fake, waits):
    with pytest.raises(wb.WebApiDataAccessError, match=r"\(503\)"):
        get(client, fake, "e", ["503"] * 10)
    assert fake.calls["e"] == 4

    with pytest.raises(wb.WebApiDataAccessError, match="^GET f failed"):
        get(client, fake, "f", ["drop"] * 10)
    assert fake.calls["f"] == 4


def test_permanent_errors_fail_at_once(client, fake, waits, caplog):
    with pytest.raises(wb.WebApiDataAccessError, match=r"\(403\)"):
        get(client, fake, "g", ["403"])
    assert fake.calls["g"] == 1
    assert waits == []
    assert caplog.records == []
