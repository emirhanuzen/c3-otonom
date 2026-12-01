"""
Logs the terrain data status of every aircraft (telemetry terrain.terrainStatus) when it changes.

OK is logged at INFO, PENDING and UNAVAILABLE as a warning: without terrain data the autopilot
cannot follow the ground and altitudes above the terrain mean nothing. An aircraft just heard
from has sent no TERRAIN_REPORT yet, so UNAVAILABLE is only reported once it lasted grace_s.
"""

import logging
import time

from edge_adapter.telemetry import TERRAIN_OK, TERRAIN_UNAVAILABLE

log = logging.getLogger(__name__)

GRACE_S = 10


class TerrainWatch:
    def __init__(self, grace_s=GRACE_S, monotonic=time.monotonic):
        self._grace_s = grace_s
        self._monotonic = monotonic
        self._logged = {}       # drone_id -> the status last logged
        self._first_seen = {}   # drone_id -> monotonic time of its first update

    def update(self, drone_id, status):
        """The aircraft's current terrain status; logs it when it differs from the last logged one."""
        now = self._monotonic()
        first = self._first_seen.setdefault(drone_id, now)
        if self._logged.get(drone_id) == status:
            return
        if status == TERRAIN_UNAVAILABLE and drone_id not in self._logged and now - first < self._grace_s:
            return
        self._logged[drone_id] = status
        if status == TERRAIN_OK:
            log.info("Aircraft %d: terrain data available (TERRAIN_REPORT, no pending blocks)", drone_id)
        elif status == TERRAIN_UNAVAILABLE:
            log.warning("Aircraft %d: no TERRAIN_REPORT; terrain following is off or the autopilot has no "
                        "terrain data (check TERRAIN_ENABLE and the terrain files)", drone_id)
        else:
            log.warning("Aircraft %d: terrain data still loading (TERRAIN_REPORT pending > 0); "
                        "altitudes above the terrain are not reliable yet", drone_id)
