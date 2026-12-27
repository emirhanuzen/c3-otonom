"""
Carries out commands on the aircraft over MAVLink.

Everything runs in the main loop's thread, the only one that touches the
pymavlink connections:
  - handle_message() is called with every command taken from RabbitMQ;
  - on_mavlink() is called by MavlinkReader.poll() with every COMMAND_ACK,
    PARAM_VALUE, STATUSTEXT, MISSION_REQUEST(_INT), MISSION_ACK, MISSION_CURRENT,
    MISSION_COUNT and MISSION_ITEM(_INT) an autopilot sends;
  - tick() is called once per loop to detect timeouts.

A command is sent on the same connection the aircraft is read from, and its
reply is matched by the reader's on_mavlink() call. Each command is written as
a generator: it sends a MAVLink message, yields an _Await describing the reply
it needs, and gets that reply back from send(). This keeps multi-step commands
(set a parameter, then RTL) readable without threads or callbacks.

The commands of one aircraft run one after the other, so two replies of the
same kind (two COMMAND_ACKs for RTL) can never be confused. Different aircraft
run in parallel.
"""

import logging
import math
import time
from collections import defaultdict, deque
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Callable

from pymavlink import mavutil

from edge_adapter.command import Command, CommandResult, CommandStatus, CommandType
from edge_adapter.command_schema import InvalidCommand, parse_command
from edge_adapter.telemetry import SimFaults

log = logging.getLogger(__name__)
mavlink = mavutil.mavlink

REPLY_TIMEOUT_S = 5    # each awaited reply (COMMAND_ACK, PARAM_VALUE, fence item request) must arrive within this
MAX_COMMAND_AGE_S = 10  # a command issued longer ago than this is not carried out (EXPIRED)
# A refused TAKEOFF reports the "PreArm:" STATUSTEXTs received from this long before
# the command started until it ended.
PREARM_WINDOW_S = 3
# After a refused arm the adapter sends MAV_CMD_RUN_PREARM_CHECKS, which makes ArduPilot
# send its "PreArm:" STATUSTEXTs again (the queued ones of the refusal also arrive after its
# COMMAND_ACK); they are collected for this long.
PREARM_COLLECT_S = 2
PREARM_PREFIX = "PreArm:"
PREARM_MEMORY = 20      # PreArm messages kept per aircraft
# The detail's last part when no PreArm message came at all (the core translates it).
PREARM_NO_REASON = "the autopilot reported no reason, see the MAVProxy console"

AUTOPILOT = mavlink.MAV_COMP_ID_AUTOPILOT1

# ArduPlane custom_mode numbers (mavutil.mode_mapping_apm).
PLANE_MODE_AUTO = 10
PLANE_MODE_LOITER = 12
PLANE_MODE_TAKEOFF = 13

PARAM_TAKEOFF_ALT = "TKOFF_ALT"              # metres

# Navigation of ROUTE / MISSION_UPLOAD (optional params wpRadius, l1Period).
PARAM_WP_RADIUS = "WP_RADIUS"                # metres: a waypoint counts as reached within this
PARAM_L1_PERIOD = "NAVL1_PERIOD"             # seconds: L1 controller period, smaller = tighter tracking
# Terrain following, set once per aircraft when the adapter first hears it (setup_terrain):
# both 1 with onboard_terrain, both 0 without (see Config.onboard_terrain).
PARAM_TERRAIN_ENABLE = "TERRAIN_ENABLE"
PARAM_TERRAIN_FOLLOW = "TERRAIN_FOLLOW"
# RTL_AUTOLAND, set once per aircraft (setup_rtl_autoland). LAND, ROUTE and MISSION_UPLOAD (with the
# core's landing param) leave a mission with a DO_LAND_START on the aircraft, and ArduPlane refuses to
# arm with one while RTL_AUTOLAND is 0 ("PreArm: DO_LAND_START set and RTL_AUTOLAND disabled",
# AP_Arming_Plane::mission_checks). 3 (OnlyForGoAround) passes that check without changing RTL: an
# RTL circles above home and never flies the landing sequence by itself (mode_rtl.cpp only looks at
# 1, 2 and 4). The landing sequence is reached by the battery failsafe instead (BATT_FS_CRT_ACT=2).
PARAM_RTL_AUTOLAND = "RTL_AUTOLAND"
RTL_AUTOLAND_GO_AROUND_ONLY = 3
# Battery failsafe, set once per aircraft when the adapter first hears it (setup_battery): the low one
# returns home (BATT_FS_LOW_ACT 1 = RTL), the critical one lands (BATT_FS_CRT_ACT 2 = Land: ArduPlane's
# handle_battery_failsafe jumps to the nearest DO_LAND_START, i.e. the landing sequence appended to every
# ROUTE / MISSION_UPLOAD, which flies home first; without one it falls back to RTL). ArduPilot has no
# percentage thresholds, so the remaining-capacity ones (mAh) are set from BATT_CAPACITY to the core's
# alarm levels (otonom.alarm.battery-warning-percent / -critical-percent).
PARAM_BATT_FS_LOW_ACT = "BATT_FS_LOW_ACT"
PARAM_BATT_FS_CRT_ACT = "BATT_FS_CRT_ACT"
PARAM_BATT_CAPACITY = "BATT_CAPACITY"          # mAh
PARAM_BATT_LOW_MAH = "BATT_LOW_MAH"
PARAM_BATT_CRT_MAH = "BATT_CRT_MAH"
BATT_FS_ACTION_RTL = 1
BATT_FS_ACTION_LAND = 2
BATTERY_LOW_PERCENT = 30
BATTERY_CRITICAL_PERCENT = 15
# Voltage thresholds as well (volts, from Config.battery_low_volt / battery_critical_volt): the battery
# monitor triggers the same failsafe when either the remaining mAh or the voltage (held below the threshold
# for BATT_LOW_TIMER seconds) is crossed, so a wrong percentage does not keep the failsafe off.
PARAM_BATT_LOW_VOLT = "BATT_LOW_VOLT"
PARAM_BATT_CRT_VOLT = "BATT_CRT_VOLT"
BATTERY_LOW_VOLT = 10.5        # 3S LiPo
BATTERY_CRITICAL_VOLT = 10.0
# A parameter the firmware may not have: without a PARAM_VALUE within this it is skipped.
OPTIONAL_PARAM_TIMEOUT_S = 2
# altFrame of GOTO / ROUTE / MISSION_UPLOAD / LAND -> MAVLink frame of the waypoint items.
ALT_FRAMES = {
    "RELATIVE": mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT,
    "TERRAIN": mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT,
}

# Onboard geofence (FENCE_UPLOAD).
PARAM_FENCE_ACTION = "FENCE_ACTION"
PARAM_FENCE_TYPE = "FENCE_TYPE"              # bitmask; FENCE_TYPE_POLYGON is the polygon fences' bit
PARAM_FENCE_ENABLE = "FENCE_ENABLE"
FENCE_TYPE_POLYGON = 4
FENCE_ACTION_VALUES = {"REPORT": 0, "RTL": 1}  # ArduPlane FENCE_ACTION
MISSION_TYPE_FENCE = mavlink.MAV_MISSION_TYPE_FENCE
MISSION_TYPE_MISSION = mavlink.MAV_MISSION_TYPE_MISSION

# SITL parameters used by the fault commands.
PARAM_BATTERY_CAPACITY = "SIM_BATT_CAP_AH"   # amp-hours
# The RTL altitude (above home) has two names: ArduPlane 4.5 renamed ALT_HOLD_RTL (centimetres) to RTL_ALTITUDE
# (metres) and converts the stored value (Parameters.cpp, "PARAMETER_CONVERSION - Added: Dec-2023"); the SITL
# built from ~/ardupilot (4.8.0-dev) only has RTL_ALTITUDE. A firmware has one or the other, so the adapter asks
# for RTL_ALTITUDE first, falls back to ALT_HOLD_RTL when that does not answer, and remembers per aircraft which
# one answered (until its link is opened again). Altitudes are metres inside the adapter; the factor converts
# them to the parameter's unit.
PARAM_RTL_ALTITUDE = "RTL_ALTITUDE"          # metres (ArduPlane 4.5 and later)
PARAM_RTL_ALTITUDE_OLD = "ALT_HOLD_RTL"      # centimetres (before 4.5)
RTL_ALTITUDE_PARAMS = ((PARAM_RTL_ALTITUDE, 1), (PARAM_RTL_ALTITUDE_OLD, 100))  # (name, units per metre), in order
RTL_ALTITUDE_NOT_FOUND = (f"RTL altitude parameter not found (no answer for {PARAM_RTL_ALTITUDE} "
                          f"or {PARAM_RTL_ALTITUDE_OLD})")
# ArduPilot 4.6 replaced SIM_GPS_DISABLE (1 = off) with SIM_GPS1_ENABLE (1 = on);
# a firmware has one or the other, so the adapter asks which one exists.
PARAM_GPS_ENABLE = "SIM_GPS1_ENABLE"
PARAM_GPS_DISABLE = "SIM_GPS_DISABLE"
# FAULT_GPS_SPOOF (docs/design/gps-sahteciligi.md, section 6). SITL's GPS glitches are Vector3 parameters, one
# name per axis (<prefix>_X/_Y/_Z). Checked in ~/ardupilot (ArduPlane 4.8.0-dev, libraries/SITL/SIM_GPS.cpp):
# - SIM_GPS1_GLTV: velocity glitch, m/s NED, added to the GPS velocity, and the position drifts with it, so the two
#   stay consistent (a slow, careful spoofing). The drift is forgotten once all three are 0. Newer firmware only.
# - SIM_GPS1_GLTCH: fixed position offset, degrees of latitude / longitude and metres; called SIM_GPS_GLITCH
#   before ArduPilot 4.6 (SITL.cpp "6 was GPS_GLITCH"). A firmware has one of the two names.
# The spoof uses GLTV when the firmware has it (a slow drift), else the position glitch (an offset at once).
PARAM_GPS_VEL_GLITCH = "SIM_GPS1_GLTV"
PARAM_GPS_GLITCH = "SIM_GPS1_GLTCH"
PARAM_GPS_GLITCH_OLD = "SIM_GPS_GLITCH"
GPS_GLITCH_AXES = ("X", "Y", "Z")
# North 3, east 3 (about 4.2 m/s towards north-east) and up 0.5 m/s (NED: down is positive): in a minute about
# 250 m sideways and 30 m up, while the barometer and the airspeed stay true.
GPS_SPOOF_VELOCITY = (3.0, 3.0, -0.5)
# Without GLTV: about 220 m north, 170 m east (at 38.6 deg latitude) and 40 m up, at once.
GPS_SPOOF_OFFSET = (0.002, 0.002, 40.0)
GPS_SPOOF_NOT_FOUND = (f"GPS spoofing parameters not found (no answer for {PARAM_GPS_VEL_GLITCH}_X, "
                       f"{PARAM_GPS_GLITCH}_X or {PARAM_GPS_GLITCH_OLD}_X)")

