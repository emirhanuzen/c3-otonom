"""Tests of command_executor.py with a fake MAVLink connection and fake clocks."""

import json
import math
from datetime import datetime, timedelta, timezone

import pytest
from pymavlink import mavutil

from edge_adapter.command import CommandStatus
from edge_adapter.command_executor import CommandExecutor

mavlink = mavutil.mavlink

DRONE = 3
NOW = datetime(2026, 11, 5, 12, 0, 0, tzinfo=timezone.utc)
COMMAND_IDS = iter(f"00000000-0000-4000-8000-{i:012d}" for i in range(1, 1000))


class FakeMav:
    """Records every *_send call as (name, args)."""

    def __init__(self):
        self.sent = []

    def __getattr__(self, name):
        if not name.endswith("_send"):
            raise AttributeError(name)
        return lambda *args: self.sent.append((name[:-len("_send")], args))


class FakeConnection:
    def __init__(self):
        self.mav = FakeMav()


class FakeReader:
    def __init__(self, drones=(DRONE,)):
        self.connections = {drone: FakeConnection() for drone in drones}
        self.messages = {}   # (sysid, kind) -> latest message

    def latest(self, sysid, kind):
        return self.messages.get((sysid, kind))

    def connection_for(self, sysid):
        return self.connections.get(sysid)

    def sent(self, drone=DRONE):
        return self.connections[drone].mav.sent


class Clock:
    def __init__(self):
        self.monotonic = 100.0
        self.utc = NOW

    def advance(self, seconds):
        self.monotonic += seconds
        self.utc += timedelta(seconds=seconds)


@pytest.fixture
def clock():
    return Clock()


@pytest.fixture
def reader():
    return FakeReader(drones=(DRONE, 4))


@pytest.fixture
def executor(reader, clock):
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc)


def command(command_type, params=None, drone=DRONE, issued_at=NOW, command_id=None):
    return json.dumps({
        "schemaVersion": 1,
        "commandId": command_id or next(COMMAND_IDS),
        "droneId": drone,
        "type": command_type,
        "params": params or {},
        "issuedAt": issued_at.isoformat().replace("+00:00", "Z"),
    }).encode()


def ack(command_id, result=mavlink.MAV_RESULT_ACCEPTED):
    return mavlink.MAVLink_command_ack_message(command=command_id, result=result)


def param_value(name, value):
    return mavlink.MAVLink_param_value_message(
        param_id=name.encode("ascii"), param_value=value, param_type=mavlink.MAV_PARAM_TYPE_REAL32,
        param_count=1000, param_index=1)


def single_result(executor):
    results = executor.take_results()
    assert len(results) == 1
    return results[0]


def sent_param_sets(reader, drone=DRONE):
    return [(args[2].decode(), args[3]) for name, args in reader.sent(drone) if name == "param_set"]


# The RTL altitude has two names: ArduPlane 4.5 and later have RTL_ALTITUDE (metres), older firmware ALT_HOLD_RTL
# (centimetres). The fake autopilot of each firmware answers only its own name.
NEW_FIRMWARE = ("RTL_ALTITUDE", 1)
OLD_FIRMWARE = ("ALT_HOLD_RTL", 100)


@pytest.fixture(params=[NEW_FIRMWARE, OLD_FIRMWARE], ids=["RTL_ALTITUDE", "ALT_HOLD_RTL"])
def firmware(request):
    return request.param


def rtl_value(firmware, metres):
    """The PARAM_VALUE this firmware sends for an RTL altitude of metres."""
    name, factor = firmware
    return param_value(name, metres * factor)


def skip_new_name(executor, clock, firmware):
    """An older firmware does not answer RTL_ALTITUDE: 2 s later the adapter asks for ALT_HOLD_RTL instead."""
    if firmware == OLD_FIRMWARE:
        clock.advance(2)
        executor.tick()


def answer_rtl_lookup(executor, clock, firmware, metres, drone=DRONE):
    """Answer the adapter's first RTL altitude read the way this firmware does."""
    skip_new_name(executor, clock, firmware)
    executor.on_mavlink(drone, rtl_value(firmware, metres))


# The GPS glitch parameters of FAULT_GPS_SPOOF on each firmware: (velocity glitch, position glitch), the prefix of
# their _X/_Y/_Z names or None when the firmware does not have it. SIM_GPS1_GLTV is only in the newest SITL;
# ArduPilot 4.6 renamed SIM_GPS_GLITCH to SIM_GPS1_GLTCH.
SPOOF_NEWEST = ("SIM_GPS1_GLTV", "SIM_GPS1_GLTCH")
SPOOF_46 = (None, "SIM_GPS1_GLTCH")
SPOOF_OLD = (None, "SIM_GPS_GLITCH")


def answer_spoof_lookup(executor, clock=None, spoof=SPOOF_NEWEST, drone=DRONE):
    """Answer the lookup of the glitch parameters: SIM_GPS1_GLTV_X, then the position glitch's name. A parameter
    the firmware does not have does not answer: 2 s later the adapter goes on (clock needed then)."""
    for prefix in spoof:
        if prefix is not None:
            executor.on_mavlink(drone, param_value(f"{prefix}_X", 0))
        else:
            clock.advance(2)
            executor.tick()


def answer_spoof_sets(executor, prefix, values, drone=DRONE):
    """Answer the PARAM_SETs of <prefix>_X/_Y/_Z with the values asked for."""
    for axis, value in zip("XYZ", values):
        executor.on_mavlink(drone, param_value(f"{prefix}_{axis}", value))


def answer_spoof_reset(executor, clock=None, spoof=SPOOF_NEWEST, drone=DRONE):
    """FAULT_RESET's glitch part (the first one on this executor, so with the lookup): every glitch back to 0."""
    answer_spoof_lookup(executor, clock, spoof, drone)
    for prefix in spoof:
        if prefix is not None:
            answer_spoof_sets(executor, prefix, (0, 0, 0), drone)


def spoof_zero_sets(spoof=SPOOF_NEWEST):
    return [(f"{prefix}_{axis}", 0.0) for prefix in spoof if prefix is not None for axis in "XYZ"]


# --- Flight commands -------------------------------------------------------------

def test_rtl_is_accepted_on_ack(executor, reader):
    executor.handle_message(command("RTL"))

    assert reader.sent() == [("command_long", (DRONE, 1, mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH, 0,
                                               0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))]
    assert executor.take_results() == []

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.drone_id == DRONE
    assert result.completed_at == NOW


def test_refused_ack_is_rejected(executor):
    executor.handle_message(command("RTL"))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH, mavlink.MAV_RESULT_DENIED))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "MAV_RESULT_DENIED" in result.detail


def test_in_progress_ack_keeps_waiting(executor):
    executor.handle_message(command("RTL"))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH, mavlink.MAV_RESULT_IN_PROGRESS))
    assert executor.take_results() == []

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    assert single_result(executor).status is CommandStatus.ACCEPTED


def test_ack_of_another_command_or_drone_is_ignored(executor):
    executor.handle_message(command("RTL"))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    executor.on_mavlink(4, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    assert executor.take_results() == []


def test_no_reply_within_five_seconds_is_timeout(executor, clock):
    executor.handle_message(command("RTL"))
    clock.advance(4.9)
    executor.tick()
    assert executor.take_results() == []

    clock.advance(0.1)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "COMMAND_ACK for MAV_CMD_NAV_RETURN_TO_LAUNCH" in result.detail

    # A late ACK changes nothing.
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    assert executor.take_results() == []


@pytest.mark.parametrize("command_type, custom_mode, mode_name", [
    ("RESUME_MISSION", 10, "AUTO"),
    ("LOITER", 12, "LOITER"),
])
def test_mode_change_uses_do_set_mode(executor, reader, command_type, custom_mode, mode_name):
    assert mavutil.mode_mapping_apm[custom_mode] == mode_name

    executor.handle_message(command(command_type))

    name, args = reader.sent()[0]
    assert name == "command_long"
    assert args[2] == mavlink.MAV_CMD_DO_SET_MODE
    assert args[4] == mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED
    assert args[5] == custom_mode

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert mode_name in result.detail


def test_goto_sends_do_reposition_as_command_int(executor, reader):
    executor.handle_message(command("GOTO", {"lat": 38.6063123, "lon": 39.2914123, "alt": 120}))

    name, args = reader.sent()[0]
    assert name == "command_int"
    (target_system, target_component, frame, cmd, current, autocontinue,
     speed, flags, radius, yaw, x, y, z) = args
    assert (target_system, target_component) == (DRONE, 1)
    assert frame == mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT
    assert cmd == mavlink.MAV_CMD_DO_REPOSITION
    assert flags == mavlink.MAV_DO_REPOSITION_FLAGS_CHANGE_MODE
    assert math.isnan(yaw)
    assert (x, y, z) == (386063123, 392914123, 120.0)

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_REPOSITION))
    assert single_result(executor).status is CommandStatus.ACCEPTED


# --- Validation, expiry, unknown aircraft --------------------------------------------

def test_command_older_than_ten_seconds_is_expired_and_not_sent(executor, reader):
    executor.handle_message(command("RTL", issued_at=NOW - timedelta(seconds=10.1)))

    result = single_result(executor)
    assert result.status is CommandStatus.EXPIRED
    assert reader.sent() == []


def test_command_ten_seconds_old_still_runs(executor, reader):
    executor.handle_message(command("RTL", issued_at=NOW - timedelta(seconds=10)))
    assert executor.take_results() == []
    assert len(reader.sent()) == 1


def test_unknown_drone_is_rejected(executor):
    executor.handle_message(command("RTL", drone=9))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert result.drone_id == 9
    assert "unknown drone 9" in result.detail


def test_invalid_command_is_rejected(executor, reader):
    executor.handle_message(command("GOTO", {"lat": 38.6}, command_id="11111111-1111-4111-8111-111111111111"))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert result.command_id == "11111111-1111-4111-8111-111111111111"
    assert reader.sent() == []


def test_message_without_drone_id_produces_no_result(executor):
    executor.handle_message(b'{"schemaVersion": 1, "type": "RTL"}')
    assert executor.take_results() == []


def test_lost_link_while_sending_is_failed(executor, reader):
    executor.handle_message(command("FAULT_LOW_ALTITUDE"))
    del reader.connections[DRONE]   # the link drops after the first step was sent
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))

    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert "link" in result.detail


# --- Ordering ------------------------------------------------------------------------

def test_commands_of_one_drone_run_one_after_the_other(executor, reader):
    executor.handle_message(command("RTL"))
    executor.handle_message(command("LOITER"))
    assert len(reader.sent()) == 1

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    assert [r.status for r in executor.take_results()] == [CommandStatus.ACCEPTED]
    assert reader.sent()[1][1][2] == mavlink.MAV_CMD_DO_SET_MODE


def test_different_drones_run_in_parallel(executor, reader):
    executor.handle_message(command("RTL", drone=DRONE))
    executor.handle_message(command("RTL", drone=4))
    assert len(reader.sent(DRONE)) == 1
    assert len(reader.sent(4)) == 1


def test_queued_command_starts_when_the_previous_one_times_out(executor, clock, reader):
    executor.handle_message(command("RTL"))
    executor.handle_message(command("LOITER", issued_at=NOW))
    clock.advance(4)
    executor.tick()
    clock.advance(1)
    executor.tick()          # RTL times out at 5 s, LOITER starts: 5 s old, still valid
    assert [r.status for r in executor.take_results()] == [CommandStatus.TIMEOUT]
    assert reader.sent()[-1][1][2] == mavlink.MAV_CMD_DO_SET_MODE


# --- Simulator faults ----------------------------------------------------------------

def requested_params(reader):
    return [args[2].decode() for name, args in reader.sent() if name == "param_request_read"]


def drain(executor):
    """FAULT_BATTERY_DRAIN answered: BATT_AMP_PERVLT set to 4 x 17."""
    executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 68.0))
    return single_result(executor)


def test_battery_drain_multiplies_the_current_scale_so_the_percentage_falls_faster(executor, reader):
    executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    # SITL's current pin is fixed at 17 A/V: the drain sets 4 x 17 without reading anything, and
    # SIM_BATT_CAP_AH (the simulated pack, whose voltage the motor needs) is not touched.
    assert requested_params(reader) == []
    assert sent_param_sets(reader) == [("BATT_AMP_PERVLT", 68.0)]

    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 68.0))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "battery drain x4: BATT_AMP_PERVLT=68"


def test_a_second_drain_also_after_an_adapter_restart_does_not_multiply_again(executor, reader, clock):
    drain(executor)
    reader.sent().clear()
    executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    assert sent_param_sets(reader) == [("BATT_AMP_PERVLT", 68.0)]

    # A new adapter knows nothing of the first drain; the aircraft still has 68.
    restarted = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc)
    reader.sent().clear()
    restarted.handle_message(command("FAULT_BATTERY_DRAIN", command_id="00000000-0000-0000-0000-000000000002"))
    assert sent_param_sets(reader) == [("BATT_AMP_PERVLT", 68.0)]


def test_parameter_with_other_value_is_failed(executor):
    executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17.0))

    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert "BATT_AMP_PERVLT is 17, expected 68" in result.detail


def test_param_value_of_another_parameter_is_ignored(executor):
    executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    executor.on_mavlink(DRONE, param_value("ALT_HOLD_RTL", 0.3))
    assert executor.take_results() == []


def test_gps_loss_with_sim_gps1_enable(executor, reader):
    executor.handle_message(command("FAULT_GPS_LOSS", {"enabled": True}))
    requested = [args[2].decode() for name, args in reader.sent() if name == "param_request_read"]
    assert requested == ["SIM_GPS1_ENABLE", "SIM_GPS_DISABLE"]

    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    assert sent_param_sets(reader) == [("SIM_GPS1_ENABLE", 0.0)]

    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))
    assert single_result(executor).status is CommandStatus.ACCEPTED


