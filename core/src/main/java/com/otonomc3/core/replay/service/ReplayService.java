package com.otonomc3.core.replay.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.otonomc3.core.config.ReplayProperties;
import com.otonomc3.core.geofence.mapper.GeofenceMapper;
import com.otonomc3.core.geofence.persistence.GeofenceEntity;
import com.otonomc3.core.geofence.persistence.GeofenceRepository;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationRepository;
import com.otonomc3.core.operation.service.OperationEventType;
import com.otonomc3.core.operation.service.OperationNotFoundException;
import com.otonomc3.core.operation.service.OperationStatus;
import com.otonomc3.core.replay.dto.ReplayDroneDto;
import com.otonomc3.core.replay.dto.ReplayDroneTrackDto;
import com.otonomc3.core.replay.dto.ReplayDto;
import com.otonomc3.core.replay.dto.ReplayHomeDto;
import com.otonomc3.core.replay.dto.ReplayIntervalDto;
import com.otonomc3.core.replay.dto.ReplayRouteDto;
import com.otonomc3.core.replay.dto.ReplayTrackDto;
import com.otonomc3.core.replay.dto.ReplayZoneDto;
import com.otonomc3.core.replay.persistence.ReplayRepository;
import com.otonomc3.core.replay.persistence.ReplayRepository.AlarmRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.EventRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.SampleRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * The flight replay of an operation (docs/design/3d-gorunum.md, section 3): read only, keeps no state and
 * sends nothing, so a replay cannot mix with the live view or reach a drone.
 */
@Service
public class ReplayService {

	private final OperationRepository operations;
	private final ReplayRepository repository;
	private final GeofenceRepository geofences;
	private final GeofenceMapper geofenceMapper;
	private final ReplayProperties properties;
	private final JsonMapper jsonMapper;
	private final Clock clock;

	public ReplayService(OperationRepository operations, ReplayRepository repository, GeofenceRepository geofences,
			GeofenceMapper geofenceMapper, ReplayProperties properties, JsonMapper jsonMapper, Clock clock) {
		this.operations = operations;
		this.repository = repository;
		this.geofences = geofences;
		this.geofenceMapper = geofenceMapper;
		this.properties = properties;
		this.jsonMapper = jsonMapper;
		this.clock = clock;
	}

	/** The replay window of an operation and the operation itself. */
	record Window(OperationEntity operation, Instant from, Instant to, boolean ongoing) {
	}

	@Transactional(readOnly = true)
	public ReplayDto replay(long operationId) {
		Window window = window(operationId);
		Instant from = window.from();
		Instant to = window.to();
		List<EventRow> events = repository.events(operationId);

		Map<Integer, List<ReplayIntervalDto>> membership = ReplayTimeline.membership(events,
				repository.members(operationId), from, to);

		List<Long> alarmIds = events.stream()
				.filter(event -> event.type() == OperationEventType.ALARM)
				.map(ReplayTimeline::alarmId)
				.filter(id -> id != null)
				.distinct()
				.toList();
		Map<Long, AlarmRow> alarms = repository.alarms(alarmIds).stream()
				.collect(Collectors.toMap(AlarmRow::id, Function.identity()));

		List<ReplayRouteDto> routes = new ArrayList<>();
		List<ReplayHomeDto> homes = new ArrayList<>();
		for (int droneId : membership.keySet()) {
			routes.addAll(ReplayTimeline.routes(droneId,
					repository.acceptedCommands(droneId, ReplayTimeline.MOVEMENT_TYPES, to), from, to, jsonMapper));
			repository.homes(droneId, from, to).forEach(home -> homes.add(
					new ReplayHomeDto(droneId, home.ts(), home.lat(), home.lon(), home.altMsl(), home.rtlAltitudeM())));
		}

		List<ReplayDroneDto> drones = membership.entrySet().stream()
				.map(entry -> new ReplayDroneDto(entry.getKey(), List.copyOf(entry.getValue())))
				.toList();
		OperationEntity operation = window.operation();
		return new ReplayDto(operation.getId(), operation.getName(), operation.getStatus(), from, to,
				window.ongoing(), properties.allowedHz(), properties.maxSamples(), drones,
				ReplayTimeline.pauses(events, from, to), ReplayTimeline.markers(events, alarms, from, to), routes,
				homes, geofences.findWithin(from, to).stream().map(this::zone).toList());
	}

	private ReplayZoneDto zone(GeofenceEntity zone) {
		return new ReplayZoneDto(zone.getId(), zone.getName(), zone.getKind(), zone.getSource(),
				geofenceMapper.toGeoJson(zone.getArea()), zone.isActive(), zone.getCreatedAt(), zone.getDeletedAt(),
				zone.getValidFrom(), zone.getValidUntil(), zone.getFloorM(), zone.getCeilingM(), zone.getAltitudeRef());
	}

