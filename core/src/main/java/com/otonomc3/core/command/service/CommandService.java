package com.otonomc3.core.command.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.dto.CommandMessageDto;
import com.otonomc3.core.command.dto.CommandResultMessageDto;
import com.otonomc3.core.command.mapper.CommandMapper;
import com.otonomc3.core.command.messaging.CommandPublishException;
import com.otonomc3.core.command.messaging.CommandPublisher;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.config.CommandProperties;
import com.otonomc3.core.config.MissionProperties;
import com.otonomc3.core.config.MissionProperties.AltitudeFrame;
import com.otonomc3.core.config.SimProperties;
import com.otonomc3.core.config.WebSocketConfig;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.DroneNotFoundException;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.geofence.service.GeofenceChecker;
import com.otonomc3.core.geofence.service.GeofenceStatus;
import com.otonomc3.core.landing.service.LandingBlockedException;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingQueue;
import com.otonomc3.core.landing.service.LandingService;
import com.otonomc3.core.mission.service.DroneMissionService;
import com.otonomc3.core.route.service.RouteBlockedException;
import com.otonomc3.core.route.service.RoutePlan;
import com.otonomc3.core.route.service.RouteService;
import com.otonomc3.core.security.CurrentUser;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Issues commands to the edge adapter and follows them to their result.
 *
 * <p>A command is stored as PENDING, then published; if publishing fails it
 * becomes FAILED at once. The edge adapter's result finishes it; one that gets
 * no result within otonom.command.result-timeout becomes TIMEOUT. A result that
 * arrives after that still replaces the TIMEOUT, because it tells what the
 * aircraft actually did; any other final state is never changed.
 *
 * <p>Every state change is sent to /topic/commands; a stored command is also published as a
 * {@link CommandIssuedEvent} before it is sent, and one that reaches a final state as a
 * {@link CommandCompletedEvent} (FenceSyncService follows its FENCE_UPLOAD commands this way).
 */
@Slf4j
@Service
public class CommandService {

	public static final String TOPIC = WebSocketConfig.TOPIC_PREFIX + "/commands";
	public static final int DEFAULT_LIMIT = 50;
	public static final int MAX_LIMIT = 500;
	/** The note of a command whose altitudes fell back from TERRAIN to RELATIVE (see altitudeFrame). */
	public static final String TERRAIN_FALLBACK_NOTE = "Arazi verisi yok, kalkışa göre irtifa kullanıldı";
	/** The start of the note of a ROUTE or MISSION_UPLOAD that goes without its landing sequence; the reason follows. */
	public static final String LANDING_QUEUE_MISSING_NOTE =
			"İniş dizisi eklenemedi, batarya bitince İHA evin üstünde tur atabilir: ";
	/**
	 * issuedBy of a command the core sends by itself, over and over, as part of its upkeep (the fence
	 * sync's FENCE_UPLOAD). A user's command has the username, a safety action of the core null. An
	 * operation's log leaves a SYSTEM command out unless it fails.
	 */
	public static final String SYSTEM = "SYSTEM";
	/** The commands whose altitudes go with an altFrame param. */
	private static final Set<CommandType> ALTITUDE_COMMANDS = EnumSet.of(CommandType.GOTO, CommandType.ROUTE,
			CommandType.MISSION_UPLOAD, CommandType.LAND);

	private static final Set<CommandStatus> ONLY_PENDING = EnumSet.of(CommandStatus.PENDING);
	private static final Set<CommandStatus> RESULT_MAY_REPLACE = EnumSet.of(CommandStatus.PENDING, CommandStatus.TIMEOUT);

	private final CommandRepository repository;
	private final CommandPublisher publisher;
	private final DroneLiveStateService liveStateService;
	private final GeofenceChecker geofenceChecker;
	private final RouteService routeService;
	private final DroneMissionService droneMissionService;
	private final LandingService landingService;
	private final SimpMessageSendingOperations messagingTemplate;
	private final ApplicationEventPublisher eventPublisher;
	private final JsonMapper jsonMapper;
	private final Clock clock;
	private final Duration resultTimeout;
	private final boolean simEnabled;
	private final MissionProperties missionProperties;
	private final FlightPhaseResolver phaseResolver;
	private final CommandMapper mapper;