# The landing sequence of ROUTE / MISSION_UPLOAD flies over home at the RTL altitude (RTL_ALTITUDE or
# ALT_HOLD_RTL, read before each such upload); this when it cannot be read or is negative (-1 = keep the altitude).
DEFAULT_LANDING_HOME_ALT_M = 100

# FAULT_BATTERY_DRAIN: the battery percentage (SYS_STATUS.battery_remaining) is worked out by the battery
# monitor as 100 * (1 - consumed mAh / BATT_CAPACITY), the consumed mAh integrating the measured current.
# The drain multiplies the current sensor's scale (BATT_AMP_PERVLT, amps per volt of the current pin):
# SITL feeds that pin with current / 17 whatever the parameter (SITL_State_common.cpp
# set_voltage_current_pins), so the measured current, and with it the fall of the percentage, become
# BATTERY_DRAIN_FACTOR times faster from where they are, without a jump; BATT_CAPACITY and the failsafe's
# BATT_LOW_MAH / BATT_CRT_MAH stay as they are. Because SITL's pin is fixed, 17 is the only right scale:
# the drain sets 17 x factor and FAULT_RESET sets 17, without reading or remembering anything, so a restart
# of the adapter between the two cannot multiply an already multiplied value.
# SIM_BATT_CAP_AH is SITL's simulated pack (SIM_Plane battery.setup): 0, the default, is unlimited; a small
# value makes the simulated voltage collapse and the motor lose power in flight. FAULT_RESET puts 0 back.
# Parameters set over MAVLink are saved to the EEPROM and survive a SITL restart, so the setup checks both
# when an aircraft is first heard (setup_sim_battery_check) and logs a warning when they are off.
PARAM_BATT_AMP_PERVLT = "BATT_AMP_PERVLT"
BATTERY_DRAIN_FACTOR = 4
SITL_AMP_PER_VOLT = 17.0
SITL_BATT_CAP_AH_UNLIMITED = 0
# MAV_CMD_BATTERY_RESET of FAULT_RESET: param1 = bitmask of the batteries, param2 = charge in %.
BATTERY_RESET_ALL = 0xFF
BATTERY_RESET_PERCENT = 100
BATTERY_RESET_NOT_SUPPORTED = "battery reset not supported"
# LAND: item 1 of the landing mission is the DO_LAND_START.
LAND_START_SEQ = 1
# TAKEOFF clears a mission on board that contains this (the landing LAND left behind), and without
# onboard terrain also one with an item in a terrain frame (ArduPlane refuses to arm with it while
# TERRAIN_ENABLE=0: "PreArm: terrain disabled"); any other mission stays. The detail of such a
# TAKEOFF starts with "<kind> mission cleared, " (MISSION_CLEARED).
LANDING_MARKER = mavlink.MAV_CMD_DO_LAND_START
TERRAIN_FRAMES = frozenset({mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT, mavlink.MAV_FRAME_GLOBAL_TERRAIN_ALT_INT})
MISSION_KIND_LANDING = "landing"
MISSION_KIND_TERRAIN = "terrain"
MISSION_CLEARED = "{kind} mission cleared"
LOW_RTL_ALTITUDE_M = 20
# Staggered RTL altitudes (setup_rtl_altitude, FAULT_LOW_ALTITUDE_OFF, FAULT_RESET): drone n gets
# the RTL altitude base + step x (n - 1) metres, so a fleet sent home together does not circle at one altitude
# (docs/design/carpisma-uyarisi.md, decision 2). The defaults give drone 1 the former fixed 100 m.
RTL_ALTITUDE_BASE_M = 100
RTL_ALTITUDE_STEP_M = 30
# Fault state (read_sim_faults): SIM_BATT_CAP_AH, BATT_AMP_PERVLT, the GPS switch and the RTL altitude are read when
# an aircraft answers on a newly opened link (also after a SITL restart) and after every FAULT_* command, and
# published as the telemetry's simFaults (sim_faults_from_params). A fault stays until FAULT_RESET.
SIM_FAULT_READ = "Sim fault read"
FAULT_PREFIX = "FAULT_"


@dataclass(frozen=True)
class _Await:
    """A reply a command is waiting for."""
    description: str                  # used in the TIMEOUT detail, e.g. "COMMAND_ACK for MAV_CMD_..."
    matches: Callable[[object], bool]
    timeout_s: float | None = None    # None: the executor's reply_timeout_s
    optional: bool = False            # True: at the deadline the command resumes with None instead of TIMEOUT


class _Outcome(Exception):
    """Raised inside a command generator to end the command with a status other than ACCEPTED."""

    def __init__(self, status, detail):
        super().__init__(detail)
        self.status = status
        self.detail = detail


@dataclass
class _Run:
    command: Command
    steps: object               # the command's generator
    wait: _Await | None = None
    deadline: float = 0.0       # monotonic time by which `wait` must be satisfied
    internal: tuple | None = None  # (drone_id, label) of an adapter task (terrain setup): logged, no result


def _utcnow():
    return datetime.now(timezone.utc)


