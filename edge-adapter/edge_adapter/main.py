"""
OTONOM-C3 edge adapter: entry point.

What it does, in a single loop (no threads):
  1. Polls the MAVLink link of every aircraft without blocking.
  2. Keeps the RabbitMQ connection alive, reconnecting with backoff if needed.
  3. PUBLISH_RATE_HZ times per second, puts one JSON snapshot into the outbox
     for every aircraft heard from in the last STALE_AFTER_S seconds.
  4. While RabbitMQ is up, sends buffered snapshots in order, at most
     OUTBOX_FLUSH_BATCH per loop, each one confirmed by the broker.
  5. Every 10 seconds, logs how many messages each aircraft got published.
  6. Receives commands on a second RabbitMQ connection, carries them out over
     the aircraft's MAVLink link and publishes their results
     (docs/contracts/command-v1.md). An aircraft under FAULT_LINK_DROP gets
     no snapshots for the requested time.
  7. Once per aircraft: sets TERRAIN_ENABLE / TERRAIN_FOLLOW (1, or 0 with
     ADAPTER_ONBOARD_TERRAIN=false), RTL_AUTOLAND=3 (go-around only), the staggered RTL altitude
     (RTL_ALTITUDE, or ALT_HOLD_RTL before ArduPlane 4.5, = ADAPTER_RTL_ALT_BASE_M + ADAPTER_RTL_ALT_STEP_M x (droneId - 1)) and the battery failsafe, and logs
     when its terrain data is missing or still loading (terrain_watch.py).
  8. On every (re)connect of an aircraft and after every FAULT_* command: reads the SITL
     fault parameters and publishes them as the snapshot's simFaults.

Data flow of one snapshot:
  mavlink_reader (raw MAVLink messages) -> mavlink_mapper (DroneTelemetry)
  -> schema (JSON) -> outbox (local buffer) -> publisher (RabbitMQ)

How to run (inside the Ubuntu / WSL terminal, while SITL and RabbitMQ are running):
  cd /mnt/c/Users/Emirhan/Desktop/otonom-c3/edge-adapter
  source ~/venv-edge/bin/activate
  python -m edge_adapter.main

Stop with Ctrl+C.
"""

import logging
import time
import uuid
from collections import Counter, defaultdict
from datetime import datetime, timezone

from edge_adapter.command_channel import CommandChannel
from edge_adapter.command_executor import CommandExecutor
from edge_adapter.command_schema import result_to_json
from edge_adapter.config import load_config
from edge_adapter.mavlink_mapper import to_telemetry
from edge_adapter.mavlink_reader import MavlinkReader
from edge_adapter.outbox import Outbox
from edge_adapter.publisher import PublishResult, Publisher
from edge_adapter.schema import build_snapshot, to_json
from edge_adapter.terrain_watch import TerrainWatch

log = logging.getLogger("edge_adapter")

SUMMARY_INTERVAL_S = 10
# Without a short pause the loop would spin at 100% CPU doing nothing.
# 5 ms is far shorter than the 100 ms between two snapshots at 10 Hz.
LOOP_SLEEP_S = 0.005


