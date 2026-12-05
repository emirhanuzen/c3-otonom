package com.otonomc3.core.drone.service;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Works out each drone's {@link FlightPhase}, the only place that decides "on the ground" or "in the air".
 *
 * <ul>
 * <li>armed unknown: UNKNOWN; disarmed: GROUND_SAFE;</li>
 * <li>armed in mode TAKEOFF: TAKING_OFF;</li>
 * <li>armed and landing: LANDING. Landing is a landing mode ({@link #LANDING_MODES}) or AUTO while the
 * drone's last accepted mission-changing command is a LAND (followed from the command results);</li>
 * <li>armed and {@link #isAirborne}: AIRBORNE; armed without any altitude or speed: UNKNOWN;
 * otherwise GROUND_ARMED.</li>
 * </ul>
 *
 * <p>Which drones fly a LAND is kept in memory; after a restart of the core a landing in progress
 * shows as AIRBORNE until the drone disarms.
 */
@Component
public class FlightPhaseResolver {

	/** Armed at or above this height (m) counts as in the air: above the ground (agl) when known, else above home. */
	public static final double AIRBORNE_HEIGHT_M = 10;
	/** ...or at or above this ground speed (m/s)... */
	public static final double AIRBORNE_GROUND_SPEED_MS = 8;
	/** ...or at or above this airspeed (m/s). */
	public static final double AIRBORNE_AIRSPEED_MS = 10;
	public static final String TAKEOFF_MODE = "TAKEOFF";
	public static final String AUTO_MODE = "AUTO";
	/** Modes in which the autopilot lands by itself (ArduPlane's quadplane modes; LAND for other firmware). */
	public static final Set<String> LANDING_MODES = Set.of("LAND", "QLAND");

	/** The commands after which what the drone flies in AUTO is no longer a landing. */
	private static final Set<CommandType> NOT_LANDING = EnumSet.of(CommandType.MISSION_UPLOAD, CommandType.ROUTE,
			CommandType.GOTO, CommandType.TAKEOFF, CommandType.RTL, CommandType.LOITER);

	/** Drones whose last accepted mission-changing command is a LAND. */
	private final Set<Integer> landing = ConcurrentHashMap.newKeySet();

	public FlightPhase resolve(DroneLiveState state) {
		return state == null ? FlightPhase.UNKNOWN : resolve(state.message());
	}

	public FlightPhase resolve(TelemetryMessageDto message) {
		if (message == null) {
			return FlightPhase.UNKNOWN;
		}
		Boolean armed = message.status() == null ? null : message.status().armed();
		if (Boolean.FALSE.equals(armed) && message.droneId() != null) {
			// Down and disarmed: the landing, if any, is over.
			landing.remove(message.droneId());
		}
		return phase(message, message.droneId() != null && landing.contains(message.droneId()));
	}

	/** The phase from the telemetry alone; landingMission: the drone flies a LAND's mission. */
	public static FlightPhase phase(TelemetryMessageDto message, boolean landingMission) {
		TelemetryMessageDto.Status status = message == null ? null : message.status();
		Boolean armed = status == null ? null : status.armed();
		if (armed == null) {
			return FlightPhase.UNKNOWN;
		}
		if (!armed) {
			return FlightPhase.GROUND_SAFE;
		}
		String mode = status.mode();
		if (TAKEOFF_MODE.equals(mode)) {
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

	private static boolean hasHeightOrSpeed(TelemetryMessageDto message) {
		return height(message) != null || (message.velocity() != null
				&& (message.velocity().groundSpeed() != null || message.velocity().airSpeed() != null));
	}

	/** Follows which drones fly a LAND: an accepted LAND starts it, another accepted flight command ends it. */
	@EventListener
	public void onCommandCompleted(CommandCompletedEvent event) {
		CommandDto command = event.command();
		if (command.droneId() == null || command.status() != CommandStatus.ACCEPTED) {
			return;
		}
		if (command.type() == CommandType.LAND) {
			landing.add(command.droneId());
		} else if (NOT_LANDING.contains(command.type())) {
			landing.remove(command.droneId());
		}
	}

}