class CommandExecutor:
    def __init__(self, reader, reply_timeout_s=REPLY_TIMEOUT_S, max_age_s=MAX_COMMAND_AGE_S,
                 monotonic=time.monotonic, utcnow=_utcnow, setup_terrain=False, setup_battery=False,
                 onboard_terrain=True, setup_rtl_autoland=False, setup_sim_battery_check=False,
                 battery_low_volt=BATTERY_LOW_VOLT, battery_critical_volt=BATTERY_CRITICAL_VOLT,
                 read_sim_faults=False, setup_rtl_altitude=False, rtl_altitude_base_m=RTL_ALTITUDE_BASE_M,
                 rtl_altitude_step_m=RTL_ALTITUDE_STEP_M):
        self.reader = reader
        self.reply_timeout_s = reply_timeout_s
        self.max_age = timedelta(seconds=max_age_s)
        self._monotonic = monotonic
        self._utcnow = utcnow
        self._queues = defaultdict(deque)  # drone_id -> commands waiting for their turn
        self._running = {}                 # drone_id -> _Run
        self._results = []                 # finished, not yet taken by the main loop
        self._gps_param = {}               # drone_id -> PARAM_GPS_ENABLE or PARAM_GPS_DISABLE
        # drone_id -> (PARAM_GPS_VEL_GLITCH or None, PARAM_GPS_GLITCH / PARAM_GPS_GLITCH_OLD or None): the GPS glitch
        # parameters this firmware has, looked up once per link (_find_spoof_params)
        self._spoof_params = {}
        self._rtl_param = {}               # drone_id -> (name, units per metre) of RTL_ALTITUDE_PARAMS that answered
        self._rtl_altitudes = {}           # drone_id -> metres, from the last PARAM_VALUE of the RTL altitude
        self._link_drop_until = {}         # drone_id -> monotonic time the telemetry drop ends
        self._prearm = defaultdict(lambda: deque(maxlen=PREARM_MEMORY))  # drone_id -> (monotonic, text)
        # Adapter tasks run once on every aircraft when it is first heard, in this order:
        # setup_terrain: TERRAIN_ENABLE and TERRAIN_FOLLOW (1 with onboard_terrain, else 0);
        # setup_rtl_autoland: RTL_AUTOLAND=3; setup_rtl_altitude: the staggered RTL altitude (rtl_altitude_m);
        # setup_battery: the battery failsafe (BATT_FS_*);
        # setup_sim_battery_check: a warning when SIM_BATT_CAP_AH / BATT_AMP_PERVLT were left by a drain.
        self._onboard_terrain = onboard_terrain
        self._battery_volts = ((PARAM_BATT_LOW_VOLT, battery_low_volt), (PARAM_BATT_CRT_VOLT, battery_critical_volt))
        self._rtl_altitude_base_m = rtl_altitude_base_m
        self._rtl_altitude_step_m = rtl_altitude_step_m
        self._setups = [(label, steps) for enabled, label, steps in (
            (setup_terrain, "Terrain setup", self._terrain_setup),
            (setup_rtl_autoland, "RTL autoland setup", self._rtl_autoland_setup),
            (setup_rtl_altitude, "RTL altitude setup", self._rtl_altitude_setup),
            (setup_battery, "Battery failsafe setup", self._battery_setup),
            (setup_sim_battery_check, "SITL battery check", self._sim_battery_check),
        ) if enabled]
        self._next_setup = defaultdict(int)  # drone_id -> index in _setups of its next setup
        # read_sim_faults: the fault state is read on connect (on_connect) and after every FAULT_* command.
        self._read_sim_faults = read_sim_faults
        self._fault_reads = set()          # drone_ids whose fault state is to be read when they are idle
        self._sim_faults = {}              # drone_id -> SimFaults last read, or None when nothing answered

    # --- Called from the main loop ----------------------------------------------
    def handle_message(self, body):
        """Parse one command message and queue it, or answer it right away when it is invalid."""
        try:
            command = parse_command(body)
        except InvalidCommand as err:
            if err.drone_id is None:
                # No routing key for a result; the sender cannot be told.
                log.warning("Command %s drone=? type=%s status=REJECTED (not answered): %s",
                            err.command_id or "?", err.command_type or "?", err.detail)
                return
            self._finish(err.command_id, err.drone_id, err.command_type, CommandStatus.REJECTED, err.detail)
            return
        self._queues[command.drone_id].append(command)
        self._start_next(command.drone_id)

    def on_mavlink(self, drone_id, msg):
        """A COMMAND_ACK, PARAM_VALUE or STATUSTEXT from the autopilot of drone_id."""
        if msg.get_type() == "STATUSTEXT":
            text = _statustext(msg)
            if text.startswith(PREARM_PREFIX):
                self._prearm[drone_id].append((self._monotonic(), text))
        elif msg.get_type() == "PARAM_VALUE":
            self._note_rtl_altitude(drone_id, msg)
        run = self._running.get(drone_id)
        if run is None or run.wait is None or not run.wait.matches(msg):
            return
        self._advance(run, msg)
        self._start_next(drone_id)

    def _note_rtl_altitude(self, drone_id, msg):
        """Keeps the RTL altitude of any PARAM_VALUE: the answer to a read or a set, or the one ArduPilot sends when
        another ground station changed it."""
        for name, factor in RTL_ALTITUDE_PARAMS:
            if _param_id(msg) == name and math.isfinite(msg.param_value):
                self._rtl_altitudes[drone_id] = msg.param_value / factor

    def tick(self):
        """End commands whose reply is overdue, start waiting ones, forget finished link drops."""
        now = self._monotonic()
        for drone_id, run in list(self._running.items()):
            if run.wait is not None and now >= run.deadline:
                if run.wait.optional:
                    self._advance(run, None)
                else:
                    self._finish_run(run, CommandStatus.TIMEOUT,
                                     f"no {run.wait.description} within {self.reply_timeout_s:g} s")
        if self._setups:
            self._start_setups()
        if self._fault_reads:
            self._start_fault_reads()
        for drone_id in list(self._queues):
            self._start_next(drone_id)
        for drone_id, until in list(self._link_drop_until.items()):
            if now >= until:
                del self._link_drop_until[drone_id]

    def take_results(self):
        """Finished results, oldest first; each is returned only once."""
        results, self._results = self._results, []
        return results

    def on_connect(self, drone_id):
        """An autopilot answered on a newly opened link (MavlinkReader.add_connect_listener): read its faults.
        The RTL altitude parameter is looked up again: the aircraft behind the new link may run another firmware."""
        self._rtl_param.pop(drone_id, None)
        self._rtl_altitudes.pop(drone_id, None)
        self._spoof_params.pop(drone_id, None)
        if self._read_sim_faults:
            self._fault_reads.add(drone_id)

    def sim_faults(self, drone_id):
        """The SimFaults last read from this aircraft, or None (not read yet, or no parameter answered)."""
        return self._sim_faults.get(drone_id)

    def rtl_altitude_m(self, drone_id):
        """The staggered RTL altitude of this aircraft in metres: base + step x (drone_id - 1)."""
        return self._rtl_altitude_base_m + self._rtl_altitude_step_m * (drone_id - 1)

    def known_rtl_altitude_m(self, drone_id):
        """The RTL altitude in metres above home as the aircraft last reported it (status.rtlAltitudeM), or None: not
        read yet, or negative (-1: an RTL keeps the altitude it starts at)."""
        metres = self._rtl_altitudes.get(drone_id)
        return metres if metres is not None and metres >= 0 else None

    def rtl_altitude_param(self, drone_id):
        """The name of the RTL altitude parameter this aircraft answered to (RTL_ALTITUDE or ALT_HOLD_RTL), or None
        when it has not been looked up yet or neither answered."""
        found = self._rtl_param.get(drone_id)
        return found[0] if found is not None else None

    def is_link_dropped(self, drone_id):
        """True while a FAULT_LINK_DROP of this aircraft is in effect: its telemetry must not be published."""
        until = self._link_drop_until.get(drone_id)
        return until is not None and self._monotonic() < until

    # --- Running commands -------------------------------------------------------
    def _start_next(self, drone_id):
        queue = self._queues.get(drone_id)
        # A command may finish without waiting (expired, rejected, local), so keep going.
        while queue and drone_id not in self._running:
            self._start(queue.popleft())
        if queue is not None and not queue:
            del self._queues[drone_id]

    def _start(self, command):
        age = self._utcnow() - command.issued_at
        if age > self.max_age:
            self._finish_command(command, CommandStatus.EXPIRED,
                                 f"issued {age.total_seconds():.1f} s ago, the limit is "
                                 f"{self.max_age.total_seconds():g} s")
            return
        if self.reader.connection_for(command.drone_id) is None:
            self._finish_command(command, CommandStatus.REJECTED,
                                 f"unknown drone {command.drone_id} (no MAVLink link)")
            return
        run = _Run(command, self._steps(command))
        self._running[command.drone_id] = run
        self._advance(run, None)

    def _advance(self, run, reply):
        """Resume the command's generator with the reply it was waiting for."""
        try:
            run.wait = run.steps.send(reply)
        except StopIteration as done:
            self._finish_run(run, CommandStatus.ACCEPTED, done.value or "done")
            return
        except _Outcome as outcome:
            self._finish_run(run, outcome.status, outcome.detail)
            return
        except OSError as err:
            self._finish_run(run, CommandStatus.FAILED, f"sending to the aircraft failed: {err}")
            return
        timeout = run.wait.timeout_s if run.wait.timeout_s is not None else self.reply_timeout_s
        run.deadline = self._monotonic() + timeout

    def _finish_run(self, run, status, detail):
        drone_id = run.command.drone_id if run.internal is None else run.internal[0]
        del self._running[drone_id]
        run.steps.close()
        if run.internal is not None:
            level = logging.INFO if status is CommandStatus.ACCEPTED else logging.WARNING
            log.log(level, "%s of drone %s: %s (%s)", run.internal[1], drone_id, detail, status.value)
            return
        self._finish_command(run.command, status, detail)

    # --- Setups (adapter tasks, no result) ------------------------------------------
    def _start_setups(self):
        """Start the next setup of every aircraft heard from that is not busy."""
        for drone_id in sorted(getattr(self.reader, "fleet", {})):
            index = self._next_setup[drone_id]
            if (index >= len(self._setups) or drone_id in self._running or self._queues.get(drone_id)
                    or self.reader.connection_for(drone_id) is None):
                continue
            self._next_setup[drone_id] = index + 1
            label, steps = self._setups[index]
            run = _Run(None, steps(drone_id), internal=(drone_id, label))
            self._running[drone_id] = run
            self._advance(run, None)

    def _terrain_setup(self, drone_id):
        """TERRAIN_ENABLE and TERRAIN_FOLLOW, 1 with onboard terrain and 0 without, each checked with its
        PARAM_VALUE; a missing one is skipped."""
        value = 1 if self._onboard_terrain else 0
        enable = yield from self._try_set_param(drone_id, PARAM_TERRAIN_ENABLE, value)
        follow = yield from self._try_set_param(drone_id, PARAM_TERRAIN_FOLLOW, value)
        detail = f"{enable}, {follow}"
        if "skipped" in detail:
            # Logged as a warning: on, the aircraft will not follow the terrain; off, a terrain
            # database left enabled may keep it waiting for terrain data before arming.
            raise _Outcome(CommandStatus.FAILED, detail)
        return detail

    def _rtl_autoland_setup(self, drone_id):
        """RTL_AUTOLAND=3 checked with its PARAM_VALUE; a missing or refused one is logged as a warning."""
        detail = yield from self._try_set_param(drone_id, PARAM_RTL_AUTOLAND, RTL_AUTOLAND_GO_AROUND_ONLY)
        if "skipped" in detail:
            # A mission with a DO_LAND_START (LAND, or a ROUTE / MISSION_UPLOAD with its landing sequence)
            # would keep the aircraft from arming while RTL_AUTOLAND is 0.
            raise _Outcome(CommandStatus.FAILED, f"{detail}; a TAKEOFF may be refused")
        return detail

    def _rtl_altitude_setup(self, drone_id):
        """The staggered RTL altitude (rtl_altitude_m), checked with its PARAM_VALUE. A FAULT_LOW_ALTITUDE kept in
        the EEPROM (0..LOW_RTL_ALTITUDE_M) is left alone: a fault stays until it is turned off. Read the fault state
        again afterwards, so the telemetry's simFaults.rtlAltitudeM shows the new value."""
        if self._read_sim_faults:
            self._fault_reads.add(drone_id)
        name, factor, current = yield from self._read_rtl_altitude(drone_id)
        if name is None:
            raise _Outcome(CommandStatus.FAILED, f"{RTL_ALTITUDE_NOT_FOUND}; the RTL altitude is not staggered")
        if 0 <= current <= LOW_RTL_ALTITUDE_M:
            return f"{name}={current * factor:g} kept (low RTL altitude fault on)"
        detail = yield from self._try_set_param(drone_id, name, self.rtl_altitude_m(drone_id) * factor)
        if "skipped" in detail:
            # Logged as a warning: aircraft sent home together may circle at one altitude.
            raise _Outcome(CommandStatus.FAILED, f"{detail}; the RTL altitude is not staggered")
        return detail

    def _battery_setup(self, drone_id):
        """BATT_FS_LOW_ACT to RTL and BATT_FS_CRT_ACT to Land, BATT_LOW_VOLT / BATT_CRT_VOLT to the configured
        voltages, then BATT_LOW_MAH / BATT_CRT_MAH to the alarm percentages of BATT_CAPACITY; each checked with
        its PARAM_VALUE, a missing one logged and skipped. The voltages do not depend on BATT_CAPACITY, so
        they are set even when it cannot be read."""
        parts = []
        for name, action in ((PARAM_BATT_FS_LOW_ACT, BATT_FS_ACTION_RTL), (PARAM_BATT_FS_CRT_ACT, BATT_FS_ACTION_LAND)):
            parts.append((yield from self._try_set_param(drone_id, name, action)))
        for name, volts in self._battery_volts:
            parts.append((yield from self._try_set_param(drone_id, name, volts)))
        capacity = yield from self._try_read_param(drone_id, PARAM_BATT_CAPACITY)
        if capacity is None or capacity <= 0:
            parts.append(f"{PARAM_BATT_CAPACITY} unknown, thresholds skipped")
        else:
            for name, percent in ((PARAM_BATT_LOW_MAH, BATTERY_LOW_PERCENT),
                                  (PARAM_BATT_CRT_MAH, BATTERY_CRITICAL_PERCENT)):
                parts.append((yield from self._try_set_param(drone_id, name, round(capacity * percent / 100))))
        detail = ", ".join(parts)
        if "skipped" in detail:
            # Logged as a warning: the autopilot's own battery failsafe may not return home.
            raise _Outcome(CommandStatus.FAILED, detail)
        return detail

    # --- Fault state (adapter task, no result) ---------------------------------------
    def _start_fault_reads(self):
        """Start the fault read of every aircraft waiting for one that is not busy (its commands go first)."""
        for drone_id in sorted(self._fault_reads):
            if (drone_id in self._running or self._queues.get(drone_id)
                    or self.reader.connection_for(drone_id) is None):
                continue
            self._fault_reads.discard(drone_id)
            run = _Run(None, self._fault_read(drone_id), internal=(drone_id, SIM_FAULT_READ))
            self._running[drone_id] = run
            self._advance(run, None)

    def _fault_read(self, drone_id):
        """SIM_BATT_CAP_AH, BATT_AMP_PERVLT, the GPS switch and the RTL altitude, each optional; the result is kept for
        sim_faults(). Changes nothing on the aircraft."""
        capacity = yield from self._try_read_param(drone_id, PARAM_BATTERY_CAPACITY)
        scale = yield from self._try_read_param(drone_id, PARAM_BATT_AMP_PERVLT)
        gps_name, gps_value = yield from self._try_read_gps(drone_id)
        _, _, rtl = yield from self._read_rtl_altitude(drone_id)
        spoofing = yield from self._read_spoofing(drone_id)
        faults = sim_faults_from_params(capacity, scale, gps_name, gps_value, rtl, gps_spoofing=spoofing)
        self._sim_faults[drone_id] = faults
        return f"faults: {_fault_summary(faults)}"

    def _read_rtl_altitude(self, drone_id):
        """(name, units per metre, value in metres) of this aircraft's RTL altitude parameter; (None, None, None)
        when neither RTL_ALTITUDE nor ALT_HOLD_RTL answers. The name that answered is remembered, so later reads
        and writes go straight to it; until then RTL_ALTITUDE is tried first, then ALT_HOLD_RTL."""
        known = self._rtl_param.get(drone_id)
        candidates = (known,) if known is not None else RTL_ALTITUDE_PARAMS
        for name, factor in candidates:
            value = yield from self._try_read_param(drone_id, name)
            if value is not None:
                self._rtl_param[drone_id] = (name, factor)
                return name, factor, value / factor
        return None, None, None

    def _set_rtl_altitude(self, drone_id, metres):
        """The RTL altitude set to metres in whichever parameter this firmware has (looked up first when not known
        yet), checked with its PARAM_VALUE; the command ends FAILED when neither parameter answers."""
        known = self._rtl_param.get(drone_id)
        if known is None:
            name, _, _ = yield from self._read_rtl_altitude(drone_id)
            if name is None:
                raise _Outcome(CommandStatus.FAILED, RTL_ALTITUDE_NOT_FOUND)
            known = self._rtl_param[drone_id]
        name, factor = known
        return (yield from self._set_param(drone_id, name, metres * factor))

    def _try_read_gps(self, drone_id):
        """(name, value) of the GPS switch parameter this firmware has, or (None, None) when neither answers."""
        name = self._gps_param.get(drone_id)
        if name is not None:
            value = yield from self._try_read_param(drone_id, name)
            return (name, value) if value is not None else (None, None)
        names = (PARAM_GPS_ENABLE, PARAM_GPS_DISABLE)
        conn = self._connection(drone_id)
        for candidate in names:
            conn.mav.param_request_read_send(drone_id, AUTOPILOT, candidate.encode("ascii"), -1)
        reply = yield _Await(f"PARAM_VALUE for {PARAM_GPS_ENABLE} or {PARAM_GPS_DISABLE}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) in names,
                             timeout_s=OPTIONAL_PARAM_TIMEOUT_S, optional=True)
        if reply is None:
            return None, None
        name = _param_id(reply)
        self._gps_param[drone_id] = name
        return name, reply.param_value

    def _finish_command(self, command, status, detail):
        self._finish(command.command_id, command.drone_id, command.type.value, status, detail)
        # Whatever the outcome, the fault state on board may have changed: read it again.
        if self._read_sim_faults and command.type.value.startswith(FAULT_PREFIX):
            self._fault_reads.add(command.drone_id)

    def _finish(self, command_id, drone_id, command_type, status, detail):
        self._results.append(CommandResult(command_id=command_id, drone_id=drone_id, status=status,
                                           detail=detail, completed_at=self._utcnow()))
        log.info("Command %s drone=%s type=%s status=%s: %s",
                 command_id or "?", drone_id, command_type or "?", status.value, detail)

    # --- Command steps (generators) ----------------------------------------------
    def _steps(self, command):
        drone_id = command.drone_id
        params = command.params
        kind = command.type

        if kind is CommandType.RTL:
            return (yield from self._command_long(drone_id, mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH))
        if kind is CommandType.RESUME_MISSION:
            return (yield from self._set_mode(drone_id, "AUTO", PLANE_MODE_AUTO))
        if kind is CommandType.LOITER:
            return (yield from self._set_mode(drone_id, "LOITER", PLANE_MODE_LOITER))
        if kind is CommandType.GOTO:
            return (yield from self._reposition(drone_id, params["lat"], params["lon"], params["alt"],
                                                params.get("altFrame", "RELATIVE")))
        if kind is CommandType.ROUTE:
            navigation = yield from self._navigation_params(drone_id, params)
            route = yield from self._route(drone_id, params["waypoints"], params.get("altFrame", "RELATIVE"),
                                           params.get("landing"))
            return f"{navigation}{route}"
        if kind is CommandType.LAND:
            return (yield from self._land(drone_id, params["approach"], params["land"],
                                          params.get("altFrame", "RELATIVE")))
        if kind is CommandType.MISSION_UPLOAD:
            navigation = yield from self._navigation_params(drone_id, params)
            mission = yield from self._mission_upload(drone_id, params["waypoints"], params["loop"],
                                                      params["startSeq"], params.get("altFrame", "RELATIVE"),
                                                      params.get("landing"))
            return f"{navigation}{mission}"
        if kind is CommandType.TAKEOFF:
            return (yield from self._takeoff(drone_id, params["alt"]))
        if kind is CommandType.FENCE_UPLOAD:
            return (yield from self._fence_upload(drone_id, params["version"], params["action"], params["polygons"]))
        if kind is CommandType.DISARM:
            # param1 0 = disarm; param2 stays 0 (no force), so the autopilot refuses it in flight.
            yield from self._command_long(drone_id, mavlink.MAV_CMD_COMPONENT_ARM_DISARM, 0)
            return "disarmed"
        if kind is CommandType.FAULT_BATTERY_DRAIN:
            return (yield from self._battery_drain(drone_id))
        if kind is CommandType.FAULT_GPS_LOSS:
            return (yield from self._set_gps(drone_id, gps_on=not params["enabled"]))
        if kind is CommandType.FAULT_GPS_SPOOF:
            return (yield from self._gps_spoof(drone_id, params["enabled"]))
        if kind is CommandType.FAULT_LOW_ALTITUDE:
            altitude = yield from self._set_rtl_altitude(drone_id, LOW_RTL_ALTITUDE_M)
            rtl = yield from self._command_long(drone_id, mavlink.MAV_CMD_NAV_RETURN_TO_LAUNCH)
            return f"{altitude}, {rtl}"
        if kind is CommandType.FAULT_LINK_DROP:
            # Nothing is sent to the aircraft; only the adapter stops publishing it.
            self._link_drop_until[drone_id] = self._monotonic() + params["seconds"]
            return f"telemetry of drone {drone_id} is not published for {params['seconds']:g} s"
        if kind is CommandType.FAULT_BATTERY_DRAIN_OFF:
            # The battery is not refilled: the charge used so far stays used.
            detail = yield from self._set_param(drone_id, PARAM_BATT_AMP_PERVLT, SITL_AMP_PER_VOLT)
            return f"battery drain off: {detail}"
        if kind is CommandType.FAULT_LOW_ALTITUDE_OFF:
            # No RTL: the aircraft keeps doing what it does; only its next RTL climbs to its staggered altitude.
            detail = yield from self._set_rtl_altitude(drone_id, self.rtl_altitude_m(drone_id))
            return f"low RTL altitude off: {detail}"
        if kind is CommandType.FAULT_LINK_DROP_OFF:
            # Nothing is sent to the aircraft; the adapter publishes it again (also when no drop was on).
            self._link_drop_until.pop(drone_id, None)
            return f"telemetry of drone {drone_id} is published again"
        if kind is CommandType.FAULT_BATTERY_CAPACITY_OFF:
            detail = yield from self._set_param(drone_id, PARAM_BATTERY_CAPACITY, SITL_BATT_CAP_AH_UNLIMITED)
            return f"battery capacity unlimited: {detail}"
        if kind is CommandType.FAULT_RESET:
            self._link_drop_until.pop(drone_id, None)
            battery = yield from self._set_param(drone_id, PARAM_BATTERY_CAPACITY, SITL_BATT_CAP_AH_UNLIMITED)
            # Not fatal: a firmware without an analog current sensor has no BATT_AMP_PERVLT to put back.
            current = yield from self._try_set_param(drone_id, PARAM_BATT_AMP_PERVLT, SITL_AMP_PER_VOLT)
            gps = yield from self._set_gps(drone_id, gps_on=True)
            altitude = yield from self._set_rtl_altitude(drone_id, self.rtl_altitude_m(drone_id))
            # Not fatal either: a firmware without the glitch parameters (not SITL) has no spoofing to undo.
            spoof = yield from self._reset_spoof(drone_id)
            charge = yield from self._reset_battery(drone_id)
            return (f"faults reset: {battery}, {current}, {gps}, {altitude}, {spoof}, {charge}, "
                    "link drop cancelled")
        raise _Outcome(CommandStatus.REJECTED, f"unsupported command type {kind.value}")

    def _connection(self, drone_id):
        conn = self.reader.connection_for(drone_id)
        if conn is None:
            raise _Outcome(CommandStatus.FAILED, f"MAVLink link to drone {drone_id} lost")
        return conn

    def _command_long(self, drone_id, command, *params):
        """Send a COMMAND_LONG and wait for its COMMAND_ACK; a refused one ends the command REJECTED."""
        ack = yield from self._command_long_ack(drone_id, command, *params)
        return self._check_ack(command, ack)

    def _command_long_ack(self, drone_id, command, *params):
        """Send a COMMAND_LONG and return its final COMMAND_ACK, whatever its result."""
        p = list(params) + [0.0] * (7 - len(params))
        self._connection(drone_id).mav.command_long_send(drone_id, AUTOPILOT, command, 0, *p)
        return (yield self._await_ack(command))

    def _takeoff(self, drone_id, alt):
        """A mission on board that would get in the way is cleared (_clear_blocking_mission), then
        TKOFF_ALT, mode TAKEOFF and arm: ArduPlane takes off as soon as it is armed."""
        prearm_since = self._monotonic() - PREARM_WINDOW_S
        cleared = yield from self._clear_blocking_mission(drone_id)
        altitude = yield from self._set_param(drone_id, PARAM_TAKEOFF_ALT, alt)
        yield from self._set_mode(drone_id, "TAKEOFF", PLANE_MODE_TAKEOFF)
        command = mavlink.MAV_CMD_COMPONENT_ARM_DISARM
        ack = yield from self._command_long_ack(drone_id, command, 1)
        if ack.result != mavlink.MAV_RESULT_ACCEPTED:
            # Ask the autopilot to run (and report) its pre-arm checks again. Its COMMAND_ACK is not
            # awaited: the STATUSTEXTs are what matters, and a stray ACK matches no later command.
            self._connection(drone_id).mav.command_long_send(
                drone_id, AUTOPILOT, mavlink.MAV_CMD_RUN_PREARM_CHECKS, 0, 0, 0, 0, 0, 0, 0, 0)
            # Collect the "PreArm:" STATUSTEXTs; this wait never times out the command.
            yield _Await("PreArm STATUSTEXT", lambda m: False, timeout_s=PREARM_COLLECT_S, optional=True)
            detail = f"arming refused by the aircraft: {_result_name(ack.result)}"
            reasons = self._prearm_reasons(drone_id, prearm_since)
            detail += "; " + "; ".join(reasons or [PREARM_NO_REASON])
            raise _Outcome(CommandStatus.REJECTED, detail)
        prefix = MISSION_CLEARED.format(kind=cleared) + ", " if cleared else ""
        return f"{prefix}{altitude}, mode TAKEOFF set, armed"

    def _clear_blocking_mission(self, drone_id):
        """Clear the mission on board when it would get in the way; the kind cleared, or None.

        - landing: it contains a DO_LAND_START. A LAND leaves [home, DO_LAND_START, approach, NAV_LAND]
          on the aircraft, and so does every ROUTE / MISSION_UPLOAD with the core's landing sequence.
          Kept after the next take-off, a RESUME_MISSION would fly that landing (or that old mission)
          again, and the battery failsafe would land with an approach planned for the earlier flight.
          The core counts every TAKEOFF as taking the mission off board (DroneMissionService).
        - terrain (only without onboard terrain): an item is in a terrain frame, e.g. a mission of an
          earlier run with onboard terrain. ArduPlane needs the terrain database for it, and with
          TERRAIN_ENABLE=0 it refuses to arm ("PreArm: terrain disabled"). With onboard terrain such a
          mission is fine and stays.
        Any other mission is left as it is: a mission put on board while on the ground (by a ground
        station; the core uploads only in the air) must survive the take-off.

        The mission is downloaded (MISSION_REQUEST_LIST, MISSION_COUNT, then MISSION_REQUEST_INT for
        each item from 1, item 0 being home) until the first item that matches either rule; every
        reply must come within the reply timeout. Then MISSION_CLEAR_ALL, checked with its MISSION_ACK.
        """
        conn = self._connection(drone_id)
        conn.mav.mission_request_list_send(drone_id, AUTOPILOT, MISSION_TYPE_MISSION)
        reply = yield _Await("MISSION_COUNT of the mission on board",
                             lambda m: _is_mission(m, MISSION_TYPE_MISSION, "MISSION_COUNT", "MISSION_ACK"))
        if reply.get_type() == "MISSION_ACK":
            # ArduPilot denies the download while another upload is in progress.
            raise _Outcome(CommandStatus.REJECTED, "reading the mission on board refused by the aircraft: "
                                                   f"{_enum_name('MAV_MISSION_RESULT', reply.type)}")
        kind = None
        for seq in range(1, reply.count):
            self._connection(drone_id).mav.mission_request_int_send(drone_id, AUTOPILOT, seq, MISSION_TYPE_MISSION)
            item = yield _Await(f"mission item {seq} of {reply.count} on board",
                                lambda m, seq=seq: (_is_mission(m, MISSION_TYPE_MISSION, "MISSION_ITEM_INT",
                                                                "MISSION_ITEM") and m.seq == seq))
            kind = self._blocking_kind(item)
            if kind is not None:
                break
        if reply.count > 1:
            # Ends the download (the autopilot keeps no state for it, so stopping early is fine).
            self._connection(drone_id).mav.mission_ack_send(drone_id, AUTOPILOT, mavlink.MAV_MISSION_ACCEPTED,
                                                            MISSION_TYPE_MISSION)
        if kind is None:
            return None
        self._connection(drone_id).mav.mission_clear_all_send(drone_id, AUTOPILOT, MISSION_TYPE_MISSION)
        ack = yield _Await(f"MISSION_ACK for the {kind} mission clear",
                           lambda m: _is_mission(m, MISSION_TYPE_MISSION, "MISSION_ACK"))
        if ack.type != mavlink.MAV_MISSION_ACCEPTED:
            raise _Outcome(CommandStatus.REJECTED, f"clearing the {kind} mission refused by the aircraft: "
                                                   f"{_enum_name('MAV_MISSION_RESULT', ack.type)}")
        log.info("Drone %s: %s before the take-off", drone_id, MISSION_CLEARED.format(kind=kind))
        return kind

    def _blocking_kind(self, item):
        """MISSION_KIND_LANDING / MISSION_KIND_TERRAIN when this item makes its mission one to clear, else None."""
        if item.command == LANDING_MARKER:
            return MISSION_KIND_LANDING
        if not self._onboard_terrain and item.frame in TERRAIN_FRAMES:
            return MISSION_KIND_TERRAIN
        return None

    def _fence_upload(self, drone_id, version, action, polygons):
        """Replace the fence items, then FENCE_ACTION, the polygon bit of FENCE_TYPE and FENCE_ENABLE=1.

        Each vertex is one MAV_CMD_NAV_FENCE_POLYGON_VERTEX_EXCLUSION item whose param1 is
        the vertex count of its polygon. The autopilot asks for the items one by one
        (MISSION_REQUEST_INT, or MISSION_REQUEST from older firmware) and ends the upload
        with a MISSION_ACK; every request must come within the reply timeout.

        An empty polygon list clears the fence items with MISSION_CLEAR_ALL and turns the
        fence off (FENCE_ENABLE=0): an enabled polygon fence without polygons could keep
        the autopilot from arming. FENCE_ACTION and FENCE_TYPE are then left as they are.
        """
        items = [(lat, lon, len(polygon)) for polygon in polygons for lat, lon in polygon]
        if not items:
            self._connection(drone_id).mav.mission_clear_all_send(drone_id, AUTOPILOT, MISSION_TYPE_FENCE)
            ack = yield _Await("MISSION_ACK for the fence clear",
                               lambda m: _is_mission(m, MISSION_TYPE_FENCE, "MISSION_ACK"))
            _check_mission_ack(ack, "fence")
            disable = yield from self._set_param(drone_id, PARAM_FENCE_ENABLE, 0)
            return f"fence {version}: fence items cleared, {disable}"
        def send_vertex(conn, seq):
            lat, lon, vertices = items[seq]
            conn.mav.mission_item_int_send(
                drone_id, AUTOPILOT, seq,
                mavlink.MAV_FRAME_GLOBAL,
                mavlink.MAV_CMD_NAV_FENCE_POLYGON_VERTEX_EXCLUSION,
                0, 0,                       # current, autocontinue: unused for fence items
                vertices, 0, 0, 0,          # param1: vertex count of this item's polygon
                round(lat * 1e7), round(lon * 1e7), 0,
                MISSION_TYPE_FENCE,
            )

        yield from self._upload_items(drone_id, MISSION_TYPE_FENCE, "fence", len(items), send_vertex)
        upload = f"{len(polygons)} polygon(s) with {len(items)} vertices uploaded"
        fence_action = yield from self._set_param(drone_id, PARAM_FENCE_ACTION, FENCE_ACTION_VALUES[action])
        fence_type = yield from self._add_polygon_fence_type(drone_id)
        enable = yield from self._set_param(drone_id, PARAM_FENCE_ENABLE, 1)
        return f"fence {version}: {upload}, {fence_action}, {fence_type}, {enable}"

    def _upload_items(self, drone_id, mission_type, label, count, send_item):
        """The upload half of the mission protocol, for any mission_type.

        MISSION_COUNT, then send_item(connection, seq) for every MISSION_REQUEST(_INT) of that
        mission_type, until the MISSION_ACK. Each request must come within the reply timeout.
        """
        self._connection(drone_id).mav.mission_count_send(drone_id, AUTOPILOT, count, mission_type)
        sent = set()
        while True:
            reply = yield _Await(f"{label} item request or MISSION_ACK ({len(sent)} of {count} items sent)",
                                 lambda m: _is_mission(m, mission_type,
                                                       "MISSION_REQUEST_INT", "MISSION_REQUEST", "MISSION_ACK"))
            if reply.get_type() == "MISSION_ACK":
                _check_mission_ack(reply, label)
                if len(sent) < count:
                    raise _Outcome(CommandStatus.FAILED,
                                   f"the aircraft ended the {label} upload after {len(sent)} of {count} items")
                return
            seq = reply.seq
            if not 0 <= seq < count:
                raise _Outcome(CommandStatus.FAILED, f"the aircraft asked for {label} item {seq} of {count}")
            # A repeated request (the item got lost on the way) is simply answered again.
            send_item(self._connection(drone_id), seq)
            sent.add(seq)

    def _navigation_params(self, drone_id, params):
        """WP_RADIUS and NAVL1_PERIOD before an upload, when the command carries them; "" when it does not.

        A parameter this firmware does not have (no PARAM_VALUE) or that does not take the value is
        skipped and logged; it never fails the upload.
        """
        parts = []
        for key, name in (("wpRadius", PARAM_WP_RADIUS), ("l1Period", PARAM_L1_PERIOD)):
            if params.get(key) is not None:
                parts.append((yield from self._try_set_param(drone_id, name, params[key])))
        return "".join(f"{part}, " for part in parts)

    def _try_set_param(self, drone_id, name, value):
        """PARAM_SET checked with its PARAM_VALUE, like _set_param, but a missing or different answer is
        only logged and the detail says "<name> skipped (...)"."""
        self._connection(drone_id).mav.param_set_send(
            drone_id, AUTOPILOT, name.encode("ascii"), float(value), mavlink.MAV_PARAM_TYPE_REAL32)
        reply = yield _Await(f"PARAM_VALUE for {name}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) == name,
                             timeout_s=OPTIONAL_PARAM_TIMEOUT_S, optional=True)
        if reply is None:
            log.warning("Drone %s: parameter %s did not answer within %g s, skipped (not on this firmware?)",
                        drone_id, name, OPTIONAL_PARAM_TIMEOUT_S)
            return f"{name} skipped (no answer)"
        if not math.isclose(reply.param_value, value, rel_tol=1e-4, abs_tol=1e-4):
            log.warning("Drone %s: parameter %s is %g, expected %g; skipped", drone_id, name,
                        reply.param_value, value)
            return f"{name} skipped (is {reply.param_value:g})"
        log.info("Drone %s: parameter %s=%g set", drone_id, name, value)
        return f"{name}={value:g}"

    def _try_read_param(self, drone_id, name):
        """PARAM_REQUEST_READ; the value of its PARAM_VALUE, or None (logged) when none comes in time."""
        self._connection(drone_id).mav.param_request_read_send(drone_id, AUTOPILOT, name.encode("ascii"), -1)
        reply = yield _Await(f"PARAM_VALUE for {name}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) == name,
                             timeout_s=OPTIONAL_PARAM_TIMEOUT_S, optional=True)
        if reply is None:
            log.warning("Drone %s: parameter %s did not answer within %g s (not on this firmware?)",
                        drone_id, name, OPTIONAL_PARAM_TIMEOUT_S)
            return None
        return reply.param_value

    def _route(self, drone_id, waypoints, alt_frame="RELATIVE", landing=None):
        """Upload the route as the mission, make item 1 current, then switch to AUTO.

        Item 0 is ArduPilot's home slot; it gets the aircraft's current position as a
        placeholder (the autopilot keeps its own home). Items 1..n-1 are NAV_WAYPOINTs and the
        target is a NAV_LOITER_UNLIM, so the plane circles there instead of ending the mission.
        With landing, the landing sequence follows from item n+1 (_landing_sequence).
        The upload replaces the mission that was on the aircraft.
        """
        frame = ALT_FRAMES[alt_frame]
        items = [self._home_placeholder(drone_id, waypoints[0])]
        items += [_nav_item(mavlink.MAV_CMD_NAV_WAYPOINT, point, frame) for point in waypoints[:-1]]
        items.append(_nav_item(mavlink.MAV_CMD_NAV_LOITER_UNLIM, waypoints[-1], frame))
        queue = yield from self._landing_sequence(drone_id, items, landing, frame)
        mode = yield from self._fly_mission(drone_id, items, 1)
        return (f"route of {len(waypoints)} waypoint(s) uploaded as the mission{_frame_text(alt_frame)}{queue}, "
                f"item 1 current, {mode}")

    def _mission_upload(self, drone_id, waypoints, loop, start_seq, alt_frame="RELATIVE", landing=None):
        """Upload a planned mission, make item start_seq current, then switch to AUTO.

        Items: 0 the home placeholder (as for ROUTE), 1..n the waypoints. A loop's waypoints are
        all NAV_WAYPOINTs followed by DO_JUMP(1, -1), which sends the plane back to item 1 for ever;
        otherwise the last waypoint is a NAV_LOITER_UNLIM, so the plane circles there. With landing,
        the landing sequence follows (from item n+1, or n+2 after a loop's DO_JUMP).
        """
        frame = ALT_FRAMES[alt_frame]
        items = [self._home_placeholder(drone_id, waypoints[0])]
        if loop:
            items += [_nav_item(mavlink.MAV_CMD_NAV_WAYPOINT, point, frame) for point in waypoints]
            # param1: the item to jump to; param2: repeat count, -1 = for ever.
            items.append((mavlink.MAV_CMD_DO_JUMP, mavlink.MAV_FRAME_MISSION, 1, -1, 0, 0, 0))
        else:
            items += [_nav_item(mavlink.MAV_CMD_NAV_WAYPOINT, point, frame) for point in waypoints[:-1]]
            items.append(_nav_item(mavlink.MAV_CMD_NAV_LOITER_UNLIM, waypoints[-1], frame))
        queue = yield from self._landing_sequence(drone_id, items, landing, frame)
        mode = yield from self._fly_mission(drone_id, items, start_seq)
        kind = "looped mission" if loop else "mission"
        return (f"{kind} of {len(waypoints)} waypoint(s) uploaded{_frame_text(alt_frame)}{queue}, "
                f"item {start_seq} current, {mode}")

    def _landing_sequence(self, drone_id, items, landing, frame):
        """Append the landing sequence to items (in place); the detail's note on it, "" without landing.

        [DO_LAND_START, NAV_WAYPOINT above home at the RTL altitude, NAV_WAYPOINT approach, NAV_LAND at home].
        It comes after the NAV_LOITER_UNLIM or the endless DO_JUMP, so the mission never flies into it.
        The battery failsafe with action Land (BATT_FS_CRT_ACT=2) jumps to the DO_LAND_START
        (AP_Mission::jump_to_landing_sequence) and AUTO goes on with the next item: home first, wherever
        the plane was, then the approach and the landing; this works without the core and without a link.
        The home waypoint is relative to home; the approach takes the command's altFrame, like LAND.
        """
        if landing is None:
            return ""
        land_lat, land_lon = landing["land"]
        home_alt = yield from self._landing_home_alt(drone_id)
        start = len(items)
        items += [
            (mavlink.MAV_CMD_DO_LAND_START, mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT, 0, 0, land_lat, land_lon, 0),
            _nav_item(mavlink.MAV_CMD_NAV_WAYPOINT, (land_lat, land_lon, home_alt)),
            _nav_item(mavlink.MAV_CMD_NAV_WAYPOINT, landing["approach"], frame),
            (mavlink.MAV_CMD_NAV_LAND, mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT, 0, 0, land_lat, land_lon, 0),
        ]
        return f", landing sequence at items {start}-{len(items) - 1} (home at {home_alt:g} m)"

    def _landing_home_alt(self, drone_id):
        """The RTL altitude in metres (RTL_ALTITUDE, or ALT_HOLD_RTL in cm), or DEFAULT_LANDING_HOME_ALT_M when
        unknown or negative."""
        _, _, metres = yield from self._read_rtl_altitude(drone_id)
        if metres is None or metres < 0:
            return DEFAULT_LANDING_HOME_ALT_M
        return round(metres, 1)

    def _land(self, drone_id, approach, land, alt_frame="RELATIVE"):
        """Upload a landing: [home, DO_LAND_START, approach waypoint, NAV_LAND], start at DO_LAND_START, AUTO.

        DO_LAND_START marks where the landing sequence begins (an RTL with RTL_AUTOLAND or a later
        DO_LAND_START also finds it). It is not a navigation command, so ArduPilot may report the
        approach waypoint (item 2) as current right away; MISSION_CURRENT 1 or 2 both count.
        After the touchdown the autopilot disarms by itself (LAND_DISARMDELAY).
        alt_frame only changes the approach waypoint; DO_LAND_START and NAV_LAND (alt 0) stay above home.
        """
        approach_lat, approach_lon, approach_alt = approach
        land_lat, land_lon = land
        items = [
            self._home_placeholder(drone_id, (land_lat, land_lon, 0)),
            (mavlink.MAV_CMD_DO_LAND_START, mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT, 0, 0, land_lat, land_lon, 0),
            _nav_item(mavlink.MAV_CMD_NAV_WAYPOINT, approach, ALT_FRAMES[alt_frame]),
            # param1: abort altitude, 0 = default; param2: precision land mode, 0 = off.
            (mavlink.MAV_CMD_NAV_LAND, mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT, 0, 0, land_lat, land_lon, 0),
        ]
        mode = yield from self._fly_mission(drone_id, items, LAND_START_SEQ, accepted_seqs=(LAND_START_SEQ,
                                                                                           LAND_START_SEQ + 1))
        above = " above the terrain" if alt_frame == "TERRAIN" else ""
        return (f"landing uploaded: approach {approach_lat:.7f}, {approach_lon:.7f} at {approach_alt:g} m{above}, "
                f"land {land_lat:.7f}, {land_lon:.7f}, item {LAND_START_SEQ} current, {mode}")

    def _fly_mission(self, drone_id, items, start_seq, accepted_seqs=None):
        """Upload the mission items, MISSION_SET_CURRENT start_seq, wait for MISSION_CURRENT to say so, then AUTO.

        Each item is (command, frame, param1, param2, lat, lon, alt); the upload replaces the
        mission on the aircraft. Every reply has its own reply timeout. accepted_seqs: the
        MISSION_CURRENT seqs that confirm start_seq (default: start_seq only).
        """
        accepted = tuple(accepted_seqs) if accepted_seqs else (start_seq,)
        def send_item(conn, seq):
            command, frame, param1, param2, lat, lon, alt = items[seq]
            conn.mav.mission_item_int_send(
                drone_id, AUTOPILOT, seq, frame, command,
                0, 1,                       # current: no; autocontinue: yes
                param1, param2, 0, 0,       # NAV items: default hold and radii; DO_JUMP: target item, repeats
                round(lat * 1e7), round(lon * 1e7), alt,
                MISSION_TYPE_MISSION,
            )

        yield from self._upload_items(drone_id, MISSION_TYPE_MISSION, "mission", len(items), send_item)
        self._connection(drone_id).mav.mission_set_current_send(drone_id, AUTOPILOT, start_seq)
        yield _Await(f"MISSION_CURRENT with item {' or '.join(str(seq) for seq in accepted)}",
                     lambda m: m.get_type() == "MISSION_CURRENT" and m.seq in accepted)
        return (yield from self._set_mode(drone_id, "AUTO", PLANE_MODE_AUTO))

    def _home_placeholder(self, drone_id, first_waypoint):
        """Item 0: the current position (absolute altitude), or the first waypoint when it is unknown."""
        position = self.reader.latest(drone_id, "GLOBAL_POSITION_INT")
        if position is not None:
            return (mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_FRAME_GLOBAL, 0, 0,
                    position.lat / 1e7, position.lon / 1e7, position.alt / 1000)
        lat, lon, _ = first_waypoint
        return (mavlink.MAV_CMD_NAV_WAYPOINT, mavlink.MAV_FRAME_GLOBAL, 0, 0, lat, lon, 0)

    def _battery_drain(self, drone_id):
        """BATT_AMP_PERVLT to SITL's 17 times BATTERY_DRAIN_FACTOR: always the same value, so a second drain,
        also after a restart of the adapter, does not multiply it again."""
        detail = yield from self._set_param(drone_id, PARAM_BATT_AMP_PERVLT, SITL_AMP_PER_VOLT * BATTERY_DRAIN_FACTOR)
        return f"battery drain x{BATTERY_DRAIN_FACTOR}: {detail}"

    def _sim_battery_check(self, drone_id):
        """SIM_BATT_CAP_AH and BATT_AMP_PERVLT read when the aircraft is first heard; a value left over from a
        FAULT_BATTERY_DRAIN (they are kept in the EEPROM across SITL restarts) ends the setup FAILED, which logs
        it as a warning. Changes nothing. A parameter that does not answer (no SITL, no analog current sensor)
        is not checked."""
        problems = []
        capacity = yield from self._try_read_param(drone_id, PARAM_BATTERY_CAPACITY)
        if capacity is not None and not math.isclose(capacity, SITL_BATT_CAP_AH_UNLIMITED, abs_tol=1e-4):
            problems.append(f"{PARAM_BATTERY_CAPACITY} is {capacity:g}, expected {SITL_BATT_CAP_AH_UNLIMITED:g} "
                            "(unlimited); the simulated battery runs flat and the motor loses power")
        scale = yield from self._try_read_param(drone_id, PARAM_BATT_AMP_PERVLT)
        if scale is not None and not math.isclose(scale, SITL_AMP_PER_VOLT, rel_tol=1e-4):
            problems.append(f"{PARAM_BATT_AMP_PERVLT} is {scale:g}, expected {SITL_AMP_PER_VOLT:g}; the battery "
                            "percentage falls too fast")
        if problems:
            raise _Outcome(CommandStatus.FAILED, "; ".join(problems) + "; send FAULT_RESET to fix")
        if capacity is None and scale is None:
            return "SITL battery parameters not found, not checked"
        return f"{PARAM_BATTERY_CAPACITY} and {PARAM_BATT_AMP_PERVLT} as expected"

    def _reset_battery(self, drone_id):
        """MAV_CMD_BATTERY_RESET to 100 %: the battery monitor forgets the consumed charge.

        A larger SIM_BATT_CAP_AH alone does not refill it. A refusal does not fail FAULT_RESET;
        the detail then says so (the test page shows that a SITL restart refills the battery).
        """
        ack = yield from self._command_long_ack(drone_id, mavlink.MAV_CMD_BATTERY_RESET,
                                                BATTERY_RESET_ALL, BATTERY_RESET_PERCENT)
        if ack.result == mavlink.MAV_RESULT_ACCEPTED:
            return f"battery reset to {BATTERY_RESET_PERCENT} %"
        return f"{BATTERY_RESET_NOT_SUPPORTED} ({_result_name(ack.result)})"

    def _add_polygon_fence_type(self, drone_id):
        """Read FENCE_TYPE and set its polygon bit, keeping the other bits (max altitude, circle...)."""
        self._connection(drone_id).mav.param_request_read_send(
            drone_id, AUTOPILOT, PARAM_FENCE_TYPE.encode("ascii"), -1)
        reply = yield _Await(f"PARAM_VALUE for {PARAM_FENCE_TYPE}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) == PARAM_FENCE_TYPE)
        current = int(round(reply.param_value))
        wanted = current | FENCE_TYPE_POLYGON
        if wanted == current:
            return f"{PARAM_FENCE_TYPE}={current}"
        return (yield from self._set_param(drone_id, PARAM_FENCE_TYPE, wanted))

    def _prearm_reasons(self, drone_id, since):
        """Distinct PreArm texts received at or after monotonic time `since`, oldest first."""
        reasons = []
        for at, text in self._prearm.get(drone_id, ()):
            if at >= since and text not in reasons:
                reasons.append(text)
        return reasons

    def _set_mode(self, drone_id, name, custom_mode):
        yield from self._command_long(drone_id, mavlink.MAV_CMD_DO_SET_MODE,
                                      mavlink.MAV_MODE_FLAG_CUSTOM_MODE_ENABLED, custom_mode)
        return f"mode {name} set"

    def _reposition(self, drone_id, lat, lon, alt, alt_frame="RELATIVE"):
        """MAV_CMD_DO_REPOSITION as COMMAND_INT; lat/lon go into x/y as degrees * 10^7.

        altFrame TERRAIN sends MAV_FRAME_GLOBAL_TERRAIN_ALT_INT: ArduPlane's
        handle_command_int_do_reposition turns it into an ABOVE_TERRAIN location and keeps it
        (no conversion to absolute for terrain_alt) for the GUIDED waypoint.
        """
        command = mavlink.MAV_CMD_DO_REPOSITION
        self._connection(drone_id).mav.command_int_send(
            drone_id, AUTOPILOT,
            ALT_FRAMES[alt_frame],
            command,
            0, 0,                                           # current, autocontinue: unused
            -1,                                             # param1: ground speed, -1 = default
            mavlink.MAV_DO_REPOSITION_FLAGS_CHANGE_MODE,    # param2: switch to GUIDED
            0,                                              # param3: loiter radius, 0 = default
            math.nan,                                       # param4: yaw, NaN = unchanged
            round(lat * 1e7), round(lon * 1e7), alt,
        )
        ack = yield self._await_ack(command)
        self._check_ack(command, ack)
        return f"repositioning to {lat:.7f}, {lon:.7f} at {alt:g} m{' above the terrain' if alt_frame == 'TERRAIN' else ''}"

    def _set_param(self, drone_id, name, value):
        """PARAM_SET, then check the PARAM_VALUE the autopilot answers with."""
        self._connection(drone_id).mav.param_set_send(
            drone_id, AUTOPILOT, name.encode("ascii"), float(value), mavlink.MAV_PARAM_TYPE_REAL32)
        reply = yield _Await(f"PARAM_VALUE for {name}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) == name)
        # PARAM_VALUE carries a float32, so 0.3 comes back as 0.30000001.
        if not math.isclose(reply.param_value, value, rel_tol=1e-4, abs_tol=1e-4):
            raise _Outcome(CommandStatus.FAILED, f"{name} is {reply.param_value:g}, expected {value:g}")
        return f"{name}={value:g}"

    def _set_gps(self, drone_id, gps_on):
        name = self._gps_param.get(drone_id)
        if name is None:
            name = yield from self._find_gps_param(drone_id)
        if name == PARAM_GPS_ENABLE:
            value = 1 if gps_on else 0
        else:
            value = 0 if gps_on else 1
        return (yield from self._set_param(drone_id, name, value))

    def _find_gps_param(self, drone_id):
        """Ask for both GPS switch parameters; the one that answers exists. Cached per aircraft."""
        conn = self._connection(drone_id)
        for name in (PARAM_GPS_ENABLE, PARAM_GPS_DISABLE):
            # param_index -1: look the parameter up by name.
            conn.mav.param_request_read_send(drone_id, AUTOPILOT, name.encode("ascii"), -1)
        names = (PARAM_GPS_ENABLE, PARAM_GPS_DISABLE)
        reply = yield _Await(f"PARAM_VALUE for {PARAM_GPS_ENABLE} or {PARAM_GPS_DISABLE}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) in names)
        name = _param_id(reply)
        self._gps_param[drone_id] = name
        return name

    # --- GPS spoofing (FAULT_GPS_SPOOF) -------------------------------------------------
    def _find_spoof_params(self, drone_id):
        """(velocity glitch prefix or None, position glitch prefix or None) of this firmware, looked up once per
        link: SIM_GPS1_GLTV_X first, then SIM_GPS1_GLTCH_X and SIM_GPS_GLITCH_X together (the one that answers
        exists). Each lookup is optional; (None, None) when it is not SITL."""
        known = self._spoof_params.get(drone_id)
        if known is not None:
            return known
        velocity = yield from self._try_read_param(drone_id, f"{PARAM_GPS_VEL_GLITCH}_X")
        names = (f"{PARAM_GPS_GLITCH}_X", f"{PARAM_GPS_GLITCH_OLD}_X")
        conn = self._connection(drone_id)
        for name in names:
            conn.mav.param_request_read_send(drone_id, AUTOPILOT, name.encode("ascii"), -1)
        reply = yield _Await(f"PARAM_VALUE for {names[0]} or {names[1]}",
                             lambda m: m.get_type() == "PARAM_VALUE" and _param_id(m) in names,
                             timeout_s=OPTIONAL_PARAM_TIMEOUT_S, optional=True)
        position = None if reply is None else _param_id(reply)[:-len("_X")]
        found = (PARAM_GPS_VEL_GLITCH if velocity is not None else None, position)
        self._spoof_params[drone_id] = found
        return found

    def _set_axes(self, drone_id, prefix, values):
        """<prefix>_X, _Y and _Z set to values, each checked with its PARAM_VALUE."""
        parts = []
        for axis, value in zip(GPS_GLITCH_AXES, values):
            parts.append((yield from self._set_param(drone_id, f"{prefix}_{axis}", value)))
        return ", ".join(parts)

    def _gps_spoof(self, drone_id, enabled):
        """On: the velocity glitch (slow drift) when the firmware has it, else the position glitch (an offset at
        once). Off: every glitch parameter the firmware has back to 0. FAILED when it has none."""
        velocity, position = yield from self._find_spoof_params(drone_id)
        if velocity is None and position is None:
            raise _Outcome(CommandStatus.FAILED, GPS_SPOOF_NOT_FOUND)
        if not enabled:
            detail = yield from self._zero_glitches(drone_id, velocity, position)
            return f"GPS spoofing off: {detail}"
        if velocity is not None:
            detail = yield from self._set_axes(drone_id, velocity, GPS_SPOOF_VELOCITY)
            return f"GPS spoofing on (slow drift): {detail}"
        detail = yield from self._set_axes(drone_id, position, GPS_SPOOF_OFFSET)
        return f"GPS spoofing on (position offset at once): {detail}"

    def _zero_glitches(self, drone_id, velocity, position):
        parts = []
        for prefix in (velocity, position):
            if prefix is not None:
                parts.append((yield from self._set_axes(drone_id, prefix, (0.0, 0.0, 0.0))))
        return ", ".join(parts)

    def _reset_spoof(self, drone_id):
        """FAULT_RESET's part: every glitch parameter back to 0; skipped (not fatal) when the firmware has none."""
        velocity, position = yield from self._find_spoof_params(drone_id)
        if velocity is None and position is None:
            return "GPS glitch skipped (no parameters)"
        return (yield from self._zero_glitches(drone_id, velocity, position))

    def _read_spoofing(self, drone_id):
        """True when a glitch parameter is not 0, False when all that answered are 0, None when none answered."""
        velocity, position = yield from self._find_spoof_params(drone_id)
        values = []
        for prefix in (velocity, position):
            if prefix is None:
                continue
            for axis in GPS_GLITCH_AXES:
                value = yield from self._try_read_param(drone_id, f"{prefix}_{axis}")
                if value is not None:
                    values.append(value)
        if not values:
            return None
        return any(abs(value) > 1e-6 for value in values)

    @staticmethod
    def _await_ack(command):
        # IN_PROGRESS is not the final answer; keep waiting for the next ACK.
        return _Await(f"COMMAND_ACK for {_command_name(command)}",
                      lambda m: (m.get_type() == "COMMAND_ACK" and m.command == command
                                 and m.result != mavlink.MAV_RESULT_IN_PROGRESS))

    @staticmethod
    def _check_ack(command, ack):
        if ack.result != mavlink.MAV_RESULT_ACCEPTED:
            raise _Outcome(CommandStatus.REJECTED,
                           f"{_command_name(command)} refused by the aircraft: {_result_name(ack.result)}")
        return f"{_command_name(command)} accepted"


def sim_faults_from_params(capacity_ah, amp_per_volt, gps_param, gps_value, rtl_m, gps_spoofing=None):
    """The SimFaults these SITL parameter values mean; None when none of them is known.

    - battery drain: BATT_AMP_PERVLT is not SITL's 17 (FAULT_BATTERY_DRAIN sets 17 x BATTERY_DRAIN_FACTOR);
    - battery capacity limited: SIM_BATT_CAP_AH is not 0 (unlimited), so the simulated pack runs flat;
    - GPS loss: SIM_GPS1_ENABLE is 0, or SIM_GPS_DISABLE is 1 (older firmware);
    - low RTL altitude: the RTL altitude (metres, from RTL_ALTITUDE or ALT_HOLD_RTL) between 0 and
      LOW_RTL_ALTITUDE_M (FAULT_LOW_ALTITUDE); -1 keeps the altitude;
    - GPS spoofing: gps_spoofing as _read_spoofing found it (a GPS glitch parameter is not 0).
    Each is None when its parameter is unknown.
    """
    if (capacity_ah is None and amp_per_volt is None and gps_value is None and rtl_m is None
            and gps_spoofing is None):
        return None
    drain = None if amp_per_volt is None else not math.isclose(amp_per_volt, SITL_AMP_PER_VOLT, rel_tol=1e-4)
    limited = None if capacity_ah is None else not math.isclose(capacity_ah, SITL_BATT_CAP_AH_UNLIMITED,
                                                                 abs_tol=1e-4)
    if gps_value is None:
        gps_loss = None
    elif gps_param == PARAM_GPS_ENABLE:
        gps_loss = gps_value < 0.5
    else:
        gps_loss = gps_value >= 0.5
    return SimFaults(
        battery_drain=drain,
        battery_drain_factor=None if amp_per_volt is None else amp_per_volt / SITL_AMP_PER_VOLT,
        battery_capacity_limited=limited,
        battery_capacity_ah=capacity_ah,
        gps_loss=gps_loss,
        low_rtl_altitude=None if rtl_m is None else 0 <= rtl_m <= LOW_RTL_ALTITUDE_M,
        rtl_altitude_m=rtl_m,
        gps_spoofing=gps_spoofing,
    )


def _fault_summary(faults):
    """For the log: the faults that are on, "none", or "parameters not found"."""
    if faults is None:
        return "parameters not found"
    active = []
    if faults.battery_drain:
        active.append(f"battery drain x{faults.battery_drain_factor:g}")
    if faults.battery_capacity_limited:
        active.append(f"battery capacity {faults.battery_capacity_ah:g} Ah")
    if faults.gps_loss:
        active.append("GPS off")
    if faults.gps_spoofing:
        active.append("GPS spoofing")
    if faults.low_rtl_altitude:
        active.append(f"RTL altitude {faults.rtl_altitude_m:g} m")
    return ", ".join(active) if active else "none"


def _nav_item(command, point, frame=mavlink.MAV_FRAME_GLOBAL_RELATIVE_ALT):
    """A navigation mission item at (lat, lon, alt): alt above home, or above the ground in the terrain frame."""
    lat, lon, alt = point
    return (command, frame, 0, 0, lat, lon, alt)


def _frame_text(alt_frame):
    """The detail's note on the terrain frame; nothing for the default frame."""
    return " with altitudes above the terrain" if alt_frame == "TERRAIN" else ""


def _is_mission(msg, mission_type, *types):
    """True for a message of one of these types that belongs to the protocol of this mission_type."""
    return msg.get_type() in types and getattr(msg, "mission_type", MISSION_TYPE_MISSION) == mission_type


def _check_mission_ack(ack, label):
    if ack.type != mavlink.MAV_MISSION_ACCEPTED:
        raise _Outcome(CommandStatus.REJECTED,
                       f"{label} upload refused by the aircraft: {_enum_name('MAV_MISSION_RESULT', ack.type)}")


def _enum_name(enum, value):
    entry = mavlink.enums[enum].get(value)
    return entry.name if entry is not None else str(value)


def _param_id(msg):
    """PARAM_VALUE.param_id as a plain string; pymavlink may give bytes padded with NULs."""
    value = msg.param_id
    if isinstance(value, bytes):
        value = value.decode("ascii", errors="replace")
    return value.rstrip("\x00")


def _statustext(msg):
    """STATUSTEXT.text as a plain string; it may be bytes padded with NULs."""
    value = msg.text
    if isinstance(value, bytes):
        value = value.decode("utf-8", errors="replace")
    return value.rstrip("\x00").strip()


def _command_name(command):
    entry = mavlink.enums["MAV_CMD"].get(command)
    return entry.name if entry is not None else str(command)


def _result_name(result):
    entry = mavlink.enums["MAV_RESULT"].get(result)
    return entry.name if entry is not None else str(result)