	/**
	 * The drones' samples within [from, to) (each defaulting to the replay's window and clipped to it), at
	 * {@code hz} (defaulting to otonom.replay.default-hz), only while each drone was in the operation.
	 *
	 * @throws InvalidReplayQueryException when hz is not allowed, from is not before to, the window does not meet
	 *                                     the operation's, or it would give more than otonom.replay.max-samples
	 */
	@Transactional(readOnly = true)
	public ReplayTrackDto track(long operationId, Instant requestedFrom, Instant requestedTo, Double requestedHz) {
		double hz = requestedHz == null ? properties.defaultHz() : requestedHz;
		if (properties.allowedHz().stream().noneMatch(allowed -> Math.abs(allowed - hz) < 1e-9)) {
			throw new InvalidReplayQueryException("hz " + ReplayFormat.hz(hz) + " olamaz; izin verilenler: "
					+ properties.allowedHz().stream().map(ReplayFormat::hz).collect(Collectors.joining(", ")));
		}
		Window window = window(operationId);
		Instant from = requestedFrom == null ? window.from() : requestedFrom;
		Instant to = requestedTo == null ? window.to() : requestedTo;
		if (!from.isBefore(to)) {
			throw new InvalidReplayQueryException("from, to'dan önce olmalı");
		}
		if (from.isBefore(window.from())) {
			from = window.from();
		}
		if (to.isAfter(window.to())) {
			to = window.to();
		}
		if (!from.isBefore(to)) {
			throw new InvalidReplayQueryException("Aralık operasyonun tekrar penceresinin ("
					+ window.from() + " – " + window.to() + ") dışında");
		}

		Map<Integer, List<ReplayIntervalDto>> membership = ReplayTimeline.membership(
				repository.events(operationId), repository.members(operationId), from, to);
		checkBudget(membership, hz);

		long stepMillis = Math.round(1000 / hz);
		Map<String, Integer> modes = new LinkedHashMap<>();
		List<ReplayDroneTrackDto> drones = new ArrayList<>();
		for (Map.Entry<Integer, List<ReplayIntervalDto>> entry : membership.entrySet()) {
			List<SampleRow> samples = new ArrayList<>();
			for (ReplayIntervalDto interval : entry.getValue()) {
				// Intervals are inclusive, the track is half open: an interval ending at `to` ends just before it.
				Instant end = interval.to().equals(to) ? to : interval.to().plusMillis(1);
				samples.addAll(repository.samples(entry.getKey(), interval.from(), end, window.from(), stepMillis));
			}
			if (!samples.isEmpty()) {
				drones.add(ReplayFormat.columns(entry.getKey(), samples, from, modes));
			}
		}
		return new ReplayTrackDto(from, to, hz, List.copyOf(modes.keySet()), drones);
	}

	private void checkBudget(Map<Integer, List<ReplayIntervalDto>> membership, double hz) {
		double seconds = membership.values().stream().flatMap(List::stream)
				.mapToDouble(interval -> Duration.between(interval.from(), interval.to()).toMillis() / 1000.0)
				.sum();
		long samples = (long) Math.ceil(seconds * hz);
		if (samples > properties.maxSamples()) {
			int droneCount = Math.max(1, membership.size());
			long maxMinutes = (long) Math.floor(properties.maxSamples() / (hz * droneCount) / 60);
			throw new InvalidReplayQueryException("Aralık çok uzun: " + ReplayFormat.hz(hz) + "'de " + droneCount
					+ " İHA için en fazla " + maxMinutes + " dk istenebilir (yaklaşık " + samples + " örnek, sınır "
					+ properties.maxSamples() + ")");
		}
	}

	Window window(long operationId) {
		OperationEntity operation = operations.findById(operationId)
				.orElseThrow(() -> new OperationNotFoundException(operationId));
		if (operation.getStartedAt() == null) {
			throw new ReplayNotAvailableException(operationId);
		}
		Instant from = operation.getStartedAt();
		boolean ongoing = operation.getEndedAt() == null
				&& (operation.getStatus() == OperationStatus.ACTIVE || operation.getStatus() == OperationStatus.PAUSED);
		Instant to;
		if (operation.getEndedAt() != null) {
			to = operation.getEndedAt();
		} else {
			to = clock.instant().minus(properties.liveMargin());
		}
		if (to.isBefore(from)) {
			to = from;
		}
		return new Window(operation, from, to, ongoing);
	}

}