	public CommandService(CommandRepository repository, CommandPublisher publisher,
			DroneLiveStateService liveStateService, GeofenceChecker geofenceChecker, RouteService routeService,
			DroneMissionService droneMissionService, LandingService landingService,
			SimpMessageSendingOperations messagingTemplate, ApplicationEventPublisher eventPublisher,
			JsonMapper jsonMapper, Clock clock, CommandProperties properties, SimProperties simProperties,
			MissionProperties missionProperties, FlightPhaseResolver phaseResolver, CommandMapper mapper) {
		this.repository = repository;
		this.publisher = publisher;
		this.liveStateService = liveStateService;
		this.geofenceChecker = geofenceChecker;
		this.routeService = routeService;
		this.droneMissionService = droneMissionService;
		this.landingService = landingService;
		this.messagingTemplate = messagingTemplate;
		this.eventPublisher = eventPublisher;
		this.jsonMapper = jsonMapper;
		this.clock = clock;
		this.resultTimeout = properties.resultTimeout();
		this.simEnabled = simProperties.enabled();
		this.missionProperties = missionProperties;
		this.phaseResolver = phaseResolver;
		this.mapper = mapper;
	}

	/**
	 * Validates, stores and publishes a command.
	 *
	 * @return the command, PENDING, or FAILED when it could not be published
	 * @throws InvalidCommandException  when the params are invalid
	 * @throws SimDisabledException     for a FAULT_* type while simulation is disabled
	 * @throws DroneNotFoundException   when no live state is known for the drone
	 * @throws DroneNotOnlineException  when the drone's link is not ONLINE (but for FAULT_LINK_DROP_OFF,
	 *                                  CommandRules.LINK_EXEMPT)
	 * @throws DroneOnGroundException   for a flight command while the drone is on the ground (its flight
	 *                                  phase, FlightPhaseResolver; the table is CommandRules, applied by
	 *                                  CommandValidator.checkAllowed; RTL, FENCE_UPLOAD and FAULT_* are exempt)
	 * @throws DroneInFlightException   for TAKEOFF in the air, or DISARM while not standing on the ground
	 * @throws CommandNotAllowedException for the other refusals of CommandRules (taking off, landing, unknown flight phase)
	 * @throws TakeoffInNoFlyZoneException for TAKEOFF while the drone is inside an effective no-fly zone
	 * @throws RouteBlockedException    for GOTO when no safe route to the target exists; a GOTO whose
	 *                                  straight line crosses a zone is sent as a ROUTE around it
	 *
	 * <p>LAND is planned by the core (LandingService): its params are the approach and the home,
	 * whatever the request carried; it throws LandingBlockedException (409) when no safe landing exists.
	 *
	 * <p>A RESUME_MISSION of a drone whose assigned mission is not on board (a ROUTE or GOTO came
	 * after it) is sent as a MISSION_UPLOAD of that mission from its last known item instead.
	 *
	 * <p>GOTO, ROUTE, MISSION_UPLOAD and LAND carry altFrame: otonom.mission.altitude-frame, but RELATIVE
	 * for a drone without terrain data; such a command gets {@link #TERRAIN_FALLBACK_NOTE} as its note.
	 *
	 * <p>ROUTE and MISSION_UPLOAD (also one sent for a GOTO or a RESUME_MISSION) carry the landing sequence
	 * at the home ({@link LandingQueue}), or go without it with {@link #LANDING_QUEUE_MISSING_NOTE} as note.
	 */
	public CommandDto issue(int droneId, CommandType requestedType, Map<String, Object> rawParams) {
		return issue(droneId, requestedType, rawParams, null);
	}