def test_gps_loss_with_sim_gps_disable_and_cached_param(executor, reader):
    executor.handle_message(command("FAULT_GPS_LOSS", {"enabled": True}))
    executor.on_mavlink(DRONE, param_value("SIM_GPS_DISABLE", 0))
    assert sent_param_sets(reader) == [("SIM_GPS_DISABLE", 1.0)]
    executor.on_mavlink(DRONE, param_value("SIM_GPS_DISABLE", 1))
    assert single_result(executor).status is CommandStatus.ACCEPTED

    # The second time the parameter name is known: no PARAM_REQUEST_READ.
    reader.sent().clear()
    executor.handle_message(command("FAULT_GPS_LOSS", {"enabled": False}))
    assert reader.sent()[0][0] == "param_set"
    assert sent_param_sets(reader) == [("SIM_GPS_DISABLE", 0.0)]


def test_gps_parameter_not_found_is_timeout(executor, clock):
    executor.handle_message(command("FAULT_GPS_LOSS", {"enabled": True}))
    clock.advance(5)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "SIM_GPS1_ENABLE or SIM_GPS_DISABLE" in result.detail


def test_low_altitude_sets_rtl_altitude_then_rtl(executor, reader, clock, firmware):
    name, factor = firmware
    executor.handle_message(command("FAULT_LOW_ALTITUDE"))
    # The parameter's name is looked up first: RTL_ALTITUDE, then ALT_HOLD_RTL when that does not answer.
    assert sent_param_reads(reader) == ["RTL_ALTITUDE"]
    answer_rtl_lookup(executor, clock, firmware, 160)
    assert sent_param_reads(reader) == (["RTL_ALTITUDE"] if firmware == NEW_FIRMWARE
                                        else ["RTL_ALTITUDE", "ALT_HOLD_RTL"])
    assert sent_param_sets(reader) == [(name, 20.0 * factor)]

    executor.on_mavlink(DRONE, rtl_value(firmware, 20))
    assert reader.sent()[-1][0] == "command_long"
    assert reader.sent()[-1][1][2] == mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH
    assert executor.take_results() == []

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == f"{name}={20 * factor:g}, MAV_CMD_NAV_RETURN_TO_LAUNCH accepted"


def test_the_rtl_altitude_name_that_answered_is_remembered_per_drone(executor, reader, clock):
    # Drone 3 runs ArduPlane 4.5+, drone 4 an older firmware; each keeps its own name and is not asked again.
    executor.handle_message(command("FAULT_LOW_ALTITUDE"))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 20))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    executor.handle_message(command("FAULT_LOW_ALTITUDE", drone=4))
    answer_rtl_lookup(executor, clock, OLD_FIRMWARE, 190, drone=4)
    executor.on_mavlink(4, param_value("ALT_HOLD_RTL", 2000))
    executor.on_mavlink(4, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    assert [result.status for result in executor.take_results()] == [CommandStatus.ACCEPTED] * 2
    assert (executor.rtl_altitude_param(DRONE), executor.rtl_altitude_param(4)) == ("RTL_ALTITUDE", "ALT_HOLD_RTL")
    reader.sent(DRONE).clear()
    reader.sent(4).clear()

    executor.handle_message(command("FAULT_LOW_ALTITUDE_OFF"))
    executor.handle_message(command("FAULT_LOW_ALTITUDE_OFF", drone=4))
    assert reader.sent(DRONE)[0][0] == "param_set"                       # no lookup the second time
    assert sent_param_sets(reader, DRONE) == [("RTL_ALTITUDE", 160.0)]
    assert sent_param_sets(reader, 4) == [("ALT_HOLD_RTL", 19000.0)]

    # A newly opened link (e.g. SITL restarted with another build) looks the name up again.
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    executor.on_connect(DRONE)
    assert executor.rtl_altitude_param(DRONE) is None
    assert executor.rtl_altitude_param(4) == "ALT_HOLD_RTL"


def test_low_altitude_without_either_rtl_parameter_is_failed(executor, reader, clock):
    executor.handle_message(command("FAULT_LOW_ALTITUDE"))
    clock.advance(2)
    executor.tick()
    clock.advance(2)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert result.detail == "RTL altitude parameter not found (no answer for RTL_ALTITUDE or ALT_HOLD_RTL)"
    assert sent_param_reads(reader) == ["RTL_ALTITUDE", "ALT_HOLD_RTL"]
    assert sent_param_sets(reader) == []


def test_link_drop_hides_telemetry_for_the_requested_time(executor, reader, clock):
    executor.handle_message(command("FAULT_LINK_DROP", {"seconds": 5}))

    assert single_result(executor).status is CommandStatus.ACCEPTED
    assert reader.sent() == []            # nothing goes to the aircraft
    assert executor.is_link_dropped(DRONE)
    assert not executor.is_link_dropped(4)

    clock.advance(4.9)
    assert executor.is_link_dropped(DRONE)
    clock.advance(0.1)
    assert not executor.is_link_dropped(DRONE)


def test_drain_off_puts_17_back_and_does_not_refill_the_battery(executor, reader):
    drain(executor)
    reader.sent().clear()

    executor.handle_message(command("FAULT_BATTERY_DRAIN_OFF", command_id="00000000-0000-0000-0000-000000000002"))
    assert sent_param_sets(reader) == [("BATT_AMP_PERVLT", 17.0)]
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17.0))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "battery drain off: BATT_AMP_PERVLT=17"
    # Only the scale: no MAV_CMD_BATTERY_RESET, the other faults are left alone.
    assert [name for name, _ in reader.sent()] == ["param_set"]


def test_low_altitude_off_puts_the_staggered_altitude_back_without_rtl(executor, reader, clock, firmware):
    # Drone 3: 100 m + 30 m x 2 = 160 m.
    name, factor = firmware
    executor.handle_message(command("FAULT_LOW_ALTITUDE_OFF"))
    answer_rtl_lookup(executor, clock, firmware, 20)
    assert sent_param_sets(reader) == [(name, 160.0 * factor)]

    executor.on_mavlink(DRONE, rtl_value(firmware, 160))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == f"low RTL altitude off: {name}={160 * factor:g}"
    assert "command_long" not in [kind for kind, _ in reader.sent()]   # no RTL


def test_link_drop_off_ends_the_drop_early(executor, reader, clock):
    executor.handle_message(command("FAULT_LINK_DROP", {"seconds": 30}))
    executor.take_results()
    clock.advance(4)
    assert executor.is_link_dropped(DRONE)

    executor.handle_message(command("FAULT_LINK_DROP_OFF", command_id="00000000-0000-0000-0000-000000000002"))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == f"telemetry of drone {DRONE} is published again"
    assert not executor.is_link_dropped(DRONE)
    assert reader.sent() == []


def test_link_drop_off_without_a_drop_is_accepted(executor):
    executor.handle_message(command("FAULT_LINK_DROP_OFF"))
    assert single_result(executor).status is CommandStatus.ACCEPTED
    assert not executor.is_link_dropped(DRONE)


def test_battery_capacity_off_makes_the_simulated_pack_unlimited(executor, reader):
    executor.handle_message(command("FAULT_BATTERY_CAPACITY_OFF"))
    assert sent_param_sets(reader) == [("SIM_BATT_CAP_AH", 0.0)]

    executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "battery capacity unlimited: SIM_BATT_CAP_AH=0"
    assert [name for name, _ in reader.sent()] == ["param_set"]


def test_reset_restores_everything_and_cancels_link_drop(executor, reader, clock, firmware):
    executor.handle_message(command("FAULT_LINK_DROP", {"seconds": 60}))
    executor.take_results()

    executor.handle_message(command("FAULT_RESET"))
    assert not executor.is_link_dropped(DRONE)

    executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))   # answer to the lookup
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))   # answer to the PARAM_SET
    answer_rtl_lookup(executor, clock, firmware, 20)                # the RTL altitude's name
    executor.on_mavlink(DRONE, rtl_value(firmware, 160))
    answer_spoof_reset(executor)                                    # both GPS glitches back to 0
    # The battery monitor's consumed charge is reset to a full battery.
    assert reader.sent()[-1] == ("command_long", (DRONE, 1, mavlink.MAV_CMD_BATTERY_RESET, 0,
                                                  0xFF, 100, 0.0, 0.0, 0.0, 0.0, 0.0))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET))

    # SITL defaults: the unlimited simulated pack (0) and the fixed 17 A/V current scale; the staggered RTL altitude.
    assert sent_param_sets(reader) == [("SIM_BATT_CAP_AH", 0.0), ("BATT_AMP_PERVLT", 17.0),
                                       ("SIM_GPS1_ENABLE", 1.0), (firmware[0], 160.0 * firmware[1]),
                                       *spoof_zero_sets()]
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "battery reset to 100 %" in result.detail
    assert "link drop cancelled" in result.detail


def test_reset_after_an_adapter_restart_still_puts_17_back(reader, clock):
    # The drain was sent by an earlier adapter run; this one has never seen it.
    restarted = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc)
    restarted.handle_message(command("FAULT_RESET"))
    restarted.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    assert sent_param_sets(reader)[-1] == ("BATT_AMP_PERVLT", 17.0)
    restarted.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    restarted.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))
    restarted.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    restarted.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    restarted.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    answer_spoof_reset(restarted)
    restarted.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET))
    assert single_result(restarted).status is CommandStatus.ACCEPTED


def test_reset_without_a_current_scale_still_succeeds(executor, reader, clock):
    executor.handle_message(command("FAULT_RESET"))
    executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    clock.advance(2)
    executor.tick()                                  # no BATT_AMP_PERVLT on this firmware: skipped
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    answer_spoof_reset(executor)
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "BATT_AMP_PERVLT skipped (no answer)" in result.detail


def test_reset_without_battery_reset_still_succeeds_and_says_so(executor, reader):
    executor.handle_message(command("FAULT_RESET"))
    executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    answer_spoof_reset(executor)
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET, mavlink.MAV_RESULT_UNSUPPORTED))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "battery reset not supported (MAV_RESULT_UNSUPPORTED)" in result.detail


# --- Takeoff and disarm ----------------------------------------------------------------

ARM = mavlink.MAV_CMD_COMPONENT_ARM_DISARM


def statustext(text):
    return mavlink.MAVLink_statustext_message(severity=mavlink.MAV_SEVERITY_CRITICAL, text=text.encode())


MISSION = mavlink.MAV_MISSION_TYPE_MISSION


def mission_count(count, mission_type=MISSION):
    return mavlink.MAVLink_mission_count_message(target_system=255, target_component=0, count=count,
                                                 mission_type=mission_type)


def mission_item(seq, command_id, mission_type=MISSION, frame=mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT):
    return mavlink.MAVLink_mission_item_int_message(
        target_system=255, target_component=0, seq=seq, frame=frame,
        command=command_id, current=0, autocontinue=1, param1=0, param2=0, param3=0, param4=0,
        x=386063123, y=392914123, z=100, mission_type=mission_type)


def answer_mission_on_board(executor, commands=()):
    """Answer TAKEOFF's mission download: home, then these items (requested one by one).

    An item is a command id (frame relative to home) or a (command id, frame) pair.
    """
    executor.on_mavlink(DRONE, mission_count(1 + len(commands)))
    for seq, item in enumerate(commands, start=1):
        command_id, frame = item if isinstance(item, tuple) else (item, mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT)
        executor.on_mavlink(DRONE, mission_item(seq, command_id, frame=frame))


def start_takeoff_until_arm(executor, reader, issued_at=NOW):
    """TAKEOFF up to the point where it waits for the arm COMMAND_ACK."""
    executor.handle_message(command("TAKEOFF", {"alt": 60}, issued_at=issued_at))
    answer_mission_on_board(executor)
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    assert executor.take_results() == []


def test_takeoff_sets_altitude_then_mode_then_arms(executor, reader):
    executor.handle_message(command("TAKEOFF", {"alt": 80}))
    assert reader.sent() == [("mission_request_list", (DRONE, 1, MISSION))]
    executor.on_mavlink(DRONE, mission_count(1))   # only home on board: nothing to read or clear
    assert sent_param_sets(reader) == [("TKOFF_ALT", 80.0)]
    assert len(reader.sent()) == 2          # nothing else before PARAM_VALUE

    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 80))
    name, args = reader.sent()[2]
    assert name == "command_long"
    assert args[2] == mavlink.MAV_CMD_DO_SET_MODE
    assert args[4] == mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED
    assert args[5] == 13
    assert mavutil.mode_mapping_apm[13] == "TAKEOFF"
    assert len(reader.sent()) == 3          # no arm before the mode ACK

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    assert reader.sent()[3] == ("command_long", (DRONE, 1, ARM, 0, 1, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
    assert executor.take_results() == []

    executor.on_mavlink(DRONE, ack(ARM))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "TKOFF_ALT=80, mode TAKEOFF set, armed"


def test_takeoff_without_alt_uses_60_m(executor, reader):
    executor.handle_message(command("TAKEOFF"))
    answer_mission_on_board(executor)
    assert sent_param_sets(reader) == [("TKOFF_ALT", 60.0)]


def test_takeoff_with_wrong_altitude_back_is_failed_and_not_armed(executor, reader):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(executor)
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 50))

    assert single_result(executor).status is CommandStatus.FAILED
    assert len(reader.sent()) == 2          # the mission request and TKOFF_ALT


def test_takeoff_mode_refused_is_rejected_and_not_armed(executor, reader):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(executor)
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE, mavlink.MAV_RESULT_DENIED))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "MAV_CMD_DO_SET_MODE" in result.detail
    assert not [args for name, args in reader.sent() if name == "command_long" and args[2] == ARM]


