package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.otonomc3.core.mission.persistence.MissionRepository;
import com.otonomc3.core.mission.service.MissionNotFoundException;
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

	private final OperationRepository repository;
	private final OperationDroneRepository drones;
	private final MissionRepository missions;
	private final OperationMapper mapper;
	private final ApplicationEventPublisher eventPublisher;
	private final Clock clock;

	public OperationService(OperationRepository repository, OperationDroneRepository drones, MissionRepository missions,
			OperationMapper mapper, ApplicationEventPublisher eventPublisher, Clock clock) {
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
	 * Replaces the name and the objective.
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
	 *
	 * @throws OperationNotFoundException when the operation does not exist
	 * @throws OperationStateException    when OperationRules does not allow the action in its status
	 * @throws DroneBusyException         for START when one of its drones is in another running operation
	 */
	@Transactional
	public OperationDto transition(long id, OperationAction action) {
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
		Instant now = now();
		entity.setStatus(to);
		entity.setUpdatedAt(now);
		switch (action) {
			case START -> entity.setStartedAt(now);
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
