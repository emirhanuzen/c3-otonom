package com.otonomc3.core.alarm.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.dto.AlarmEventDto;
import com.otonomc3.core.alarm.dto.AlarmEventType;
import com.otonomc3.core.alarm.mapper.AlarmMapper;
import com.otonomc3.core.alarm.persistence.AlarmEntity;
import com.otonomc3.core.alarm.persistence.AlarmRepository;
import com.otonomc3.core.alarm.rule.AlarmCondition;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.config.WebSocketConfig;
import org.springframework.data.domain.Limit;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.stereotype.Service;

/**
 * Stores alarm changes and announces each one on /topic/alarms.
 *
 * <p>Every repository call runs in its own transaction, so an event is only sent
 * after its change is committed and a client reacting to it reads the new state.
 */
@Service
public class AlarmService {

	/** An alarm was raised, or its severity changed (sent after its change is stored and announced). */
	public record AlarmRaisedEvent(AlarmDto alarm) {
	}

	/** An operator acknowledged an alarm (sent after its change is stored and announced). */
	public record AlarmAcknowledgedEvent(AlarmDto alarm) {
	}

	/** An alarm's condition went away (sent after its change is stored and announced). */
	public record AlarmClearedEvent(AlarmDto alarm) {
	}

	public static final String TOPIC = WebSocketConfig.TOPIC_PREFIX + "/alarms";

	private final AlarmRepository repository;
	private final SimpMessageSendingOperations messagingTemplate;
	private final Clock clock;
	private final ApplicationEventPublisher eventPublisher;
	private final AlarmMapper mapper;

	public AlarmService(AlarmRepository repository, SimpMessageSendingOperations messagingTemplate, Clock clock,
			ApplicationEventPublisher eventPublisher, AlarmMapper mapper) {
		this.repository = repository;
		this.messagingTemplate = messagingTemplate;
		this.clock = clock;
		this.eventPublisher = eventPublisher;
		this.mapper = mapper;
	}

	public AlarmDto raise(int droneId, AlarmCondition condition, Instant now) {
		return raise(droneId, null, condition, now);
	}

	/**
	 * Raises an alarm; peerDroneId is the second drone of an alarm about a pair (droneId the smaller id), null
	 * for an alarm about one drone.
	 */
	public AlarmDto raise(int droneId, Integer peerDroneId, AlarmCondition condition, Instant now) {
		AlarmEntity entity = mapper.toNewEntity(droneId, peerDroneId, condition, now);
		AlarmDto alarm = publish(AlarmEventType.RAISED, mapper.toDto(repository.save(entity)));
		eventPublisher.publishEvent(new AlarmRaisedEvent(alarm));
		return alarm;
	}

	/**
	 * Changes the severity and message of an active alarm; called only when the
	 * severity actually changed. With two levels, a change to CRITICAL is always an
	 * escalation from WARNING, and it removes any acknowledgement so the operator
	 * has to acknowledge the more serious alarm again. A change to WARNING keeps it.
	 */
	public AlarmDto updateSeverity(long alarmId, AlarmCondition condition, Instant now) {
		if (condition.severity() == AlarmSeverity.CRITICAL) {
			repository.escalate(alarmId, condition.severity(), condition.message(), now);
		} else {
			repository.updateSeverity(alarmId, condition.severity(), condition.message(), now);
		}
		AlarmDto alarm = publish(AlarmEventType.UPDATED, load(alarmId));
		eventPublisher.publishEvent(new AlarmRaisedEvent(alarm));
		return alarm;
	}

	/**
	 * Adds a note to the end of an active alarm's message (e.g. what the core did about it) and sends
	 * it as UPDATED. Sends no AlarmRaisedEvent, so a listener writing a note cannot call itself again.
	 */
	public AlarmDto appendMessage(long alarmId, String suffix) {
		repository.appendMessage(alarmId, suffix, clock.instant());
		return publish(AlarmEventType.UPDATED, load(alarmId));
	}

	public AlarmDto clear(long alarmId, Instant now) {
		repository.clear(alarmId, now);
		AlarmDto alarm = publish(AlarmEventType.CLEARED, load(alarmId));
		eventPublisher.publishEvent(new AlarmClearedEvent(alarm));
		return alarm;
	}

	/**
	 * Acknowledges the alarm. An alarm that is already acknowledged is returned
	 * unchanged and no event is sent.
	 *
	 * @throws AlarmNotFoundException when the alarm does not exist
	 */
	public AlarmDto acknowledge(long alarmId) {
		if (repository.acknowledge(alarmId, clock.instant()) == 0) {
			return load(alarmId);
		}
		AlarmDto alarm = publish(AlarmEventType.ACKNOWLEDGED, load(alarmId));
		eventPublisher.publishEvent(new AlarmAcknowledgedEvent(alarm));
		return alarm;
	}

	/** Newest first. */
	public List<AlarmDto> find(AlarmQuery query) {
		Limit limit = Limit.of(query.limit());
		List<AlarmEntity> entities;
		if (query.droneId() == null) {
			entities = query.active()
					? repository.findByClearedAtIsNullOrderByRaisedAtDescIdDesc(limit)
					: repository.findByClearedAtIsNotNullOrderByRaisedAtDescIdDesc(limit);
		} else {
			// An alarm about a pair of drones is one of both drones' (drone_id or peer_drone_id).
			entities = query.active()
					? repository.findActiveOfDrone(query.droneId(), limit)
					: repository.findClearedOfDrone(query.droneId(), limit);
		}
		return entities.stream().map(mapper::toDto).toList();
	}

	/**
	 * Clears all alarms left active by a previous run. No events are sent.
	 *
	 * @return the number of alarms cleared
	 */
	public int clearAllActive(Instant now) {
		return repository.clearAllActive(now);
	}

	private AlarmDto load(long alarmId) {
		return repository.findById(alarmId)
				.map(mapper::toDto)
				.orElseThrow(() -> new AlarmNotFoundException(alarmId));
	}

	private AlarmDto publish(AlarmEventType event, AlarmDto alarm) {
		messagingTemplate.convertAndSend(TOPIC, new AlarmEventDto(event, alarm));
		return alarm;
	}

}