def test_refused_arm_reports_prearm_reasons(executor, reader, clock):
    clock.advance(10)
    executor.on_mavlink(DRONE, statustext("PreArm: old reason"))       # more than 3 s before the command
    clock.advance(3.5)
    executor.on_mavlink(DRONE, statustext("PreArm: GPS not healthy"))  # 2 s before the command
    executor.on_mavlink(DRONE, statustext("Some other message"))
    executor.on_mavlink(4, statustext("PreArm: of another drone"))
    clock.advance(2)

    start_takeoff_until_arm(executor, reader, issued_at=clock.utc)
    executor.on_mavlink(DRONE, ack(ARM, mavlink.MAV_RESULT_FAILED))
    # The pre-arm checks are run again, so the autopilot reports its reasons once more.
    assert reader.sent()[-1] == ("command_long", (DRONE, 1, mavlink.MAV_CMD_RUN_PREARM_CHECKS, 0,
                                                  0, 0, 0, 0, 0, 0, 0))
    # ArduPilot sends the reasons after the ACK; the result waits 2 s for them.
    assert executor.take_results() == []
    executor.on_mavlink(DRONE, statustext("PreArm: Throttle not zero"))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_RUN_PREARM_CHECKS))   # its ACK ends nothing
    clock.advance(1.5)
    executor.on_mavlink(DRONE, statustext("PreArm: GPS not healthy"))  # repeated
    executor.on_mavlink(DRONE, statustext("PreArm: Waiting for Terrain data"))
    clock.advance(0.4)
    executor.tick()
    assert executor.take_results() == []

    clock.advance(0.1)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert result.detail == ("arming refused by the aircraft: MAV_RESULT_FAILED; "
                             "PreArm: GPS not healthy; PreArm: Throttle not zero; PreArm: Waiting for Terrain data")


def test_refused_arm_without_prearm_messages_says_so(executor, reader, clock):
    start_takeoff_until_arm(executor, reader)
    executor.on_mavlink(DRONE, ack(ARM, mavlink.MAV_RESULT_DENIED))
    assert reader.sent()[-1][1][2] == mavlink.MAV_CMD_RUN_PREARM_CHECKS
    clock.advance(2)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert result.detail == ("arming refused by the aircraft: MAV_RESULT_DENIED; "
                             "the autopilot reported no reason, see the MAVProxy console")


def test_accepted_arm_runs_no_prearm_checks(executor, reader):
    start_takeoff_until_arm(executor, reader)
    executor.on_mavlink(DRONE, ack(ARM))

    assert single_result(executor).status is CommandStatus.ACCEPTED
    assert not [args for name, args in reader.sent() if args[2] == mavlink.MAV_CMD_RUN_PREARM_CHECKS]


@pytest.mark.parametrize("answered", [0, 1, 2, 3])
def test_takeoff_step_without_answer_is_timeout(executor, reader, clock, answered):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    replies = [mission_count(1), param_value("TKOFF_ALT", 60), ack(mavlink.MAV_CMD_DO_SET_MODE)]
    for reply in replies[:answered]:
        clock.advance(4)                     # each step has its own 5 s
        executor.on_mavlink(DRONE, reply)
    clock.advance(4.9)
    executor.tick()
    assert executor.take_results() == []

    clock.advance(0.1)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    expected = ["MISSION_COUNT of the mission on board", "PARAM_VALUE for TKOFF_ALT",
                "COMMAND_ACK for MAV_CMD_DO_SET_MODE",
                "COMMAND_ACK for MAV_CMD_COMPONENT_ARM_DISARM"][answered]
    assert expected in result.detail


# The landing mission of an earlier LAND is cleared before a take-off; any other mission stays.

LANDING_ON_BOARD = (mavlink.MAV_CMD_DO_LAND_START, mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_LAND)


def sent_names(reader):
    return [name for name, args in reader.sent()]


def test_takeoff_clears_the_landing_mission_of_an_earlier_land(executor, reader, caplog):
    caplog.set_level("INFO")
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    executor.on_mavlink(DRONE, mission_count(4))
    assert reader.sent()[-1] == ("mission_request_int", (DRONE, 1, 1, MISSION))   # item 0 is home
    executor.on_mavlink(DRONE, mission_item(1, mavlink.MAV_CMD_DO_LAND_START))
    # The DO_LAND_START is enough: the rest is not read, the download is ended, the mission cleared.
    assert sent_names(reader) == ["mission_request_list", "mission_request_int", "mission_ack", "mission_clear_all"]
    assert reader.sent()[-1] == ("mission_clear_all", (DRONE, 1, MISSION))
    assert sent_param_sets(reader) == []                    # no TKOFF_ALT before the clear is confirmed

    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    executor.on_mavlink(DRONE, ack(ARM))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "landing mission cleared, TKOFF_ALT=60, mode TAKEOFF set, armed"
    assert "Drone 3: landing mission cleared before the take-off" in caplog.text


def test_takeoff_clears_a_mission_whose_landing_sequence_follows_the_waypoints(executor, reader):
    # A ROUTE / MISSION_UPLOAD of the core ends with [DO_LAND_START, home, approach, NAV_LAND]: the items
    # are read until that DO_LAND_START, then the mission is cleared like LAND's.
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(executor, (mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_WAYPOINT,
                                       mavlink.MAV_CMD_DO_JUMP, mavlink.MAV_CMD_DO_LAND_START,
                                       mavlink.MAV_CMD_NAV_WAYPOINT))
    requested = [args[2] for name, args in reader.sent() if name == "mission_request_int"]
    assert requested == [1, 2, 3, 4]
    assert reader.sent()[-1] == ("mission_clear_all", (DRONE, 1, MISSION))
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    executor.on_mavlink(DRONE, ack(ARM))
    assert single_result(executor).detail == "landing mission cleared, TKOFF_ALT=60, mode TAKEOFF set, armed"


@pytest.mark.parametrize("on_board", [
    (mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_LOITER_UNLIM),
    (mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_DO_JUMP),
    (),
])
def test_takeoff_keeps_a_mission_without_do_land_start(executor, reader, on_board):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(executor, on_board)
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    executor.on_mavlink(DRONE, ack(ARM))

    assert "mission_clear_all" not in sent_names(reader)
    requested = [args[2] for name, args in reader.sent() if name == "mission_request_int"]
    assert requested == list(range(1, len(on_board) + 1))   # every item read
    assert single_result(executor).detail == "TKOFF_ALT=60, mode TAKEOFF set, armed"


def test_mission_uploaded_on_the_ground_survives_the_takeoff(executor, reader):
    # A mission put on board while on the ground, then a TAKEOFF: the autopilot reports the very
    # items the upload sent, and none of them is cleared.
    executor.handle_message(command("MISSION_UPLOAD", {"waypoints": [[38.61, 39.29, 100], [38.62, 39.30, 120]],
                                                       "loop": False, "startSeq": 1}))
    request_route_items(executor, 3)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    assert single_result(executor).status is CommandStatus.ACCEPTED
    on_board = [args[4] for name, args in reader.sent() if name == "mission_item_int"][1:]   # without home

    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(executor, on_board)
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    executor.on_mavlink(DRONE, ack(ARM))

    assert single_result(executor).status is CommandStatus.ACCEPTED
    assert "mission_clear_all" not in sent_names(reader)


def test_refused_landing_mission_clear_rejects_the_takeoff_before_anything_else(executor, reader):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(executor, LANDING_ON_BOARD[:1])
    executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_DENIED, mission_type=MISSION))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert result.detail == "clearing the landing mission refused by the aircraft: MAV_MISSION_DENIED"
    assert sent_param_sets(reader) == []


def test_mission_download_denied_rejects_the_takeoff(executor, reader):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_DENIED, mission_type=MISSION))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert result.detail == "reading the mission on board refused by the aircraft: MAV_MISSION_DENIED"


def test_fence_items_do_not_answer_the_mission_download(executor, reader, clock):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    executor.on_mavlink(DRONE, mission_count(5, mission_type=FENCE))
    assert sent_names(reader) == ["mission_request_list"]
    executor.on_mavlink(DRONE, mission_count(2))
    executor.on_mavlink(DRONE, mission_item(1, mavlink.MAV_CMD_DO_LAND_START, mission_type=FENCE))
    executor.on_mavlink(DRONE, mission_item(2, mavlink.MAV_CMD_DO_LAND_START))       # another seq
    assert "mission_clear_all" not in sent_names(reader)
    clock.advance(5)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "mission item 1 of 2 on board" in result.detail


# Without onboard terrain (ADAPTER_ONBOARD_TERRAIN=false) a mission with an item in a terrain frame is
# cleared too: ArduPlane refuses to arm with it while TERRAIN_ENABLE=0 ("PreArm: terrain disabled").

WAYPOINT = mavlink.MAV_CMD_NAV_WAYPOINT
TERRAIN_ALT = mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT
TERRAIN_ALT_INT = mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT


@pytest.fixture
def no_terrain_executor(reader, clock):
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc, onboard_terrain=False)


def requested_items(reader):
    return [args[2] for name, args in reader.sent() if name == "mission_request_int"]


def finish_takeoff(executor):
    executor.on_mavlink(DRONE, param_value("TKOFF_ALT", 60))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    executor.on_mavlink(DRONE, ack(ARM))
    return single_result(executor)


@pytest.mark.parametrize("frame", [TERRAIN_ALT, TERRAIN_ALT_INT])
def test_without_onboard_terrain_a_terrain_mission_is_cleared_at_its_first_terrain_item(no_terrain_executor,
                                                                                         reader, frame):
    no_terrain_executor.handle_message(command("TAKEOFF", {"alt": 60}))
    no_terrain_executor.on_mavlink(DRONE, mission_count(5))
    no_terrain_executor.on_mavlink(DRONE, mission_item(1, WAYPOINT))                 # relative: read on
    no_terrain_executor.on_mavlink(DRONE, mission_item(2, WAYPOINT, frame=frame))   # first match: stop
    assert requested_items(reader) == [1, 2]
    assert sent_names(reader)[-2:] == ["mission_ack", "mission_clear_all"]
    assert sent_param_sets(reader) == []

    no_terrain_executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    result = finish_takeoff(no_terrain_executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "terrain mission cleared, TKOFF_ALT=60, mode TAKEOFF set, armed"


@pytest.mark.parametrize("frame", [TERRAIN_ALT, TERRAIN_ALT_INT])
def test_with_onboard_terrain_a_terrain_mission_stays(executor, reader, frame):
    # The default executor has onboard terrain (ADAPTER_ONBOARD_TERRAIN=true).
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    on_board = [(WAYPOINT, frame), (WAYPOINT, frame), (mavlink.MAV_CMD_NAV_LOITER_UNLIM, frame)]
    answer_mission_on_board(executor, on_board)
    result = finish_takeoff(executor)

    assert requested_items(reader) == [1, 2, 3]                          # read to the end
    assert "mission_clear_all" not in sent_names(reader)
    assert result.detail == "TKOFF_ALT=60, mode TAKEOFF set, armed"


def test_with_onboard_terrain_a_landing_mission_is_still_cleared(executor, reader):
    executor.handle_message(command("TAKEOFF", {"alt": 60}))
    executor.on_mavlink(DRONE, mission_count(3))
    executor.on_mavlink(DRONE, mission_item(1, WAYPOINT, frame=TERRAIN_ALT_INT))    # kept rule: no stop
    executor.on_mavlink(DRONE, mission_item(2, mavlink.MAV_CMD_DO_LAND_START))
    assert sent_names(reader)[-1] == "mission_clear_all"
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    assert finish_takeoff(executor).detail == "landing mission cleared, TKOFF_ALT=60, mode TAKEOFF set, armed"


def test_without_onboard_terrain_the_first_matching_item_names_the_kind(no_terrain_executor, reader):
    # LAND's own approach may be in the terrain frame, but its DO_LAND_START (item 1) comes first.
    no_terrain_executor.handle_message(command("TAKEOFF", {"alt": 60}))
    no_terrain_executor.on_mavlink(DRONE, mission_count(4))
    no_terrain_executor.on_mavlink(DRONE, mission_item(1, mavlink.MAV_CMD_DO_LAND_START))
    assert requested_items(reader) == [1]
    no_terrain_executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    assert finish_takeoff(no_terrain_executor).detail.startswith("landing mission cleared, ")


def test_without_onboard_terrain_a_relative_mission_stays(no_terrain_executor, reader):
    no_terrain_executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(no_terrain_executor, [WAYPOINT, WAYPOINT, mavlink.MAV_CMD_DO_JUMP])
    result = finish_takeoff(no_terrain_executor)
    assert "mission_clear_all" not in sent_names(reader)
    assert result.detail == "TKOFF_ALT=60, mode TAKEOFF set, armed"


def test_refused_terrain_mission_clear_rejects_the_takeoff(no_terrain_executor, reader):
    no_terrain_executor.handle_message(command("TAKEOFF", {"alt": 60}))
    answer_mission_on_board(no_terrain_executor, [(WAYPOINT, TERRAIN_ALT_INT)])
    no_terrain_executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_DENIED, mission_type=MISSION))

    result = single_result(no_terrain_executor)
    assert result.status is CommandStatus.REJECTED
    assert result.detail == "clearing the terrain mission refused by the aircraft: MAV_MISSION_DENIED"
    assert sent_param_sets(reader) == []


def test_disarm_without_force(executor, reader):
    executor.handle_message(command("DISARM"))
    assert reader.sent() == [("command_long", (DRONE, 1, ARM, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))]

    executor.on_mavlink(DRONE, ack(ARM))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "disarmed"


def test_refused_disarm_is_rejected(executor):
    executor.handle_message(command("DISARM"))
    executor.on_mavlink(DRONE, ack(ARM, mavlink.MAV_RESULT_DENIED))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "MAV_RESULT_DENIED" in result.detail


# --- Onboard geofence (FENCE_UPLOAD) ----------------------------------------------

FENCE = mavlink.MAV_MISSION_TYPE_FENCE
VERTEX = mavlink.MAV_CMD_NAV_FENCE_POLYGON_VERTEX_EXCLUSION
TRIANGLE = [[38.60, 39.30], [38.60, 39.31], [38.61, 39.30]]
SQUARE = [[38.70, 39.40], [38.70, 39.41], [38.71, 39.41], [38.71, 39.40]]


def fence_command(polygons, action="RTL", version="v1"):
    return command("FENCE_UPLOAD", {"version": version, "action": action, "polygons": polygons})


