package com.otonomc3.core.mission.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.persistence.DroneMissionEntity;
import com.otonomc3.core.mission.persistence.MissionEntity;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * The progress of each drone along its assigned mission ({@link MissionProgress}), for the live
 * drone state that is broadcast several times a second.
 *
 * <p>The assignments, their missions and whether each is on board (DroneMissionService) are read
 * from the database at most once per {@link #REFRESH_INTERVAL}. While the assigned mission is on
 * board, the drone's MISSION_CURRENT (status.missionSeq) and position give the progress; while it
 * is not (a GOTO or ROUTE replaced it), the last item the drone reported on it (last_seq) does,
 * without the part of the current leg.
 *
 * <p>Laps of a looped mission are counted in memory: the item going from the last waypoint (or the
 * DO_JUMP after it) back to the first is one lap. They start again with a new assignment and after
 * a restart of the core.
 */
@Slf4j
@Service
public class MissionProgressService {

	static final Duration REFRESH_INTERVAL = Duration.ofSeconds(1);

	private final DroneMissionService droneMissions;
	private final MissionRepository missionRepository;
	private final MissionCodec codec;
	private final Clock clock;

	private volatile Map<Integer, Plan> plans = Map.of();
	private volatile Instant loadedAt;
	/** droneId -> laps of its current assignment. */
	private final Map<Integer, Laps> laps = new ConcurrentHashMap<>();

	public MissionProgressService(DroneMissionService droneMissions, MissionRepository missionRepository,
			MissionCodec codec, Clock clock) {
		this.droneMissions = droneMissions;
		this.missionRepository = missionRepository;
		this.codec = codec;
		this.clock = clock;
	}

	/** The drone's progress on its assigned mission; empty without one or while it is unknown. */
	public Optional<MissionProgress> progress(TelemetryMessageDto message) {
		if (message == null || message.droneId() == null) {
			return Optional.empty();
		}
		Plan plan = plans().get(message.droneId());
		if (plan == null) {
			laps.remove(message.droneId());
			return Optional.empty();
		}
		if (!plan.onBoard()) {
			Laps known = laps.get(message.droneId());
			int wraps = known != null && known.belongsTo(plan) ? known.wraps() : 0;
			return Optional.ofNullable(MissionProgress.of(plan.waypoints(), plan.loop(), plan.lastSeq(), null, null,
					wraps));
		}
		Integer seq = message.status() == null ? null : message.status().missionSeq();
		int wraps = countLaps(message.droneId(), plan, seq);
		TelemetryMessageDto.Position position = message.position();
		return Optional.ofNullable(MissionProgress.of(plan.waypoints(), plan.loop(), seq,
				position == null ? null : position.lat(), position == null ? null : position.lon(), wraps));
	}

	/** Adds a lap when the item goes from the last waypoint (or beyond) back to the first. */
	private int countLaps(int droneId, Plan plan, Integer seq) {
		Laps updated = laps.compute(droneId, (id, current) -> {
			Laps base = current != null && current.belongsTo(plan) ? current : new Laps(plan.missionId(),
					plan.assignedAt(), null, 0);
			if (seq == null) {
				return base;
			}
			boolean wrapped = plan.loop() && seq == 1 && base.lastSeq() != null
					&& base.lastSeq() >= plan.waypoints().size();
			return new Laps(base.missionId(), base.assignedAt(), seq, base.wraps() + (wrapped ? 1 : 0));
		});
		return updated.wraps();
	}

	private Map<Integer, Plan> plans() {
		Instant now = clock.instant();
		if (loadedAt == null || Duration.between(loadedAt, now).compareTo(REFRESH_INTERVAL) >= 0) {
			try {
				plans = load();
			} catch (RuntimeException e) {
				// The last known plans stay; the live state must not fail because of the database.
				log.warn("Mission progress could not be refreshed: {}", e.toString());
			}
			loadedAt = now;
		}
		return plans;
	}

	private Map<Integer, Plan> load() {
		List<DroneMissionEntity> assignments = droneMissions.findAll();
		if (assignments.isEmpty()) {
			return Map.of();
		}
		Map<Long, MissionEntity> missions = missionRepository
				.findAllById(assignments.stream().map(DroneMissionEntity::getMissionId).distinct().toList())
				.stream()
				.collect(Collectors.toMap(MissionEntity::getId, Function.identity()));
		Map<Integer, Plan> loaded = new HashMap<>();
		for (DroneMissionEntity assignment : assignments) {
			MissionEntity mission = missions.get(assignment.getMissionId());
			if (mission == null) {
				continue;
			}
			loaded.put(assignment.getDroneId(), new Plan(mission.getId(), assignment.getAssignedAt(),
					codec.read(mission.getWaypoints()), mission.isLoop(), assignment.getLastSeq(),
					droneMissions.isAssignedMissionOnBoard(assignment.getDroneId())));
		}
		return Map.copyOf(loaded);
	}

	private record Plan(long missionId, Instant assignedAt, List<MissionWaypointDto> waypoints, boolean loop,
			Integer lastSeq, boolean onBoard) {
	}

	private record Laps(long missionId, Instant assignedAt, Integer lastSeq, int wraps) {

		boolean belongsTo(Plan plan) {
			return missionId == plan.missionId() && assignedAt.equals(plan.assignedAt());
		}

	}

}
