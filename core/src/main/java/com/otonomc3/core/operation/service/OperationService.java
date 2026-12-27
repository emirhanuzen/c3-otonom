package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import com.otonomc3.core.config.OperationProperties;
import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.mission.service.MissionNotFoundException;
import com.otonomc3.core.mission.service.MissionPlanChangedEvent;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.mapper.OperationMapper;
import com.otonomc3.core.operation.persistence.OperationDroneEntity;
import com.otonomc3.core.operation.persistence.OperationDroneKey;
import com.otonomc3.core.operation.persistence.OperationDroneRepository;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.operation.service.OperationChangedEvent.Change;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores operations and their drones and moves them through their life cycle ({@link OperationRules}).
 * It sends nothing to the drones: {@link OperationCommandService} does, after the change is committed.
 *
 * <p>Every change locks the operation's row first, so of two requests at the same time the second
 * one sees the status the first one left and is refused when that no longer allows it. START and
 * addDrone first take a lock common to all operations, so two operations cannot take one drone at once.
 *
 * <p>Every change is published as an {@link OperationChangedEvent}, for listeners after the commit.
 */
@Slf4j
@Service
public class OperationService {

	/** Key of the lock common to all operations (OperationDroneRepository.lockMembership); any fixed number. */
	private static final long MEMBERSHIP_LOCK = 0x4F_50_44_52L;
	static final String APPROVAL_DROPPED = "Görev değişti, onay düştü";

	private final OperationRepository repository;
	private final OperationDroneRepository drones;
	private final MissionRepository missions;
	private final OperationMapper mapper;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;
	private final OperationProperties properties;

	public OperationService(OperationRepository repository, OperationDroneRepository drones, MissionRepository missions,
			OperationMapper mapper, ApplicationEventPublisher eventPublisher, Clock clock, OperationProperties properties) {
		this.properties = properties;
		this.repository = repository;
		this.drones = drones;
		this.missions = missions;
		this.mapper = mapper;
		this.eventPublisher = eventPublisher;
		this.clock = clock;
	}

	/**
	 * Ordered by id.
	 *
	 * @param status the name of an OperationStatus; null or blank: every operation
	 * @throws InvalidOperationQueryException when the status is not one
	 */
	public List<OperationDto> findAll(String status) {
		List<OperationEntity> entities = status == null || status.isBlank() ? repository.findAllByOrderByIdAsc()
				: repository.findByStatusOrderByIdAsc(parseStatus(status.trim()));
		Map<Long, List<OperationDroneEntity>> members = drones
				.findByOperationIdInOrderByDroneIdAsc(entities.stream().map(OperationEntity::getId).toList()).stream()
				.collect(Collectors.groupingBy(OperationDroneEntity::getOperationId));
		return entities.stream()
				.map(entity -> mapper.toDto(entity, members.getOrDefault(entity.getId(), List.of())))
				.toList();
	}

	/** @throws OperationNotFoundException when the operation does not exist */
	public OperationDto find(long id) {
		return repository.findById(id).map(this::toDto).orElseThrow(() -> new OperationNotFoundException(id));
	}

	/** Creates a PLANNED operation. */
	@Transactional
	public OperationDto create(OperationRequestDto request) {
		OperationEntity entity = new OperationEntity();
		Instant now = now();
		entity.setStatus(OperationStatus.PLANNED);
		entity.setCreatedAt(now);
		apply(entity, request, now);
		OperationDto created = mapper.toDto(repository.save(entity), List.of());
		log.info("Operation {} created", created.id());
		eventPublisher.publishEvent(OperationChangedEvent.of(Change.CREATED, created));
		return created;
	}

	/**
	 * Replaces the name, the objective and the schedule.
	 *
	 * @throws OperationNotFoundException when the operation does not exist
	 * @throws OperationStateException    when it is not PLANNED
	 */
	@Transactional
	public OperationDto update(long id, OperationRequestDto request) {
		OperationEntity entity = lock(id);
		if (!OperationRules.isEditable(entity.getStatus())) {
			throw OperationStateException.edit(id, entity.getStatus());
		}
		apply(entity, request, now());
		OperationDto edited = toDto(repository.save(entity));
		eventPublisher.publishEvent(OperationChangedEvent.of(Change.EDITED, edited));
		return edited;
	}

