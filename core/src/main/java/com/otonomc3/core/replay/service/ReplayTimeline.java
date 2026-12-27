package com.otonomc3.core.replay.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.service.OperationAction;
import com.otonomc3.core.operation.service.OperationEventKinds;
import com.otonomc3.core.operation.service.OperationEventKinds.AlarmEvent;
import com.otonomc3.core.operation.service.OperationEventKinds.AlarmEventKind;
import com.otonomc3.core.operation.service.OperationEventType;
import com.otonomc3.core.replay.dto.ReplayIntervalDto;
import com.otonomc3.core.replay.dto.ReplayMarkerDto;
import com.otonomc3.core.replay.dto.ReplayMarkerType;
import com.otonomc3.core.replay.dto.ReplayRouteDto;
import com.otonomc3.core.replay.persistence.ReplayRepository.AlarmRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.CommandRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.EventRow;
import com.otonomc3.core.replay.persistence.ReplayRepository.MemberRow;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the replay derives from the stored records, without the database: who was in the operation when, its
 * pauses, the timeline markers and the routes the drones flew. Every result is clipped to the replay's window.
 */
@Slf4j
final class ReplayTimeline {

	/**
	 * A log row is written a moment after what it tells (after the commit): a row this close outside the window
	 * still belongs to it, e.g. "Operasyon tamamlandı" a few milliseconds after ended_at. Its marker is put on
	 * the window's edge.
	 */
	static final Duration EVENT_SLACK = Duration.ofSeconds(5);

	/** The commands that give a drone a route (GOTO as a one point route). */
	static final Set<CommandType> ROUTE_TYPES = Set.of(CommandType.GOTO, CommandType.ROUTE, CommandType.MISSION_UPLOAD);

	/** Every command that ends the route flown before it; RESUME_MISSION brings the last mission back. */
	static final Set<CommandType> MOVEMENT_TYPES = Set.of(CommandType.GOTO, CommandType.ROUTE,
			CommandType.MISSION_UPLOAD, CommandType.RESUME_MISSION, CommandType.RTL, CommandType.LOITER,
			CommandType.LAND, CommandType.TAKEOFF, CommandType.DISARM);

	private ReplayTimeline() {
	}

	// --- Membership ----------------------------------------------------------------------

	/**
	 * When each drone was in the operation, from its DRONE_JOINED / DRONE_LEFT rows. A drone still in it
	 * without a DRONE_JOINED row (added before the log existed) counts from the start; a DRONE_LEFT row
	 * without a DRONE_JOINED before it, likewise. Sorted by drone id.
	 */
	static Map<Integer, List<ReplayIntervalDto>> membership(List<EventRow> events, List<MemberRow> members,
			Instant from, Instant to) {
		Map<Integer, List<ReplayIntervalDto>> result = new TreeMap<>();
		Map<Integer, Instant> open = new LinkedHashMap<>();
		Set<Integer> seen = new HashSet<>();
		for (EventRow event : events) {
			if (event.droneId() == null) {
				continue;
			}
			int droneId = event.droneId();
			if (event.type() == OperationEventType.DRONE_JOINED) {
				open.putIfAbsent(droneId, event.at());
				seen.add(droneId);
			} else if (event.type() == OperationEventType.DRONE_LEFT) {
				Instant start = open.remove(droneId);
				if (start == null && !seen.contains(droneId)) {
					start = from;
				}
				seen.add(droneId);
				if (start != null) {
					add(result, droneId, start, event.at(), from, to);
				}
			}
		}
		open.forEach((droneId, start) -> add(result, droneId, start, to, from, to));
		for (MemberRow member : members) {
			if (!seen.contains(member.droneId())) {
				add(result, member.droneId(), from, to, from, to);
			}
		}
		return result;
	}

	private static void add(Map<Integer, List<ReplayIntervalDto>> result, int droneId, Instant start, Instant end,
			Instant from, Instant to) {
		clip(start, end, from, to).ifPresent(interval -> result.computeIfAbsent(droneId, id -> new ArrayList<>())
				.add(interval));
	}

	// --- Pauses --------------------------------------------------------------------------

