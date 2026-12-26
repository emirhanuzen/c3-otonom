package com.otonomc3.core.conflict.service;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.command.mapper.CommandParamsCodec;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.dto.CommandConflictDto;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.operation.service.DroneLabel;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * The check before a command (docs/design/carpisma-uyarisi.md, section 3.7): is the target a GOTO, ROUTE,
 * MISSION_UPLOAD or operation start sends a drone to, or the loiter circle it will fly there, near the target or the
 * circle of another airborne drone at the same altitude band? It never blocks: the confirmation shows the warnings
 * and offers to send the command otonom.conflict.command-check-raise-m higher.
 *
 * <p>The target of the other drones, by their flight mode: GUIDED, the newest GOTO or ROUTE (PENDING or ACCEPTED)
 * after their newest mission-changing command, else where they are; AUTO, the last waypoint of the ROUTE or the open
 * MISSION_UPLOAD on board (a looped mission has no target: skipped); RTL, the home at the RTL altitude (simFaults),
 * else at the altitude now; LOITER, where they are. Altitudes are compared above mean sea level: a target altitude
 * above home plus the drone's home altitude (HOME_POSITION, else altMsl - altRel). Altitudes in the TERRAIN frame, an
 * unknown home or position, other modes and drones that are not airborne or whose link is LOST give no warning.
 */
@Slf4j
@Service
public class CommandConflictChecker {

	static final Set<CommandType> MISSION_CHANGING = EnumSet.of(CommandType.MISSION_UPLOAD, CommandType.ROUTE,
			CommandType.GOTO, CommandType.TAKEOFF);
	static final Set<CommandStatus> ON_BOARD = EnumSet.of(CommandStatus.PENDING, CommandStatus.ACCEPTED);
	/** Below this altitude difference (m) the message says "aynı irtifa". */
	static final double SAME_ALTITUDE_M = 5;

	private final DroneLiveStateService liveStateService;
	private final CommandRepository commandRepository;
	private final CommandParamsCodec codec;
	private final ConflictProperties properties;

	public CommandConflictChecker(DroneLiveStateService liveStateService, CommandRepository commandRepository,
			CommandParamsCodec codec, ConflictProperties properties) {
		this.liveStateService = liveStateService;
		this.commandRepository = commandRepository;
		this.codec = codec;
		this.properties = properties;
	}

	/**
	 * A point a drone is sent to or holds at.
	 *
	 * @param altMsl metres above mean sea level
	 */
	public record Target(int droneId, double lat, double lon, double altMsl) {
	}

	/**
	 * The warnings for sending the drone to this point at this altitude above its home, against every other airborne
	 * drone; empty when the drone or its home altitude is unknown, or the check is switched off.
	 */
	public List<CommandConflictDto> check(int droneId, double lat, double lon, double altAboveHome) {
		return target(droneId, lat, lon, altAboveHome)
				.map(target -> check(List.of(target), Set.of()))
				.orElse(List.of());
	}

	/** The warnings for flying this mission (none when it loops: its drone never holds at an end of it). */
	public List<CommandConflictDto> checkMission(int droneId, List<MissionWaypointDto> waypoints, boolean loop) {
		return missionTarget(droneId, waypoints, loop).map(target -> check(List.of(target), Set.of()))
				.orElse(List.of());
	}

	/** The target of a drone that flies this mission, when it has one (an open mission: its last waypoint). */
	public Optional<Target> missionTarget(int droneId, List<MissionWaypointDto> waypoints, boolean loop) {
		if (loop || waypoints == null || waypoints.isEmpty()) {
			return Optional.empty();
		}
		MissionWaypointDto last = waypoints.getLast();
		if (last.lat() == null || last.lon() == null || last.alt() == null) {
			return Optional.empty();
		}
		return target(droneId, last.lat(), last.lon(), last.alt());
	}