def item_request(seq, message="MISSION_REQUEST_INT", mission_type=FENCE):
    factory = (mavlink.MAVLink_mission_request_int_message if message == "MISSION_REQUEST_INT"
               else mavlink.MAVLink_mission_request_message)
    return factory(target_system=255, target_component=0, seq=seq, mission_type=mission_type)


def mission_ack(result=mavlink.MAV_MISSION_ACCEPTED, mission_type=FENCE):
    return mavlink.MAVLink_mission_ack_message(target_system=255, target_component=0, type=result,
                                               mission_type=mission_type)


def answer_fence_params(executor, fence_type=1):
    """The autopilot's answers to FENCE_ACTION, FENCE_TYPE (read, then set) and FENCE_ENABLE."""
    executor.on_mavlink(DRONE, param_value("FENCE_ACTION", 1))
    executor.on_mavlink(DRONE, param_value("FENCE_TYPE", fence_type))
    if not fence_type & 4:
        executor.on_mavlink(DRONE, param_value("FENCE_TYPE", fence_type | 4))
    executor.on_mavlink(DRONE, param_value("FENCE_ENABLE", 1))


def test_fence_upload_sends_items_in_order_then_params(executor, reader):
    executor.handle_message(fence_command([TRIANGLE, SQUARE]))
    assert reader.sent() == [("mission_count", (DRONE, 1, 7, FENCE))]

    for seq in range(7):
        executor.on_mavlink(DRONE, item_request(seq))
    items = [args for name, args in reader.sent() if name == "mission_item_int"]
    assert [item[2] for item in items] == list(range(7))                     # seq
    assert {item[3] for item in items} == {mavlink.MAV_FRAME_GLOBAL}
    assert {item[4] for item in items} == {VERTEX}
    assert [item[7] for item in items] == [3, 3, 3, 4, 4, 4, 4]              # param1: vertex count
    assert [(item[11], item[12]) for item in items[:3]] == [
        (386000000, 393000000), (386000000, 393100000), (386100000, 393000000)]
    assert {item[14] for item in items} == {FENCE}                          # mission_type
    assert executor.take_results() == []

    executor.on_mavlink(DRONE, mission_ack())
    assert executor.take_results() == []
    assert sent_param_sets(reader) == [("FENCE_ACTION", 1)]

    executor.on_mavlink(DRONE, param_value("FENCE_ACTION", 1))
    reads = [args for name, args in reader.sent() if name == "param_request_read"]
    assert reads == [(DRONE, 1, b"FENCE_TYPE", -1)]

    executor.on_mavlink(DRONE, param_value("FENCE_TYPE", 3))                 # max altitude + circle
    assert sent_param_sets(reader)[-1] == ("FENCE_TYPE", 7)                  # bits kept, polygon added
    executor.on_mavlink(DRONE, param_value("FENCE_TYPE", 7))
    assert sent_param_sets(reader)[-1] == ("FENCE_ENABLE", 1)
    executor.on_mavlink(DRONE, param_value("FENCE_ENABLE", 1))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == ("fence v1: 2 polygon(s) with 7 vertices uploaded, FENCE_ACTION=1, "
                             "FENCE_TYPE=7, FENCE_ENABLE=1")


def test_fence_upload_answers_repeated_and_old_style_requests(executor, reader):
    executor.handle_message(fence_command([TRIANGLE]))
    executor.on_mavlink(DRONE, item_request(0))
    executor.on_mavlink(DRONE, item_request(0))                              # item 0 got lost
    executor.on_mavlink(DRONE, item_request(1, message="MISSION_REQUEST"))
    executor.on_mavlink(DRONE, item_request(2))
    executor.on_mavlink(DRONE, mission_ack())
    answer_fence_params(executor, fence_type=4)

    seqs = [args[2] for name, args in reader.sent() if name == "mission_item_int"]
    assert seqs == [0, 0, 1, 2]
    assert single_result(executor).status is CommandStatus.ACCEPTED


def test_fence_type_with_polygon_bit_is_not_set_again(executor, reader):
    executor.handle_message(fence_command([TRIANGLE], action="REPORT"))
    for seq in range(3):
        executor.on_mavlink(DRONE, item_request(seq))
    executor.on_mavlink(DRONE, mission_ack())
    executor.on_mavlink(DRONE, param_value("FENCE_ACTION", 0))
    executor.on_mavlink(DRONE, param_value("FENCE_TYPE", 6))
    executor.on_mavlink(DRONE, param_value("FENCE_ENABLE", 1))

    assert sent_param_sets(reader) == [("FENCE_ACTION", 0), ("FENCE_ENABLE", 1)]
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "FENCE_TYPE=6" in result.detail


def test_empty_fence_upload_clears_the_items_and_disables_the_fence(executor, reader):
    executor.handle_message(fence_command([]))
    assert reader.sent() == [("mission_clear_all", (DRONE, 1, FENCE))]

    executor.on_mavlink(DRONE, mission_ack(mission_type=mavlink.MAV_MISSION_TYPE_MISSION))  # not ours
    assert sent_param_sets(reader) == []

    executor.on_mavlink(DRONE, mission_ack())
    assert sent_param_sets(reader) == [("FENCE_ENABLE", 0)]
    assert executor.take_results() == []                     # waits for the PARAM_VALUE

    executor.on_mavlink(DRONE, param_value("FENCE_ENABLE", 0))

    # Nothing uploaded, FENCE_ACTION and FENCE_TYPE untouched.
    assert not [name for name, _ in reader.sent()
                if name in ("mission_count", "mission_item_int", "param_request_read")]
    assert sent_param_sets(reader) == [("FENCE_ENABLE", 0)]
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "fence v1: fence items cleared, FENCE_ENABLE=0"


def test_empty_fence_upload_with_fence_still_enabled_is_failed(executor):
    executor.handle_message(fence_command([]))
    executor.on_mavlink(DRONE, mission_ack())
    executor.on_mavlink(DRONE, param_value("FENCE_ENABLE", 1))

    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert "FENCE_ENABLE is 1, expected 0" in result.detail


def test_empty_fence_upload_without_param_answer_is_timeout(executor, clock):
    executor.handle_message(fence_command([]))
    executor.on_mavlink(DRONE, mission_ack())
    clock.advance(5)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "PARAM_VALUE for FENCE_ENABLE" in result.detail


def test_refused_fence_clear_does_not_disable_the_fence(executor, reader):
    executor.handle_message(fence_command([]))
    executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_ERROR))

    assert single_result(executor).status is CommandStatus.REJECTED
    assert sent_param_sets(reader) == []


def test_refused_fence_upload_is_rejected_and_sets_no_params(executor, reader):
    executor.handle_message(fence_command([TRIANGLE]))
    executor.on_mavlink(DRONE, item_request(0))
    executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_NO_SPACE))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "MAV_MISSION_NO_SPACE" in result.detail
    assert sent_param_sets(reader) == []


def test_fence_upload_ended_early_is_failed(executor):
    executor.handle_message(fence_command([TRIANGLE]))
    executor.on_mavlink(DRONE, item_request(0))
    executor.on_mavlink(DRONE, mission_ack())

    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert "1 of 3" in result.detail


def test_fence_request_out_of_range_is_failed(executor):
    executor.handle_message(fence_command([TRIANGLE]))
    executor.on_mavlink(DRONE, item_request(5))

    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert "item 5 of 3" in result.detail


def test_mission_messages_of_another_type_are_ignored(executor, reader):
    executor.handle_message(fence_command([TRIANGLE]))
    executor.on_mavlink(DRONE, item_request(0, mission_type=mavlink.MAV_MISSION_TYPE_MISSION))

    assert not [name for name, _ in reader.sent() if name == "mission_item_int"]


def test_each_fence_item_has_its_own_timeout(executor, clock):
    executor.handle_message(fence_command([TRIANGLE]))
    for seq in range(3):
        clock.advance(4)
        executor.on_mavlink(DRONE, item_request(seq))
        executor.tick()
    assert executor.take_results() == []

    clock.advance(5)                       # no MISSION_ACK
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "3 of 3 items sent" in result.detail


def upload_triangle(executor):
    executor.handle_message(fence_command([TRIANGLE]))
    for seq in range(3):
        executor.on_mavlink(DRONE, item_request(seq))
    executor.on_mavlink(DRONE, mission_ack())


def test_fence_param_not_applied_is_failed(executor):
    upload_triangle(executor)
    executor.on_mavlink(DRONE, param_value("FENCE_ACTION", 1))
    executor.on_mavlink(DRONE, param_value("FENCE_TYPE", 4))
    executor.on_mavlink(DRONE, param_value("FENCE_ENABLE", 0))

    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert "FENCE_ENABLE is 0, expected 1" in result.detail


def test_fence_param_without_answer_is_timeout(executor, clock):
    upload_triangle(executor)
    executor.on_mavlink(DRONE, param_value("FENCE_ACTION", 1))
    clock.advance(5)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "PARAM_VALUE for FENCE_TYPE" in result.detail


# --- ROUTE ---------------------------------------------------------------------------

ROUTE_POINTS = [[38.61, 39.28, 120], [38.62, 39.30, 120], [38.6063, 39.2914, 120]]


def route_command(waypoints=None):
    return command("ROUTE", {"waypoints": waypoints or ROUTE_POINTS})


def mission_current(seq):
    return mavlink.MAVLink_mission_current_message(seq=seq)


def request_route_items(executor, count):
    for seq in range(count):
        executor.on_mavlink(DRONE, item_request(seq, mission_type=MISSION))


def test_route_is_uploaded_as_mission_then_item_1_and_auto(executor, reader):
    reader.messages[(DRONE, "GLOBAL_POSITION_INT")] = mavlink.MAVLink_global_position_int_message(
        time_boot_ms=0, lat=386000000, lon=392000000, alt=1100500, relative_alt=100000,
        vx=0, vy=0, vz=0, hdg=9000)
    executor.handle_message(route_command())
    assert reader.sent() == [("mission_count", (DRONE, 1, 4, MISSION))]

    request_route_items(executor, 4)
    items = [args for name, args in reader.sent() if name == "mission_item_int"]
    assert [item[2] for item in items] == [0, 1, 2, 3]
    assert [item[4] for item in items] == [mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_WAYPOINT,
                                           mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_LOITER_UNLIM]
    # Item 0: the current position as home placeholder, absolute altitude.
    assert items[0][3] == mavlink.MAV_FRAME_GLOBAL
    assert (items[0][11], items[0][12], items[0][13]) == (386000000, 392000000, 1100.5)
    # The waypoints and the target, altitude above home.
    assert {item[3] for item in items[1:]} == {mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT}
    assert [(item[11], item[12], item[13]) for item in items[1:]] == [
        (386100000, 392800000, 120.0), (386200000, 393000000, 120.0), (386063000, 392914000, 120.0)]
    assert {item[5] for item in items} == {0}                # current
    assert {item[6] for item in items} == {1}                # autocontinue
    assert {item[14] for item in items} == {MISSION}         # mission_type
    assert executor.take_results() == []

    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    assert reader.sent()[-1] == ("mission_set_current", (DRONE, 1, 1))

    executor.on_mavlink(DRONE, mission_current(0))           # an old one: keeps waiting
    assert reader.sent()[-1][0] == "mission_set_current"
    executor.on_mavlink(DRONE, mission_current(1))
    assert reader.sent()[-1] == ("command_long", (DRONE, 1, mavlink.MAV_CMD_DO_SET_MODE, 0,
                                                  mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, 10,
                                                  0.0, 0.0, 0.0, 0.0, 0.0))

    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "route of 3 waypoint(s) uploaded as the mission, item 1 current, mode AUTO set"


def test_route_without_known_position_uses_the_first_waypoint_as_home_placeholder(executor, reader):
    executor.handle_message(route_command([[38.6063, 39.2914, 100]]))
    assert reader.sent() == [("mission_count", (DRONE, 1, 2, MISSION))]
    request_route_items(executor, 2)

    items = [args for name, args in reader.sent() if name == "mission_item_int"]
    assert (items[0][4], items[0][11], items[0][12], items[0][13]) == (
        mavlink.MAV_CMD_NAV_WAYPOINT, 386063000, 392914000, 0)
    assert items[1][4] == mavlink.MAV_CMD_NAV_LOITER_UNLIM


def test_refused_route_upload_is_rejected_and_mode_unchanged(executor, reader):
    executor.handle_message(route_command())
    executor.on_mavlink(DRONE, item_request(0, mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_INVALID, mission_type=MISSION))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "mission upload refused by the aircraft: MAV_MISSION_INVALID" in result.detail
    assert not [name for name, _ in reader.sent() if name in ("mission_set_current", "command_long")]


def test_fence_messages_do_not_drive_a_route_upload(executor, reader):
    executor.handle_message(route_command())
    executor.on_mavlink(DRONE, item_request(0))                       # fence type
    executor.on_mavlink(DRONE, mission_ack())                         # fence type

    assert not [name for name, _ in reader.sent() if name == "mission_item_int"]
    assert executor.take_results() == []


def test_route_without_mission_current_is_timeout(executor, clock):
    executor.handle_message(route_command())
    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    clock.advance(5)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "MISSION_CURRENT with item 1" in result.detail


def test_route_with_auto_refused_is_rejected(executor):
    executor.handle_message(route_command())
    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE, mavlink.MAV_RESULT_DENIED))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "MAV_CMD_DO_SET_MODE refused" in result.detail


def test_route_item_requests_each_have_their_own_timeout(executor, clock):
    executor.handle_message(route_command())
    for seq in range(2):
        clock.advance(4)
        executor.on_mavlink(DRONE, item_request(seq, mission_type=MISSION))
        executor.tick()
    assert executor.take_results() == []

    clock.advance(5)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "mission item request or MISSION_ACK (2 of 4 items sent)" in result.detail


# --- MISSION_UPLOAD --------------------------------------------------------------------

MISSION_POINTS = [[38.61, 39.28, 100], [38.62, 39.29, 120], [38.63, 39.30, 100]]


