package com.otonomc3.core.alarm.rule;

import static com.otonomc3.core.alarm.AlarmTestData.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.service.AlarmEngine;
import com.otonomc3.core.alarm.service.AlarmService;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.service.ConflictDetector;
import com.otonomc3.core.conflict.service.ConflictService;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.geofence.service.GeofenceChecker;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * The SITL flight of 2026-12-26 22:47-22:51 (local time) replayed through the real alarm engine, once a second as the
 * engine saw it (src/test/resources/conflict/sitl-2026-12-26-2247.csv; docs/design/carpisma-uyarisi.md, 3.6 and 8.1).
 *
 * <p>What happened: IHA-3 reached its GOTO target and began to circle it while IHA-2 flew north through that circle
 * (closest 35 m at 19:48:08-09 UTC); the straight-line prediction only raised alarm 5903 at 19:48:02.8, 5 s before.
 * Then both circled their own GOTO targets next to each other, never nearer than 159 m, and the straight-line
 * prediction along the tangent raised the false alarm 5904 at 19:48:40.8 ("21 sn içinde 71 m"). At 19:50:10.8 both
 * circled their homes in RTL at the same 100 m and came within 148 m: alarm 5905, inside the warn cylinder.
 */
class CollisionReplayTest {

	private static final String RECORDING = "/conflict/sitl-2026-12-26-2247.csv";
	private static final UUID SESSION = UUID.fromString("2d1f5c3a-7b8e-4f60-9a1d-3c5e7f9b2a40");
	private static final DronePair PAIR = new DronePair(2, 3);
	/** The real alarms of the pair, raised by the straight-line prediction. */
	private static final Instant ALARM_5903 = Instant.parse("2026-12-26T19:48:02.823Z");
	private static final Instant ALARM_5904 = Instant.parse("2026-12-26T19:48:40.823Z");
	private static final Instant ALARM_5905 = Instant.parse("2026-12-26T19:50:10.823Z");
	/** When IHA-2 passed closest to IHA-3 (35 m, the same altitude), by the 10 Hz telemetry. */
	private static final Instant CLOSEST_PASS = Instant.parse("2026-12-26T19:48:08.500Z");

	/** The landing of 2026-12-27: the alarm 15756 was raised at 16:39:07.967 UTC (3.8). */
	private static final String LANDING = "/conflict/sitl-2026-12-27-1939.csv";
	private static final Instant ALARM_15756 = Instant.parse("2026-12-27T16:39:07.967Z");

	private static Map<Instant, List<DroneLiveState>> evaluations;
	private static Map<Instant, List<DroneLiveState>> landing;

	@BeforeAll
	static void readRecordings() throws IOException {
		evaluations = read(RECORDING);
		landing = read(LANDING);
	}

