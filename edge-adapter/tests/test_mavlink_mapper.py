"""Tests of mavlink_mapper.py: fake MAVLink messages -> DroneTelemetry."""

import pytest
from pymavlink import mavutil

from edge_adapter.mavlink_mapper import to_telemetry
from edge_adapter.mavlink_reader import DroneState
import math

from edge_adapter.telemetry import (EKF_GPS_GLITCHING, Attitude, Battery, Ekf, Navigation, Terrain, Gps, Position,
                                    Status, Velocity, Wind)

mavlink = mavutil.mavlink

# ArduPlane custom_mode 10 is AUTO.
PLANE_AUTO = 10


def heartbeat(armed=True, custom_mode=PLANE_AUTO):
    base_mode = mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED
    if armed:
        base_mode |= mavlink.MAV_MODE_FLAG_SAFETY_ARMED
    return mavlink.MAVLink_heartbeat_message(
        type=mavlink.MAV_TYPE_FIXED_WING,
        autopilot=mavlink.MAV_AUTOPILOT_ARDUPILOTMEGA,
        base_mode=base_mode,
        custom_mode=custom_mode,
        system_status=mavlink.MAV_STATE_ACTIVE,
        mavlink_version=3,
    )


def global_position_int(hdg=8755):
    return mavlink.MAVLink_global_position_int_message(
        time_boot_ms=1000,
        lat=386063123,         # 38.6063123 degrees
        lon=392914123,         # 39.2914123 degrees
        alt=1012345,           # 1012.345 m MSL
        relative_alt=100250,   # 100.25 m above home
        vx=0, vy=0, vz=0,
        hdg=hdg,               # centidegrees
    )


def vfr_hud():
    return mavlink.MAVLink_vfr_hud_message(
        airspeed=21.5, groundspeed=22.25, heading=87, throttle=60, alt=1012.3, climb=-0.75,
    )


def sys_status(voltage_battery=12587, battery_remaining=97):
    return mavlink.MAVLink_sys_status_message(
        onboard_control_sensors_present=0,
        onboard_control_sensors_enabled=0,
        onboard_control_sensors_health=0,
        load=0,
        voltage_battery=voltage_battery,  # millivolts
        current_battery=-1,
        battery_remaining=battery_remaining,
        drop_rate_comm=0,
        errors_comm=0,
        errors_count1=0, errors_count2=0, errors_count3=0, errors_count4=0,
    )


def gps_raw_int(satellites_visible=10, fix_type=3):
    return mavlink.MAVLink_gps_raw_int_message(
        time_usec=0, fix_type=fix_type, lat=386063123, lon=392914123, alt=1012345,
        eph=100, epv=100, vel=2225, cog=8755, satellites_visible=satellites_visible,
    )


def state_with(*messages):
    state = DroneState()
    for msg in messages:
        state.messages[msg.get_type()] = msg
    return state


def test_no_messages_gives_all_none():
    telemetry = to_telemetry(5, DroneState())
    assert telemetry.drone_id == 5
    assert telemetry.position == Position()
    assert telemetry.velocity == Velocity()
    assert telemetry.battery == Battery()
    assert telemetry.gps == Gps()
    assert telemetry.status == Status()


def test_unit_conversions():
    telemetry = to_telemetry(1, state_with(
        heartbeat(), global_position_int(), vfr_hud(), sys_status(), gps_raw_int(),
    ))

    # degrees * 10^7 -> degrees, millimetres -> metres, centidegrees -> degrees
    assert telemetry.position.lat == pytest.approx(38.6063123)
    assert telemetry.position.lon == pytest.approx(39.2914123)
    assert telemetry.position.alt_msl == pytest.approx(1012.345)
    assert telemetry.position.alt_rel == pytest.approx(100.25)
    assert telemetry.position.heading == pytest.approx(87.55)

    # VFR_HUD is already in m/s
    assert telemetry.velocity.ground_speed == pytest.approx(22.25)
    assert telemetry.velocity.air_speed == pytest.approx(21.5)
    assert telemetry.velocity.climb_rate == pytest.approx(-0.75)

    # millivolts -> volts
    assert telemetry.battery.voltage == pytest.approx(12.587)
    assert telemetry.battery.percent == 97

    assert telemetry.gps.fix_type == 3
    assert telemetry.gps.satellites == 10

    assert telemetry.status.mode == "AUTO"
    assert telemetry.status.armed is True


