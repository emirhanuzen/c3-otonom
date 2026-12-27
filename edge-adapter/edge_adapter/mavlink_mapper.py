"""
Converts the latest MAVLink messages of one aircraft into DroneTelemetry.

All MAVLink-specific knowledge lives here: scaled integer units, the
"unknown" sentinel values and how flight mode and arming state are encoded.
Fields whose message has not arrived yet stay None.
"""

import math

from pymavlink import mavutil

from edge_adapter.telemetry import (TERRAIN_OK, TERRAIN_PENDING, TERRAIN_UNAVAILABLE, Attitude, Battery,
                                    DroneTelemetry, Ekf, Gps, Home, Navigation, Position, Status, Terrain, Velocity,
                                    Wind)

# MAVLink uses these values to say "unknown" in some fields.
UINT8_UNKNOWN = 255
UINT16_UNKNOWN = 65535
# GPS_FIX_TYPE_3D_FIX: from here on GPS_RAW_INT carries a position.
GPS_FIX_3D = 3


def to_telemetry(drone_id, state, sim_faults=None, rtl_altitude_m=None):
    """Build the DroneTelemetry of one aircraft from its DroneState.

    sim_faults: the SimFaults the command executor last read from its parameters, or None.
    rtl_altitude_m: the RTL altitude the command executor last saw in its parameters, or None.
    """
    return DroneTelemetry(
        sim_faults=sim_faults,
        drone_id=drone_id,
        position=_position(state.messages.get("GLOBAL_POSITION_INT")),
        velocity=_velocity(state.messages.get("VFR_HUD"), state.messages.get("GLOBAL_POSITION_INT")),
        battery=_battery(state.messages.get("SYS_STATUS")),
        gps=_gps(state.messages.get("GPS_RAW_INT")),
        status=_status(state.messages.get("HEARTBEAT"), state.messages.get("FENCE_STATUS"),
                       state.messages.get("MISSION_CURRENT"), rtl_altitude_m),
        home=_home(state.messages.get("HOME_POSITION")),
        attitude=_attitude(state.messages.get("ATTITUDE")),
        terrain=_terrain(state.messages.get("TERRAIN_REPORT")),
        navigation=_navigation(state.messages.get("NAV_CONTROLLER_OUTPUT")),
        ekf=_ekf(state.messages.get("EKF_STATUS_REPORT")),
        wind=_wind(state.messages.get("WIND")),
    )


def _terrain(msg):
    """TERRAIN_REPORT: terrain_height (m MSL) and current_height (m above the terrain).

    Without the message the status is UNAVAILABLE. While blocks are still pending the
    heights may be placeholders (ArduPilot sends 0 for an unknown height), so they stay unknown.
    ArduPilot keeps sending the report with TERRAIN_ENABLE=0 too: spacing 0 (no terrain data under
    the aircraft), heights 0 and, when the database was never allocated, pending 0. That is no
    data at all, so UNAVAILABLE, not OK with an AGL of 0.
    """
    if msg is None:
        return Terrain()
    if msg.pending > 0:
        return Terrain(status=TERRAIN_PENDING)
    if msg.spacing == 0:
        return Terrain(status=TERRAIN_UNAVAILABLE)
    return Terrain(height=float(msg.terrain_height), agl=float(msg.current_height), status=TERRAIN_OK)


def _navigation(msg):
    if msg is None:
        return Navigation()
    # xtrack_error: metres, signed; wp_dist: metres (uint16).
    return Navigation(xtrack_error=float(msg.xtrack_error), wp_dist=float(msg.wp_dist))


def _attitude(msg):
    if msg is None:
        return Attitude()
    # ATTITUDE.roll/pitch are radians; NaN would mean the autopilot does not know them.
    roll = math.degrees(msg.roll) if math.isfinite(msg.roll) else None
    pitch = math.degrees(msg.pitch) if math.isfinite(msg.pitch) else None
    return Attitude(roll=roll, pitch=pitch)


def _home(msg):
    if msg is None:
        return Home()
    # latitude/longitude are degrees * 10^7, altitude millimetres above mean sea level.
    return Home(lat=msg.latitude / 1e7, lon=msg.longitude / 1e7, alt_msl=msg.altitude / 1000)