	/**
	 * Like {@link #issue(int, CommandType, Map)}, with a note of the caller for the operator (e.g. why the
	 * core sent the command by itself), put before the core's own note.
	 */
	public CommandDto issue(int droneId, CommandType requestedType, Map<String, Object> rawParams, String callerNote) {
		return issue(droneId, requestedType, rawParams, callerNote, null);
	}

	/**
	 * Like {@link #issue(int, CommandType, Map)}, for a command of the core's own upkeep: its issuedBy is
	 * {@link #SYSTEM}. The checks are the same.
	 */
	public CommandDto issueBySystem(int droneId, CommandType type, Map<String, Object> rawParams) {
		return issue(droneId, type, rawParams, null, SYSTEM);
	}

	private CommandDto issue(int droneId, CommandType requestedType, Map<String, Object> rawParams, String callerNote,
			String issuedBy) {
		CommandType type = requestedType;
		// A LAND's params are planned below; what the request carried is not used.
		Map<String, Object> params = type == CommandType.LAND ? Map.of() : CommandValidator.validate(type, rawParams);
		if (type.isSimFault() && !simEnabled) {
			throw new SimDisabledException(type);
		}
		DroneLiveState state = liveStateService.find(droneId).orElseThrow(() -> new DroneNotFoundException(droneId));
		if (state.linkStatus() != LinkStatus.ONLINE && !CommandRules.LINK_EXEMPT.contains(type)) {
			throw new DroneNotOnlineException(droneId, state.linkStatus());
		}
		FlightPhase phase = phaseResolver.resolve(state);
		CommandValidator.checkAllowed(droneId, type, phase, state.message());
		if (type == CommandType.TAKEOFF) {
			checkTakeoffZone(state);
		}
		if (type == CommandType.GOTO) {
			// Planned now, right before sending: the zones may have changed since a preview.
			RoutePlan route = routeService.plan(state, (Double) params.get("lat"), (Double) params.get("lon"));
			if (!route.direct()) {
				log.info("GOTO of drone {} goes around {} as a ROUTE of {} waypoint(s), {} m", droneId,
						route.avoidedZones(), route.waypoints().size(), Math.round(route.distanceM()));
				type = CommandType.ROUTE;
				params = CommandValidator.validate(type, Map.of("waypoints", withAltitude(route, (Double) params.get("alt"))));
			}
		}
		if (type == CommandType.LAND) {
			// Whatever the request carried: the landing is planned now, from the drone's home and the zones.
			params = CommandValidator.validate(type, landingService.plan(state).params());
		}
		if (type == CommandType.RESUME_MISSION) {
			Optional<Map<String, Object>> upload = droneMissionService.resumeUpload(droneId);
			if (upload.isPresent()) {
				type = CommandType.MISSION_UPLOAD;
				params = CommandValidator.validate(type, upload.get());
			}
		}

		String note = null;
		if (ALTITUDE_COMMANDS.contains(type)) {
			AltitudeFrame frame = altitudeFrame(state);
			if (frame != missionProperties.altitudeFrame()) {
				log.info("Drone {} has no terrain data (terrainStatus {}): its {} uses altitudes above home",
						droneId, terrainStatus(state.message()), type);
				note = TERRAIN_FALLBACK_NOTE;
			}
			params = new LinkedHashMap<>(params);
			params.put("altFrame", frame.name());
			if (type == CommandType.ROUTE || type == CommandType.MISSION_UPLOAD) {
				params = withNavigation(params);
				String missing = addLandingQueue(droneId, type, state, params);
				if (missing != null) {
					note = note == null ? missing : note + ". " + missing;
				}
			}
		}

		CommandEntity entity = new CommandEntity();
		entity.setId(UUID.randomUUID());
		entity.setDroneId(droneId);
		entity.setType(type);
		entity.setParams(jsonMapper.writeValueAsString(params));
		entity.setStatus(CommandStatus.PENDING);
		entity.setIssuedAt(clock.instant());
		entity.setNote(callerNote == null ? note : note == null ? callerNote : callerNote + ". " + note);
		entity.setIssuedBy(issuedBy != null ? issuedBy : CurrentUser.name());
		CommandDto pending = broadcast(mapper.toDto(repository.save(entity)));
		announce(new CommandIssuedEvent(pending), pending.id());

		try {
			publisher.publish(new CommandMessageDto(CommandMessageDto.SCHEMA_VERSION, entity.getId(), droneId, type,
					params, entity.getIssuedAt()));
		} catch (CommandPublishException e) {
			log.warn("Command {} drone={} type={} could not be published: {}",
					entity.getId(), droneId, type, e.getMessage());
			return complete(entity.getId(), CommandStatus.FAILED, "could not be sent: " + e.getMessage(),
					clock.instant(), ONLY_PENDING);
		}
		log.info("Command {} drone={} type={} published", entity.getId(), droneId, type);
		return pending;
	}

