"""Tests of schema.py: DroneTelemetry -> JSON snapshot."""

import json
from datetime import datetime, timedelta, timezone

from edge_adapter.schema import SCHEMA_VERSION, build_snapshot, to_json
from edge_adapter.telemetry import (Attitude, Battery, Ekf, Navigation, Terrain, DroneTelemetry, Gps, Home,
                                    Position, SimFaults, Status, Velocity, Wind)

TIMESTAMP = datetime(2026, 10, 24, 12, 34, 56, 789123, tzinfo=timezone.utc)
SESSION_ID = "0b6f1c2e-5d4a-4e8b-9a37-2f1d6c8e4b90"


def full_telemetry():
    return DroneTelemetry(
        drone_id=3,
        position=Position(lat=38.606312345678, lon=39.291412345678,
                          alt_msl=1012.3456, alt_rel=100.2049, heading=87.56),
        velocity=Velocity(ground_speed=22.1234, air_speed=21.8765, climb_rate=-0.3333, vn=21.9666, ve=-2.6049, vd=0.3333),
        battery=Battery(percent=97, voltage=12.5876),
        gps=Gps(fix_type=3, satellites=10),
        status=Status(mode="AUTO", armed=True),
    )


def snapshot_of(telemetry, seq=42, timestamp=TIMESTAMP):
    # Go through the real JSON bytes, so we test what consumers actually receive.
    return json.loads(to_json(build_snapshot(telemetry, SESSION_ID, seq, timestamp)))


def test_top_level_fields():
    snap = snapshot_of(full_telemetry())
    assert snap["schemaVersion"] == SCHEMA_VERSION == 2
    assert snap["droneId"] == 3
    assert snap["sessionId"] == SESSION_ID
    assert snap["seq"] == 42
    assert snap["timestamp"] == "2026-10-24T12:34:56.789Z"
    assert set(snap) == {"schemaVersion", "droneId", "sessionId", "seq", "timestamp",
                         "position", "velocity", "battery", "gps", "status", "home", "attitude",
                         "terrain", "navigation", "ekf", "wind", "simFaults"}


def test_timestamp_is_converted_to_utc():
    istanbul = timezone(timedelta(hours=3))
    snap = snapshot_of(full_telemetry(), timestamp=datetime(2026, 10, 24, 15, 0, 0, tzinfo=istanbul))
    assert snap["timestamp"] == "2026-10-24T12:00:00.000Z"


def test_values_are_rounded():
    snap = snapshot_of(full_telemetry())
    assert snap["position"] == {
        "lat": 38.6063123,        # 7 decimals
        "lon": 39.2914123,        # 7 decimals
        "altMsl": 1012.35,        # 2 decimals
        "altRel": 100.2,          # 2 decimals (100.20)
        "heading": 87.6,          # 1 decimal
    }
    assert snap["velocity"] == {"groundSpeed": 22.12, "airSpeed": 21.88, "climbRate": -0.33,
                                "vn": 21.97, "ve": -2.6, "vd": 0.33}
    assert snap["battery"] == {"percent": 97, "voltage": 12.59}
    assert snap["gps"] == {"fixType": 3, "satellites": 10, "lat": None, "lon": None, "altMsl": None,
                           "groundSpeed": None, "hdop": None}
    assert snap["status"] == {"mode": "AUTO", "armed": True, "fenceBreached": None, "fenceBreachCount": None, "missionSeq": None,
                              "rtlAltitudeM": None}


def test_unknown_values_are_null():
    snap = snapshot_of(DroneTelemetry(drone_id=7))
    assert snap["droneId"] == 7
    assert snap["position"] == {"lat": None, "lon": None, "altMsl": None, "altRel": None, "heading": None}
    assert snap["velocity"] == {"groundSpeed": None, "airSpeed": None, "climbRate": None, "vn": None, "ve": None,
                                "vd": None}
    assert snap["battery"] == {"percent": None, "voltage": None}
    assert snap["gps"] == {"fixType": None, "satellites": None, "lat": None, "lon": None, "altMsl": None,
                           "groundSpeed": None, "hdop": None}
    assert snap["ekf"] == {"flags": None, "velocityVariance": None, "posHorizVariance": None, "posVertVariance": None}
    assert snap["wind"] == {"speed": None, "direction": None}
    assert snap["status"] == {"mode": None, "armed": None, "fenceBreached": None, "fenceBreachCount": None, "missionSeq": None,
                              "rtlAltitudeM": None}
    # null in the JSON text itself, not just a missing key.
    assert b'"lat":null' in to_json(build_snapshot(DroneTelemetry(drone_id=7), SESSION_ID, 0, TIMESTAMP))


def test_armed_false_is_not_null():
    snap = snapshot_of(DroneTelemetry(drone_id=1, status=Status(mode="MANUAL", armed=False)))
    assert snap["status"] == {"mode": "MANUAL", "armed": False, "fenceBreached": None, "fenceBreachCount": None, "missionSeq": None,
                              "rtlAltitudeM": None}


