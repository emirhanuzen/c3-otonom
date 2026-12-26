package com.otonomc3.core.operation.service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.service.AlarmService;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandIssuedEvent;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto.Outcome;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Writes what happens to the operations and their drones into the operations' logs. Which operation:
 * <ul>
 * <li>a command an operation sends itself: that operation, even when it has just ended (the RTLs of an
 * abort or a completion, {@link OperationCommandScope});</li>
 * <li>a command's result: the operation the command was logged in, even when it has ended since;</li>
 * <li>any other command or alarm: the ACTIVE or PAUSED operation the drone is in; when there is none,
 * nothing is written.</li>
 * </ul>
 *
 * <p>A command of the core's own upkeep (issuedBy {@link CommandService#SYSTEM}, the fence sync's
 * FENCE_UPLOAD) is left out: neither it nor its result is written, unless the result is a failure
 * (ERROR), which goes to the drone's running operation. Commands of the operator and of the operations
 * are written as before.
 *
 * <p>The command and alarm services publish outside of any transaction, after their change is committed;
 * fallbackExecution makes the listeners run then too. They run in the thread of the command or alarm, so
 * the log keeps the order of events, and a failure here is only logged: it never reaches that thread.
 */
@Slf4j
@Component
public class OperationEventRecorder {

	/** Before the listeners that react to an event (CriticalBatteryLanding), so the cause is logged first. */
	private static final int FIRST = 0;

	private final OperationEventService events;
	private final OperationBroadcaster broadcaster;
	private final OperationRepository operations;

	/** The alarms whose escalation is logged already: one that goes up and down again is a single event. */
	private final Set<Escalation> escalated = ConcurrentHashMap.newKeySet();

	public OperationEventRecorder(OperationEventService events, OperationBroadcaster broadcaster,
			OperationRepository operations) {
		this.events = events;
		this.broadcaster = broadcaster;
		this.operations = operations;
	}

	// --- Commands ------------------------------------------------------------------------

	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onCommandIssued(CommandIssuedEvent event) {
		safely(event, () -> {
			CommandDto command = event.command();
			if (isSystem(command)) {
				return; // the core's upkeep: only a failure is the operator's business (onCommandCompleted)
			}
			OperationCommandScope.current().or(() -> events.runningOperationOf(command.droneId()))
					.ifPresent(operation -> add(operation, OperationEventType.COMMAND, command.droneId(),
							command.id().toString(), OperationEventSummary.issued(command)));
		});
	}

	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onCommandCompleted(CommandCompletedEvent event) {
		safely(event, () -> {
			CommandDto command = event.command();
			OperationEventSeverity severity = OperationEventSeverity.of(command.status());
			if (isSystem(command) && severity != OperationEventSeverity.ERROR) {
				return;
			}
			// A failed system command was not logged when issued: it goes to the drone's running operation.
			events.operationOf(command.id()).or(() -> events.runningOperationOf(command.droneId()))
					.ifPresent(operation -> add(operation, OperationEventType.COMMAND_RESULT, severity,
							command.droneId(), command.id().toString(), OperationEventSummary.completed(command)));
		});
	}

	/** A command of the core's own upkeep (the fence sync), sent over and over without anyone asking. */
	private static boolean isSystem(CommandDto command) {
		return CommandService.SYSTEM.equals(command.issuedBy());
	}

	// --- Alarms --------------------------------------------------------------------------

	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onAlarmRaised(AlarmService.AlarmRaisedEvent event) {
		safely(event, () -> {
			AlarmDto alarm = event.alarm();
			// The event also tells about a changed severity; updatedAt equals raisedAt until then.
			if (alarm.updatedAt().equals(alarm.raisedAt())) {
				addAlarm(alarm, OperationEventSummary.raised(alarm));
			} else if (alarm.severity() == AlarmSeverity.CRITICAL) {
				addEscalation(alarm);
			}
		});
	}

	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onAlarmAcknowledged(AlarmService.AlarmAcknowledgedEvent event) {
		safely(event, () -> addAlarm(event.alarm(), OperationEventSummary.acknowledged(event.alarm())));
	}

	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onAlarmCleared(AlarmService.AlarmClearedEvent event) {
		safely(event, () -> {
			AlarmDto alarm = event.alarm();
			escalated.removeIf(escalation -> escalation.alarmId() == alarm.id());
			addAlarm(alarm, OperationEventSummary.cleared(alarm));
		});
	}