def fence_status(breach_status=0, breach_count=0):
    return mavlink.MAVLink_fence_status_message(
        breach_status=breach_status, breach_count=breach_count,
        breach_type=mavlink.FENCE_BREACH_BOUNDARY if breach_status else mavlink.FENCE_BREACH_NONE,
        breach_time=123456)


def test_fence_status_breached():
    telemetry = to_telemetry(1, state_with(heartbeat(), fence_status(breach_status=1, breach_count=3)))
    assert telemetry.status.fence_breached is True
    assert telemetry.status.fence_breach_count == 3
    assert telemetry.status.mode == "AUTO"


def test_fence_status_not_breached():
    telemetry = to_telemetry(1, state_with(heartbeat(), fence_status(breach_status=0, breach_count=1)))
    assert telemetry.status.fence_breached is False
    assert telemetry.status.fence_breach_count == 1


def test_without_fence_status_the_fence_fields_are_none():
    telemetry = to_telemetry(1, state_with(heartbeat()))
    assert telemetry.status.fence_breached is None
    assert telemetry.status.fence_breach_count is None


def test_mission_current_gives_the_mission_seq():
    telemetry = to_telemetry(1, state_with(heartbeat(), mavlink.MAVLink_mission_current_message(seq=3)))
    assert telemetry.status.mission_seq == 3
    assert to_telemetry(1, state_with(heartbeat())).status.mission_seq is None


def test_the_rtl_altitude_goes_into_the_status():
    assert to_telemetry(1, state_with(heartbeat()), rtl_altitude_m=130.0).status.rtl_altitude_m == 130.0
    assert to_telemetry(1, DroneState(), rtl_altitude_m=130.0).status.rtl_altitude_m == 130.0
    assert to_telemetry(1, state_with(heartbeat())).status.rtl_altitude_m is None


def test_home_position_gives_the_home():
    home = mavlink.MAVLink_home_position_message(
        latitude=386125000, longitude=392850000, altitude=1010500, x=0, y=0, z=0, q=[1, 0, 0, 0],
        approach_x=0, approach_y=0, approach_z=0, time_usec=0)
    telemetry = to_telemetry(1, state_with(heartbeat(), home))
    assert (telemetry.home.lat, telemetry.home.lon, telemetry.home.alt_msl) == (38.6125, 39.285, 1010.5)
    assert to_telemetry(1, state_with(heartbeat())).home.lat is None


def test_fence_status_without_heartbeat():
    telemetry = to_telemetry(1, state_with(fence_status(breach_status=1, breach_count=1)))
    assert telemetry.status == Status(fence_breached=True, fence_breach_count=1)


def test_disarmed():
    telemetry = to_telemetry(1, state_with(heartbeat(armed=False)))
    assert telemetry.status.armed is False
    assert telemetry.status.mode == "AUTO"


def test_unknown_heading_65535_is_none():
    telemetry = to_telemetry(1, state_with(global_position_int(hdg=65535)))
    assert telemetry.position.heading is None
    # The other position fields are still converted.
    assert telemetry.position.lat == pytest.approx(38.6063123)


def test_unknown_voltage_65535_is_none():
    telemetry = to_telemetry(1, state_with(sys_status(voltage_battery=65535)))
    assert telemetry.battery.voltage is None
    assert telemetry.battery.percent == 97


def test_unknown_battery_percent_minus_one_is_none():
    telemetry = to_telemetry(1, state_with(sys_status(battery_remaining=-1)))
    assert telemetry.battery.percent is None