def run():
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
    )
    # pika logs every connection failure itself at ERROR/WARNING level; our
    # publisher already reports them in one line.
    logging.getLogger("pika").setLevel(logging.CRITICAL)

    config = load_config()
    # seq restarts at 0 on every run, so (droneId, sessionId, seq) identifies a message.
    session_id = str(uuid.uuid4())
    log.info("Session %s", session_id)
    log.info("Fleet of %d aircraft on %s, publishing at %s Hz",
             config.fleet_size, ", ".join(config.connection_strings), config.publish_rate_hz)

    # The telemetry stream is requested at the publish rate, so every
    # snapshot carries fresh values instead of repeating the previous ones.
    reader = MavlinkReader(config.connection_strings, stream_rate_hz=config.publish_rate_hz)
    publisher = Publisher(config.rabbitmq_host, config.rabbitmq_port,
                          config.rabbitmq_user, config.rabbitmq_password,
                          max_backoff_s=config.rabbitmq_max_backoff_s)
    outbox = Outbox(config.outbox_max_messages)
    commands = CommandChannel(config.rabbitmq_host, config.rabbitmq_port,
                              config.rabbitmq_user, config.rabbitmq_password,
                              max_backoff_s=config.rabbitmq_max_backoff_s)
    # When an aircraft is first heard: setup_terrain sets TERRAIN_ENABLE / TERRAIN_FOLLOW (1 with
    # onboard terrain, else 0); setup_rtl_autoland sets RTL_AUTOLAND=3 (go-around only: passes the
    # DO_LAND_START arming check without changing RTL) so the landing mission LAND
    # leaves behind does not block the next arming; setup_rtl_altitude staggers the RTL altitude by drone id, so
    # a fleet sent home together does not circle at one altitude; setup_battery makes its battery failsafe
    # return home (BATT_FS_*_ACT, BATT_*_VOLT, BATT_*_MAH); setup_sim_battery_check warns when SIM_BATT_CAP_AH or
    # BATT_AMP_PERVLT were left off by a FAULT_BATTERY_DRAIN (kept in the EEPROM across SITL restarts).
    log.info("Onboard terrain %s (ADAPTER_ONBOARD_TERRAIN)", "on" if config.onboard_terrain else "off")
    executor = CommandExecutor(reader, setup_terrain=True, setup_battery=True, setup_rtl_autoland=True,
                               setup_sim_battery_check=True, onboard_terrain=config.onboard_terrain,
                               battery_low_volt=config.battery_low_volt,
                               battery_critical_volt=config.battery_critical_volt, read_sim_faults=True,
                               setup_rtl_altitude=True, rtl_altitude_base_m=config.rtl_altitude_base_m,
                               rtl_altitude_step_m=config.rtl_altitude_step_m)
    log.info("Battery failsafe voltages %g V / %g V (ADAPTER_BATT_LOW_VOLT / ADAPTER_BATT_CRT_VOLT)",
             config.battery_low_volt, config.battery_critical_volt)
    log.info("RTL altitude %g m + %g m x (droneId - 1) (ADAPTER_RTL_ALT_BASE_M / ADAPTER_RTL_ALT_STEP_M)",
             config.rtl_altitude_base_m, config.rtl_altitude_step_m)
    terrain = TerrainWatch(onboard_terrain=config.onboard_terrain)
    # COMMAND_ACK / PARAM_VALUE read by reader.poll() go straight to the waiting commands.
    reader.add_listener(executor.on_mavlink)
    # On every (re)connect the SITL fault parameters are read again (telemetry simFaults): they survive a SITL restart.
    reader.add_connect_listener(executor.on_connect)

    publish_period = 1 / config.publish_rate_hz
    seq = defaultdict(int)       # next sequence number per aircraft, starts at 0
    published = Counter()        # messages published per aircraft since the last summary
    summary = Summary(outbox, publisher)
    next_publish = time.monotonic()
    next_summary = next_publish + SUMMARY_INTERVAL_S

    try:
        while True:
            reader.poll()
            publisher.tick()
            commands.tick()
            for body in commands.take_received():
                executor.handle_message(body)
            executor.tick()
            for result in executor.take_results():
                commands.publish_result(result.drone_id, result_to_json(result))
            now = time.monotonic()

            if now >= next_publish:
                # Snapshots are produced even while RabbitMQ is down: they wait
                # in the outbox. seq and timestamp are fixed here, so a message
                # sent late still tells when it was measured.
                timestamp = datetime.now(timezone.utc)
                for drone_id, state in reader.fresh_drones(config.stale_after_s):
                    if executor.is_link_dropped(drone_id):
                        continue  # FAULT_LINK_DROP: the core must see this aircraft go silent
                    telemetry = to_telemetry(drone_id, state, executor.sim_faults(drone_id),
                                             executor.known_rtl_altitude_m(drone_id))
                    terrain.update(drone_id, telemetry.terrain.status)
                    outbox.append(drone_id, to_json(build_snapshot(telemetry, session_id, seq[drone_id], timestamp)))
                    seq[drone_id] += 1
                next_publish += publish_period
                # After a long stall (for example, a slow reconnect) do not try
                # to catch up with a burst of snapshots, just restart the beat.
                if next_publish < now:
                    next_publish = now + publish_period

            if publisher.connected and outbox.pending:
                flush(outbox, publisher, config.outbox_flush_batch, published)

            if now >= next_summary:
                summary.log(reader, published)
                published.clear()
                next_summary += SUMMARY_INTERVAL_S

            time.sleep(LOOP_SLEEP_S)

    except KeyboardInterrupt:
        log.info("Stopping (Ctrl+C), %d buffered messages are discarded", outbox.pending)

    finally:
        reader.close()
        publisher.close()
        commands.close()
        log.info("All connections closed")


def flush(outbox, publisher, batch_size, published):
    """Send up to batch_size buffered messages, oldest first.

    On the first message that could not be sent, it and everything after it
    go back to the front of the outbox in the same order, and sending stops
    until the next loop. This keeps the per-aircraft order intact.
    """
    batch = outbox.take(batch_size)
    for i, message in enumerate(batch):
        result = publisher.publish(message.drone_id, message.body)
        if result is PublishResult.FAILED:
            outbox.put_back(batch[i:])
            return
        if result is PublishResult.SENT:
            published[message.drone_id] += 1
        # UNROUTABLE: counted by the publisher, the message is gone.


class Summary:
    """Builds the 10-second log line. Outbox and publisher counters are totals
    since start, so we remember the previous values to report the difference."""

    def __init__(self, outbox, publisher):
        self.outbox = outbox
        self.publisher = publisher
        self.last_dropped = 0
        self.last_unroutable = 0

    def log(self, reader, published):
        dropped = self.outbox.dropped - self.last_dropped
        unroutable = self.publisher.unroutable - self.last_unroutable
        self.last_dropped = self.outbox.dropped
        self.last_unroutable = self.publisher.unroutable

        # Every aircraft ever heard from is listed, so a silent one shows up as 0.
        counts = " ".join(f"IHA-{sysid}={published[sysid]}" for sysid in sorted(reader.fleet))
        rabbit = "up" if self.publisher.connected else "DOWN"
        log.info("Published in last %ss: %s | outbox pending=%d dropped=%d unroutable=%d (RabbitMQ %s)",
                 SUMMARY_INTERVAL_S, counts or "no aircraft yet",
                 self.outbox.pending, dropped, unroutable, rabbit)


if __name__ == "__main__":
    run()