	/** The operation's PAUSE ... RESUME / COMPLETE / ABORT intervals; an open pause lasts to the window's end. */
	static List<ReplayIntervalDto> pauses(List<EventRow> events, Instant from, Instant to) {
		List<ReplayIntervalDto> result = new ArrayList<>();
		Instant paused = null;
		for (EventRow event : events) {
			if (event.type() != OperationEventType.STATUS_CHANGED) {
				continue;
			}
			Optional<OperationAction> action = OperationEventKinds.status(event.summary());
			if (action.isEmpty()) {
				continue;
			}
			if (action.get() == OperationAction.PAUSE) {
				if (paused == null) {
					paused = event.at();
				}
			} else if (paused != null) {
				clip(paused, event.at(), from, to).ifPresent(result::add);
				paused = null;
			}
		}
		if (paused != null) {
			clip(paused, to, from, to).ifPresent(result::add);
		}
		return result;
	}

	// --- Markers -------------------------------------------------------------------------

	/**
	 * The ALARM and STATUS_CHANGED rows within the window (and EVENT_SLACK), oldest first.
	 *
	 * <p>The severity a pair's "raised" row does not tell is WARNING when the same alarm was escalated later in
	 * this log, else the alarm's stored severity.
	 */
	static List<ReplayMarkerDto> markers(List<EventRow> events, Map<Long, AlarmRow> alarms, Instant from,
			Instant to) {
		Set<Long> escalated = new HashSet<>();
		for (EventRow event : events) {
			if (event.type() == OperationEventType.ALARM) {
				Long alarmId = alarmId(event);
				OperationEventKinds.alarm(event.summary())
						.filter(kind -> kind.kind() == AlarmEventKind.ESCALATED && alarmId != null)
						.ifPresent(kind -> escalated.add(alarmId));
			}
		}

		List<ReplayMarkerDto> result = new ArrayList<>();
		for (EventRow event : events) {
			if (event.at().isBefore(from.minus(EVENT_SLACK)) || event.at().isAfter(to.plus(EVENT_SLACK))) {
				continue;
			}
			Instant at = event.at().isBefore(from) ? from : event.at().isAfter(to) ? to : event.at();
			if (event.type() == OperationEventType.ALARM) {
				result.add(alarmMarker(event, at, alarms, escalated));
			} else if (event.type() == OperationEventType.STATUS_CHANGED) {
				OperationEventKinds.status(event.summary()).filter(action -> statusType(action) != null)
						.ifPresent(action -> result.add(new ReplayMarkerDto(at, statusType(action), null, null, null,
								null, null, event.summary())));
			}
		}
		return result;
	}

	private static ReplayMarkerDto alarmMarker(EventRow event, Instant at, Map<Long, AlarmRow> alarms,
			Set<Long> escalated) {
		Long alarmId = alarmId(event);
		AlarmRow alarm = alarmId == null ? null : alarms.get(alarmId);
		Optional<AlarmEvent> kind = OperationEventKinds.alarm(event.summary());
		ReplayMarkerType type = kind.map(k -> switch (k.kind()) {
			case RAISED -> ReplayMarkerType.ALARM_RAISED;
			case ESCALATED -> ReplayMarkerType.ALARM_ESCALATED;
			case ACKNOWLEDGED -> ReplayMarkerType.ALARM_ACKNOWLEDGED;
			case CLEARED -> ReplayMarkerType.ALARM_CLEARED;
		}).orElse(ReplayMarkerType.ALARM);

		AlarmSeverity severity = kind.map(AlarmEvent::severity).orElse(null);
		if (severity == null && type == ReplayMarkerType.ALARM_RAISED) {
			severity = escalated.contains(alarmId) ? AlarmSeverity.WARNING : alarm == null ? null : alarm.severity();
		}
		if (type == ReplayMarkerType.ALARM && alarm != null) {
			severity = alarm.severity();
		}

		Integer droneId = alarm != null ? Integer.valueOf(alarm.droneId()) : event.droneId();
		return new ReplayMarkerDto(at, type, severity, droneId, alarm == null ? null : alarm.peerDroneId(), alarmId,
				alarm == null ? null : alarm.type(), event.summary());
	}

