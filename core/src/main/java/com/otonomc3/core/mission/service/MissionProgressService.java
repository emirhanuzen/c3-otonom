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

import com.otonomc3.core.mission.dto.MissionAssignmentDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.service.MissionProgress.Phase;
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
 *
 * <p>The phase ({@link MissionProgress.Phase}): APPROACH while the drone flies to the first waypoint,
 * ACTIVE on the legs, COMPLETED once an open mission's last waypoint is reached (remembered in memory for
 * the assignment, like the laps, so a later RTL or landing does not undo it), STOPPED when the mission is
 * not flown before it was completed: it is not on board any more, the drone's known mode is not AUTO, or it
 * flies the landing sequence after the mission (LandingQueue; its items never count as progress).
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

	/** The name of the drone's assigned mission and whether it flies an old version of it; empty without one. */
	public Optional<AssignedMission> assigned(int droneId) {
		Plan plan = plans().get(droneId);
		return plan == null ? Optional.empty() : Optional.of(new AssignedMission(plan.missionId(), plan.name(),
				plan.outdated()));
	}

	/**
	 * @param outdated the mission was edited after it was uploaded to the drone (MissionAssignmentDto.outdated)
	 */
	public record AssignedMission(long missionId, String name, boolean outdated) {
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
			boolean belongs = known != null && known.belongsTo(plan);
			MissionProgress last = MissionProgress.of(plan.waypoints(), plan.loop(), plan.lastSeq(), null, null,
					belongs ? known.wraps() : 0);
			if (last == null) {
				return Optional.empty();
			}
			return Optional.of(last.withPhase(belongs && known.completed() ? Phase.COMPLETED : Phase.STOPPED));
		}
		Integer seq = message.status() == null ? null : message.status().missionSeq();
		if (seq != null && seq > MissionProgress.lastItem(plan.waypoints().size(), plan.loop())) {
			return landingSequence(message.droneId(), plan);
		}
		Laps known = countLaps(message.droneId(), plan, seq);
		TelemetryMessageDto.Position position = message.position();
		MissionProgress progress = MissionProgress.of(plan.waypoints(), plan.loop(), seq,
				position == null ? null : position.lat(), position == null ? null : position.lon(), known.wraps());
		if (progress == null) {
			return Optional.empty();
		}
		if (progress.phase() == Phase.COMPLETED && !known.completed()) {
			laps.computeIfPresent(message.droneId(), (id, current) -> current.belongsTo(plan) ? current.complete()
					: current);
			log.info("Drone {} completed mission {}", message.droneId(), plan.missionId());
			return Optional.of(progress);
		}
		if (known.completed()) {
			return Optional.of(progress.withPhase(Phase.COMPLETED));
		}
		String mode = message.status() == null ? null : message.status().mode();
		if (mode != null && !DroneMissionService.AUTO_MODE.equals(mode)) {
			return Optional.of(progress.withPhase(Phase.STOPPED));
		}
		return Optional.of(progress);
	}

	/**
	 * The drone flies an item after the mission: the landing sequence the battery failsafe jumped to. The mission
	 * is not flown any more; its progress stays where the drone left it (the last mission item seen in this run,
	 * else last_seq), without the part of a leg, and its laps are not counted on.
	 */
	private Optional<MissionProgress> landingSequence(int droneId, Plan plan) {
		Laps known = laps.get(droneId);
		boolean belongs = known != null && known.belongsTo(plan);
		Integer lastSeq = belongs && known.lastSeq() != null ? known.lastSeq() : plan.lastSeq();
		MissionProgress last = MissionProgress.of(plan.waypoints(), plan.loop(), lastSeq, null, null,
				belongs ? known.wraps() : 0);
		if (last == null) {
			return Optional.empty();
		}
		return Optional.of(last.withPhase(belongs && known.completed() ? Phase.COMPLETED : Phase.STOPPED));
	}

	/** Adds a lap when the item goes from the last waypoint (or beyond) back to the first. */
	private Laps countLaps(int droneId, Plan plan, Integer seq) {
		return laps.compute(droneId, (id, current) -> {
			Laps base = current != null && current.belongsTo(plan) ? current : new Laps(plan.missionId(),
					plan.assignedAt(), null, 0, false);
			if (seq == null) {
				return base;
			}
			boolean wrapped = plan.loop() && seq == 1 && base.lastSeq() != null
					&& base.lastSeq() >= plan.waypoints().size();
			return new Laps(base.missionId(), base.assignedAt(), seq, base.wraps() + (wrapped ? 1 : 0),
					base.completed());
		});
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
			loaded.put(assignment.getDroneId(), new Plan(mission.getId(), mission.getName(),
					MissionAssignmentDto.outdated(assignment.getMissionVersion(), mission.getUpdatedAt()),
					assignment.getAssignedAt(),
					codec.read(mission.getWaypoints()), mission.isLoop(), assignment.getLastSeq(),
					droneMissions.isAssignedMissionOnBoard(assignment.getDroneId())));
		}
		return Map.copyOf(loaded);
	}

	private record Plan(long missionId, String name, boolean outdated, Instant assignedAt, List<MissionWaypointDto> waypoints, boolean loop,
			Integer lastSeq, boolean onBoard) {
	}

	/** What is remembered of a drone's assignment: its laps and whether it was completed. */
	private record Laps(long missionId, Instant assignedAt, Integer lastSeq, int wraps, boolean completed) {

		boolean belongsTo(Plan plan) {
			return missionId == plan.missionId() && assignedAt.equals(plan.assignedAt());
		}

		Laps complete() {
			return new Laps(missionId, assignedAt, lastSeq, wraps, true);
		}

	}

}