def test_unknown_satellites_255_is_none():
    telemetry = to_telemetry(1, state_with(gps_raw_int(satellites_visible=255)))
    assert telemetry.gps.satellites is None
    assert telemetry.gps.fix_type == 3


def attitude(roll, pitch):
    return mavlink.MAVLink_attitude_message(
        time_boot_ms=1000, roll=roll, pitch=pitch, yaw=0.0, rollspeed=0.0, pitchspeed=0.0, yawspeed=0.0)


def test_attitude_radians_become_degrees():
    telemetry = to_telemetry(1, state_with(attitude(math.radians(-12.5), math.radians(4.0))))
    assert telemetry.attitude.roll == pytest.approx(-12.5)
    assert telemetry.attitude.pitch == pytest.approx(4.0)


def test_without_attitude_roll_and_pitch_are_none():
    assert to_telemetry(1, DroneState()).attitude == Attitude()


def test_nan_attitude_is_none():
    telemetry = to_telemetry(1, state_with(attitude(float("nan"), 0.1)))
    assert telemetry.attitude.roll is None
    assert telemetry.attitude.pitch == pytest.approx(math.degrees(0.1))


def terrain_report(terrain_height=1012.5, current_height=85.25, pending=0, loaded=200, spacing=100):
    return mavlink.MAVLink_terrain_report_message(
        lat=386063123, lon=392914123, spacing=spacing, terrain_height=terrain_height,
        current_height=current_height, pending=pending, loaded=loaded)


def test_terrain_report_gives_terrain_height_and_agl():
    telemetry = to_telemetry(1, state_with(terrain_report()))
    assert telemetry.terrain == Terrain(height=pytest.approx(1012.5), agl=pytest.approx(85.25), status="OK")


def test_terrain_report_with_pending_blocks_is_pending_without_heights():
    telemetry = to_telemetry(1, state_with(terrain_report(terrain_height=0, current_height=0, pending=12)))
    assert telemetry.terrain == Terrain(status="PENDING")


def test_terrain_report_without_data_is_unavailable_not_ok_at_zero_agl():
    # ArduPilot with TERRAIN_ENABLE=0 still sends TERRAIN_REPORT: spacing 0, heights 0, pending 0.
    report = terrain_report(terrain_height=0, current_height=0, pending=0, loaded=0, spacing=0)
    assert to_telemetry(1, state_with(report)).terrain == Terrain(status="UNAVAILABLE")


def test_without_terrain_report_terrain_is_unavailable():
    assert to_telemetry(1, DroneState()).terrain == Terrain(status="UNAVAILABLE")


def test_nav_controller_output_gives_cross_track_error_and_waypoint_distance():
    msg = mavlink.MAVLink_nav_controller_output_message(
        nav_roll=-10.0, nav_pitch=2.0, nav_bearing=90, target_bearing=95, wp_dist=640,
        alt_error=1.5, aspd_error=0.2, xtrack_error=-12.5)
    telemetry = to_telemetry(1, state_with(msg))
    assert telemetry.navigation == Navigation(xtrack_error=pytest.approx(-12.5), wp_dist=640.0)


def test_without_nav_controller_output_navigation_is_unknown():
    assert to_telemetry(1, DroneState()).navigation == Navigation()


def test_ground_velocity_comes_from_global_position_int_in_metres_per_second():
    # vx/vy/vz are cm/s, north / east / down: this is the track over the ground, the wind's crab angle included.
    position = mavlink.MAVLink_global_position_int_message(
        time_boot_ms=1000, lat=386063123, lon=392914123, alt=1012345, relative_alt=100250,
        vx=1950, vy=-1025, vz=-310, hdg=8755)
    telemetry = to_telemetry(1, state_with(position, vfr_hud()))
    assert telemetry.velocity.vn == pytest.approx(19.5)
    assert telemetry.velocity.ve == pytest.approx(-10.25)
    assert telemetry.velocity.vd == pytest.approx(-3.1)          # climbing: vd is negative
    assert telemetry.velocity.ground_speed == pytest.approx(22.25)  # VFR_HUD as before


