package com.otonomc3.core.mission.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.landing.service.LandingQueue;
import com.otonomc3.core.mission.dto.MissionValidationDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.persistence.DroneMissionEntity;
import com.otonomc3.core.mission.persistence.DroneMissionRepository;
import com.otonomc3.core.mission.persistence.MissionEntity;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Follows the mission assigned to each drone (table drone_mission).
 *
 * <p>The assigned mission counts as the one on board while the drone's newest mission-changing
 * command (MISSION_UPLOAD, ROUTE, GOTO or TAKEOFF) is a MISSION_UPLOAD that is PENDING or ACCEPTED: a
 * ROUTE replaces the mission on the aircraft, a GOTO leaves it for a detour (which the core may send
 * as a ROUTE), a TAKEOFF clears a mission with a landing sequence (every MISSION_UPLOAD of the core has
 * one, LandingQueue; the edge adapter clears it before the take-off), and a MISSION_UPLOAD that did not
 * succeed may have left anything on board.
 *
 * <p>While it is on board and the drone flies in AUTO, the MISSION_CURRENT.seq of its telemetry
 * (status.missionSeq) is stored as last_seq, written only when it changed; an item of the landing
 * sequence after the mission is not stored. RESUME_MISSION uses it to upload the assigned mission
 * again from there when it is not on board.
 */
@Slf4j
@Service
public class DroneMissionService {

	/** The commands that change what the drone flies in AUTO. */
	static final Set<CommandType> MISSION_COMMANDS = EnumSet.of(CommandType.MISSION_UPLOAD, CommandType.ROUTE,
			CommandType.GOTO, CommandType.TAKEOFF);
	/** A MISSION_UPLOAD in one of these states may have put the mission on board. */
	static final Set<CommandStatus> UPLOAD_ON_BOARD = EnumSet.of(CommandStatus.PENDING, CommandStatus.ACCEPTED);
	static final String AUTO_MODE = "AUTO";

	private final DroneMissionRepository repository;
	private final MissionRepository missionRepository;
	private final CommandRepository commandRepository;
	private final MissionCodec codec;
	private final MissionChecker checker;
	private final Clock clock;

	/** droneId -> the missionSeq last looked at, so an unchanged one costs no query. */
	private final Map<Integer, Integer> seenSeq = new ConcurrentHashMap<>();

	public DroneMissionService(DroneMissionRepository repository, MissionRepository missionRepository,
			CommandRepository commandRepository, MissionCodec codec, MissionChecker checker, Clock clock) {
		this.repository = repository;
		this.missionRepository = missionRepository;
		this.commandRepository = commandRepository;
		this.codec = codec;
		this.checker = checker;
		this.clock = clock;
	}

	/** The params of a MISSION_UPLOAD of these waypoints, flown from startSeq (1 = first waypoint). */
	public static Map<String, Object> uploadParams(List<MissionWaypointDto> waypoints, boolean loop, int startSeq) {
		List<List<Double>> points = new ArrayList<>(waypoints.size());
		for (MissionWaypointDto waypoint : waypoints) {
			points.add(List.of(waypoint.lat(), waypoint.lon(), waypoint.alt()));
		}
		Map<String, Object> params = new LinkedHashMap<>();
		params.put("waypoints", points);
		params.put("loop", loop);
		params.put("startSeq", startSeq);
		return params;
	}

	/**
	 * Records the assignment (replacing the drone's previous one), without a known item yet.
	 *
	 * @param missionVersion the mission's updatedAt, the version that is uploaded
	 */
	public void assign(int droneId, long missionId, Instant missionVersion) {
		DroneMissionEntity entity = repository.findById(droneId).orElseGet(DroneMissionEntity::new);
		entity.setDroneId(droneId);
		entity.setMissionId(missionId);
		entity.setAssignedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
		entity.setLastSeq(null);
		entity.setMissionVersion(missionVersion);
		repository.save(entity);
		seenSeq.remove(droneId);
	}

	/** Records that this version of the drone's assigned mission was uploaded again; the assignment stays. */
	public void uploaded(int droneId, Instant missionVersion) {
		repository.findById(droneId).ifPresent(entity -> {
			entity.setMissionVersion(missionVersion);
			repository.save(entity);
		});
		seenSeq.remove(droneId);
	}

	public Optional<DroneMissionEntity> find(int droneId) {
		return repository.findById(droneId);
	}

	/** The item to fly a mission of this many waypoints from: the last known one, else 1. */
	public static int startSeq(Integer lastSeq, int waypointCount) {
		return lastSeq != null && lastSeq >= 1 && lastSeq <= waypointCount ? lastSeq : 1;
	}

