"""
Configuration of the edge adapter.

Every value comes from an environment variable. The .env file in the project
root (the same file docker-compose.yml uses) is loaded first, so RabbitMQ
credentials only have to be written in one place. Variables that are already
set in the shell win over the .env file.
"""

import os
from dataclasses import dataclass
from pathlib import Path

from dotenv import load_dotenv

# edge-adapter/edge_adapter/config.py -> parents[2] is the project root.
PROJECT_ROOT = Path(__file__).resolve().parents[2]
ENV_FILE = PROJECT_ROOT / ".env"


@dataclass(frozen=True)
class Config:
    rabbitmq_host: str
    rabbitmq_port: int
    rabbitmq_user: str
    rabbitmq_password: str

    # With --count N, sim_vehicle.py shifts every port of instance i by
    # i * SITL_PORT_STEP. SERIAL0 (5760, 5770, ...) is taken by MAVProxy,
    # so the default base port is SERIAL1 (5762, 5772, ...).
    fleet_size: int
    sitl_base_port: int
    sitl_port_step: int

    publish_rate_hz: float  # snapshots per second, per aircraft
    stale_after_s: float    # seconds without any message before an aircraft is skipped

    # 6000 = 10 aircraft x 10 Hz x 60 s: one minute of broker outage without loss.
    outbox_max_messages: int
    outbox_flush_batch: int       # at most this many buffered messages are sent per loop
    rabbitmq_max_backoff_s: float  # upper limit of the wait between two reconnect attempts

    # True: TERRAIN_ENABLE=1 / TERRAIN_FOLLOW=1 on every aircraft, so the autopilot follows the ground
    # with its own terrain database. That database is filled by a ground station answering the
    # autopilot's TERRAIN_REQUESTs (MAVProxy does); the adapter does not, so without one the
    # autopilot keeps "PreArm: waiting for terrain data" and never arms. False (SITL without
    # MAVProxy): TERRAIN_ENABLE=0 / TERRAIN_FOLLOW=0; the core then flies altitudes above home.
    onboard_terrain: bool = True

    # Voltage thresholds of the battery failsafe (BATT_LOW_VOLT / BATT_CRT_VOLT), in volts. They back up the
    # remaining-capacity ones (BATT_LOW_MAH / BATT_CRT_MAH): a pack whose percentage is wrong (wrong
    # BATT_CAPACITY, a current sensor off scale, a pack not charged) still triggers the failsafe when its
    # voltage collapses. The defaults suit a 3S LiPo (3.5 V and 3.33 V per cell, under load).
    battery_low_volt: float = 10.5
    battery_critical_volt: float = 10.0

    # Staggered RTL altitudes (metres above home): every aircraft gets the RTL altitude
    # (RTL_ALTITUDE, or ALT_HOLD_RTL before ArduPlane 4.5) = base + step x (droneId - 1),
    # so a fleet sent home together (an operation aborted or completed) does not circle its homes, 30 m apart in
    # SITL, at one altitude. The base must stay above the low RTL altitude of FAULT_LOW_ALTITUDE (20 m).
    rtl_altitude_base_m: float = 100.0
    rtl_altitude_step_m: float = 30.0

    @property
    def connection_strings(self):
        """One MAVLink connection string per aircraft of the fleet."""
        return [f"tcp:127.0.0.1:{self.sitl_base_port + i * self.sitl_port_step}"
                for i in range(self.fleet_size)]


def _get(name, default=None):
    """Read one variable. A variable without a default is required."""
    value = os.getenv(name, default)
    if value is None or value == "":
        raise RuntimeError(f"Environment variable {name} is not set (see .env.example)")
    return value


def _get_bool(name, default):
    """Read a true/false variable; anything else is a configuration error."""
    value = _get(name, default).strip().lower()
    if value in ("true", "1", "yes", "on"):
        return True
    if value in ("false", "0", "no", "off"):
        return False
    raise RuntimeError(f"Environment variable {name} must be true or false, not {value!r}")