def test_ground_velocity_is_unknown_without_global_position_int():
    telemetry = to_telemetry(1, state_with(vfr_hud()))
    assert (telemetry.velocity.vn, telemetry.velocity.ve, telemetry.velocity.vd) == (None, None, None)
    assert telemetry.velocity.climb_rate == pytest.approx(-0.75)


def test_ground_velocity_is_known_without_vfr_hud():
    telemetry = to_telemetry(1, state_with(global_position_int()))
    assert telemetry.velocity == Velocity(vn=0.0, ve=0.0, vd=0.0)


# --- GPS spoofing inputs (docs/design/gps-sahteciligi.md) ------------------------------------

def test_raw_gps_solution_and_hdop():
    telemetry = to_telemetry(1, state_with(gps_raw_int()))
    # GPS_RAW_INT: degE7 -> degrees, mm -> m, cm/s -> m/s, eph (HDOP x 100) -> HDOP.
    assert telemetry.gps.lat == pytest.approx(38.6063123)
    assert telemetry.gps.lon == pytest.approx(39.2914123)
    assert telemetry.gps.alt_msl == pytest.approx(1012.345)
    assert telemetry.gps.ground_speed == pytest.approx(22.25)
    assert telemetry.gps.hdop == pytest.approx(1.0)


def test_raw_gps_without_a_3d_fix_has_no_position():
    # Below a 3D fix the receiver's lat/lon/alt are placeholders: they must never look like a jump.
    gps = to_telemetry(1, state_with(gps_raw_int(fix_type=2))).gps
    assert (gps.lat, gps.lon, gps.alt_msl, gps.ground_speed) == (None, None, None, None)
    assert gps.fix_type == 2 and gps.hdop == pytest.approx(1.0)


def test_raw_gps_unknown_speed_and_hdop_are_none():
    msg = mavlink.MAVLink_gps_raw_int_message(
        time_usec=0, fix_type=3, lat=386063123, lon=392914123, alt=1012345,
        eph=65535, epv=65535, vel=65535, cog=65535, satellites_visible=10)
    gps = to_telemetry(1, state_with(msg)).gps
    assert gps.ground_speed is None and gps.hdop is None
    assert gps.lat == pytest.approx(38.6063123)


def test_ekf_status_report():
    msg = mavlink.MAVLink_ekf_status_report_message(
        flags=0x83A7, velocity_variance=0.25, pos_horiz_variance=1.2, pos_vert_variance=0.05,
        compass_variance=0.1, terrain_alt_variance=0.0)
    ekf = to_telemetry(1, state_with(msg)).ekf
    assert ekf == Ekf(flags=0x83A7, velocity_variance=pytest.approx(0.25), pos_horiz_variance=pytest.approx(1.2),
                      pos_vert_variance=pytest.approx(0.05))
    assert ekf.flags & EKF_GPS_GLITCHING


def test_ekf_nan_variance_is_none():
    msg = mavlink.MAVLink_ekf_status_report_message(
        flags=0, velocity_variance=math.nan, pos_horiz_variance=0.1, pos_vert_variance=0.1,
        compass_variance=0.1, terrain_alt_variance=0.0)
    assert to_telemetry(1, state_with(msg)).ekf.velocity_variance is None


def test_wind():
    wind = to_telemetry(1, state_with(mavlink.MAVLink_wind_message(direction=270.5, speed=4.25, speed_z=0.1))).wind
    assert wind == Wind(speed=pytest.approx(4.25), direction=pytest.approx(270.5))


def test_without_ekf_and_wind_messages_they_are_unknown():
    telemetry = to_telemetry(1, DroneState())
    assert telemetry.ekf == Ekf()
    assert telemetry.wind == Wind()
