"""Tests of terrain_watch.py."""

import logging

from edge_adapter.terrain_watch import TerrainWatch


class Clock:
    def __init__(self):
        self.now = 0.0


def watch(clock):
    return TerrainWatch(grace_s=10, monotonic=lambda: clock.now)


def test_unavailable_is_only_logged_after_the_grace_time(caplog):
    caplog.set_level(logging.INFO)
    clock = Clock()
    terrain = watch(clock)
    terrain.update(1, "UNAVAILABLE")
    clock.now = 9
    terrain.update(1, "UNAVAILABLE")
    assert caplog.records == []
    clock.now = 10
    terrain.update(1, "UNAVAILABLE")
    assert [r.levelname for r in caplog.records] == ["WARNING"]
    assert "no TERRAIN_REPORT" in caplog.text


def test_pending_warns_ok_informs_and_repeats_are_quiet(caplog):
    caplog.set_level(logging.INFO)
    clock = Clock()
    terrain = watch(clock)
    terrain.update(2, "PENDING")
    terrain.update(2, "PENDING")
    terrain.update(2, "OK")
    terrain.update(2, "OK")
    assert [r.levelname for r in caplog.records] == ["WARNING", "INFO"]
    assert "pending > 0" in caplog.records[0].getMessage()


def test_without_onboard_terrain_unavailable_is_expected_and_only_informed(caplog):
    caplog.set_level(logging.INFO)
    clock = Clock()
    terrain = TerrainWatch(grace_s=10, monotonic=lambda: clock.now, onboard_terrain=False)
    terrain.update(4, "UNAVAILABLE")
    clock.now = 30
    terrain.update(4, "UNAVAILABLE")
    assert [r.levelname for r in caplog.records] == ["INFO"]
    assert "ADAPTER_ONBOARD_TERRAIN=false" in caplog.text
