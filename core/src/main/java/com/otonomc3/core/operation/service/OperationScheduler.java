package com.otonomc3.core.operation.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Looks after the approved operations with a planned start time. It keeps no state of its own: what waits is in the
 * database, so a restart loses nothing (a window that closed meanwhile is marked MISSED on the first tick).
 */
@Slf4j
@Component
public class OperationScheduler {

	static final String READY = "Uçuş öncesi kontrol geçti; BAŞLAT onayı bekleniyor";
	static final String AUTO_STARTING = "Uçuş öncesi kontrol geçti; otomatik başlatılıyor";
	static final String BLOCKED = "Uçuş öncesi kontrol geçmedi: ";
	static final String MISSED = "Planlanan başlangıç zamanı geçti; operasyon başlatılmadı";

	private final OperationRepository operations;
	private final OperationService service;
	private final OperationCommandService commands;
	private final PreflightCheck preflight;
	private final Clock clock;

	public OperationScheduler(OperationRepository operations, OperationService service,
			OperationCommandService commands, PreflightCheck preflight, Clock clock) {
		this.operations = operations;
		this.service = service;
		this.commands = commands;
		this.preflight = preflight;
		this.clock = clock;
	}

	@Scheduled(fixedDelayString = "${otonom.operation.schedule-interval:1s}")
	public void tick() {
		for (OperationEntity operation : operations.findByStatusOrderByIdAsc(OperationStatus.ONAYLANDI)) {
			try {
				look(operation);
			} catch (RuntimeException e) {
				log.warn("Scheduled operation {} could not be looked after: {}", operation.getId(), e.toString());
			}
		}
	}

	private void look(OperationEntity operation) {
		Instant planned = operation.getPlannedStartAt();
		Instant now = clock.instant();
		if (planned == null || operation.getScheduleState() == ScheduleState.MISSED || now.isBefore(planned)) {
			return;
		}
		long id = operation.getId();
		if (now.isAfter(operation.getStartDeadlineAt())) {
			service.recordSchedule(id, ScheduleState.MISSED, List.of(), OperationEventSeverity.WARN, MISSED);
			return;
		}
		List<String> failures = preflight.failures(id);
		if (!failures.isEmpty()) {
			service.recordSchedule(id, ScheduleState.BLOCKED, failures, OperationEventSeverity.WARN,
					BLOCKED + String.join("; ", failures));
			return;
		}
		service.recordSchedule(id, ScheduleState.READY, List.of(), OperationEventSeverity.INFO,
				operation.isAutoStart() ? AUTO_STARTING : READY);
		if (operation.isAutoStart()) {
			commands.start(id);
		}
	}

}