	/**
	 * What the altitudes of the drone's GOTO, ROUTE, MISSION_UPLOAD or LAND are measured from (the altFrame
	 * param): otonom.mission.altitude-frame, except that TERRAIN needs the drone's latest telemetry to say
	 * terrainStatus OK. PENDING, UNAVAILABLE or no terrain report at all falls back to RELATIVE (above
	 * home), since the autopilot cannot fly terrain altitudes without terrain data.
	 */
	AltitudeFrame altitudeFrame(DroneLiveState state) {
		if (missionProperties.altitudeFrame() != AltitudeFrame.TERRAIN) {
			return missionProperties.altitudeFrame();
		}
		return TelemetryMessageDto.TERRAIN_OK.equals(terrainStatus(state.message()))
				? AltitudeFrame.TERRAIN : AltitudeFrame.RELATIVE;
	}

	private static String terrainStatus(TelemetryMessageDto message) {
		return message == null || message.terrain() == null ? null : message.terrain().terrainStatus();
	}

	/**
	 * The params of a ROUTE or MISSION_UPLOAD with how the edge adapter flies them (otonom.mission.*):
	 * wpRadius (WP_RADIUS) and l1Period (NAVL1_PERIOD); altFrame is put by issue. An adapter older than
	 * these params ignores them.
	 */
	private Map<String, Object> withNavigation(Map<String, Object> params) {
		Map<String, Object> result = new LinkedHashMap<>(params);
		result.put("wpRadius", missionProperties.wpRadiusM());
		result.put("l1Period", missionProperties.l1Period());
		return result;
	}

	/**
	 * Puts the landing sequence of a ROUTE or MISSION_UPLOAD into its params ({@link LandingQueue#PARAM}: the
	 * LAND params at the drone's home, LandingService#planQueue), which the battery failsafe flies when the
	 * battery runs out. Without a home, or when the landing leg crosses a zone, the command goes without it
	 * (the failsafe then falls back to RTL and circles above home); the reason is returned for its note.
	 *
	 * @return null when the landing sequence was added
	 */
	private String addLandingQueue(int droneId, CommandType type, DroneLiveState state, Map<String, Object> params) {
		String reason;
		try {
			Optional<LandingPlan> plan = landingService.planQueue(state);
			if (plan.isPresent()) {
				params.put(LandingQueue.PARAM, plan.get().params());
				return null;
			}
			reason = LandingBlockedException.Reason.NO_HOME.message();
		} catch (LandingBlockedException e) {
			reason = e.getMessage();
		}
		log.warn("{} of drone {} goes without a landing sequence: {}", type, droneId, reason);
		return LANDING_QUEUE_MISSING_NOTE + reason;
	}

	private static List<List<Double>> withAltitude(RoutePlan route, double alt) {
		List<List<Double>> waypoints = new ArrayList<>(route.waypoints().size());
		for (List<Double> point : route.waypoints()) {
			waypoints.add(List.of(point.get(0), point.get(1), alt));
		}
		return waypoints;
	}

	/** A takeoff inside an effective no-fly zone is refused; a drone without a known position is let through. */
	private void checkTakeoffZone(DroneLiveState state) {
		// A drone without a known position is left out of the query's result and let through.
		GeofenceStatus zones = geofenceChecker.query(List.of(state), clock.instant()).get(state.droneId());
		if (zones != null && !zones.insideZones().isEmpty()) {
			throw new TakeoffInNoFlyZoneException(state.droneId(), zones.insideZones());
		}
	}