	/** The ALARM row's alarm id; null when its ref_id is not a number. */
	static Long alarmId(EventRow event) {
		if (event.refId() == null) {
			return null;
		}
		try {
			return Long.valueOf(event.refId());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static ReplayMarkerType statusType(OperationAction action) {
		return switch (action) {
			case START -> ReplayMarkerType.STARTED;
			case PAUSE -> ReplayMarkerType.PAUSED;
			case RESUME -> ReplayMarkerType.RESUMED;
			case COMPLETE -> ReplayMarkerType.COMPLETED;
			case ABORT -> ReplayMarkerType.ABORTED;
			// Before the flight: not on the timeline.
			case SUBMIT, APPROVE, REJECT -> null;
		};
	}

	// --- Routes --------------------------------------------------------------------------

	/**
	 * The routes one drone flew within the window, from its accepted movement commands (MOVEMENT_TYPES, any
	 * order). A route lasts from its command taking effect until the next movement command; RESUME_MISSION
	 * brings back the last MISSION_UPLOAD. The waypoints come from the command's params, the copy uploaded
	 * then (the mission itself may have been edited since).
	 */
	static List<ReplayRouteDto> routes(int droneId, List<CommandRow> commands, Instant from, Instant to,
			JsonMapper jsonMapper) {
		List<CommandRow> ordered = commands.stream().sorted(Comparator.comparing(CommandRow::effectiveAt)).toList();
		List<ReplayRouteDto> result = new ArrayList<>();
		Route current = null;
		Route lastMission = null;
		for (CommandRow command : ordered) {
			Instant at = command.effectiveAt();
			if (at.isAfter(to)) {
				break;
			}
			if (current != null) {
				current.end(at, from, to).ifPresent(result::add);
				current = null;
			}
			if (ROUTE_TYPES.contains(command.type())) {
				current = Route.of(droneId, command, at, jsonMapper);
				if (current != null && command.type() == CommandType.MISSION_UPLOAD) {
					lastMission = current;
				}
			} else if (command.type() == CommandType.RESUME_MISSION && lastMission != null) {
				current = lastMission.from(at);
			}
		}
		if (current != null) {
			current.end(to, from, to).ifPresent(result::add);
		}
		return result;
	}

	private record Route(int droneId, CommandRow command, Instant start, String altFrame, boolean loop,
			List<List<Double>> waypoints) {

		/** Null, after logging, when the params cannot be read. */
		static Route of(int droneId, CommandRow command, Instant start, JsonMapper jsonMapper) {
			try {
				JsonNode params = jsonMapper.readTree(command.params());
				String altFrame = params.path("altFrame").isString() ? params.get("altFrame").asString() : "RELATIVE";
				List<List<Double>> waypoints = new ArrayList<>();
				if (command.type() == CommandType.GOTO) {
					waypoints.add(List.of(params.get("lat").asDouble(), params.get("lon").asDouble(),
							params.get("alt").asDouble()));
				} else {
					for (JsonNode point : params.path("waypoints")) {
						waypoints.add(List.of(point.get(0).asDouble(), point.get(1).asDouble(),
								point.get(2).asDouble()));
					}
				}
				if (waypoints.isEmpty()) {
					return null;
				}
				return new Route(droneId, command, start, altFrame, params.path("loop").asBoolean(false),
						List.copyOf(waypoints));
			} catch (JacksonException | NullPointerException e) {
				log.warn("Replay: skipping the route of command {} ({}): unreadable params", command.id(),
						command.type());
				return null;
			}
		}

		Route from(Instant at) {
			return new Route(droneId, command, at, altFrame, loop, waypoints);
		}

		Optional<ReplayRouteDto> end(Instant end, Instant from, Instant to) {
			return clip(start, end, from, to).map(interval -> new ReplayRouteDto(droneId, interval.from(),
					interval.to(), command.id(), command.type(), altFrame, loop, waypoints));
		}

	}

	// --- Helpers -------------------------------------------------------------------------

	/** [start, end] within [from, to]; empty when they do not meet. */
	static Optional<ReplayIntervalDto> clip(Instant start, Instant end, Instant from, Instant to) {
		Instant a = start.isBefore(from) ? from : start;
		Instant b = end.isAfter(to) ? to : end;
		return a.isAfter(b) ? Optional.empty() : Optional.of(new ReplayIntervalDto(a, b));
	}

}