def _position(msg):
    if msg is None:
        return Position()
    return Position(
        # lat/lon are degrees * 10^7.
        lat=msg.lat / 1e7,
        lon=msg.lon / 1e7,
        # alt is millimetres above mean sea level, relative_alt millimetres above home.
        alt_msl=msg.alt / 1000,
        alt_rel=msg.relative_alt / 1000,
        # hdg is centidegrees (0..35999), 65535 means unknown.
        heading=msg.hdg / 100 if msg.hdg != UINT16_UNKNOWN else None,
    )


def _velocity(msg, position=None):
    """VFR_HUD's speeds, and the NED ground velocity of GLOBAL_POSITION_INT; each part None without its message."""
    # GLOBAL_POSITION_INT.vx/vy/vz are cm/s, north / east / down (vz positive when descending).
    vn = position.vx / 100 if position is not None else None
    ve = position.vy / 100 if position is not None else None
    vd = position.vz / 100 if position is not None else None
    if msg is None:
        return Velocity(vn=vn, ve=ve, vd=vd)
    # VFR_HUD already uses m/s for all three. climb is positive when going up.
    return Velocity(
        ground_speed=msg.groundspeed,
        air_speed=msg.airspeed,
        climb_rate=msg.climb,
        vn=vn,
        ve=ve,
        vd=vd,
    )


def _battery(msg):
    if msg is None:
        return Battery()
    return Battery(
        # battery_remaining is a percentage, -1 means unknown.
        percent=msg.battery_remaining if msg.battery_remaining >= 0 else None,
        # voltage_battery is millivolts, 65535 means unknown.
        voltage=msg.voltage_battery / 1000 if msg.voltage_battery != UINT16_UNKNOWN else None,
    )


def _gps(msg):
    if msg is None:
        return Gps()
    # Below a 3D fix the receiver's lat/lon/alt are placeholders (often 0), not a position.
    solution = msg.fix_type >= GPS_FIX_3D
    return Gps(
        # fix_type is the raw MAVLink GPS_FIX_TYPE value, same numbering as Gps.fix_type.
        fix_type=msg.fix_type,
        # satellites_visible is 255 when unknown.
        satellites=msg.satellites_visible if msg.satellites_visible != UINT8_UNKNOWN else None,
        # lat/lon are degrees * 10^7, alt millimetres above mean sea level, vel cm/s (65535 unknown).
        lat=msg.lat / 1e7 if solution else None,
        lon=msg.lon / 1e7 if solution else None,
        alt_msl=msg.alt / 1000 if solution else None,
        ground_speed=msg.vel / 100 if solution and msg.vel != UINT16_UNKNOWN else None,
        # eph is HDOP * 100, 65535 when unknown.
        hdop=msg.eph / 100 if msg.eph != UINT16_UNKNOWN else None,
    )


def _ekf(msg):
    """EKF_STATUS_REPORT: the flags and the velocity / position test ratios; Ekf() without the message."""
    if msg is None:
        return Ekf()
    return Ekf(
        flags=msg.flags,
        velocity_variance=_finite(msg.velocity_variance),
        pos_horiz_variance=_finite(msg.pos_horiz_variance),
        pos_vert_variance=_finite(msg.pos_vert_variance),
    )


def _wind(msg):
    """WIND (ArduPilot): the autopilot's estimate, speed m/s and the direction it comes from in degrees."""
    if msg is None:
        return Wind()
    return Wind(speed=_finite(msg.speed), direction=_finite(msg.direction))


def _finite(value):
    return float(value) if value is not None and math.isfinite(value) else None


def _status(heartbeat, fence, mission_current=None, rtl_altitude_m=None):
    # FENCE_STATUS only arrives while the autopilot's fence is enabled; without it both stay None.
    fence_breached = bool(fence.breach_status) if fence is not None else None
    fence_breach_count = fence.breach_count if fence is not None else None
    # MISSION_CURRENT.seq: the mission item the autopilot flies to now (0 = home, 1 = first waypoint).
    mission_seq = mission_current.seq if mission_current is not None else None
    if heartbeat is None:
        return Status(fence_breached=fence_breached, fence_breach_count=fence_breach_count, mission_seq=mission_seq,
                      rtl_altitude_m=rtl_altitude_m)
    return Status(
        # The mode name comes from custom_mode, interpreted per vehicle type.
        mode=mavutil.mode_string_v10(heartbeat),
        armed=bool(heartbeat.base_mode & mavutil.mavlink.MAV_MODE_FLAG_SAFETY_ARMED),
        fence_breached=fence_breached,
        fence_breach_count=fence_breach_count,
        mission_seq=mission_seq,
        rtl_altitude_m=rtl_altitude_m,
    )
