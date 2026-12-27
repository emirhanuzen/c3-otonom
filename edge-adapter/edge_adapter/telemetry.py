"""
Domain model of the edge adapter: the telemetry of one aircraft.

This module knows nothing about MAVLink, RabbitMQ or JSON, and must not
import any external library. Protocol-specific code converts into these
classes (mavlink_mapper.py) or out of them (schema.py).

Units: metres, m/s, degrees and volts. None means "unknown / not received yet".
"""

from dataclasses import dataclass, field


@dataclass(frozen=True)
class Position:
    lat: float | None = None       # degrees, WGS84
    lon: float | None = None       # degrees, WGS84
    alt_msl: float | None = None   # metres above mean sea level
    alt_rel: float | None = None   # metres above the home position
    heading: float | None = None   # degrees, 0..360, 0 = north


@dataclass(frozen=True)
class Velocity:
    ground_speed: float | None = None  # m/s
    air_speed: float | None = None     # m/s
    climb_rate: float | None = None    # m/s, positive when going up
    # Ground velocity in the local NED frame (GLOBAL_POSITION_INT.vx/vy/vz): the track over the ground, unlike the
    # heading (yaw), so it holds the wind's crab angle. Used by the core's collision prediction.
    vn: float | None = None            # m/s, positive towards north
    ve: float | None = None            # m/s, positive towards east
    vd: float | None = None            # m/s, positive when going DOWN


# Terrain data of the autopilot (TERRAIN_REPORT), DroneTelemetry.terrain.status.
TERRAIN_OK = "OK"                    # the height of the ground under the aircraft is known
TERRAIN_PENDING = "PENDING"          # the autopilot is still waiting for terrain blocks (pending > 0)
TERRAIN_UNAVAILABLE = "UNAVAILABLE"  # no TERRAIN_REPORT (terrain disabled or no data at all)


@dataclass(frozen=True)
class Terrain:
    height: float | None = None    # metres above mean sea level of the ground under the aircraft
    agl: float | None = None       # metres above that ground (TERRAIN_REPORT.current_height)
    status: str = TERRAIN_UNAVAILABLE


@dataclass(frozen=True)
class Navigation:
    xtrack_error: float | None = None  # metres off the line to the current waypoint (NAV_CONTROLLER_OUTPUT)
    wp_dist: float | None = None       # metres to the current waypoint


@dataclass(frozen=True)
class Attitude:
    roll: float | None = None      # degrees, positive right wing down
    pitch: float | None = None     # degrees, positive nose up


@dataclass(frozen=True)
class Battery:
    percent: int | None = None     # remaining charge, 0..100
    voltage: float | None = None   # volts


@dataclass(frozen=True)
class Gps:
    # 0 no GPS, 1 no fix, 2 2D, 3 3D, 4 DGPS, 5 RTK float, 6 RTK fixed, 7 static, 8 PPP.
    fix_type: int | None = None
    satellites: int | None = None
    # The receiver's own (raw) solution, GPS_RAW_INT; unlike Position, which is the EKF's filtered estimate.
    # None below a 3D fix. Used by the core's GPS spoofing detection (docs/design/gps-sahteciligi.md).
    lat: float | None = None           # degrees, WGS84
    lon: float | None = None           # degrees, WGS84
    alt_msl: float | None = None       # metres above mean sea level
    ground_speed: float | None = None  # m/s
    hdop: float | None = None          # horizontal dilution of precision (GPS_RAW_INT.eph / 100)


# EKF_STATUS_REPORT.flags bit ArduPilot's EKF3 sets while GPS glitching affects its navigation.
EKF_GPS_GLITCHING = 1 << 15


@dataclass(frozen=True)
class Ekf:
    """The autopilot's EKF health (EKF_STATUS_REPORT). The variances are ArduPilot's test ratios: 1 or more
    means the measurement is rejected."""
    flags: int | None = None
    velocity_variance: float | None = None
    pos_horiz_variance: float | None = None
    pos_vert_variance: float | None = None


@dataclass(frozen=True)
class Wind:
    speed: float | None = None      # m/s, horizontal, the autopilot's estimate (WIND)
    direction: float | None = None  # degrees, where the wind comes from


@dataclass(frozen=True)
class Status:
    mode: str | None = None    # flight mode name, e.g. "AUTO"
    armed: bool | None = None
    fence_breached: bool | None = None     # the autopilot's own fence is breached now (FENCE_STATUS)
    fence_breach_count: int | None = None  # breaches the autopilot counted since it booted
    mission_seq: int | None = None         # mission item flown to now (MISSION_CURRENT); 0 = home, 1 = first waypoint
    rtl_altitude_m: float | None = None    # RTL altitude above home, metres; None: unknown, or it keeps its altitude (-1)


@dataclass(frozen=True)
class Home:
    lat: float | None = None       # degrees, WGS84; the autopilot's home (HOME_POSITION)
    lon: float | None = None
    alt_msl: float | None = None   # metres above mean sea level


@dataclass(frozen=True)
class SimFaults:
    """Fault injections (FAULT_* commands) in effect on a SITL aircraft, read from its parameters.

    They stay until FAULT_RESET, also across a SITL restart (the parameters are kept in its EEPROM).
    None: the parameter did not answer.
    """
    battery_drain: bool | None = None             # the battery percentage falls faster than normal
    battery_drain_factor: float | None = None     # how many times faster
    battery_capacity_limited: bool | None = None  # the simulated pack is not unlimited: it runs flat
    battery_capacity_ah: float | None = None      # its capacity, amp-hours (0 = unlimited)
    gps_loss: bool | None = None                  # the simulated GPS is off
    low_rtl_altitude: bool | None = None          # the RTL altitude is very low (FAULT_LOW_ALTITUDE)
    rtl_altitude_m: float | None = None           # the RTL altitude, metres
    gps_spoofing: bool | None = None              # a simulated GPS glitch offset is on (FAULT_GPS_SPOOF)


@dataclass(frozen=True)
class DroneTelemetry:
    drone_id: int
    position: Position = field(default_factory=Position)
    velocity: Velocity = field(default_factory=Velocity)
    battery: Battery = field(default_factory=Battery)
    gps: Gps = field(default_factory=Gps)
    status: Status = field(default_factory=Status)
    home: Home = field(default_factory=Home)
    attitude: Attitude = field(default_factory=Attitude)
    terrain: Terrain = field(default_factory=Terrain)
    navigation: Navigation = field(default_factory=Navigation)
    ekf: Ekf = field(default_factory=Ekf)
    wind: Wind = field(default_factory=Wind)
    sim_faults: SimFaults | None = None    # None: not read (yet), or not a SITL aircraft