	/**
	 * @throws OperationNotFoundException when the operation does not exist
	 * @throws OperationStateException    when it is not PLANNED; ended operations stay as history
	 */
	@Transactional
	public void delete(long id) {
		OperationEntity entity = lock(id);
		if (!OperationRules.isEditable(entity.getStatus())) {
			throw OperationStateException.delete(id, entity.getStatus());
		}
		OperationDto deleted = toDto(entity);
		repository.delete(entity);
		eventPublisher.publishEvent(OperationChangedEvent.of(Change.DELETED, deleted));
		log.info("Operation {} deleted", id);
	}

	/**
	 * Carries out an action: startedAt is set by START and kept afterwards, endedAt by COMPLETE and ABORT.
	 * A scheduled operation is not started once its window closed.
	 *
	 * @throws OperationNotFoundException when the operation does not exist
	 * @throws OperationStateException    when OperationRules does not allow the action in its status
	 * @throws DroneBusyException         for START when one of its drones is in another running operation
	 */
	@Transactional
	public OperationDto transition(long id, OperationAction action) {
		return change(id, action, null, null);
	}

	/** Sends a PLANNED operation for approval. @param by the username, as in the other approval steps */
	@Transactional
	public OperationDto submit(long id, String by) {
		return change(id, OperationAction.SUBMIT, by.trim(), null);
	}

	/** @throws OperationSelfApprovalException when the same user sent it for approval, whatever the role */
	@Transactional
	public OperationDto approve(long id, String by) {
		return change(id, OperationAction.APPROVE, by.trim(), null);
	}

	/** Back to PLANNED, from waiting for approval or from approved. */
	@Transactional
	public OperationDto reject(long id, String by, String reason) {
		return change(id, OperationAction.REJECT, by.trim(), reason.trim());
	}

	/**
	 * Stores what the scheduler found about an approved operation; nothing happens when it is no longer one, its
	 * window closed before, or the result is the one already stored.
	 *
	 * @param summary for the log
	 */
	@Transactional
	public void recordSchedule(long id, ScheduleState state, List<String> failures, OperationEventSeverity severity,
			String summary) {
		OperationEntity entity = lock(id);
		String text = failures.isEmpty() ? null : String.join("\n", failures);
		if (entity.getStatus() != OperationStatus.ONAYLANDI || entity.getScheduleState() == ScheduleState.MISSED
				|| entity.getScheduleState() == state && Objects.equals(entity.getPreflightFailures(), text)) {
			return;
		}
		Instant now = now();
		entity.setScheduleState(state);
		entity.setPreflightFailures(text);
		entity.setPreflightAt(now);
		entity.setUpdatedAt(now);
		OperationDto changed = toDto(repository.save(entity));
		eventPublisher.publishEvent(OperationChangedEvent.of(Change.EDITED, changed));
		eventPublisher.publishEvent(new OperationNoteEvent(id, severity, summary));
	}

	/**
	 * A mission changed: the operations waiting for approval or approved that fly it go back to PLANNED. An upload
	 * of another mission than the planned one to one of their drones does the same. Running ones are not touched.
	 */
	@EventListener
	@Transactional
	public void onMissionPlanChanged(MissionPlanChangedEvent event) {
		List<OperationDroneEntity> members = event.droneId() == null ? drones.findByMissionId(event.missionId())
				: drones.findByDroneId(event.droneId()).stream()
						.filter(member -> !Objects.equals(member.getMissionId(), event.missionId()))
						.toList();
		// In id order, so that two changes at the same time cannot wait for each other's rows.
		members.stream().map(OperationDroneEntity::getOperationId).distinct().sorted().forEach(this::dropApproval);
	}

	private void dropApproval(long id) {
		OperationEntity entity = lock(id);
		OperationStatus from = entity.getStatus();
		if (from != OperationStatus.ONAY_BEKLIYOR && from != OperationStatus.ONAYLANDI) {
			return;
		}
		Instant now = now();
		entity.setStatus(OperationStatus.PLANNED);
		// A rejection without a name: nobody took the approval back, the change did.
		clearApproval(entity, now, null, APPROVAL_DROPPED);
		entity.setUpdatedAt(now);
		OperationDto changed = toDto(repository.save(entity));
		log.info("Operation {}: {} -> PLANNED, a mission of it changed", id, from);
		eventPublisher.publishEvent(OperationChangedEvent.of(Change.EDITED, changed));
		eventPublisher.publishEvent(new OperationNoteEvent(id, OperationEventSeverity.WARN, APPROVAL_DROPPED));
	}