	/**
	 * The warnings for these targets sent together (an operation start): each against the other airborne drones,
	 * then against the targets before it in the list (that warning is the later one's). The drones in skip (their
	 * targets now are replaced by these) are not compared as airborne drones.
	 */
	public List<CommandConflictDto> check(List<Target> targets, Set<Integer> skip) {
		if (!properties.enabled()) {
			return List.of();
		}
		Set<Integer> commanded = new HashSet<>(skip);
		targets.forEach(target -> commanded.add(target.droneId()));
		List<Target> airborne = new ArrayList<>();
		for (DroneLiveState state : liveStateService.findAll()) {
			if (!commanded.contains(state.droneId())) {
				heldTarget(state).ifPresent(airborne::add);
			}
		}
		List<CommandConflictDto> warnings = new ArrayList<>();
		for (int i = 0; i < targets.size(); i++) {
			Target target = targets.get(i);
			for (Target other : airborne) {
				compare(target, other).ifPresent(warnings::add);
			}
			for (int j = 0; j < i; j++) {
				compare(target, targets.get(j)).ifPresent(warnings::add);
			}
		}
		return warnings;
	}

	/** The point above mean sea level for this altitude above the drone's home, when its home altitude is known. */
	public Optional<Target> target(int droneId, double lat, double lon, double altAboveHome) {
		return liveStateService.find(droneId).flatMap(CommandConflictChecker::homeAltMsl)
				.map(home -> new Target(droneId, lat, lon, home + altAboveHome));
	}

	/** The warning for target a against b, if there is one. */
	Optional<CommandConflictDto> compare(Target a, Target b) {
		double vertical = Math.abs(a.altMsl() - b.altMsl());
		double band = properties.warnVerticalM();
		if (vertical >= band) {
			return Optional.empty();
		}
		double centres = ConflictGeometry.relative(
				new ConflictGeometry.Track(a.lat(), a.lon(), a.altMsl(), 0, 0, 0, false),
				new ConflictGeometry.Track(b.lat(), b.lon(), b.altMsl(), 0, 0, 0, false)).horizontalDistance();
		double limit = properties.commandCheckM();
		String kind;
		double distance;
		if (centres < limit) {
			kind = CommandConflictDto.TARGET;
			distance = centres;
		} else {
			distance = Math.max(0, centres - 2 * properties.loiterRadiusM());
			if (distance >= limit) {
				return Optional.empty();
			}
			kind = CommandConflictDto.CIRCLE;
		}
		boolean raisedClear = Math.abs(a.altMsl() + properties.commandCheckRaiseM() - b.altMsl()) >= band;
		String peer = DroneLabel.of(b.droneId()) + genitive(b.droneId());
		String where = CommandConflictDto.TARGET.equals(kind) ? peer + " hedefine " : peer + " bekleme dairesine ";
		String altitude = vertical < SAME_ALTITUDE_M ? "aynı irtifa" : "irtifa farkı " + Math.round(vertical) + " m";
		return Optional.of(new CommandConflictDto(a.droneId(), b.droneId(), kind, Math.round(distance),
				Math.round(vertical), properties.commandCheckRaiseM(), raisedClear, where + Math.round(distance) + " m, " + altitude));
	}

	/** Where an airborne drone holds or is headed for, as far as is known. */
	Optional<Target> heldTarget(DroneLiveState state) {
		TelemetryMessageDto message = state.message();
		if (state.linkStatus() == LinkStatus.LOST || !FlightPhaseResolver.isAirborne(message)
				|| message.status() == null || message.status().mode() == null) {
			return Optional.empty();
		}
		int droneId = state.droneId();
		Optional<Target> here = here(state);
		return switch (message.status().mode()) {
			case "GUIDED" -> {
				Optional<CommandEntity> command = onBoard(droneId).filter(latest -> latest.getType() == CommandType.GOTO
						|| latest.getType() == CommandType.ROUTE);
				yield command.isPresent() ? commandTarget(state, command.get()) : here;
			}
			case "AUTO" -> onBoard(droneId).filter(command -> command.getType() == CommandType.ROUTE
					|| command.getType() == CommandType.MISSION_UPLOAD).flatMap(command -> commandTarget(state, command));
			case "RTL" -> home(state);
			case "LOITER" -> here;
			default -> Optional.empty();
		};
	}

	private Optional<CommandEntity> onBoard(int droneId) {
		try {
			return commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(droneId, MISSION_CHANGING)
					.filter(command -> ON_BOARD.contains(command.getStatus()));
		} catch (RuntimeException e) {
			log.warn("The target of drone {} could not be read: {}", droneId, e.toString());
			return Optional.empty();
		}
	}