def mission_command(loop, start_seq=1, waypoints=None):
    return command("MISSION_UPLOAD", {"waypoints": waypoints or MISSION_POINTS, "loop": loop, "startSeq": start_seq})


def uploaded_items(reader):
    return [args for name, args in reader.sent() if name == "mission_item_int"]


def test_looped_mission_ends_with_a_do_jump_to_item_1_for_ever(executor, reader):
    executor.handle_message(mission_command(loop=True))
    assert reader.sent() == [("mission_count", (DRONE, 1, 5, MISSION))]

    request_route_items(executor, 5)
    items = uploaded_items(reader)
    assert [item[4] for item in items] == [mavlink.MAV_CMD_NAV_WAYPOINT] * 4 + [mavlink.MAV_CMD_DO_JUMP]
    # Every waypoint, the last one too, is a NAV_WAYPOINT at its altitude above home.
    assert [(item[11], item[12], item[13]) for item in items[1:4]] == [
        (386100000, 392800000, 100.0), (386200000, 392900000, 120.0), (386300000, 393000000, 100.0)]
    assert {item[3] for item in items[1:4]} == {mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT}
    jump = items[4]
    assert (jump[7], jump[8]) == (1, -1)                       # jump to item 1, repeat for ever
    assert (jump[11], jump[12], jump[13]) == (0, 0, 0)
    assert {item[6] for item in items} == {1}                  # autocontinue

    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    assert reader.sent()[-1] == ("mission_set_current", (DRONE, 1, 1))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == "looped mission of 3 waypoint(s) uploaded, item 1 current, mode AUTO set"


def test_mission_without_loop_loiters_at_its_last_waypoint(executor, reader):
    executor.handle_message(mission_command(loop=False))
    assert reader.sent() == [("mission_count", (DRONE, 1, 4, MISSION))]

    request_route_items(executor, 4)
    items = uploaded_items(reader)
    assert [item[4] for item in items] == [mavlink.MAV_CMD_NAV_WAYPOINT] * 3 + [mavlink.MAV_CMD_NAV_LOITER_UNLIM]
    assert (items[3][11], items[3][12], items[3][13]) == (386300000, 393000000, 100.0)
    assert not [item for item in items if item[4] == mavlink.MAV_CMD_DO_JUMP]


def test_mission_is_flown_from_its_start_seq(executor, reader):
    executor.handle_message(mission_command(loop=True, start_seq=3))
    request_route_items(executor, 5)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    assert reader.sent()[-1] == ("mission_set_current", (DRONE, 1, 3))

    executor.on_mavlink(DRONE, mission_current(1))             # not yet the asked item: keeps waiting
    assert reader.sent()[-1][0] == "mission_set_current"
    executor.on_mavlink(DRONE, mission_current(3))
    assert reader.sent()[-1] == ("command_long", (DRONE, 1, mavlink.MAV_CMD_DO_SET_MODE, 0,
                                                  mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, 10,
                                                  0.0, 0.0, 0.0, 0.0, 0.0))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "item 3 current" in result.detail


def test_mission_without_mission_current_of_its_start_seq_is_timeout(executor, clock):
    executor.handle_message(mission_command(loop=False, start_seq=2))
    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    clock.advance(5)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "MISSION_CURRENT with item 2" in result.detail


def test_refused_mission_upload_is_rejected_and_mode_unchanged(executor, reader):
    executor.handle_message(mission_command(loop=True))
    executor.on_mavlink(DRONE, item_request(0, mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_ack(mavlink.MAV_MISSION_NO_SPACE, mission_type=MISSION))

    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert "MAV_MISSION_NO_SPACE" in result.detail
    assert not [name for name, _ in reader.sent() if name in ("mission_set_current", "command_long")]


def test_mission_item_requests_each_have_their_own_timeout(executor, clock):
    executor.handle_message(mission_command(loop=True))
    for seq in range(3):
        clock.advance(4)
        executor.on_mavlink(DRONE, item_request(seq, mission_type=MISSION))
        executor.tick()
    assert executor.take_results() == []

    clock.advance(5)
    executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "mission item request or MISSION_ACK (3 of 5 items sent)" in result.detail


# --- Landing sequence of ROUTE / MISSION_UPLOAD -------------------------------------------

QUEUE = {"approach": [38.6017, 39.2850, 60], "land": [38.6125, 39.2850]}
LANDING_COMMANDS = [mavlink.MAV_CMD_DO_LAND_START, mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_WAYPOINT,
                    mavlink.MAV_CMD_NAV_LAND]


def answer_rtl_altitude(executor, metres):
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", metres))


def finish_upload(executor, start_seq=1):
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(start_seq))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    return single_result(executor)


def test_route_with_landing_appends_the_landing_sequence_after_the_loiter(executor, reader, clock, firmware):
    executor.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "landing": QUEUE}))
    # The RTL altitude is read before the upload starts: RTL_ALTITUDE, or ALT_HOLD_RTL (cm) on older firmware.
    assert sent_names(reader) == ["param_request_read"]
    assert sent_param_reads(reader) == ["RTL_ALTITUDE"]
    answer_rtl_lookup(executor, clock, firmware, 100)
    assert reader.sent()[-1] == ("mission_count", (DRONE, 1, 8, MISSION))

    request_route_items(executor, 8)
    items = uploaded_items(reader)
    assert [item[4] for item in items[3:]] == [mavlink.MAV_CMD_NAV_LOITER_UNLIM] + LANDING_COMMANDS
    do_land_start, home, approach, land = items[4:]
    assert (do_land_start[11], do_land_start[12]) == (386125000, 392850000)
    # Home first, at the RTL altitude above home: the battery failsafe flies there from wherever it was.
    assert (home[11], home[12], home[13]) == (386125000, 392850000, 100.0)
    assert (approach[11], approach[12], approach[13]) == (386017000, 392850000, 60.0)
    assert (land[11], land[12], land[13]) == (386125000, 392850000, 0)
    assert {item[3] for item in items[4:]} == {mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT}
    assert {item[6] for item in items} == {1}                  # autocontinue

    result = finish_upload(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == ("route of 3 waypoint(s) uploaded as the mission, landing sequence at items 4-7 "
                             "(home at 100 m), item 1 current, mode AUTO set")


def test_looped_mission_with_landing_puts_the_sequence_after_the_do_jump(executor, reader):
    executor.handle_message(command("MISSION_UPLOAD", {"waypoints": MISSION_POINTS, "loop": True, "startSeq": 2,
                                                       "landing": QUEUE}))
    answer_rtl_altitude(executor, 80)
    assert reader.sent()[-1] == ("mission_count", (DRONE, 1, 9, MISSION))
    request_route_items(executor, 9)
    items = uploaded_items(reader)
    assert [item[4] for item in items[4:]] == [mavlink.MAV_CMD_DO_JUMP] + LANDING_COMMANDS
    assert (items[4][7], items[4][8]) == (1, -1)               # the loop still jumps to item 1 for ever
    assert items[6][13] == 80.0

    result = finish_upload(executor, start_seq=2)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail == ("looped mission of 3 waypoint(s) uploaded, landing sequence at items 5-8 "
                             "(home at 80 m), item 2 current, mode AUTO set")


def test_open_mission_with_landing_and_terrain_frame_puts_only_the_approach_above_the_ground(executor, reader):
    executor.handle_message(command("MISSION_UPLOAD", {"waypoints": MISSION_POINTS, "loop": False,
                                                       "altFrame": "TERRAIN", "landing": QUEUE}))
    answer_rtl_altitude(executor, 100)
    request_route_items(executor, 8)
    items = uploaded_items(reader)
    assert [item[4] for item in items[4:]] == LANDING_COMMANDS
    assert [item[3] for item in items[4:]] == [mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT,
                                               mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT,
                                               mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT,
                                               mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT]


@pytest.mark.parametrize("answer", [None, -1])
def test_unknown_rtl_altitude_puts_home_at_the_default_altitude(executor, reader, clock, answer):
    executor.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "landing": QUEUE}))
    if answer is None:
        for _ in range(2):                                      # neither RTL_ALTITUDE nor ALT_HOLD_RTL answers
            clock.advance(2)
            executor.tick()
    else:
        answer_rtl_altitude(executor, answer)                   # -1: RTL keeps the current altitude
    request_route_items(executor, 8)
    assert uploaded_items(reader)[5][13] == 100.0
    assert "(home at 100 m)" in finish_upload(executor).detail


def test_upload_without_landing_has_no_landing_sequence(executor, reader):
    # An older core sends no landing: the mission is uploaded as before, without reading the RTL altitude.
    executor.handle_message(mission_command(loop=False))
    assert reader.sent() == [("mission_count", (DRONE, 1, 4, MISSION))]
    request_route_items(executor, 4)
    assert mavlink.MAV_CMD_DO_LAND_START not in [item[4] for item in uploaded_items(reader)]


@pytest.mark.parametrize("landing, detail", [
    ("home", "landing must be an object with approach and land"),
    ({"land": [38.6, 39.2]}, "landing.approach must be [lat, lon, alt]"),
    ({"approach": [38.6, 39.2, -5], "land": [38.6, 39.2]}, "landing.approach alt must not be negative"),
    ({"approach": [38.6, 39.2, 60]}, "landing.land must be [lat, lon]"),
])
def test_invalid_landing_is_rejected(executor, reader, landing, detail):
    executor.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "landing": landing}))
    result = single_result(executor)
    assert result.status is CommandStatus.REJECTED
    assert detail in result.detail
    assert reader.sent() == []


# --- LAND ------------------------------------------------------------------------------

LAND_PARAMS = {"approach": [38.6017, 39.2850, 60], "land": [38.6125, 39.2850]}


def test_land_uploads_do_land_start_approach_and_nav_land_then_auto(executor, reader):
    reader.messages[(DRONE, "GLOBAL_POSITION_INT")] = mavlink.MAVLink_global_position_int_message(
        time_boot_ms=0, lat=386200000, lon=392900000, alt=1150000, relative_alt=150000,
        vx=0, vy=0, vz=0, hdg=0)
    executor.handle_message(command("LAND", LAND_PARAMS))
    assert reader.sent() == [("mission_count", (DRONE, 1, 4, MISSION))]

    request_route_items(executor, 4)
    items = uploaded_items(reader)
    assert [item[4] for item in items] == [mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_DO_LAND_START,
                                           mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_CMD_NAV_LAND]
    assert items[0][3] == mavlink.MAV_FRAME_GLOBAL                          # home placeholder
    assert (items[1][11], items[1][12]) == (386125000, 392850000)          # DO_LAND_START at the land point
    assert (items[2][11], items[2][12], items[2][13]) == (386017000, 392850000, 60.0)   # approach
    assert (items[3][11], items[3][12], items[3][13]) == (386125000, 392850000, 0)      # touchdown at home
    assert {item[3] for item in items[1:]} == {mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT}

    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    assert reader.sent()[-1] == ("mission_set_current", (DRONE, 1, 1))
    # DO_LAND_START is no navigation command: ArduPilot may report the approach as current.
    executor.on_mavlink(DRONE, mission_current(2))
    assert reader.sent()[-1] == ("command_long", (DRONE, 1, mavlink.MAV_CMD_DO_SET_MODE, 0,
                                                  mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, 10,
                                                  0.0, 0.0, 0.0, 0.0, 0.0))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail.startswith("landing uploaded: approach 38.6017000, 39.2850000 at 60 m")


def test_land_also_accepts_mission_current_of_do_land_start(executor):
    executor.handle_message(command("LAND", LAND_PARAMS))
    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))

    assert single_result(executor).status is CommandStatus.ACCEPTED


def test_land_without_mission_current_of_the_landing_is_timeout(executor, clock):
    executor.handle_message(command("LAND", LAND_PARAMS))
    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(3))           # not the start of the landing
    clock.advance(5)
    executor.tick()

    result = single_result(executor)
    assert result.status is CommandStatus.TIMEOUT
    assert "MISSION_CURRENT with item 1 or 2" in result.detail


# --- Terrain frame, navigation parameters, terrain setup ---------------------------------

def test_mission_with_terrain_frame_uploads_waypoints_above_the_ground(executor, reader):
    executor.handle_message(command("MISSION_UPLOAD", {"waypoints": MISSION_POINTS, "loop": True,
                                                       "altFrame": "TERRAIN"}))
    request_route_items(executor, 5)
    items = uploaded_items(reader)
    # The home placeholder keeps its absolute altitude and the DO_JUMP its own frame.
    assert items[0][3] == mavlink.MAV_FRAME_GLOBAL
    assert {item[3] for item in items[1:4]} == {mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT}
    assert [item[13] for item in items[1:4]] == [100.0, 120.0, 100.0]
    assert items[4][3] == mavlink.MAV_FRAME_MISSION

    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "uploaded with altitudes above the terrain" in result.detail


def test_land_with_terrain_frame_puts_only_the_approach_above_the_ground(executor, reader):
    executor.handle_message(command("LAND", {**LAND_PARAMS, "altFrame": "TERRAIN"}))
    request_route_items(executor, 4)
    items = uploaded_items(reader)
    assert items[0][3] == mavlink.MAV_FRAME_GLOBAL
    assert items[1][3] == mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT                  # DO_LAND_START
    assert items[2][3] == mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT               # approach
    assert items[3][3] == mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT                  # NAV_LAND, alt 0

    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "at 60 m above the terrain" in result.detail


def test_route_with_terrain_frame(executor, reader):
    executor.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "altFrame": "TERRAIN"}))
    request_route_items(executor, 4)
    items = uploaded_items(reader)
    assert {item[3] for item in items[1:]} == {mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT}