	private static void clearApproval(OperationEntity entity, Instant now, String by, String reason) {
		entity.setRejectedAt(now);
		entity.setRejectedBy(by);
		entity.setRejectionReason(reason);
		entity.setApprovedAt(null);
		entity.setApprovedBy(null);
		entity.setStartDeadlineAt(null);
		clearSchedule(entity);
	}

	private OperationDto change(long id, OperationAction action, String by, String reason) {
		if (action == OperationAction.START) {
			drones.lockMembership(MEMBERSHIP_LOCK);
		}
		OperationEntity entity = lock(id);
		OperationStatus from = entity.getStatus();
		OperationStatus to = OperationRules.next(from, action)
				.orElseThrow(() -> OperationStateException.transition(id, from, action));
		if (action == OperationAction.START) {
			checkNotBusy(id, drones.findByOperationIdOrderByDroneIdAsc(id).stream()
					.map(OperationDroneEntity::getDroneId).toList());
		}
		if (action == OperationAction.APPROVE && by != null && by.equals(entity.getSubmittedBy())) {
			throw new OperationSelfApprovalException(id);
		}
		Instant now = now();
		if (action == OperationAction.START && entity.getPlannedStartAt() != null
				&& (entity.getScheduleState() == ScheduleState.MISSED || isAfterDeadline(entity, now))) {
			throw new OperationStartRefusedException(id, "Operasyonun planlanan zamanı geçti; başlatmak için onayı "
					+ "geri alıp yeni bir zaman verin");
		}
		if ((action == OperationAction.SUBMIT || action == OperationAction.APPROVE)
				&& entity.getPlannedStartAt() != null
				&& now.isAfter(entity.getPlannedStartAt().plus(properties.missedWindow()))) {
			throw new OperationStartRefusedException(id, "Planlanan başlangıç zamanı geçmiş; önce yeni bir zaman verin");
		}
		entity.setStatus(to);
		entity.setUpdatedAt(now);
		switch (action) {
			case SUBMIT -> {
				entity.setSubmittedAt(now);
				entity.setSubmittedBy(by);
				entity.setRejectedAt(null);
				entity.setRejectedBy(null);
				entity.setRejectionReason(null);
			}
			case APPROVE -> {
				entity.setApprovedAt(now);
				entity.setApprovedBy(by);
				if (entity.getPlannedStartAt() != null) {
					entity.setScheduleState(ScheduleState.WAITING);
					entity.setStartDeadlineAt(entity.getPlannedStartAt().plus(properties.missedWindow()));
				}
			}
			case REJECT -> clearApproval(entity, now, by, reason);
			case START -> {
				entity.setStartedAt(now);
				clearSchedule(entity);
			}
			case COMPLETE, ABORT -> entity.setEndedAt(now);
			case PAUSE, RESUME -> {
				// The times stay.
			}
		}
		OperationDto changed = toDto(repository.save(entity));
		log.info("Operation {}: {} -> {}", id, from, to);
		eventPublisher.publishEvent(OperationChangedEvent.status(changed, action));
		return changed;
	}

	/**
	 * Adds a drone, with the mission it flies or as a spare. The drone does not have to be known yet: a
	 * plan may be made before it is switched on.
	 *
	 * @throws OperationNotFoundException       when the operation does not exist
	 * @throws OperationStateException          when it has ended
	 * @throws DroneAlreadyInOperationException when the drone is already in it
	 * @throws MissionNotFoundException         when the mission does not exist
	 * @throws DroneBusyException               when the operation runs and the drone is in another running one
	 */
	@Transactional
	public OperationDto addDrone(long id, OperationDroneRequestDto request) {
		drones.lockMembership(MEMBERSHIP_LOCK);
		OperationEntity entity = lockForDrones(id);
		int droneId = request.droneId();
		if (drones.existsById(new OperationDroneKey(id, droneId))) {
			throw new DroneAlreadyInOperationException(id, droneId);
		}
		if (request.missionId() != null && !missions.existsById(request.missionId())) {
			throw new MissionNotFoundException(request.missionId());
		}
		if (OperationRules.RUNNING.contains(entity.getStatus())) {
			checkNotBusy(id, List.of(droneId));
		}
		Instant now = now();
		OperationDroneEntity drone = new OperationDroneEntity();
		drone.setOperationId(id);
		drone.setDroneId(droneId);
		drone.setMissionId(request.missionId());
		drone.setJoinedAt(now);
		drones.save(drone);
		entity.setUpdatedAt(now);
		log.info("Operation {}: drone {} added with mission {}", id, droneId, request.missionId());
		OperationDto changed = toDto(repository.save(entity));
		eventPublisher.publishEvent(OperationChangedEvent.drone(Change.DRONE_JOINED, changed, droneId));
		return changed;
	}

