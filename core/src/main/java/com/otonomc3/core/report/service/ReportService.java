package com.otonomc3.core.report.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.otonomc3.core.command.service.CommandDetailTranslator;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.service.OperationService;
import com.otonomc3.core.operation.service.OperationStatus;
import com.otonomc3.core.replay.dto.ReplayDroneDto;
import com.otonomc3.core.replay.dto.ReplayDto;
import com.otonomc3.core.replay.dto.ReplayIntervalDto;
import com.otonomc3.core.replay.service.ReplayService;
import com.otonomc3.core.report.dto.ReportDto;
import com.otonomc3.core.report.persistence.ReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The report of an ended operation: its window, its drones' times in it and its pauses are the replay's; the
 * numbers are read from the recorded telemetry, alarms, commands and log.
 */
@Service
public class ReportService {

	private final OperationService operations;
	private final ReplayService replays;
	private final ReportRepository repository;

	public ReportService(OperationService operations, ReplayService replays, ReportRepository repository) {
		this.operations = operations;
		this.replays = replays;
		this.repository = repository;
	}

	/** @throws ReportNotAvailableException while the operation has not ended */
	@Transactional(readOnly = true)
	public ReportDto report(long operationId) {
		OperationDto operation = operations.find(operationId);
		if (operation.status() != OperationStatus.COMPLETED && operation.status() != OperationStatus.ABORTED) {
			throw new ReportNotAvailableException(operationId);
		}
		ReplayDto replay = replays.replay(operationId);
		long paused = replay.pauses().stream()
				.mapToLong(p -> Duration.between(p.from(), p.to()).toMillis()).sum() / 1000;
		List<ReportDto.Command> commands = repository.commands(operationId).stream()
				.map(c -> new ReportDto.Command(c.issuedAt(), c.droneId(), c.type(),
						CommandDetailTranslator.status(c.status()), CommandDetailTranslator.translate(c.detail()),
						c.issuedBy()))
				.toList();
		return new ReportDto(operationId, operation.name(), operation.objective(), operation.status(),
				replay.from(), replay.to(), Duration.between(replay.from(), replay.to()).toSeconds(), paused,
				operation.schedule().plannedStartAt(), operation.schedule().autoStart(), operation.approval(),
				replay.drones().stream().map(d -> drone(d, replay.to())).toList(), repository.alarms(operationId),
				commands, repository.timeline(operationId));
	}

	private ReportDto.Drone drone(ReplayDroneDto drone, Instant end) {
		double distance = 0;
		long samples = 0;
		Double maxRel = null;
		Double maxMsl = null;
		Integer first = null;
		Integer last = null;
		Integer used = null;
		List<ReportRepository.Flight> flights = new ArrayList<>();
		for (ReplayIntervalDto interval : drone.intervals()) {
			// Intervals include their end, the query does not.
			flights.add(repository.flight(drone.droneId(), interval.from(),
					interval.to().equals(end) ? end.plusMillis(1) : interval.to()));
		}
		for (ReportRepository.Flight flight : flights) {
			distance += flight.distanceM();
			samples += flight.samples();
			maxRel = max(maxRel, flight.maxAltRelM());
			maxMsl = max(maxMsl, flight.maxAltMslM());
			if (flight.firstBattery() != null) {
				first = first == null ? flight.firstBattery() : first;
				last = flight.lastBattery();
				used = (used == null ? 0 : used) + Math.max(0, flight.firstBattery() - flight.lastBattery());
			}
		}
		return new ReportDto.Drone(drone.droneId(), samples == 0 ? null : distance, maxRel, maxMsl, first, last, used);
	}

	private static Double max(Double a, Double b) {
		if (a == null) {
			return b;
		}
		return b == null ? a : Double.valueOf(Math.max(a, b));
	}

}