def test_wp_radius_and_l1_period_are_set_before_the_upload(executor, reader):
    executor.handle_message(command("MISSION_UPLOAD", {"waypoints": MISSION_POINTS, "wpRadius": 40,
                                                       "l1Period": 15}))
    assert sent_param_sets(reader) == [("WP_RADIUS", 40.0)]
    assert not [name for name, _ in reader.sent() if name == "mission_count"]

    executor.on_mavlink(DRONE, param_value("WP_RADIUS", 40))
    assert sent_param_sets(reader) == [("WP_RADIUS", 40.0), ("NAVL1_PERIOD", 15.0)]
    executor.on_mavlink(DRONE, param_value("NAVL1_PERIOD", 15))
    assert reader.sent()[-1] == ("mission_count", (DRONE, 1, 4, MISSION))

    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail.startswith("WP_RADIUS=40, NAVL1_PERIOD=15, mission of 3 waypoint(s) uploaded")


def test_missing_navigation_parameter_is_skipped_and_the_upload_goes_on(executor, reader, clock):
    executor.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "wpRadius": 40, "l1Period": 15}))
    executor.on_mavlink(DRONE, param_value("WP_RADIUS", 40))
    # No NAVL1_PERIOD on this firmware: no PARAM_VALUE comes.
    clock.advance(2)
    executor.tick()
    assert reader.sent()[-1] == ("mission_count", (DRONE, 1, 4, MISSION))

    request_route_items(executor, 4)
    executor.on_mavlink(DRONE, mission_ack(mission_type=MISSION))
    executor.on_mavlink(DRONE, mission_current(1))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_SET_MODE))
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "WP_RADIUS=40, NAVL1_PERIOD skipped (no answer), route of 3" in result.detail


def test_navigation_parameter_with_another_value_is_skipped(executor, reader):
    executor.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "wpRadius": 40}))
    executor.on_mavlink(DRONE, param_value("WP_RADIUS", 90))
    assert reader.sent()[-1] == ("mission_count", (DRONE, 1, 4, MISSION))


def test_without_navigation_params_no_parameter_is_set(executor, reader):
    executor.handle_message(route_command())
    assert sent_param_sets(reader) == []


@pytest.fixture
def setup_executor(reader, clock):
    reader.fleet = {DRONE: object()}
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc, setup_terrain=True)


def test_terrain_setup_enables_terrain_following_once_without_a_result(setup_executor, reader, caplog):
    caplog.set_level("INFO")
    setup_executor.tick()
    assert sent_param_sets(reader) == [("TERRAIN_ENABLE", 1.0)]
    setup_executor.on_mavlink(DRONE, param_value("TERRAIN_ENABLE", 1))
    assert sent_param_sets(reader) == [("TERRAIN_ENABLE", 1.0), ("TERRAIN_FOLLOW", 1.0)]
    setup_executor.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 1))

    assert setup_executor.take_results() == []
    assert "Terrain setup of drone 3: TERRAIN_ENABLE=1, TERRAIN_FOLLOW=1 (ACCEPTED)" in caplog.text
    setup_executor.tick()
    assert len(sent_param_sets(reader)) == 2                  # only once per aircraft


def test_terrain_setup_logs_a_missing_parameter(setup_executor, reader, clock, caplog):
    setup_executor.tick()
    clock.advance(2)
    setup_executor.tick()                                     # TERRAIN_ENABLE never answered
    setup_executor.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 1))
    assert "TERRAIN_ENABLE skipped (no answer)" in caplog.text


def test_command_waits_for_the_terrain_setup(setup_executor, reader):
    setup_executor.tick()
    setup_executor.handle_message(command("RTL"))
    assert not [args for name, args in reader.sent() if name == "command_long"]
    setup_executor.on_mavlink(DRONE, param_value("TERRAIN_ENABLE", 1))
    setup_executor.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 1))
    assert reader.sent()[-1][0] == "command_long"


@pytest.fixture
def battery_executor(reader, clock):
    reader.fleet = {DRONE: object()}
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc, setup_battery=True)


def sent_param_reads(reader, drone=DRONE):
    return [args[2].decode() for name, args in reader.sent(drone) if name == "param_request_read"]


def test_battery_setup_sets_rtl_and_land_failsafes_and_thresholds_from_the_capacity(battery_executor, reader, caplog):
    caplog.set_level("INFO")
    battery_executor.tick()
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_LOW_ACT", 1))
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_CRT_ACT", 2))
    battery_executor.on_mavlink(DRONE, param_value("BATT_LOW_VOLT", 10.5))
    battery_executor.on_mavlink(DRONE, param_value("BATT_CRT_VOLT", 10.0))
    assert sent_param_reads(reader) == ["BATT_CAPACITY"]
    battery_executor.on_mavlink(DRONE, param_value("BATT_CAPACITY", 3300))
    battery_executor.on_mavlink(DRONE, param_value("BATT_LOW_MAH", 990))
    battery_executor.on_mavlink(DRONE, param_value("BATT_CRT_MAH", 495))

    assert sent_param_sets(reader) == [("BATT_FS_LOW_ACT", 1.0), ("BATT_FS_CRT_ACT", 2.0),
                                       ("BATT_LOW_VOLT", 10.5), ("BATT_CRT_VOLT", 10.0),
                                       ("BATT_LOW_MAH", 990.0), ("BATT_CRT_MAH", 495.0)]
    assert battery_executor.take_results() == []
    assert ("Battery failsafe setup of drone 3: BATT_FS_LOW_ACT=1, BATT_FS_CRT_ACT=2, BATT_LOW_VOLT=10.5, "
            "BATT_CRT_VOLT=10, BATT_LOW_MAH=990, BATT_CRT_MAH=495 (ACCEPTED)") in caplog.text
    battery_executor.tick()
    assert len(sent_param_sets(reader)) == 6                  # only once per aircraft


def test_battery_setup_without_capacity_skips_the_thresholds_and_warns(battery_executor, reader, clock, caplog):
    battery_executor.tick()
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_LOW_ACT", 1))
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_CRT_ACT", 2))
    battery_executor.on_mavlink(DRONE, param_value("BATT_LOW_VOLT", 10.5))
    battery_executor.on_mavlink(DRONE, param_value("BATT_CRT_VOLT", 10.0))
    clock.advance(2)
    battery_executor.tick()                                   # BATT_CAPACITY never answered
    # The voltage thresholds do not need the capacity: they are on even without the mAh ones.
    assert sent_param_sets(reader) == [("BATT_FS_LOW_ACT", 1.0), ("BATT_FS_CRT_ACT", 2.0),
                                       ("BATT_LOW_VOLT", 10.5), ("BATT_CRT_VOLT", 10.0)]
    assert "BATT_CAPACITY unknown, thresholds skipped (FAILED)" in caplog.text


def test_battery_setup_uses_the_configured_voltages(reader, clock, caplog):
    # A 4S pack: 14.0 V / 13.2 V. 13.2 comes back as the float32 13.199999809, which still counts as set.
    caplog.set_level("INFO")
    reader.fleet = {DRONE: object()}
    four_cell = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                                setup_battery=True, battery_low_volt=14.0, battery_critical_volt=13.2)
    four_cell.tick()
    four_cell.on_mavlink(DRONE, param_value("BATT_FS_LOW_ACT", 1))
    four_cell.on_mavlink(DRONE, param_value("BATT_FS_CRT_ACT", 2))
    four_cell.on_mavlink(DRONE, param_value("BATT_LOW_VOLT", 14.0))
    four_cell.on_mavlink(DRONE, param_value("BATT_CRT_VOLT", 13.199999809265137))

    assert sent_param_sets(reader)[2:] == [("BATT_LOW_VOLT", 14.0), ("BATT_CRT_VOLT", 13.2)]
    assert sent_param_reads(reader) == ["BATT_CAPACITY"]     # the voltages were accepted, the setup goes on
    four_cell.on_mavlink(DRONE, param_value("BATT_CAPACITY", 5000))
    four_cell.on_mavlink(DRONE, param_value("BATT_LOW_MAH", 1500))
    four_cell.on_mavlink(DRONE, param_value("BATT_CRT_MAH", 750))
    assert "BATT_LOW_VOLT=14, BATT_CRT_VOLT=13.2, BATT_LOW_MAH=1500, BATT_CRT_MAH=750 (ACCEPTED)" in caplog.text


def test_battery_setup_warns_about_a_voltage_that_does_not_take(battery_executor, reader, caplog):
    battery_executor.tick()
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_LOW_ACT", 1))
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_CRT_ACT", 2))
    battery_executor.on_mavlink(DRONE, param_value("BATT_LOW_VOLT", 0))
    assert "parameter BATT_LOW_VOLT is 0, expected 10.5; skipped" in caplog.text
    battery_executor.on_mavlink(DRONE, param_value("BATT_CRT_VOLT", 10.0))
    battery_executor.on_mavlink(DRONE, param_value("BATT_CAPACITY", 3300))
    battery_executor.on_mavlink(DRONE, param_value("BATT_LOW_MAH", 990))
    battery_executor.on_mavlink(DRONE, param_value("BATT_CRT_MAH", 495))
    assert "BATT_LOW_VOLT skipped (is 0)" in caplog.text and "(FAILED)" in caplog.text


def test_battery_setup_logs_a_parameter_that_does_not_take_the_value(battery_executor, reader, caplog):
    battery_executor.tick()
    battery_executor.on_mavlink(DRONE, param_value("BATT_FS_LOW_ACT", 0))
    assert "parameter BATT_FS_LOW_ACT is 0, expected 1; skipped" in caplog.text
    assert sent_param_sets(reader)[-1] == ("BATT_FS_CRT_ACT", 2.0)   # the rest of the setup goes on


@pytest.fixture
def sim_check_executor(reader, clock):
    reader.fleet = {DRONE: object()}
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                           setup_sim_battery_check=True)


def test_sim_battery_check_with_good_values_only_reads(sim_check_executor, reader, caplog):
    caplog.set_level("INFO")
    sim_check_executor.tick()
    sim_check_executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    sim_check_executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))

    assert sent_param_reads(reader) == ["SIM_BATT_CAP_AH", "BATT_AMP_PERVLT"]
    assert sent_param_sets(reader) == []                      # a check, it changes nothing
    assert sim_check_executor.take_results() == []
    assert "SITL battery check of drone 3: SIM_BATT_CAP_AH and BATT_AMP_PERVLT as expected (ACCEPTED)" in caplog.text


def test_sim_battery_check_warns_about_values_left_by_a_drain(sim_check_executor, reader, caplog):
    sim_check_executor.tick()
    sim_check_executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0.30000001192092896))
    sim_check_executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 68))

    assert sent_param_sets(reader) == []
    warning = [r for r in caplog.records if r.levelname == "WARNING" and "SITL battery check" in r.getMessage()]
    assert len(warning) == 1
    message = warning[0].getMessage()
    assert "SIM_BATT_CAP_AH is 0.3, expected 0 (unlimited)" in message
    assert "BATT_AMP_PERVLT is 68, expected 17" in message
    assert "send FAULT_RESET to fix" in message


def test_sim_battery_check_without_sitl_parameters_is_quiet(sim_check_executor, reader, clock, caplog):
    sim_check_executor.tick()
    clock.advance(2)
    sim_check_executor.tick()                                 # SIM_BATT_CAP_AH: no answer
    clock.advance(2)
    sim_check_executor.tick()                                 # BATT_AMP_PERVLT: no answer

    assert not [r for r in caplog.records if r.levelname == "WARNING" and "SITL battery check" in r.getMessage()]


def test_battery_setup_follows_the_terrain_setup(reader, clock):
    reader.fleet = {DRONE: object()}
    both = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                           setup_terrain=True, setup_battery=True)
    both.tick()
    both.on_mavlink(DRONE, param_value("TERRAIN_ENABLE", 1))
    both.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 1))
    assert sent_param_sets(reader)[-1] == ("TERRAIN_FOLLOW", 1.0)
    both.tick()
    assert sent_param_sets(reader)[-1] == ("BATT_FS_LOW_ACT", 1.0)


def test_without_onboard_terrain_the_setup_turns_terrain_off(reader, clock, caplog):
    # No ground station answers TERRAIN_REQUEST: with TERRAIN_FOLLOW=1 the autopilot would wait for
    # terrain data before arming for ever, so both parameters go to 0.
    caplog.set_level("INFO")
    reader.fleet = {DRONE: object()}
    off = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                          setup_terrain=True, onboard_terrain=False)
    off.tick()
    off.on_mavlink(DRONE, param_value("TERRAIN_ENABLE", 0))
    off.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 0))

    assert sent_param_sets(reader) == [("TERRAIN_ENABLE", 0.0), ("TERRAIN_FOLLOW", 0.0)]
    assert off.take_results() == []
    assert "Terrain setup of drone 3: TERRAIN_ENABLE=0, TERRAIN_FOLLOW=0 (ACCEPTED)" in caplog.text


def test_terrain_follow_left_on_without_onboard_terrain_is_warned(reader, clock, caplog):
    reader.fleet = {DRONE: object()}
    off = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                          setup_terrain=True, onboard_terrain=False)
    off.tick()
    off.on_mavlink(DRONE, param_value("TERRAIN_ENABLE", 0))
    off.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 1))
    assert "TERRAIN_FOLLOW skipped (is 1) (FAILED)" in caplog.text


@pytest.fixture
def autoland_executor(reader, clock):
    reader.fleet = {DRONE: object()}
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                           setup_rtl_autoland=True)


def test_rtl_autoland_setup_sets_and_checks_rtl_autoland_once(autoland_executor, reader, caplog):
    # A LAND leaves a DO_LAND_START in the mission; with RTL_AUTOLAND 0 ArduPlane then refuses
    # to arm ("DO_LAND_START set and RTL_AUTOLAND disabled").
    caplog.set_level("INFO")
    autoland_executor.tick()
    assert sent_param_sets(reader) == [("RTL_AUTOLAND", 3.0)]
    autoland_executor.on_mavlink(DRONE, param_value("RTL_AUTOLAND", 3))

    assert autoland_executor.take_results() == []
    assert "RTL autoland setup of drone 3: RTL_AUTOLAND=3 (ACCEPTED)" in caplog.text
    autoland_executor.tick()
    assert len(sent_param_sets(reader)) == 1                  # only once per aircraft