	public List<DroneMissionEntity> findAll() {
		return repository.findAllByOrderByDroneIdAsc();
	}

	/**
	 * For RESUME_MISSION: the params of the MISSION_UPLOAD that puts the drone's assigned mission
	 * back on board, from its last known item (1 when none is known), or empty when the drone has
	 * no assigned mission or it is still on board (then a plain RESUME_MISSION goes). The mission's
	 * current version is uploaded, so it is checked against the zones first.
	 *
	 * @throws MissionBlockedException when the current version does not pass the check
	 */
	public Optional<Map<String, Object>> resumeUpload(int droneId) {
		Optional<DroneMissionEntity> assignment = repository.findById(droneId);
		if (assignment.isEmpty() || isAssignedMissionOnBoard(droneId)) {
			return Optional.empty();
		}
		Optional<MissionEntity> mission = missionRepository.findById(assignment.get().getMissionId());
		if (mission.isEmpty()) {
			return Optional.empty();
		}
		List<MissionWaypointDto> waypoints = codec.read(mission.get().getWaypoints());
		MissionValidationDto validation = checker.validate(waypoints, mission.get().isLoop(), null);
		if (!validation.ok()) {
			throw new MissionBlockedException(validation);
		}
		int startSeq = startSeq(assignment.get().getLastSeq(), waypoints.size());
		// The upload changes what is on board; the next missionSeq is looked at again.
		uploaded(droneId, mission.get().getUpdatedAt());
		log.info("RESUME_MISSION of drone {} uploads its assigned mission {} again from item {}", droneId,
				mission.get().getId(), startSeq);
		return Optional.of(uploadParams(waypoints, mission.get().isLoop(), startSeq));
	}

	/** True when the drone's newest mission-changing command is a MISSION_UPLOAD that is PENDING or ACCEPTED. */
	boolean isAssignedMissionOnBoard(int droneId) {
		return onBoardUpload(droneId).isPresent();
	}

	/** The drone's newest mission-changing command when it is a MISSION_UPLOAD that is PENDING or ACCEPTED. */
	private Optional<CommandEntity> onBoardUpload(int droneId) {
		return commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(droneId, MISSION_COMMANDS)
				.filter(latest -> latest.getType() == CommandType.MISSION_UPLOAD
						&& UPLOAD_ON_BOARD.contains(latest.getStatus()));
	}

	/**
	 * Stores the current mission item of the drones that fly their assigned mission in AUTO. Only
	 * the newest message of each drone counts; failures are logged, never thrown, so they cannot
	 * hold up the telemetry they come with.
	 */
	public void onTelemetry(List<TelemetryMessageDto> messages) {
		Map<Integer, TelemetryMessageDto> newest = messages.stream()
				.filter(message -> message.droneId() != null && message.timestamp() != null)
				.collect(Collectors.toMap(TelemetryMessageDto::droneId, Function.identity(),
						(a, b) -> a.timestamp().isAfter(b.timestamp()) ? a : b));
		newest.values().stream().sorted(Comparator.comparing(TelemetryMessageDto::droneId)).forEach(message -> {
			try {
				track(message);
			} catch (RuntimeException e) {
				log.warn("Mission progress of drone {} could not be stored: {}", message.droneId(), e.toString());
			}
		});
	}

	private void track(TelemetryMessageDto message) {
		TelemetryMessageDto.Status status = message.status();
		if (status == null || status.missionSeq() == null || !AUTO_MODE.equals(status.mode())) {
			return;
		}
		int droneId = message.droneId();
		int seq = status.missionSeq();
		if (Objects.equals(seenSeq.get(droneId), seq)) {
			return;
		}
		seenSeq.put(droneId, seq);
		Optional<CommandEntity> upload = onBoardUpload(droneId);
		if (upload.isEmpty()) {
			return;
		}
		OptionalInt landing = LandingQueue.startSeq(CommandType.MISSION_UPLOAD, codec.readParams(upload.get().getParams()));
		if (landing.isPresent() && seq >= landing.getAsInt()) {
			// The landing sequence (the battery failsafe's): not an item to resume the mission from.
			log.info("Drone {} flies the landing sequence of its assigned mission (item {})", droneId, seq);
			return;
		}
		if (repository.updateLastSeq(droneId, seq) > 0) {
			log.debug("Drone {} is at item {} of its assigned mission", droneId, seq);
		}
	}

}