	/**
	 * @return the operation without the drone
	 * @throws OperationNotFoundException      when the operation does not exist
	 * @throws OperationStateException         when it has ended
	 * @throws OperationDroneNotFoundException when the drone is not in it
	 */
	@Transactional
	public OperationDto removeDrone(long id, int droneId) {
		OperationEntity entity = lockForDrones(id);
		OperationDroneEntity drone = drones.findById(new OperationDroneKey(id, droneId))
				.orElseThrow(() -> new OperationDroneNotFoundException(id, droneId));
		drones.delete(drone);
		entity.setUpdatedAt(now());
		log.info("Operation {}: drone {} removed", id, droneId);
		OperationDto changed = toDto(repository.save(entity));
		eventPublisher.publishEvent(OperationChangedEvent.drone(Change.DRONE_LEFT, changed, droneId));
		return changed;
	}

	private static boolean isAfterDeadline(OperationEntity entity, Instant now) {
		return entity.getStartDeadlineAt() != null && now.isAfter(entity.getStartDeadlineAt());
	}

	private static void clearSchedule(OperationEntity entity) {
		entity.setScheduleState(null);
		entity.setPreflightFailures(null);
		entity.setPreflightAt(null);
	}

	private OperationEntity lockForDrones(long id) {
		OperationEntity entity = lock(id);
		if (!OperationRules.areDronesEditable(entity.getStatus())) {
			throw OperationStateException.drones(id, entity.getStatus());
		}
		return entity;
	}

	private void checkNotBusy(long id, Collection<Integer> droneIds) {
		if (droneIds.isEmpty()) {
			return;
		}
		List<OperationDroneRepository.Busy> busy = drones.findBusy(droneIds, id, OperationRules.RUNNING);
		if (!busy.isEmpty()) {
			throw new DroneBusyException(id, busy.stream().map(OperationDroneRepository.Busy::getDroneId).toList(),
					busy.stream().map(b -> "IHA-" + b.getDroneId() + " (\"" + b.getOperationName() + "\")").toList());
		}
	}

	private OperationDto toDto(OperationEntity entity) {
		return mapper.toDto(entity, drones.findByOperationIdOrderByDroneIdAsc(entity.getId()));
	}

	private OperationEntity lock(long id) {
		return repository.findByIdForUpdate(id).orElseThrow(() -> new OperationNotFoundException(id));
	}

	private static void apply(OperationEntity entity, OperationRequestDto request, Instant now) {
		boolean autoStart = Boolean.TRUE.equals(request.autoStart());
		if (autoStart && request.plannedStartAt() == null) {
			throw new InvalidOperationQueryException("Otomatik başlatma için planlanan başlangıç zamanı gerekli");
		}
		entity.setPlannedStartAt(request.plannedStartAt() == null ? null
				: request.plannedStartAt().truncatedTo(ChronoUnit.MICROS));
		entity.setAutoStart(autoStart);
		String objective = request.objective();
		entity.setName(request.name().trim());
		entity.setObjective(objective == null || objective.isBlank() ? null : objective.trim());
		entity.setUpdatedAt(now);
	}

	private static OperationStatus parseStatus(String status) {
		try {
			return OperationStatus.valueOf(status);
		} catch (IllegalArgumentException e) {
			throw new InvalidOperationQueryException("Geçersiz durum: " + status + ". Geçerli değerler: "
					+ Arrays.stream(OperationStatus.values()).map(Enum::name).collect(Collectors.joining(", ")));
		}
	}

	/** As precise as the database stores it. */
	private Instant now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS);
	}

}