	private static Map<Instant, List<DroneLiveState>> read(String recording) throws IOException {
		Map<Instant, List<DroneLiveState>> result = new LinkedHashMap<>();
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(
				CollisionReplayTest.class.getResourceAsStream(recording), StandardCharsets.UTF_8))) {
			long seq = 0;
			String line;
			while ((line = reader.readLine()) != null) {
				if (line.startsWith("#") || line.startsWith("eval,")) {
					continue;
				}
				String[] f = line.split(",");
				Instant eval = Instant.parse(f[0]);
				Instant received = Instant.parse(f[3]);
				Duration age = Duration.between(received, eval);
				TelemetryMessageDto message = new TelemetryMessageDto(2, SESSION, Integer.parseInt(f[1]), ++seq,
						Instant.parse(f[2]),
						new TelemetryMessageDto.Position(d(f[4]), d(f[5]), d(f[6]), d(f[7]), d(f[8])),
						new TelemetryMessageDto.Velocity(d(f[9]), null, d(f[10]), d(f[11]), d(f[12]), d(f[13])),
						new TelemetryMessageDto.Battery(80, 15.8), new TelemetryMessageDto.Gps(3, 12),
						new TelemetryMessageDto.Status(f[14], "t".equals(f[15]), null, null), null, null, null, null);
				LinkStatus link = age.compareTo(Duration.ofSeconds(3)) < 0 ? LinkStatus.ONLINE
						: age.compareTo(Duration.ofSeconds(10)) <= 0 ? LinkStatus.STALE : LinkStatus.LOST;
				result.computeIfAbsent(eval, key -> new ArrayList<>())
						.add(new DroneLiveState(message, received, age, link));
			}
		}
		return result;
	}

	/** From the first warning of the pass to the end of the circling side by side (both went to RTL at 19:48:50). */
	private static final Instant CIRCLING_END = Instant.parse("2026-12-26T19:49:50Z");

	@Test
	void theStraightLinePredictionGivesTheAlarmsOfThatEvening() {
		// As the core was that evening: straight lines only, CRITICAL down to WARNING after 5 s (now critical-hold).
		List<Event> events = replay(ConflictProperties.defaults().withTurnPrediction(false)
				.withCriticalHold(Duration.ofSeconds(5)));

		// The harness is faithful: 5903 at the same evaluation, the false alarm 5904 one evaluation later (the
		// replayed velocities are differences of the stored positions, not the EKF's vn/ve). 5905 is not raised: the
		// pair came to 148 m that evening and to 150.9 m in the replay, at the warn radius itself.
		List<Event> raised = events.stream().filter(event -> event.kind() == Kind.RAISED).toList();
		assertThat(raised).extracting(Event::at).containsExactly(ALARM_5903, ALARM_5904.plusSeconds(1));
		assertThat(raised).allMatch(event -> event.pair().equals(PAIR) && event.severity() == AlarmSeverity.WARNING);
		// 5904 was a straight line along the tangent of two circles: "about 20 s, about 70 m", then even CRITICAL.
		assertThat(raised.get(1).message()).matches("2[01] sn içinde (6\\d|7\\d) m yatay.*");
		assertThat(events).anyMatch(event -> event.kind() == Kind.CRITICAL && event.at().isAfter(ALARM_5904));
	}

	@Test
	void theTurnPredictionWarnsEarlierOfThePassAndRaisesNoFalseAlarm() {
		List<Event> events = replay(ConflictProperties.defaults());

		// The pass: IHA-3's turn towards its GOTO target, carried on along its arc, points at IHA-2 24.7 s before the
		// pass (the straight line: 5.7 s), and it is CRITICAL at once.
		Event first = events.get(0);
		assertThat(first.kind()).isEqualTo(Kind.RAISED);
		assertThat(first.pair()).isEqualTo(PAIR);
		assertThat(first.severity()).isEqualTo(AlarmSeverity.CRITICAL);
		assertThat(first.at()).isBefore(ALARM_5903);
		assertThat(Duration.between(first.at(), CLOSEST_PASS)).isGreaterThanOrEqualTo(Duration.ofSeconds(20));
		// 5904: nothing CRITICAL again while the two circle side by side. The pass alarm stays, as a WARNING, while
		// the circles are 159-187 m apart, inside the release cylinder (150 m x 1.25), and clears after they leave.
		assertThat(events).noneMatch(event -> event.kind() == Kind.CRITICAL && event.at().isAfter(CLOSEST_PASS));
		Event down = events.stream().filter(event -> event.kind() == Kind.DOWN && event.at().isAfter(CLOSEST_PASS))
				.findFirst().orElseThrow();
		assertThat(down.at()).isBefore(ALARM_5904);
		assertThat(events).anyMatch(event -> event.kind() == Kind.CLEARED && event.at().isAfter(ALARM_5904)
				&& event.at().isBefore(CIRCLING_END));
	}

	@Test
	void onePassIsOneAlarm() {
		// ISA-18.2: the pass is one alarm, never cleared and raised again, CRITICAL at the pass, and no CRITICAL
		// stretch shorter than critical-hold. With the turn prediction that one alarm also covers the circling side by
		// side (no 5904); the straight line still raises 5904 there, a second approach of its own, so its window
		// ends before that.
		for (ConflictProperties settings : List.of(ConflictProperties.defaults(),
				ConflictProperties.defaults().withTurnPrediction(false))) {
			Instant end = settings.turnPrediction() ? CIRCLING_END : ALARM_5904.minusSeconds(5);
			List<Event> events = replay(settings).stream().filter(event -> event.at().isBefore(end)).toList();

			assertThat(events.stream().filter(event -> event.kind() == Kind.RAISED))
					.as("raised, turn prediction %s", settings.turnPrediction()).hasSize(1);
			assertThat(events.stream().filter(event -> event.kind() == Kind.CLEARED))
					.as("cleared, turn prediction %s", settings.turnPrediction()).hasSize(1);
			assertThat(events.getLast().kind()).isEqualTo(Kind.CLEARED);
			// CRITICAL at the pass itself, and every CRITICAL stretch at least critical-hold long.
			assertThat(severityAt(events, CLOSEST_PASS)).isEqualTo(AlarmSeverity.CRITICAL);
			Instant criticalSince = null;
			for (Event event : events) {
				if (event.severity() == AlarmSeverity.CRITICAL && criticalSince == null) {
					criticalSince = event.at();
				} else if (event.severity() != AlarmSeverity.CRITICAL && criticalSince != null) {
					assertThat(Duration.between(criticalSince, event.at())).isGreaterThanOrEqualTo(settings.criticalHold());
					criticalSince = null;
				}
			}
		}
	}

	/**
	 * IHA-2 began its landing 30 m below IHA-3, which circled in RTL, and pitched up for a second on the way into
	 * it: 2.25 m/s of climb, carried on for 30 s, "closed" the 30 m. The pair never came within 28 m vertically.
	 */
	@Test
	void aPitchUpOnTheWayIntoTheLandingRaisesNoAlarm() {
		assertThat(replay(ConflictProperties.defaults(), landing)).isEmpty();
	}

	/** The same flight with IHA-3 30 m lower, at IHA-2's height: now the horizontal approach is a real one. */
	@Test
	void theSameLandingAtTheSameHeightStillRaisesTheAlarm() {
		List<Event> events = replay(ConflictProperties.defaults(), lowered(landing, 3, 30));

		assertThat(events).first().satisfies(event -> {
			assertThat(event.kind()).isEqualTo(Kind.RAISED);
			assertThat(event.pair()).isEqualTo(PAIR);
			assertThat(event.at()).isBeforeOrEqualTo(ALARM_15756);
		});
	}

	/** The recording with one drone this many metres lower. */
	private static Map<Instant, List<DroneLiveState>> lowered(Map<Instant, List<DroneLiveState>> recording,
			int droneId, double metres) {
		Map<Instant, List<DroneLiveState>> result = new LinkedHashMap<>();
		recording.forEach((at, states) -> result.put(at, states.stream().map(state -> {
			if (state.droneId() != droneId) {
				return state;
			}
			TelemetryMessageDto m = state.message();
			TelemetryMessageDto.Position p = m.position();
			TelemetryMessageDto message = new TelemetryMessageDto(m.schemaVersion(), m.sessionId(), m.droneId(),
					m.seq(), m.timestamp(), new TelemetryMessageDto.Position(p.lat(), p.lon(),
							p.altMsl() - metres, p.altRel() - metres, p.heading()),
					m.velocity(), m.battery(), m.gps(), m.status(), null, null, null, null, null);
			return new DroneLiveState(message, state.lastSeenAt(), state.age(), state.linkStatus());
		}).toList()));
		return result;
	}

	/** The alarm's severity at this moment (null: none). */
	private static AlarmSeverity severityAt(List<Event> events, Instant at) {
		AlarmSeverity severity = null;
		for (Event event : events) {
			if (event.at().isAfter(at)) {
				break;
			}
			severity = event.severity();
		}
		return severity;
	}

	// --- Replay --------------------------------------------------------------------------------

	private enum Kind { RAISED, CRITICAL, DOWN, CLEARED }

	private record Event(Instant at, Kind kind, DronePair pair, AlarmSeverity severity, String message) {
	}

	/** What happened to the COLLISION_RISK alarms over the recording with these settings, in order. */
	private static List<Event> replay(ConflictProperties conflictProperties) {
		return replay(conflictProperties, evaluations);
	}

	private static List<Event> replay(ConflictProperties conflictProperties,
			Map<Instant, List<DroneLiveState>> evaluations) {
		ReplayClock clock = new ReplayClock();
		DroneLiveStateService live = mock(DroneLiveStateService.class);
		AlarmService alarms = mock(AlarmService.class);
		GeofenceChecker geofences = mock(GeofenceChecker.class);
		ConflictService conflicts = new ConflictService(mock(SimpMessageSendingOperations.class));
		CollisionRiskRule rule = new CollisionRiskRule(conflictProperties, properties(),
				new ConflictDetector(conflictProperties), conflicts, clock);
		AlarmEngine engine = new AlarmEngine(live, geofences, List.of(), List.of(rule), alarms, clock, properties());
		List<Event> events = new ArrayList<>();
		Map<Long, DronePair> pairs = new HashMap<>();
		AtomicLong ids = new AtomicLong(1);
		List<DroneLiveState> current = new ArrayList<>();
		when(live.findAll()).thenAnswer(invocation -> List.copyOf(current));
		when(geofences.check(any())).thenReturn(true);
		when(alarms.raise(anyInt(), any(), any(), any())).thenAnswer(invocation -> {
			int droneId = invocation.getArgument(0);
			Integer peer = invocation.getArgument(1);
			AlarmCondition condition = invocation.getArgument(2);
			Instant at = invocation.getArgument(3);
			long id = ids.getAndIncrement();
			pairs.put(id, DronePair.of(droneId, peer));
			events.add(new Event(at, Kind.RAISED, pairs.get(id), condition.severity(), condition.message()));
			return new AlarmDto(id, droneId, peer, condition.type(), condition.severity(),
					condition.message(), at, at, null, null, null, true, false);
		});
		when(alarms.updateSeverity(anyLong(), any(), any())).thenAnswer(invocation -> {
			AlarmCondition condition = invocation.getArgument(1);
			events.add(new Event(invocation.getArgument(2),
					condition.severity() == AlarmSeverity.CRITICAL ? Kind.CRITICAL : Kind.DOWN,
					pairs.get((Long) invocation.getArgument(0)), condition.severity(), condition.message()));
			return null;
		});
		when(alarms.clear(anyLong(), any())).thenAnswer(invocation -> {
			events.add(new Event(invocation.getArgument(1), Kind.CLEARED, pairs.get((Long) invocation.getArgument(0)),
					null, null));
			return null;
		});
		evaluations.forEach((at, states) -> {
			clock.now = at;
			current.clear();
			current.addAll(states);
			engine.evaluate();
		});
		return events;
	}

	private static Double d(String value) {
		return value.isEmpty() ? null : Double.valueOf(value);
	}

	private static final class ReplayClock extends Clock {

		Instant now = Instant.EPOCH;

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

}