	/** Applies a result from the edge adapter; unknown commands and invalid statuses are logged and skipped. */
	public void applyResult(CommandResultMessageDto result) {
		if (result.commandId() == null) {
			log.warn("Skipping command result without commandId (drone {}): {}", result.droneId(), result.detail());
			return;
		}
		CommandStatus status = parseResultStatus(result.status());
		if (status == null) {
			log.warn("Skipping result of command {}: invalid status {}", result.commandId(), result.status());
			return;
		}
		Instant completedAt = result.completedAt() != null ? result.completedAt() : clock.instant();
		if (complete(result.commandId(), status, result.detail(), completedAt, RESULT_MAY_REPLACE) != null) {
			log.info("Command {} drone={} result {}: {}", result.commandId(), result.droneId(), status,
					result.detail());
			return;
		}
		if (repository.existsById(result.commandId())) {
			log.info("Ignoring result {} of command {}: it is already final", status, result.commandId());
		} else {
			log.warn("Skipping result of unknown command {} (drone {})", result.commandId(), result.droneId());
		}
	}

	/** Marks commands PENDING for longer than otonom.command.result-timeout as TIMEOUT. */
	@Scheduled(fixedRateString = "${otonom.command.timeout-check-interval:1s}")
	public void timeoutStale() {
		Instant now = clock.instant();
		for (UUID id : repository.findIdsByStatusIssuedBefore(CommandStatus.PENDING, now.minus(resultTimeout))) {
			CommandDto timedOut = complete(id, CommandStatus.TIMEOUT,
					"no result from the edge adapter within " + resultTimeout.toSeconds() + " s", now, ONLY_PENDING);
			if (timedOut != null) {
				log.warn("Command {} drone={} type={} timed out", id, timedOut.droneId(), timedOut.type());
			}
		}
	}

	/** Newest first. */
	public List<CommandDto> findByDrone(int droneId, Integer limit) {
		int max = limit != null ? limit : DEFAULT_LIMIT;
		if (max < 1 || max > MAX_LIMIT) {
			throw new InvalidCommandException("limit must be between 1 and " + MAX_LIMIT + ", was " + max);
		}
		return repository.findByDroneIdOrderByIssuedAtDescIdDesc(droneId, Limit.of(max)).stream()
				.map(mapper::toDto)
				.toList();
	}

	public CommandDto find(UUID commandId) {
		return repository.findById(commandId).map(mapper::toDto)
				.orElseThrow(() -> new CommandNotFoundException(commandId));
	}

	/** @return the changed command, already broadcast, or null when it was not in one of the {@code from} states */
	private CommandDto complete(UUID id, CommandStatus status, String detail, Instant completedAt,
			Set<CommandStatus> from) {
		if (repository.complete(id, status, detail, completedAt, from) == 0) {
			return null;
		}
		CommandDto completed = repository.findById(id).map(mapper::toDto).map(this::broadcast).orElse(null);
		if (completed != null) {
			announce(new CommandCompletedEvent(completed), id);
		}
		return completed;
	}

	/** A failing listener must neither keep a command from being sent nor undo or hide a stored result. */
	private void announce(Object event, UUID commandId) {
		try {
			eventPublisher.publishEvent(event);
		} catch (RuntimeException e) {
			log.error("A listener failed on {} of command {}", event.getClass().getSimpleName(), commandId, e);
		}
	}

	private CommandDto broadcast(CommandDto command) {
		messagingTemplate.convertAndSend(TOPIC, command);
		return command;
	}

	/** A final status from the contract, or null; PENDING is not a result. */
	private static CommandStatus parseResultStatus(String status) {
		if (status == null) {
			return null;
		}
		try {
			CommandStatus parsed = CommandStatus.valueOf(status);
			return parsed == CommandStatus.PENDING ? null : parsed;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

}
