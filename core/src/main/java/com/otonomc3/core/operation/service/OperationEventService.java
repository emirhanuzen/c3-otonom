package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.mapper.OperationMapper;
import com.otonomc3.core.operation.persistence.OperationDroneRepository;
import com.otonomc3.core.operation.persistence.OperationEventEntity;
import com.otonomc3.core.operation.persistence.OperationEventRepository;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.security.CurrentUser;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores and reads the logs of the operations. What goes into them is up to {@link OperationEventRecorder},
 * which calls this right after another transaction was committed; hence the transactions of its own.
 * Their timeout keeps a blocked log from holding up the commands and the alarms for long.
 */
@Service
@Transactional(propagation = Propagation.REQUIRES_NEW, timeout = 3)
public class OperationEventService {

	public static final int DEFAULT_LIMIT = 200;
	public static final int MAX_LIMIT = 1000;

	private final OperationEventRepository events;
	private final OperationRepository operations;
	private final OperationDroneRepository drones;
	private final OperationMapper mapper;
	private final Clock clock;

	public OperationEventService(OperationEventRepository events, OperationRepository operations,
			OperationDroneRepository drones, OperationMapper mapper, Clock clock) {
		this.events = events;
		this.operations = operations;
		this.drones = drones;
		this.mapper = mapper;
		this.clock = clock;
	}

	/**
	 * Newest first.
	 *
	 * @param limit null: {@link #DEFAULT_LIMIT}
	 * @throws InvalidOperationQueryException when the limit is not between 1 and {@link #MAX_LIMIT}
	 * @throws OperationNotFoundException     when the operation does not exist
	 */
	@Transactional(readOnly = true)
	public List<OperationEventDto> find(long operationId, Integer limit) {
		int max = limit == null ? DEFAULT_LIMIT : limit;
		if (max < 1 || max > MAX_LIMIT) {
			throw new InvalidOperationQueryException("limit 1 ile " + MAX_LIMIT + " arasında olmalı, verilen: " + max);
		}
		if (!operations.existsById(operationId)) {
			throw new OperationNotFoundException(operationId);
		}
		return events.findByOperationIdOrderByAtDescIdDesc(operationId, Limit.of(max)).stream()
				.map(mapper::toDto).toList();
	}

	/** Adds an event that happens now, with the current user; a command's result has none (its COMMAND event does). */
	public OperationEventDto add(long operationId, OperationEventType type, OperationEventSeverity severity,
			Integer droneId, String refId, String summary) {
		OperationEventEntity event = new OperationEventEntity();
		event.setOperationId(operationId);
		event.setAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
		event.setType(type);
		event.setSeverity(severity);
		event.setDroneId(droneId);
		event.setRefId(refId);
		event.setActor(type == OperationEventType.COMMAND_RESULT ? null : CurrentUser.name());
		event.setSummary(summary);
		return mapper.toDto(events.save(event));
	}

	/** The ACTIVE or PAUSED operation the drone is in; there is at most one. */
	public Optional<Long> runningOperationOf(int droneId) {
		return drones.findOperationIds(droneId, OperationRules.RUNNING).stream().findFirst();
	}

	/** The operation whose log has the command. */
	public Optional<Long> operationOf(UUID commandId) {
		return events.findFirstByRefIdAndTypeOrderByIdDesc(commandId.toString(), OperationEventType.COMMAND)
				.map(OperationEventEntity::getOperationId);
	}

}