def test_fence_status_fields():
    snap = snapshot_of(DroneTelemetry(drone_id=1, status=Status(
        mode="RTL", armed=True, fence_breached=True, fence_breach_count=2)))
    assert snap["status"] == {"mode": "RTL", "armed": True, "fenceBreached": True, "fenceBreachCount": 2, "missionSeq": None,
                              "rtlAltitudeM": None}


def test_mission_seq():
    snap = snapshot_of(DroneTelemetry(drone_id=3, status=Status(mode="AUTO", armed=True, mission_seq=4)))
    assert snap["status"]["missionSeq"] == 4


def test_rtl_altitude_is_in_the_status_without_a_simulator():
    snap = snapshot_of(DroneTelemetry(drone_id=3, status=Status(mode="AUTO", armed=True, rtl_altitude_m=129.99999)))
    assert snap["status"]["rtlAltitudeM"] == 130.0
    assert snap["simFaults"] is None


def test_home_is_null_until_known_and_rounded_after():
    assert snapshot_of(DroneTelemetry(drone_id=3))["home"] == {"lat": None, "lon": None, "altMsl": None}
    snap = snapshot_of(DroneTelemetry(drone_id=3, home=Home(lat=38.612500012, lon=39.2850000049, alt_msl=1010.556)))
    assert snap["home"] == {"lat": 38.6125, "lon": 39.285, "altMsl": 1010.56}


def test_attitude_is_null_until_known_and_rounded_after():
    assert snapshot_of(DroneTelemetry(drone_id=1))["attitude"] == {"roll": None, "pitch": None}
    snap = snapshot_of(DroneTelemetry(drone_id=1, attitude=Attitude(roll=-12.345, pitch=3.06)))
    assert snap["attitude"] == {"roll": -12.3, "pitch": 3.1}


def test_terrain_and_navigation_are_null_until_known_and_rounded_after():
    snap = snapshot_of(DroneTelemetry(drone_id=1))
    assert snap["terrain"] == {"terrainHeight": None, "agl": None, "terrainStatus": "UNAVAILABLE"}
    assert snap["navigation"] == {"xtrackError": None, "wpDist": None}

    snap = snapshot_of(DroneTelemetry(drone_id=1, terrain=Terrain(height=1012.345, agl=85.06, status="OK"),
                                      navigation=Navigation(xtrack_error=-12.34, wp_dist=640.0)))
    assert snap["terrain"] == {"terrainHeight": 1012.3, "agl": 85.1, "terrainStatus": "OK"}
    assert snap["navigation"] == {"xtrackError": -12.3, "wpDist": 640.0}


def test_sim_faults_are_null_until_read_and_rounded_after():
    assert snapshot_of(DroneTelemetry(drone_id=1))["simFaults"] is None

    faults = SimFaults(battery_drain=True, battery_drain_factor=4.000001, battery_capacity_limited=False,
                       battery_capacity_ah=0.0, gps_loss=None, low_rtl_altitude=True, rtl_altitude_m=20.004)
    assert snapshot_of(DroneTelemetry(drone_id=1, sim_faults=faults))["simFaults"] == {
        "batteryDrain": True, "batteryDrainFactor": 4.0, "batteryCapacityLimited": False, "batteryCapacityAh": 0.0,
        "gpsLoss": None, "lowRtlAltitude": True, "rtlAltitudeM": 20.0, "gpsSpoofing": None,
    }


def test_raw_gps_ekf_and_wind_are_rounded():
    # The GPS spoofing detection's inputs (docs/design/gps-sahteciligi.md); added without a schema version change.
    snap = snapshot_of(DroneTelemetry(
        drone_id=1,
        gps=Gps(fix_type=3, satellites=12, lat=38.606312345678, lon=39.291412345678, alt_msl=1052.3456,
                ground_speed=23.4567, hdop=0.789),
        ekf=Ekf(flags=0x83A7, velocity_variance=0.12345, pos_horiz_variance=0.9876, pos_vert_variance=0.0),
        wind=Wind(speed=4.567, direction=271.06)))
    assert snap["gps"] == {"fixType": 3, "satellites": 12, "lat": 38.6063123, "lon": 39.2914123, "altMsl": 1052.35,
                           "groundSpeed": 23.46, "hdop": 0.79}
    assert snap["ekf"] == {"flags": 0x83A7, "velocityVariance": 0.123, "posHorizVariance": 0.988,
                           "posVertVariance": 0.0}
    assert snap["wind"] == {"speed": 4.57, "direction": 271.1}


def test_sim_faults_carry_gps_spoofing():
    faults = SimFaults(gps_spoofing=True)
    assert snapshot_of(DroneTelemetry(drone_id=1, sim_faults=faults))["simFaults"]["gpsSpoofing"] is True