@pytest.mark.parametrize("answer, skipped", [(None, "no answer"), (0, "is 0")])
def test_rtl_autoland_not_set_is_warned(autoland_executor, clock, caplog, answer, skipped):
    autoland_executor.tick()
    if answer is None:
        clock.advance(2)
        autoland_executor.tick()
    else:
        autoland_executor.on_mavlink(DRONE, param_value("RTL_AUTOLAND", answer))
    warnings = [r.getMessage() for r in caplog.records if r.levelname == "WARNING" and "RTL autoland setup" in r.getMessage()]
    assert warnings == [f"RTL autoland setup of drone 3: RTL_AUTOLAND skipped ({skipped}); "
                        f"a TAKEOFF may be refused (FAILED)"]


def test_takeoff_waits_for_rtl_autoland(autoland_executor, reader):
    autoland_executor.tick()
    autoland_executor.handle_message(command("TAKEOFF", {"alt": 60}))
    assert sent_names(reader) == ["param_set"]                # the TAKEOFF has not started yet
    autoland_executor.on_mavlink(DRONE, param_value("RTL_AUTOLAND", 3))
    assert sent_names(reader) == ["param_set", "mission_request_list"]


def test_setups_run_terrain_then_rtl_autoland_then_battery(reader, clock):
    reader.fleet = {DRONE: object()}
    every = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                            setup_terrain=True, setup_rtl_autoland=True, setup_battery=True)
    every.tick()
    every.on_mavlink(DRONE, param_value("TERRAIN_ENABLE", 1))
    every.on_mavlink(DRONE, param_value("TERRAIN_FOLLOW", 1))
    every.tick()
    assert sent_param_sets(reader)[-1] == ("RTL_AUTOLAND", 3.0)
    every.on_mavlink(DRONE, param_value("RTL_AUTOLAND", 3))
    every.tick()
    assert sent_param_sets(reader)[-1] == ("BATT_FS_LOW_ACT", 1.0)


# --- Staggered RTL altitude (setup_rtl_altitude) ------------------------------------------

@pytest.fixture
def rtl_altitude_executor(reader, clock):
    reader.fleet = {DRONE: object(), 4: object()}
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                           setup_rtl_altitude=True)


def test_rtl_altitude_setup_staggers_the_rtl_altitude_by_drone_id_once(rtl_altitude_executor, reader, clock,
                                                                        caplog, firmware):
    # base 100 m + step 30 m x (id - 1): drone 3 160 m, drone 4 190 m; a fleet sent home does not circle at one altitude.
    name, factor = firmware
    caplog.set_level("INFO")
    rtl_altitude_executor.tick()
    assert sent_param_reads(reader) == ["RTL_ALTITUDE"]       # read first: a low altitude fault is kept
    skip_new_name(rtl_altitude_executor, clock, firmware)
    rtl_altitude_executor.on_mavlink(DRONE, rtl_value(firmware, 100))
    rtl_altitude_executor.on_mavlink(4, rtl_value(firmware, 100))
    assert sent_param_sets(reader, DRONE) == [(name, 160.0 * factor)]
    assert sent_param_sets(reader, 4) == [(name, 190.0 * factor)]
    rtl_altitude_executor.on_mavlink(DRONE, rtl_value(firmware, 160))
    rtl_altitude_executor.on_mavlink(4, rtl_value(firmware, 190))

    assert rtl_altitude_executor.take_results() == []
    assert f"RTL altitude setup of drone 3: {name}={160 * factor:g} (ACCEPTED)" in caplog.text
    assert f"RTL altitude setup of drone 4: {name}={190 * factor:g} (ACCEPTED)" in caplog.text
    assert rtl_altitude_executor.rtl_altitude_param(DRONE) == name
    rtl_altitude_executor.tick()
    assert len(sent_param_sets(reader, DRONE)) == 1                    # only once per aircraft


def test_rtl_altitude_setup_uses_the_configured_base_and_step(reader, clock):
    reader.fleet = {DRONE: object()}
    custom = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                             setup_rtl_altitude=True, rtl_altitude_base_m=80, rtl_altitude_step_m=25)
    assert custom.rtl_altitude_m(1) == 80
    custom.tick()
    custom.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 100))
    assert sent_param_sets(reader) == [("RTL_ALTITUDE", 130.0)]     # 80 + 25 x 2


def test_rtl_altitude_setup_keeps_a_low_altitude_fault(rtl_altitude_executor, reader, clock, caplog, firmware):
    # FAULT_LOW_ALTITUDE stays until FAULT_LOW_ALTITUDE_OFF / FAULT_RESET, also across an adapter restart.
    name, factor = firmware
    caplog.set_level("INFO")
    rtl_altitude_executor.tick()
    answer_rtl_lookup(rtl_altitude_executor, clock, firmware, 20)
    assert sent_param_sets(reader, DRONE) == []
    assert (f"RTL altitude setup of drone 3: {name}={20 * factor:g} kept (low RTL altitude fault on) (ACCEPTED)"
            in caplog.text)


@pytest.mark.parametrize("answer, skipped", [(None, "no answer"), (100, "is 100")])
def test_rtl_altitude_not_set_is_warned(rtl_altitude_executor, clock, caplog, answer, skipped):
    rtl_altitude_executor.tick()
    rtl_altitude_executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 100))     # the read
    if answer is None:
        clock.advance(2)
        rtl_altitude_executor.tick()
    else:
        rtl_altitude_executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", answer))
    warnings = [r.getMessage() for r in caplog.records
                if r.levelname == "WARNING" and "RTL altitude setup of drone 3" in r.getMessage()]
    assert warnings == [f"RTL altitude setup of drone 3: RTL_ALTITUDE skipped ({skipped}); "
                        f"the RTL altitude is not staggered (FAILED)"]


def test_rtl_altitude_setup_without_either_parameter_is_warned(rtl_altitude_executor, reader, clock, caplog):
    rtl_altitude_executor.tick()
    for _ in range(2):
        clock.advance(2)
        rtl_altitude_executor.tick()
    assert sent_param_reads(reader) == ["RTL_ALTITUDE", "ALT_HOLD_RTL"]
    assert sent_param_sets(reader) == []
    warnings = [r.getMessage() for r in caplog.records
                if r.levelname == "WARNING" and "RTL altitude setup of drone 3" in r.getMessage()]
    assert warnings == ["RTL altitude setup of drone 3: RTL altitude parameter not found (no answer for "
                        "RTL_ALTITUDE or ALT_HOLD_RTL); the RTL altitude is not staggered (FAILED)"]


def test_rtl_altitude_setup_reads_the_fault_state_again(reader, clock):
    reader.fleet = {DRONE: object()}
    both = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                           setup_rtl_altitude=True, read_sim_faults=True)
    both.tick()
    both.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 100))
    both.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    both.tick()
    # simFaults.rtlAltitudeM follows the new value.
    assert sent_param_reads(reader)[-1] == "SIM_BATT_CAP_AH"
    answer_fault_read(both, rtl=160)
    assert both.sim_faults(DRONE).rtl_altitude_m == 160.0
    assert both.sim_faults(DRONE).low_rtl_altitude is False


def test_known_rtl_altitude_follows_every_param_value(rtl_altitude_executor, clock, firmware):
    executor, (name, factor) = rtl_altitude_executor, firmware
    assert executor.known_rtl_altitude_m(DRONE) is None
    executor.tick()
    answer_rtl_lookup(executor, clock, firmware, 100)
    assert executor.known_rtl_altitude_m(DRONE) == 100.0          # what the aircraft has, not what is being set
    executor.on_mavlink(DRONE, rtl_value(firmware, 160))
    assert executor.known_rtl_altitude_m(DRONE) == 160.0
    assert executor.known_rtl_altitude_m(4) is None

    # Changed by another ground station, with nothing waiting for it.
    executor.on_mavlink(DRONE, param_value(name, 120 * factor))
    assert executor.known_rtl_altitude_m(DRONE) == 120.0
    executor.on_mavlink(DRONE, param_value("WP_RADIUS", 90))
    assert executor.known_rtl_altitude_m(DRONE) == 120.0
    # -1: an RTL keeps the altitude it starts at.
    executor.on_mavlink(DRONE, param_value(name, -1))
    assert executor.known_rtl_altitude_m(DRONE) is None


def test_known_rtl_altitude_is_forgotten_on_a_new_link(rtl_altitude_executor):
    rtl_altitude_executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 130))
    rtl_altitude_executor.on_connect(DRONE)
    assert rtl_altitude_executor.known_rtl_altitude_m(DRONE) is None


def test_setups_run_rtl_autoland_then_rtl_altitude_then_battery(reader, clock):
    reader.fleet = {DRONE: object()}
    every = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                            setup_rtl_autoland=True, setup_rtl_altitude=True, setup_battery=True)
    every.tick()
    every.on_mavlink(DRONE, param_value("RTL_AUTOLAND", 3))
    every.tick()
    assert sent_param_reads(reader) == ["RTL_ALTITUDE"]
    every.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 100))
    every.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    every.tick()
    assert sent_param_sets(reader)[-1] == ("BATT_FS_LOW_ACT", 1.0)


def test_low_altitude_off_and_reset_put_back_each_drones_own_altitude(executor, reader, clock, firmware):
    name, factor = firmware
    executor.handle_message(command("FAULT_LOW_ALTITUDE_OFF", drone=4))
    answer_rtl_lookup(executor, clock, firmware, 20, drone=4)
    assert sent_param_sets(reader, 4) == [(name, 190.0 * factor)]
    executor.on_mavlink(4, rtl_value(firmware, 190))
    assert single_result(executor).detail == f"low RTL altitude off: {name}={190 * factor:g}"
    # The value is checked: an autopilot that kept the former fixed 100 m fails the command.
    executor.handle_message(command("FAULT_LOW_ALTITUDE_OFF"))
    answer_rtl_lookup(executor, clock, firmware, 20)
    executor.on_mavlink(DRONE, rtl_value(firmware, 100))
    failed = single_result(executor)
    assert failed.status is CommandStatus.FAILED
    assert failed.detail == f"{name} is {100 * factor:g}, expected {160 * factor:g}"


def test_landing_sequence_flies_home_at_the_staggered_altitude(reader, clock, firmware):
    # The landing sequence reads the RTL altitude from the autopilot before every upload, so it follows the setup;
    # the name found by the setup is asked straight away.
    name, _ = firmware
    reader.fleet = {DRONE: object()}
    staggered = CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                                setup_rtl_altitude=True)
    staggered.tick()
    answer_rtl_lookup(staggered, clock, firmware, 100)
    staggered.on_mavlink(DRONE, rtl_value(firmware, 160))
    reader.sent().clear()

    staggered.handle_message(command("ROUTE", {"waypoints": ROUTE_POINTS, "landing": QUEUE}))
    assert sent_param_reads(reader) == [name]
    staggered.on_mavlink(DRONE, rtl_value(firmware, 160))
    request_route_items(staggered, 8)
    home = uploaded_items(reader)[5]
    assert home[13] == 160.0
    assert "(home at 160 m)" in finish_upload(staggered).detail


def test_rtl_sends_no_altitude_so_the_autopilot_uses_its_own(executor, reader):
    # The bingo return and an operation's RTL are a plain RTL: the climb altitude is the staggered one on board.
    executor.handle_message(command("RTL"))
    name, args = reader.sent()[-1]
    assert (name, args[2], args[4:]) == ("command_long", mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH, (0.0,) * 7)


def test_goto_with_terrain_frame_sends_do_reposition_above_the_terrain(executor, reader):
    executor.handle_message(command("GOTO", {"lat": 38.6063, "lon": 39.2914, "alt": 120, "altFrame": "TERRAIN"}))
    name, args = reader.sent()[-1]
    assert name == "command_int"
    assert args[2] == mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_DO_REPOSITION))
    assert single_result(executor).detail.endswith("at 120 m above the terrain")


# --- Fault state (simFaults) --------------------------------------------------------

@pytest.fixture
def fault_executor(reader, clock):
    return CommandExecutor(reader, monotonic=lambda: clock.monotonic, utcnow=lambda: clock.utc,
                           read_sim_faults=True)


def answer_fault_read(executor, capacity=0, scale=17, gps=("SIM_GPS1_ENABLE", 1), rtl=100, drone=DRONE,
                      spoof=(0, 0, 0, 0, 0, 0), spoof_lookup=True):
    """Answer the reads of a fault read in order (the RTL altitude as RTL_ALTITUDE, metres); None leaves that one
    unanswered (it times out). Then the GPS glitches of the newest firmware: the lookup (first read on this
    executor only, spoof_lookup) and SIM_GPS1_GLTV_X/Y/Z, SIM_GPS1_GLTCH_X/Y/Z with the values of spoof."""
    for name, value in (("SIM_BATT_CAP_AH", capacity), ("BATT_AMP_PERVLT", scale), gps, ("RTL_ALTITUDE", rtl)):
        if value is not None:
            executor.on_mavlink(drone, param_value(name, value))
    if rtl is None:
        return   # the caller answers the RTL altitude's fallback first
    answer_spoof_values(executor, spoof, spoof_lookup, drone)


SPOOF_LOOKUP_READS = ["SIM_GPS1_GLTV_X", "SIM_GPS1_GLTCH_X", "SIM_GPS_GLITCH_X"]
SPOOF_READS = [f"{prefix}_{axis}" for prefix in SPOOF_NEWEST for axis in "XYZ"]


def answer_spoof_values(executor, spoof=(0, 0, 0, 0, 0, 0), lookup=True, drone=DRONE):
    if lookup:
        answer_spoof_lookup(executor, drone=drone)
    names = [f"{prefix}_{axis}" for prefix in SPOOF_NEWEST for axis in "XYZ"]
    for name, value in zip(names, spoof):
        executor.on_mavlink(drone, param_value(name, value))