	// --- The operation itself ------------------------------------------------------------

	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onOperationChanged(OperationChangedEvent event) {
		safely(event, () -> {
			OperationDto operation = event.operation();
			Integer droneId = event.droneId();
			switch (event.change()) {
				case STATUS_CHANGED -> add(operation.id(), OperationEventType.STATUS_CHANGED, null, null,
						OperationEventSummary.status(event.action()));
				case DRONE_JOINED -> add(operation.id(), OperationEventType.DRONE_JOINED, droneId, null,
						OperationEventSummary.joined(member(operation, droneId)));
				case DRONE_LEFT -> add(operation.id(), OperationEventType.DRONE_LEFT, droneId, null,
						OperationEventSummary.left(droneId));
				case CREATED, EDITED, DELETED -> {
					// Only broadcast (OperationBroadcaster).
				}
			}
		});
	}

	/** What was sent is logged by onCommandIssued; this adds the drones nothing was sent to. */
	@Order(FIRST)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onDroneResult(OperationDroneResultEvent event) {
		OperationDroneResultDto result = event.result();
		if (result.outcome() == Outcome.SENT) {
			return;
		}
		safely(event, () -> add(event.operationId(), OperationEventType.COMMAND_RESULT,
				OperationEventSeverity.of(result.outcome()), result.droneId(), null, OperationEventSummary.notSent(result)));
	}

	/** The operations go on after a restart, but no command is sent by itself; the log tells about the gap. */
	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		safely("restart", () -> {
			for (OperationStatus status : OperationRules.RUNNING) {
				for (OperationEntity operation : operations.findByStatusOrderByIdAsc(status)) {
					add(operation.getId(), OperationEventType.NOTE, null, null, OperationEventSummary.RESTARTED);
				}
			}
		});
	}

	// --- Helpers -------------------------------------------------------------------------

	private void addAlarm(AlarmDto alarm, String summary) {
		events.runningOperationOf(alarm.droneId()).ifPresent(operation -> add(operation, OperationEventType.ALARM,
				alarm.droneId(), alarm.id().toString(), summary));
	}

	private void addEscalation(AlarmDto alarm) {
		events.runningOperationOf(alarm.droneId()).ifPresent(operation -> {
			Escalation escalation = new Escalation(operation, alarm.id());
			if (!escalated.contains(escalation)) {
				add(operation, OperationEventType.ALARM, alarm.droneId(), alarm.id().toString(),
						OperationEventSummary.escalated(alarm));
				escalated.add(escalation);
			}
		});
	}

	private void add(long operationId, OperationEventType type, Integer droneId, String refId, String summary) {
		add(operationId, type, OperationEventSeverity.INFO, droneId, refId, summary);
	}

	private void add(long operationId, OperationEventType type, OperationEventSeverity severity, Integer droneId,
			String refId, String summary) {
		broadcaster.send(events.add(operationId, type, severity, droneId, refId, summary));
	}

	private static OperationDroneDto member(OperationDto operation, int droneId) {
		return operation.drones().stream().filter(drone -> drone.droneId() == droneId).findFirst().orElseThrow();
	}

	private static void safely(Object event, Runnable action) {
		try {
			action.run();
		} catch (RuntimeException e) {
			log.error("Could not write to the operation log: {}", event, e);
		}
	}

	private record Escalation(long operationId, long alarmId) {
	}

}