	/** The GOTO target or the last waypoint of a ROUTE or open MISSION_UPLOAD; empty in the TERRAIN frame. */
	@SuppressWarnings("unchecked")
	private Optional<Target> commandTarget(DroneLiveState state, CommandEntity command) {
		Map<String, Object> params = command.getParams() == null ? Map.of() : codec.read(command.getParams());
		if ("TERRAIN".equals(params.get("altFrame")) || Boolean.TRUE.equals(params.get("loop"))) {
			return Optional.empty();
		}
		Double lat;
		Double lon;
		Double alt;
		if (command.getType() == CommandType.GOTO) {
			lat = number(params.get("lat"));
			lon = number(params.get("lon"));
			alt = number(params.get("alt"));
		} else {
			Object waypoints = params.get("waypoints");
			if (!(waypoints instanceof List<?> list) || list.isEmpty() || !(list.getLast() instanceof List<?> last)
					|| last.size() < 3) {
				return Optional.empty();
			}
			List<Object> point = (List<Object>) last;
			lat = number(point.get(0));
			lon = number(point.get(1));
			alt = number(point.get(2));
		}
		if (lat == null || lon == null || alt == null) {
			return Optional.empty();
		}
		return homeAltMsl(state).map(home -> new Target(state.droneId(), lat, lon, home + alt));
	}

	private static Optional<Target> here(DroneLiveState state) {
		TelemetryMessageDto.Position position = state.message().position();
		if (position == null || position.lat() == null || position.lon() == null || position.altMsl() == null) {
			return Optional.empty();
		}
		return Optional.of(new Target(state.droneId(), position.lat(), position.lon(), position.altMsl()));
	}

	/** RTL: the home at the RTL altitude when it is known (simFaults), else at the altitude now. */
	private static Optional<Target> home(DroneLiveState state) {
		TelemetryMessageDto message = state.message();
		TelemetryMessageDto.Home home = message.home();
		if (home == null || home.lat() == null || home.lon() == null) {
			return Optional.empty();
		}
		Double rtl = message.simFaults() == null ? null : message.simFaults().rtlAltitudeM();
		Optional<Double> homeAlt = homeAltMsl(state);
		if (rtl != null && rtl > 0 && homeAlt.isPresent()) {
			return Optional.of(new Target(state.droneId(), home.lat(), home.lon(), homeAlt.get() + rtl));
		}
		return here(state).map(now -> new Target(state.droneId(), home.lat(), home.lon(), now.altMsl()));
	}

	/** The drone's home altitude above mean sea level: HOME_POSITION, else altMsl - altRel. */
	static Optional<Double> homeAltMsl(DroneLiveState state) {
		TelemetryMessageDto message = state.message();
		if (message.home() != null && message.home().altMsl() != null) {
			return Optional.of(message.home().altMsl());
		}
		TelemetryMessageDto.Position position = message.position();
		if (position != null && position.altMsl() != null && position.altRel() != null) {
			return Optional.of(position.altMsl() - position.altRel());
		}
		return Optional.empty();
	}

	/** The Turkish genitive suffix of a number as it is read: 2 -> 'nin (ikinin), 1 -> 'in, 40 -> 'ın, 100 -> 'ün. */
	static String genitive(int number) {
		int n = Math.abs(number);
		if (n % 10 != 0) {
			return DIGITS[n % 10];
		}
		if (n % 100 != 0) {
			return TENS[n / 10 % 10];
		}
		if (n % 1000 != 0 || n == 0) {
			return n == 0 ? "'ın" : "'ün"; // sıfırın, yüzün
		}
		return "'in"; // binin
	}

	private static final String[] DIGITS = { "", "'in", "'nin", "'ün", "'ün", "'in", "'nın", "'nin", "'in", "'un" };
	private static final String[] TENS = { "", "'un", "'nin", "'un", "'ın", "'nin", "'ın", "'in", "'in", "'ın" };

	private static Double number(Object value) {
		return value instanceof Number number && Double.isFinite(number.doubleValue()) ? number.doubleValue() : null;
	}

}
