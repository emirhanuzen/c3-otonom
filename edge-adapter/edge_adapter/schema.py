"""
Turns a DroneTelemetry into the JSON snapshot published to RabbitMQ.

This is the wire format seen by consumers. It only depends on the domain
model (telemetry.py), never on MAVLink. Units are already metres, m/s,
degrees and volts; unknown values become null.
"""

import json
from datetime import timezone

SCHEMA_VERSION = 2

# Decimal places kept in the snapshot. 7 decimals of a degree is ~1 cm,
# the precision MAVLink itself sends lat/lon with.
LATLON_DIGITS = 7
ALTITUDE_DIGITS = 2
SPEED_DIGITS = 2
VOLTAGE_DIGITS = 2
HEADING_DIGITS = 1
ATTITUDE_DIGITS = 1
TERRAIN_DIGITS = 1
SIM_FAULT_DIGITS = 2
HDOP_DIGITS = 2
VARIANCE_DIGITS = 3


def _round(value, digits):
    return None if value is None else round(value, digits)


def format_timestamp(timestamp):
    """Timezone-aware datetime -> UTC ISO 8601 with milliseconds, e.g. 2026-10-24T12:34:56.789Z."""
    return timestamp.astimezone(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def build_snapshot(telemetry, session_id, seq, timestamp):
    """Build the snapshot dictionary of one aircraft.

    session_id is generated once per adapter run by the caller, so tests can
    pass a fixed value.
    """
    position = telemetry.position
    velocity = telemetry.velocity
    return {
        "schemaVersion": SCHEMA_VERSION,
        "droneId": telemetry.drone_id,
        "sessionId": session_id,
        "seq": seq,
        "timestamp": format_timestamp(timestamp),
        "position": {
            "lat": _round(position.lat, LATLON_DIGITS),
            "lon": _round(position.lon, LATLON_DIGITS),
            "altMsl": _round(position.alt_msl, ALTITUDE_DIGITS),
            "altRel": _round(position.alt_rel, ALTITUDE_DIGITS),
            "heading": _round(position.heading, HEADING_DIGITS),
        },
        "velocity": {
            "groundSpeed": _round(velocity.ground_speed, SPEED_DIGITS),
            "airSpeed": _round(velocity.air_speed, SPEED_DIGITS),
            "climbRate": _round(velocity.climb_rate, SPEED_DIGITS),
            # Added without a schema version change: NED ground velocity (vd positive down), null when unknown.
            "vn": _round(velocity.vn, SPEED_DIGITS),
            "ve": _round(velocity.ve, SPEED_DIGITS),
            "vd": _round(velocity.vd, SPEED_DIGITS),
        },
        "battery": {
            "percent": telemetry.battery.percent,
            "voltage": _round(telemetry.battery.voltage, VOLTAGE_DIGITS),
        },
        "gps": {
            "fixType": telemetry.gps.fix_type,
            "satellites": telemetry.gps.satellites,
            # Added without a schema version change: the receiver's raw solution (GPS_RAW_INT), null below a
            # 3D fix, for the core's GPS spoofing detection.
            "lat": _round(telemetry.gps.lat, LATLON_DIGITS),
            "lon": _round(telemetry.gps.lon, LATLON_DIGITS),
            "altMsl": _round(telemetry.gps.alt_msl, ALTITUDE_DIGITS),
            "groundSpeed": _round(telemetry.gps.ground_speed, SPEED_DIGITS),
            "hdop": _round(telemetry.gps.hdop, HDOP_DIGITS),
        },
        "status": {
            "mode": telemetry.status.mode,
            "armed": telemetry.status.armed,
            "fenceBreached": telemetry.status.fence_breached,
            "fenceBreachCount": telemetry.status.fence_breach_count,
            "missionSeq": telemetry.status.mission_seq,
            "rtlAltitudeM": _round(telemetry.status.rtl_altitude_m, SIM_FAULT_DIGITS),
        },
        "home": {
            "lat": _round(telemetry.home.lat, LATLON_DIGITS),
            "lon": _round(telemetry.home.lon, LATLON_DIGITS),
            "altMsl": _round(telemetry.home.alt_msl, ALTITUDE_DIGITS),
        },
        # Added without a schema version change: consumers ignore fields they do not know.
        "attitude": {
            "roll": _round(telemetry.attitude.roll, ATTITUDE_DIGITS),
            "pitch": _round(telemetry.attitude.pitch, ATTITUDE_DIGITS),
        },
        # Also added without a schema version change (TERRAIN_REPORT, NAV_CONTROLLER_OUTPUT).
        "terrain": {
            "terrainHeight": _round(telemetry.terrain.height, TERRAIN_DIGITS),
            "agl": _round(telemetry.terrain.agl, TERRAIN_DIGITS),
            "terrainStatus": telemetry.terrain.status,
        },
        "navigation": {
            "xtrackError": _round(telemetry.navigation.xtrack_error, TERRAIN_DIGITS),
            "wpDist": _round(telemetry.navigation.wp_dist, TERRAIN_DIGITS),
        },
        # Also added without a schema version change: the EKF's health (EKF_STATUS_REPORT) and the autopilot's
        # wind estimate (WIND), for the core's GPS spoofing detection.
        "ekf": {
            "flags": telemetry.ekf.flags,
            "velocityVariance": _round(telemetry.ekf.velocity_variance, VARIANCE_DIGITS),
            "posHorizVariance": _round(telemetry.ekf.pos_horiz_variance, VARIANCE_DIGITS),
            "posVertVariance": _round(telemetry.ekf.pos_vert_variance, VARIANCE_DIGITS),
        },
        "wind": {
            "speed": _round(telemetry.wind.speed, SPEED_DIGITS),
            "direction": _round(telemetry.wind.direction, HEADING_DIGITS),
        },
        # Also added without a schema version change: the SITL fault injections in effect, null when unknown.
        "simFaults": _sim_faults(telemetry.sim_faults),
    }


def _sim_faults(faults):
    if faults is None:
        return None
    return {
        "batteryDrain": faults.battery_drain,
        "batteryDrainFactor": _round(faults.battery_drain_factor, SIM_FAULT_DIGITS),
        "batteryCapacityLimited": faults.battery_capacity_limited,
        "batteryCapacityAh": _round(faults.battery_capacity_ah, SIM_FAULT_DIGITS),
        "gpsLoss": faults.gps_loss,
        "lowRtlAltitude": faults.low_rtl_altitude,
        "rtlAltitudeM": _round(faults.rtl_altitude_m, SIM_FAULT_DIGITS),
        "gpsSpoofing": faults.gps_spoofing,
    }


def to_json(snapshot):
    """Serialize a snapshot to compact UTF-8 JSON bytes, ready to publish."""
    return json.dumps(snapshot, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
