"""Tests of config.py."""

import pytest

from edge_adapter.config import _get_bool

NAME = "OTONOM_TEST_BOOL"


@pytest.mark.parametrize("value, expected", [("true", True), ("TRUE", True), ("1", True), ("yes", True),
                                             ("on", True), ("false", False), (" False ", False), ("0", False),
                                             ("no", False), ("off", False)])
def test_bool_variable(monkeypatch, value, expected):
    monkeypatch.setenv(NAME, value)
    assert _get_bool(NAME, "true") is expected


def test_bool_variable_falls_back_to_its_default(monkeypatch):
    monkeypatch.delenv(NAME, raising=False)
    assert _get_bool(NAME, "true") is True
    assert _get_bool(NAME, "false") is False


def test_bool_variable_with_another_value_is_an_error(monkeypatch):
    monkeypatch.setenv(NAME, "evet")
    with pytest.raises(RuntimeError, match=f"{NAME} must be true or false"):
        _get_bool(NAME, "true")