def _battery_voltages(low, critical):
    """The failsafe voltages, checked: both above 0 and the critical one below the low one."""
    if low <= 0 or critical <= 0:
        raise RuntimeError("ADAPTER_BATT_LOW_VOLT and ADAPTER_BATT_CRT_VOLT must be greater than 0")
    if critical >= low:
        raise RuntimeError(f"ADAPTER_BATT_CRT_VOLT ({critical:g}) must be lower than "
                           f"ADAPTER_BATT_LOW_VOLT ({low:g})")
    return low, critical


# FAULT_LOW_ALTITUDE's RTL altitude (command_executor.LOW_RTL_ALTITUDE_M, metres): a staggered base at or below
# it would read as that fault (simFaults.lowRtlAltitude).
LOW_RTL_ALTITUDE_M = 20


def _rtl_altitudes(base, step):
    """The staggered RTL altitude's base and step, checked: the base above the low RTL altitude, the step not negative."""
    if not base > LOW_RTL_ALTITUDE_M:
        raise RuntimeError(f"ADAPTER_RTL_ALT_BASE_M ({base:g}) must be greater than {LOW_RTL_ALTITUDE_M} "
                           "(the low RTL altitude of FAULT_LOW_ALTITUDE)")
    if not step >= 0:
        raise RuntimeError(f"ADAPTER_RTL_ALT_STEP_M ({step:g}) must not be negative")
    return base, step


def load_config():
    load_dotenv(ENV_FILE)
    low_volt, critical_volt = _battery_voltages(float(_get("ADAPTER_BATT_LOW_VOLT", "10.5")),
                                                float(_get("ADAPTER_BATT_CRT_VOLT", "10.0")))
    rtl_base, rtl_step = _rtl_altitudes(float(_get("ADAPTER_RTL_ALT_BASE_M", "100")),
                                        float(_get("ADAPTER_RTL_ALT_STEP_M", "30")))
    config = Config(
        rabbitmq_host=_get("RABBITMQ_HOST", "localhost"),
        rabbitmq_port=int(_get("RABBITMQ_PORT", "5672")),
        rabbitmq_user=_get("RABBITMQ_USER"),
        rabbitmq_password=_get("RABBITMQ_PASSWORD"),
        fleet_size=int(_get("FLEET_SIZE", "10")),
        sitl_base_port=int(_get("SITL_BASE_PORT", "5762")),
        sitl_port_step=int(_get("SITL_PORT_STEP", "10")),
        publish_rate_hz=float(_get("PUBLISH_RATE_HZ", "10")),
        stale_after_s=float(_get("STALE_AFTER_S", "3")),
        outbox_max_messages=int(_get("OUTBOX_MAX_MESSAGES", "6000")),
        outbox_flush_batch=int(_get("OUTBOX_FLUSH_BATCH", "200")),
        rabbitmq_max_backoff_s=float(_get("RABBITMQ_MAX_BACKOFF_S", "5")),
        onboard_terrain=_get_bool("ADAPTER_ONBOARD_TERRAIN", "true"),
        battery_low_volt=low_volt,
        battery_critical_volt=critical_volt,
        rtl_altitude_base_m=rtl_base,
        rtl_altitude_step_m=rtl_step,
    )
    if config.fleet_size < 1:
        raise RuntimeError("FLEET_SIZE must be at least 1")
    if config.publish_rate_hz <= 0:
        raise RuntimeError("PUBLISH_RATE_HZ must be greater than 0")
    if config.outbox_max_messages < 1:
        raise RuntimeError("OUTBOX_MAX_MESSAGES must be at least 1")
    if config.outbox_flush_batch < 1:
        raise RuntimeError("OUTBOX_FLUSH_BATCH must be at least 1")
    if config.rabbitmq_max_backoff_s <= 0:
        raise RuntimeError("RABBITMQ_MAX_BACKOFF_S must be greater than 0")
    return config