def test_sim_faults_from_params_reads_each_fault():
    from edge_adapter.command_executor import sim_faults_from_params
    from edge_adapter.telemetry import SimFaults

    # The RTL altitude comes in metres, whichever parameter it was read from.
    assert sim_faults_from_params(0.0, 17.0, "SIM_GPS1_ENABLE", 1.0, 100.0) == SimFaults(
        battery_drain=False, battery_drain_factor=1.0, battery_capacity_limited=False, battery_capacity_ah=0.0,
        gps_loss=False, low_rtl_altitude=False, rtl_altitude_m=100.0)
    # A drain (17 x 4), a pack of 0.3 Ah, GPS off and the RTL altitude of FAULT_LOW_ALTITUDE.
    faults = sim_faults_from_params(0.30000001192092896, 68.0, "SIM_GPS1_ENABLE", 0.0, 20.0)
    assert faults.battery_drain and faults.battery_drain_factor == 4.0
    assert faults.battery_capacity_limited and faults.gps_loss and faults.low_rtl_altitude
    assert faults.rtl_altitude_m == 20.0
    # Older firmware: SIM_GPS_DISABLE=1 is GPS off. ALT_HOLD_RTL -1 (cm, -0.01 m) keeps the altitude, not a low one.
    older = sim_faults_from_params(None, None, "SIM_GPS_DISABLE", 1.0, -0.01)
    assert older.gps_loss is True and older.low_rtl_altitude is False
    assert older.battery_drain is None and older.battery_capacity_limited is None
    assert sim_faults_from_params(None, None, "SIM_GPS_DISABLE", 0.0, None).gps_loss is False
    # Not SITL: nothing answered.
    assert sim_faults_from_params(None, None, None, None, None) is None


def test_faults_are_read_on_connect_and_change_nothing(fault_executor, reader, caplog):
    caplog.set_level("INFO")
    assert fault_executor.sim_faults(DRONE) is None
    fault_executor.on_connect(DRONE)
    fault_executor.tick()
    answer_fault_read(fault_executor, scale=68)

    assert sent_param_reads(reader) == ["SIM_BATT_CAP_AH", "BATT_AMP_PERVLT", "SIM_GPS1_ENABLE", "SIM_GPS_DISABLE",
                                        "RTL_ALTITUDE", *SPOOF_LOOKUP_READS, *SPOOF_READS]
    assert sent_param_sets(reader) == []
    assert fault_executor.take_results() == []
    faults = fault_executor.sim_faults(DRONE)
    assert faults.battery_drain is True and faults.battery_drain_factor == 4.0
    assert faults.gps_loss is False and faults.low_rtl_altitude is False
    assert faults.gps_spoofing is False
    assert "Sim fault read of drone 3: faults: battery drain x4 (ACCEPTED)" in caplog.text


def test_fault_read_falls_back_to_alt_hold_rtl_in_centimetres(fault_executor, reader, clock):
    # An older firmware: RTL_ALTITUDE does not answer, ALT_HOLD_RTL does, in cm; simFaults carries metres.
    fault_executor.on_connect(DRONE)
    fault_executor.tick()
    answer_fault_read(fault_executor, rtl=None)
    clock.advance(2)
    fault_executor.tick()
    fault_executor.on_mavlink(DRONE, param_value("ALT_HOLD_RTL", 2000))
    # The last read is the GPS glitch lookup that follows.
    assert sent_param_reads(reader)[-3:-1] == ["RTL_ALTITUDE", "ALT_HOLD_RTL"]
    answer_spoof_values(fault_executor)
    faults = fault_executor.sim_faults(DRONE)
    assert faults.rtl_altitude_m == 20.0 and faults.low_rtl_altitude is True
    assert fault_executor.rtl_altitude_param(DRONE) == "ALT_HOLD_RTL"


def test_faults_are_read_again_after_every_fault_command(fault_executor, reader):
    fault_executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    fault_executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 68))
    assert single_result(fault_executor).status is CommandStatus.ACCEPTED
    assert sent_param_reads(reader) == []

    fault_executor.tick()
    answer_fault_read(fault_executor, scale=68)
    assert sent_param_reads(reader)[0] == "SIM_BATT_CAP_AH"
    assert fault_executor.sim_faults(DRONE).battery_drain is True

    # FAULT_RESET: read again, and the drain is gone. The GPS parameter found before is read alone.
    fault_executor.handle_message(command("FAULT_RESET"))
    fault_executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    fault_executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    fault_executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    fault_executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    for prefix in SPOOF_NEWEST:                 # the glitch parameters found before, without a lookup
        answer_spoof_sets(fault_executor, prefix, (0, 0, 0))
    fault_executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET))
    assert single_result(fault_executor).status is CommandStatus.ACCEPTED
    reads_before = len(sent_param_reads(reader))
    fault_executor.tick()
    answer_fault_read(fault_executor, spoof_lookup=False)
    assert sent_param_reads(reader)[reads_before:] == ["SIM_BATT_CAP_AH", "BATT_AMP_PERVLT", "SIM_GPS1_ENABLE",
                                                       "RTL_ALTITUDE", *SPOOF_READS]
    faults = fault_executor.sim_faults(DRONE)
    assert (faults.battery_drain, faults.battery_capacity_limited, faults.gps_loss, faults.low_rtl_altitude) == (
        False, False, False, False)


def test_an_off_command_reads_the_faults_again_and_leaves_the_others(fault_executor, reader):
    # Drain and low RTL altitude on; turning the drain off leaves the low altitude on.
    fault_executor.handle_message(command("FAULT_BATTERY_DRAIN_OFF"))
    fault_executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    assert single_result(fault_executor).status is CommandStatus.ACCEPTED

    fault_executor.tick()
    answer_fault_read(fault_executor, scale=17, rtl=20)
    faults = fault_executor.sim_faults(DRONE)
    assert faults.battery_drain is False
    assert faults.low_rtl_altitude is True


def test_a_refused_fault_command_also_reads_the_faults_again(fault_executor, reader):
    fault_executor.handle_message(command("FAULT_BATTERY_DRAIN"))
    fault_executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))   # did not take the value
    assert single_result(fault_executor).status is CommandStatus.FAILED
    fault_executor.tick()
    assert sent_param_reads(reader) == ["SIM_BATT_CAP_AH"]


def test_other_commands_do_not_read_the_faults(fault_executor, reader):
    fault_executor.handle_message(command("RTL"))
    fault_executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    fault_executor.tick()
    assert sent_param_reads(reader) == []


def test_a_waiting_command_goes_before_the_fault_read(fault_executor, reader):
    fault_executor.on_connect(DRONE)
    fault_executor.handle_message(command("RTL"))
    fault_executor.tick()
    assert reader.sent()[0][0] == "command_long"
    assert sent_param_reads(reader) == []

    fault_executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
    fault_executor.tick()
    assert sent_param_reads(reader) == ["SIM_BATT_CAP_AH"]


def test_without_sitl_parameters_the_faults_stay_unknown(fault_executor, clock):
    fault_executor.on_connect(DRONE)
    fault_executor.tick()
    for _ in range(6):                     # each read waits 2 s, then gives up (4 + the 2 glitch lookups)
        clock.advance(2)
        fault_executor.tick()

    assert fault_executor.sim_faults(DRONE) is None
    assert fault_executor.take_results() == []


def test_fault_reads_are_off_by_default(executor, reader):
    executor.on_connect(DRONE)
    executor.handle_message(command("FAULT_LINK_DROP", {"seconds": 5}))
    executor.take_results()
    executor.tick()
    assert sent_param_reads(reader) == []
    assert executor.sim_faults(DRONE) is None


# --- GPS spoofing (FAULT_GPS_SPOOF) ---------------------------------------------------

@pytest.fixture(params=[SPOOF_NEWEST, SPOOF_46, SPOOF_OLD], ids=["SIM_GPS1_GLTV", "SIM_GPS1_GLTCH", "SIM_GPS_GLITCH"])
def spoof_firmware(request):
    return request.param


def test_gps_spoof_on_drifts_slowly_with_the_velocity_glitch_or_offsets_the_position(executor, reader, clock,
                                                                                    spoof_firmware):
    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": True}))
    answer_spoof_lookup(executor, clock, spoof_firmware)
    velocity, position = spoof_firmware
    # The newest SITL drifts the GPS (velocity glitch); older ones offset its position at once.
    prefix, values = (velocity, (3.0, 3.0, -0.5)) if velocity else (position, (0.002, 0.002, 40.0))
    answer_spoof_sets(executor, prefix, values)                  # each PARAM_SET waits for its PARAM_VALUE
    assert sent_param_sets(reader) == [(f"{prefix}_{axis}", value) for axis, value in zip("XYZ", values)]

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail.startswith("GPS spoofing on (slow drift)" if velocity
                                    else "GPS spoofing on (position offset at once)")
    assert f"{prefix}_X=" in result.detail


def test_gps_spoof_lookup_asks_for_the_velocity_glitch_first_then_both_position_names(executor, reader, clock):
    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": True}))
    assert sent_param_reads(reader) == ["SIM_GPS1_GLTV_X"]
    clock.advance(2)
    executor.tick()                                  # no velocity glitch on this firmware
    assert sent_param_reads(reader) == ["SIM_GPS1_GLTV_X", "SIM_GPS1_GLTCH_X", "SIM_GPS_GLITCH_X"]


def test_gps_spoof_off_puts_every_glitch_the_firmware_has_back_to_zero(executor, reader, clock, spoof_firmware):
    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": False}))
    answer_spoof_lookup(executor, clock, spoof_firmware)
    for prefix in spoof_firmware:
        if prefix is not None:
            answer_spoof_sets(executor, prefix, (0, 0, 0))

    assert sent_param_sets(reader) == spoof_zero_sets(spoof_firmware)
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert result.detail.startswith("GPS spoofing off: ")


def test_gps_spoof_params_are_looked_up_once_per_link(executor, reader, clock):
    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": True}))
    answer_spoof_lookup(executor, clock)
    answer_spoof_sets(executor, "SIM_GPS1_GLTV", (3.0, 3.0, -0.5))
    executor.take_results()
    reads = len(sent_param_reads(reader))

    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": False}))
    assert len(sent_param_reads(reader)) == reads    # straight to the PARAM_SETs
    expected = spoof_zero_sets()
    for prefix in SPOOF_NEWEST:
        answer_spoof_sets(executor, prefix, (0, 0, 0))
    assert sent_param_sets(reader)[-6:] == expected
    assert single_result(executor).status is CommandStatus.ACCEPTED

    # A new link may be another firmware: looked up again.
    executor.on_connect(DRONE)
    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": True}))
    assert sent_param_reads(reader)[-1] == "SIM_GPS1_GLTV_X"


def test_gps_spoof_without_glitch_parameters_fails(executor, clock):
    executor.handle_message(command("FAULT_GPS_SPOOF", {"enabled": True}))
    for _ in range(2):                               # neither lookup answers (not SITL)
        clock.advance(2)
        executor.tick()
    result = single_result(executor)
    assert result.status is CommandStatus.FAILED
    assert result.detail.startswith("GPS spoofing parameters not found")


def test_gps_spoof_needs_enabled(executor):
    executor.handle_message(command("FAULT_GPS_SPOOF", {}))
    assert single_result(executor).status is CommandStatus.REJECTED


@pytest.mark.parametrize("spoof", [SPOOF_46, SPOOF_OLD], ids=["SIM_GPS1_GLTCH", "SIM_GPS_GLITCH"])
def test_reset_puts_the_position_glitch_of_an_older_firmware_back(executor, reader, clock, spoof):
    executor.handle_message(command("FAULT_RESET"))
    executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    answer_spoof_reset(executor, clock, spoof)
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET))

    assert sent_param_sets(reader)[-3:] == spoof_zero_sets(spoof)
    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert f"{spoof[1]}_X=0" in result.detail


def test_reset_without_glitch_parameters_still_succeeds(executor, reader, clock):
    executor.handle_message(command("FAULT_RESET"))
    executor.on_mavlink(DRONE, param_value("SIM_BATT_CAP_AH", 0))
    executor.on_mavlink(DRONE, param_value("BATT_AMP_PERVLT", 17))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 0))
    executor.on_mavlink(DRONE, param_value("SIM_GPS1_ENABLE", 1))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    executor.on_mavlink(DRONE, param_value("RTL_ALTITUDE", 160))
    answer_spoof_lookup(executor, clock, (None, None))
    executor.on_mavlink(DRONE, ack(mavlink.MAV_CMD_BATTERY_RESET))

    result = single_result(executor)
    assert result.status is CommandStatus.ACCEPTED
    assert "GPS glitch skipped (no parameters)" in result.detail


def test_fault_read_reports_gps_spoofing_while_a_glitch_is_not_zero(fault_executor):
    fault_executor.on_connect(DRONE)
    fault_executor.tick()
    answer_fault_read(fault_executor, spoof=(3.0, 3.0, -0.5, 0, 0, 0))
    assert fault_executor.sim_faults(DRONE).gps_spoofing is True


@pytest.mark.parametrize("spoof", [SPOOF_46, SPOOF_OLD], ids=["SIM_GPS1_GLTCH", "SIM_GPS_GLITCH"])
def test_fault_read_of_an_older_firmware_reads_its_position_glitch(fault_executor, reader, clock, spoof):
    fault_executor.on_connect(DRONE)
    fault_executor.tick()
    answer_fault_read(fault_executor, rtl=100, spoof=(), spoof_lookup=False)
    answer_spoof_lookup(fault_executor, clock, spoof)
    answer_spoof_sets(fault_executor, spoof[1], (0.002, 0.002, 40.0))
    assert sent_param_reads(reader)[-3:] == [f"{spoof[1]}_{axis}" for axis in "XYZ"]
    assert fault_executor.sim_faults(DRONE).gps_spoofing is True


def test_sim_faults_from_params_reads_gps_spoofing():
    from edge_adapter.command_executor import sim_faults_from_params

    assert sim_faults_from_params(None, None, None, None, None, gps_spoofing=True).gps_spoofing is True
    assert sim_faults_from_params(0.0, 17.0, "SIM_GPS1_ENABLE", 1.0, 100.0).gps_spoofing is None
    assert sim_faults_from_params(None, None, None, None, None, gps_spoofing=None) is None
