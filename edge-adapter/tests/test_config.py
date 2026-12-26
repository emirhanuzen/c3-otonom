"""Tests of config.py."""

import pytest

from edge_adapter.config import _battery_voltages, _get_bool, _rtl_altitudes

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


def test_battery_voltages_are_kept_when_the_critical_one_is_lower():
    assert _battery_voltages(10.5, 10.0) == (10.5, 10.0)


@pytest.mark.parametrize("low, critical", [(10.0, 10.0), (10.0, 10.5)])
def test_battery_critical_voltage_must_be_below_the_low_one(low, critical):
    with pytest.raises(RuntimeError, match="ADAPTER_BATT_CRT_VOLT .* must be lower than ADAPTER_BATT_LOW_VOLT"):
        _battery_voltages(low, critical)


@pytest.mark.parametrize("low, critical", [(0, -1), (10.5, 0)])
def test_battery_voltages_must_be_positive(low, critical):
    with pytest.raises(RuntimeError, match="must be greater than 0"):
        _battery_voltages(low, critical)


def test_rtl_altitudes_are_kept_when_valid():
    assert _rtl_altitudes(100.0, 30.0) == (100.0, 30.0)
    assert _rtl_altitudes(60.0, 0.0) == (60.0, 0.0)          # step 0: every aircraft at the base


@pytest.mark.parametrize("base", [20.0, 10.0, 0.0])
def test_rtl_altitude_base_must_be_above_the_low_rtl_altitude(base):
    # 20 m and below is what FAULT_LOW_ALTITUDE sets (simFaults.lowRtlAltitude).
    with pytest.raises(RuntimeError, match="ADAPTER_RTL_ALT_BASE_M .* must be greater than 20"):
        _rtl_altitudes(base, 30.0)


def test_rtl_altitude_step_must_not_be_negative():
    with pytest.raises(RuntimeError, match="ADAPTER_RTL_ALT_STEP_M .* must not be negative"):
        _rtl_altitudes(100.0, -30.0)
