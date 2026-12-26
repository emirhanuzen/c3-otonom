package com.otonomc3.core.drone.service;

import java.util.EnumSet;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.mapper.CommandParamsCodec;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.command.service.CommandValidator;
import com.otonomc3.core.landing.service.LandingQueue;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Works out each drone's {@link FlightPhase}, the only place that decides "on the ground" or "in the air".
 *
 * <ul>
 * <li>armed unknown: UNKNOWN; disarmed: GROUND_SAFE;</li>
 * <li>armed in mode TAKEOFF below its takeoff altitude: TAKING_OFF. ArduPlane stays in TAKEOFF and circles
 * once it reaches the altitude, so from {@link #TAKEOFF_REACHED_MARGIN_M} below it (above home, altRel) on,
 * the drone is AIRBORNE. The altitude is that of the drone's last accepted TAKEOFF, else
 * {@link CommandValidator#TAKEOFF_DEFAULT_ALT} (the adapter's default too);</li>
 * <li>armed and landing: LANDING. Landing is a landing mode ({@link #LANDING_MODES}), or AUTO while the
 * drone flies a landing mission: its last accepted mission-changing command is a LAND, or a ROUTE /
 * MISSION_UPLOAD whose landing sequence ({@link LandingQueue}) the drone is in (status.missionSeq), e.g.
 * after the autopilot's battery failsafe jumped there (followed from the command results);</li>
 * <li>armed and {@link #isAirborne}: AIRBORNE; armed without any altitude or speed: UNKNOWN;
 * otherwise GROUND_ARMED.</li>
 * </ul>
 *
 * <p>What each drone has on board is kept in memory. After a restart of the core it is read once per drone
 * from its newest accepted mission-changing command, the first time the drone's phase is asked for.
 */
@Slf4j
@Component
public class FlightPhaseResolver {

	/** Armed at or above this height (m) counts as in the air: above the ground (agl) when known, else above home. */
	public static final double AIRBORNE_HEIGHT_M = 10;
	/** ...or at or above this ground speed (m/s)... */
	public static final double AIRBORNE_GROUND_SPEED_MS = 8;
	/** ...or at or above this airspeed (m/s). */
	public static final double AIRBORNE_AIRSPEED_MS = 10;
	public static final String TAKEOFF_MODE = "TAKEOFF";
	/** In TAKEOFF, at or above the takeoff altitude minus this (m) the takeoff is done. */
	public static final double TAKEOFF_REACHED_MARGIN_M = 5;
	public static final String AUTO_MODE = "AUTO";
	/** Modes in which the autopilot lands by itself (ArduPlane's quadplane modes; LAND for other firmware). */
	public static final Set<String> LANDING_MODES = Set.of("LAND", "QLAND");

	/** The commands after which what the drone flies in AUTO is no longer a LAND's landing. */
	private static final Set<CommandType> NOT_LANDING = EnumSet.of(CommandType.MISSION_UPLOAD, CommandType.ROUTE,
			CommandType.GOTO, CommandType.TAKEOFF, CommandType.RTL, CommandType.LOITER);
	/** The commands that replace (TAKEOFF: clear) the mission on board. */
	private static final Set<CommandType> MISSION_CHANGING = EnumSet.of(CommandType.MISSION_UPLOAD, CommandType.ROUTE,
			CommandType.LAND, CommandType.TAKEOFF);

	/** Drones whose last accepted mission-changing command is a LAND. */
	private final Set<Integer> landing = ConcurrentHashMap.newKeySet();
	/** droneId -> the item at which the landing sequence of its mission on board starts. */
	private final Map<Integer, Integer> landingQueues = new ConcurrentHashMap<>();
	/** droneId -> the altitude (m above home) of its last accepted TAKEOFF. */
	private final Map<Integer, Double> takeoffAltitudes = new ConcurrentHashMap<>();
	/** Drones whose mission on board is known in this run (from a command result or read back once). */
	private final Set<Integer> known = ConcurrentHashMap.newKeySet();

	private final ObjectProvider<CommandRepository> commands;
	private final ObjectProvider<CommandParamsCodec> paramsCodec;

	/** Without a database: nothing is read back (unit tests). */
	public FlightPhaseResolver() {
		this((CommandRepository) null, null);
	}

	/** For tests: reads back from this repository. */
	public FlightPhaseResolver(CommandRepository commands, CommandParamsCodec paramsCodec) {
		this(provider(commands), provider(paramsCodec));
	}

	/** Both are optional: a context without the database (a web slice test) reads nothing back. */
	@Autowired
	public FlightPhaseResolver(ObjectProvider<CommandRepository> commands, ObjectProvider<CommandParamsCodec> paramsCodec) {
		this.commands = commands;
		this.paramsCodec = paramsCodec;
	}

	private static <T> ObjectProvider<T> provider(T bean) {
		return new ObjectProvider<>() {
			@Override
			public T getObject() {
				return bean;
			}

			@Override
			public T getIfAvailable() {
				return bean;
			}
		};
	}

	public FlightPhase resolve(DroneLiveState state) {
		return state == null ? FlightPhase.UNKNOWN : resolve(state.message());
	}

	public FlightPhase resolve(TelemetryMessageDto message) {
		if (message == null) {
			return FlightPhase.UNKNOWN;
		}
		Integer droneId = message.droneId();
		if (droneId == null) {
			return phase(message, false);
		}
		readBack(droneId);
		Boolean armed = message.status() == null ? null : message.status().armed();
		if (Boolean.FALSE.equals(armed)) {
			// Down and disarmed: the landing, if any, is over.
			landing.remove(droneId);
		}
		return phase(message, landing.contains(droneId) || inLandingQueue(droneId, message),
				takeoffAltitudes.get(droneId));
	}

	/** The phase from the telemetry alone, with the default takeoff altitude. */
	public static FlightPhase phase(TelemetryMessageDto message, boolean landingMission) {
		return phase(message, landingMission, null);
	}

	/**
	 * The phase from the telemetry alone; landingMission: the drone flies a landing mission (when in AUTO);
	 * takeoffAlt: the altitude its takeoff climbs to (m above home), null when unknown (the default is used).
	 */
	public static FlightPhase phase(TelemetryMessageDto message, boolean landingMission, Double takeoffAlt) {
		TelemetryMessageDto.Status status = message == null ? null : message.status();
		Boolean armed = status == null ? null : status.armed();
		if (armed == null) {
			return FlightPhase.UNKNOWN;
		}
		if (!armed) {
			return FlightPhase.GROUND_SAFE;
		}
		String mode = status.mode();
		if (TAKEOFF_MODE.equals(mode) && !takeoffReached(message, takeoffAlt)) {
			return FlightPhase.TAKING_OFF;
		}
		if (mode != null && (LANDING_MODES.contains(mode) || (landingMission && AUTO_MODE.equals(mode)))) {
			return FlightPhase.LANDING;
		}
		if (isAirborne(message)) {
			return FlightPhase.AIRBORNE;
		}
		return hasHeightOrSpeed(message) ? FlightPhase.GROUND_ARMED : FlightPhase.UNKNOWN;
	}

	/**
	 * Armed and (height at or above {@link #AIRBORNE_HEIGHT_M}, or ground speed at or above
	 * {@link #AIRBORNE_GROUND_SPEED_MS}, or airspeed at or above {@link #AIRBORNE_AIRSPEED_MS}). The
	 * height is above the ground (terrain agl) when the terrain data is OK, else above home (altRel):
	 * a plane over a valley below its home has a negative altRel but a large agl.
	 */
	public static boolean isAirborne(TelemetryMessageDto message) {
		if (message == null || message.status() == null || !Boolean.TRUE.equals(message.status().armed())) {
			return false;
		}
		Double height = height(message);
		Double groundSpeed = message.velocity() == null ? null : message.velocity().groundSpeed();
		Double airSpeed = message.velocity() == null ? null : message.velocity().airSpeed();
		return (height != null && height >= AIRBORNE_HEIGHT_M)
				|| (groundSpeed != null && groundSpeed >= AIRBORNE_GROUND_SPEED_MS)
				|| (airSpeed != null && airSpeed >= AIRBORNE_AIRSPEED_MS);
	}

	/** Above the ground (agl) when the terrain data is OK, else above home (altRel); null when unknown. */
	public static Double height(TelemetryMessageDto message) {
		TelemetryMessageDto.Terrain terrain = message.terrain();
		if (terrain != null && TelemetryMessageDto.TERRAIN_OK.equals(terrain.terrainStatus()) && terrain.agl() != null) {
			return terrain.agl();
		}
		return message.position() == null ? null : message.position().altRel();
	}

	/**
	 * True while the drone's mission item (status.missionSeq) is in the landing sequence of the ROUTE or
	 * MISSION_UPLOAD it has on board. The mode (AUTO) is checked by {@link #phase}.
	 */
	public boolean inLandingQueue(int droneId, TelemetryMessageDto message) {
		Integer start = landingQueues.get(droneId);
		Integer seq = message == null || message.status() == null ? null : message.status().missionSeq();
		return start != null && LandingQueue.contains(start, seq);
	}

	/**
	 * In TAKEOFF: at or above the takeoff altitude (the default when unknown) minus the margin, above home
	 * (altRel, which the autopilot's takeoff altitude refers to). An unknown altRel has not reached it.
	 */
	public static boolean takeoffReached(TelemetryMessageDto message, Double takeoffAlt) {
		Double altRel = message.position() == null ? null : message.position().altRel();
		double target = takeoffAlt == null ? CommandValidator.TAKEOFF_DEFAULT_ALT : takeoffAlt;
		return altRel != null && altRel >= target - TAKEOFF_REACHED_MARGIN_M;
	}

	private static boolean hasHeightOrSpeed(TelemetryMessageDto message) {
		return height(message) != null || (message.velocity() != null
				&& (message.velocity().groundSpeed() != null || message.velocity().airSpeed() != null));
	}

	/**
	 * Follows what the drones fly: an accepted LAND starts its landing, another accepted flight command ends
	 * it; an accepted ROUTE / MISSION_UPLOAD sets where its landing sequence starts, LAND and TAKEOFF (which
	 * replace or clear the mission) forget it; an accepted TAKEOFF keeps its altitude. GOTO, RTL and LOITER leave the mission on board as it is.
	 */
	@EventListener
	public void onCommandCompleted(CommandCompletedEvent event) {
		CommandDto command = event.command();
		if (command.droneId() == null || command.status() != CommandStatus.ACCEPTED) {
			return;
		}
		known.add(command.droneId());
		apply(command.droneId(), command.type(), command.params());
	}

	private void apply(int droneId, CommandType type, Map<String, Object> params) {
		if (type == CommandType.LAND) {
			landing.add(droneId);
		} else if (NOT_LANDING.contains(type)) {
			landing.remove(droneId);
		}
		if (type == CommandType.TAKEOFF && params != null && params.get("alt") instanceof Number alt) {
			takeoffAltitudes.put(droneId, alt.doubleValue());
		} else if (MISSION_CHANGING.contains(type)) {
			takeoffAltitudes.remove(droneId);
		}
		if (MISSION_CHANGING.contains(type)) {
			OptionalInt start = LandingQueue.startSeq(type, params);
			if (start.isPresent()) {
				landingQueues.put(droneId, start.getAsInt());
			} else {
				landingQueues.remove(droneId);
			}
		}
	}

	/** Once per drone and run: what its newest accepted mission-changing command put on board. */
	private void readBack(int droneId) {
		CommandRepository repository = commands.getIfAvailable();
		CommandParamsCodec codec = paramsCodec.getIfAvailable();
		if (repository == null || codec == null || !known.add(droneId)) {
			return;
		}
		try {
			repository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(droneId, MISSION_CHANGING)
					.filter(command -> command.getStatus() == CommandStatus.ACCEPTED)
					.ifPresent(command -> apply(droneId, command.getType(), params(command, codec)));
		} catch (RuntimeException e) {
			log.warn("The mission on board of drone {} could not be read back: {}", droneId, e.toString());
		}
	}

	private static Map<String, Object> params(CommandEntity command, CommandParamsCodec codec) {
		return command.getParams() == null ? Map.of() : codec.read(command.getParams());
	}

}
