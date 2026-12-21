package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.mapper.OperationMapper;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores operations and moves them through their life cycle ({@link OperationRules}). It sends
 * nothing to the drones.
 *
 * <p>Every change locks the operation's row first, so of two requests at the same time the second
 * one sees the status the first one left and is refused when that no longer allows it.
 */
@Slf4j
@Service
public class OperationService {

	private final OperationRepository repository;
	private final OperationMapper mapper;
	private final Clock clock;

	public OperationService(OperationRepository repository, OperationMapper mapper, Clock clock) {
		this.repository = repository;
		this.mapper = mapper;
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
		return entities.stream().map(mapper::toDto).toList();
	}

	/** @throws OperationNotFoundException when the operation does not exist */
	public OperationDto find(long id) {
		return repository.findById(id).map(mapper::toDto).orElseThrow(() -> new OperationNotFoundException(id));
	}

	/** Creates a PLANNED operation. */
	@Transactional
	public OperationDto create(OperationRequestDto request) {
		OperationEntity entity = new OperationEntity();
		Instant now = now();
		entity.setStatus(OperationStatus.PLANNED);
		entity.setCreatedAt(now);
		apply(entity, request, now);
		OperationDto created = mapper.toDto(repository.save(entity));
		log.info("Operation {} created", created.id());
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
		return mapper.toDto(repository.save(entity));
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
		repository.delete(entity);
		log.info("Operation {} deleted", id);
	}

	/**
	 * Carries out an action: startedAt is set by START and kept afterwards, endedAt by COMPLETE and ABORT.
	 *
	 * @throws OperationNotFoundException when the operation does not exist
	 * @throws OperationStateException    when OperationRules does not allow the action in its status
	 */
	@Transactional
	public OperationDto transition(long id, OperationAction action) {
		OperationEntity entity = lock(id);
		OperationStatus from = entity.getStatus();
		OperationStatus to = OperationRules.next(from, action)
				.orElseThrow(() -> OperationStateException.transition(id, from, action));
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
		OperationDto changed = mapper.toDto(repository.save(entity));
		log.info("Operation {}: {} -> {}", id, from, to);
		return changed;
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
