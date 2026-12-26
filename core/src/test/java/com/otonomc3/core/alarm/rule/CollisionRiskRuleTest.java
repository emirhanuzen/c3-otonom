package com.otonomc3.core.alarm.rule;

import static com.otonomc3.core.alarm.AlarmTestData.T0;
import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static com.otonomc3.core.alarm.AlarmTestData.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.service.AlarmEngine;
import com.otonomc3.core.alarm.service.AlarmService;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.dto.ConflictDto;
import com.otonomc3.core.conflict.service.ConflictDetector;
import com.otonomc3.core.conflict.service.ConflictService;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.geofence.service.GeofenceChecker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * COLLISION_RISK through the real alarm engine, so the hysteresis is checked as the operator sees it
 * (docs/design/carpisma-uyarisi.md, 4.4 and 8.1). Evaluations once a second, as scheduled.
 */
class CollisionRiskRuleTest {

	private static final double LAT0 = 38.6;
	private static final double LON0 = 39.3;
	private static final double ALT0 = 1000;

	private final DroneLiveStateService liveStateService = mock(DroneLiveStateService.class);
	private final AlarmService alarmService = mock(AlarmService.class);
	private final GeofenceChecker geofenceChecker = mock(GeofenceChecker.class);
	private final SimpMessageSendingOperations messaging = mock(SimpMessageSendingOperations.class);
	private final AtomicLong nextId = new AtomicLong(1);
	private final MutableClock clock = new MutableClock();

	private ConflictService conflicts;
	private CollisionRiskRule rule;
	private AlarmEngine engine;
	private List<DroneLiveState> states = List.of();
	private final List<List<ConflictDto>> published = new ArrayList<>();

	@BeforeEach
	void setUp() {
		ConflictProperties conflictProperties = defaults();
		conflicts = new ConflictService(messaging) {
			@Override
			public void publish(List<ConflictDto> list, Map<Long, ClosestApproach> closest) {
				published.add(list);
				super.publish(list, closest);
			}
		};
		rule = new CollisionRiskRule(conflictProperties, properties(), new ConflictDetector(conflictProperties),
				conflicts, clock);
		engine = new AlarmEngine(liveStateService, geofenceChecker, List.of(), List.of(rule), alarmService, clock,
				properties());
		when(liveStateService.findAll()).thenAnswer(invocation -> states);
		when(geofenceChecker.check(any())).thenReturn(true);
		when(alarmService.raise(anyInt(), any(), any(), any())).thenAnswer(invocation -> {
			int droneId = invocation.getArgument(0);
			Integer peer = invocation.getArgument(1);
			AlarmCondition condition = invocation.getArgument(2);
			Instant at = invocation.getArgument(3);
			return new AlarmDto(nextId.getAndIncrement(), droneId, peer, condition.type(), condition.severity(),
					condition.message(), at, at, null, null, null, true, false);
		});
	}

	static ConflictProperties defaults() {
		return ConflictProperties.defaults();
	}

	@Test
	void aWarningNeedsTwoEvaluationsInARow() {
		// Parallel at the same speed, 120 m apart: inside the warn cylinder now.
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 120, 0, 0));
		verify(alarmService, never()).raise(anyInt(), any(), any(), any());

		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 120, 0, 0));
		verify(alarmService).raise(eq(1), eq(2), argThat(c -> c.type() == AlarmType.COLLISION_RISK
				&& c.severity() == AlarmSeverity.WARNING), eq(T0.plusSeconds(1)));
	}

	@Test
	void oneNoisySampleRaisesNothing() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 120, 0, 0));
		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 400, 0, 0));
		evaluateAt(2, fly(1, 0, 0, 0), fly(2, 120, 0, 0));
		evaluateAt(3, fly(1, 0, 0, 0), fly(2, 400, 0, 0));

		verify(alarmService, never()).raise(anyInt(), any(), any(), any());
	}

	@Test
	void aCriticalIsRaisedAtOnce() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0));

		verify(alarmService).raise(eq(1), eq(2), argThat(c -> c.severity() == AlarmSeverity.CRITICAL), eq(T0));
	}

	@Test
	void eitherOrderOfThePairIsTheSameAlarm() {
		assertThat(DronePair.of(2, 1)).isEqualTo(new DronePair(1, 2));

		evaluateAt(0, fly(2, 30, 0, 0), fly(1, 0, 0, 0));
		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 30, 0, 0));

		verify(alarmService, times(1)).raise(anyInt(), any(), any(), any());
		verify(alarmService).raise(eq(1), eq(2), any(), any());
	}

	@Test
	void threeDronesNearEachOtherAreThreePairs() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0), fly(3, 60, 0, 0));
		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 30, 0, 0), fly(3, 60, 0, 0)); // 1-3 is a WARNING: needs two

		verify(alarmService).raise(eq(1), eq(2), any(), any());
		verify(alarmService).raise(eq(2), eq(3), any(), any());
		verify(alarmService).raise(eq(1), eq(3), argThat(c -> c.severity() == AlarmSeverity.WARNING), any());
	}

	@Test
	void dronesOnTheGroundStaleOrWithoutAnAltitudeAreNotChecked() {
		for (int second = 0; second < 3; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), drone(2).at(lat(30), LON0, ALT0).status("AUTO", false).build());
			evaluateAt(second, fly(1, 0, 0, 0), drone(2).at(lat(30), LON0, ALT0).link(LinkStatus.STALE).build());
			evaluateAt(second, fly(1, 0, 0, 0), drone(2).at(lat(30), LON0, null).build());
			evaluateAt(second, fly(1, 0, 0, 0), drone(2).at(lat(30), LON0, ALT0).altRel(null).build());
		}

		verify(alarmService, never()).raise(anyInt(), any(), any(), any());
	}

	@Test
	void aPairSwingingAroundTheThresholdKeepsOneAlarm() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 140, 0, 0));
		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 140, 0, 0)); // raised
		for (int second = 2; second < 22; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, second % 2 == 0 ? 148 : 152, 0, 0));
		}

		verify(alarmService, times(1)).raise(anyInt(), any(), any(), any());
		verify(alarmService, never()).clear(anyLong(), any());
		verify(alarmService, never()).updateSeverity(anyLong(), any(), any());
	}

	@Test
	void criticalStaysCriticalForTheCriticalHoldThenWarningFiveSecondsMoreToClear() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0)); // CRITICAL, alarm 1
		// 100 m: a WARNING, outside even the widened critical cylinder (62.5 m): CRITICAL for critical-hold (10 s).
		for (int second = 1; second <= 9; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, 100, 0, 0));
		}
		verify(alarmService, never()).updateSeverity(anyLong(), any(), any());

		evaluateAt(10, fly(1, 0, 0, 0), fly(2, 100, 0, 0));
		verify(alarmService).updateSeverity(eq(1L), argThat(c -> c.severity() == AlarmSeverity.WARNING),
				eq(T0.plusSeconds(10)));

		// 300 m: outside the widened warn cylinder (187.5 m) from second 11; last seen at 10.
		for (int second = 11; second <= 14; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, 300, 0, 0));
		}
		verify(alarmService, never()).clear(anyLong(), any());

		evaluateAt(15, fly(1, 0, 0, 0), fly(2, 300, 0, 0));
		verify(alarmService).clear(1L, T0.plusSeconds(15));
	}

	@Test
	void aCriticalAlarmBackWithinTheHoldIsTheSameAlarmStillCritical() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0)); // CRITICAL, alarm 1
		for (int second = 1; second <= 8; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, 300, 0, 0)); // apart: nothing seen at all
		}
		evaluateAt(9, fly(1, 0, 0, 0), fly(2, 30, 0, 0)); // close again

		verify(alarmService, times(1)).raise(anyInt(), any(), any(), any());
		verify(alarmService, never()).updateSeverity(anyLong(), any(), any());
		verify(alarmService, never()).clear(anyLong(), any());
	}

	@Test
	void theCriticalHoldIsASetting() {
		ConflictProperties shorter = defaults().withCriticalHold(Duration.ofSeconds(3));
		CollisionRiskRule shortRule = new CollisionRiskRule(shorter, properties(), new ConflictDetector(shorter),
				conflicts, clock);
		engine = new AlarmEngine(liveStateService, geofenceChecker, List.of(), List.of(shortRule), alarmService, clock,
				properties());
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0));
		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 100, 0, 0));
		evaluateAt(2, fly(1, 0, 0, 0), fly(2, 100, 0, 0));
		verify(alarmService, never()).updateSeverity(anyLong(), any(), any());
		evaluateAt(3, fly(1, 0, 0, 0), fly(2, 100, 0, 0));
		verify(alarmService).updateSeverity(eq(1L), argThat(c -> c.severity() == AlarmSeverity.WARNING),
				eq(T0.plusSeconds(3)));
	}

	@Test
	void theClosestApproachIsKeptWhileTheAlarmIsActive() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 120, 0, 0));
		evaluateAt(1, fly(1, 0, 0, 0), fly(2, 110, 3, 0)); // raised
		evaluateAt(2, fly(1, 0, 0, 0), fly(2, 41, 4, 0));
		evaluateAt(3, fly(1, 0, 0, 0), fly(2, 90, 6, 0));

		ConflictService.ClosestApproach closest = conflicts.closestApproach(1L).orElseThrow();
		assertThat(closest.horizontalM()).isCloseTo(41, within(0.5));
		assertThat(closest.verticalM()).isCloseTo(4, within(0.01));
	}

	@Test
	void theLiveListHasThePairsWithAnAlarmAndEndsWithOneEmptyList() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0));
		ConflictDto conflict = conflicts.current().get(0);
		assertThat(conflict.droneId()).isEqualTo(1);
		assertThat(conflict.peerDroneId()).isEqualTo(2);
		assertThat(conflict.alarmId()).isEqualTo(1L);
		assertThat(conflict.severity()).isEqualTo(AlarmSeverity.CRITICAL);
		assertThat(conflict.horizontalM()).isCloseTo(30, within(0.2));
		assertThat(conflict.stale()).isFalse();

		for (int second = 1; second <= 17; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, 2000, 0, 0));
		}
		assertThat(conflicts.current()).isEmpty();
		// Sent while the alarm was active, then once empty, then nothing more.
		long emptySent = published.stream().filter(List::isEmpty).count();
		assertThat(emptySent).isGreaterThan(1); // publish is called every evaluation...
		verify(messaging, times(1)).convertAndSend(eq(ConflictService.TOPIC),
				argThat((Object payload) -> payload instanceof List<?> list && list.isEmpty()));
	}

	@Test
	void aHeadOnPairTellsTheSecondsLeft() {
		// 1320 m head-on at 22 m/s each: WARNING (critical cylinder only after 28.9 s), confirmed at second 1.
		evaluateAt(0, fly(1, 0, 0, 22), fly(2, 1320, 0, -22));
		evaluateAt(1, fly(1, 22, 0, 22), fly(2, 1298, 0, -22));

		verify(alarmService).raise(eq(1), eq(2), argThat(c -> c.severity() == AlarmSeverity.WARNING
				&& c.message().equals("29 sn içinde 0 m yatay, 0 m dikey yaklaşacak (şu an 1276 m / 0 m)")), any());
		assertThat(conflicts.current().get(0).tCpaS()).isCloseTo(29, within(0.05));
	}

	@Test
	void aFrozenPairIsHeldAndNeedsTheFullClearAfterOnceTheLinkIsBack() {
		evaluateAt(0, fly(1, 0, 0, 0), fly(2, 30, 0, 0)); // CRITICAL, alarm 1
		for (int second = 1; second <= 20; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), drone(2).at(lat(0), lon(30), ALT0).link(LinkStatus.LOST).build());
		}
		verify(alarmService, never()).clear(eq(1L), any());
		verify(alarmService, never()).updateSeverity(eq(1L), any(), any());
		assertThat(conflicts.current().get(0).stale()).isTrue();

		// Link back at 21, the pair far apart: the 10 s critical hold to WARNING, 5 more to clear.
		for (int second = 21; second <= 30; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, 2000, 0, 0));
		}
		verify(alarmService, never()).updateSeverity(eq(1L), any(), any());
		evaluateAt(31, fly(1, 0, 0, 0), fly(2, 2000, 0, 0));
		verify(alarmService).updateSeverity(eq(1L), argThat(c -> c.severity() == AlarmSeverity.WARNING), any());
		for (int second = 32; second <= 35; second++) {
			evaluateAt(second, fly(1, 0, 0, 0), fly(2, 2000, 0, 0));
		}
		verify(alarmService, never()).clear(eq(1L), any());
		evaluateAt(36, fly(1, 0, 0, 0), fly(2, 2000, 0, 0));
		verify(alarmService).clear(1L, T0.plusSeconds(36));
	}

	@Test
	void switchedOffRaisesNothing() {
		ConflictProperties on = ConflictProperties.defaults();
		ConflictProperties off = new ConflictProperties(false, on.lookahead(), 150, 20, 50, 15, on.criticalTime(),
				1.25, 2, on.clearAfter(), true, 5, 2, 180, 150, 80, 30, Duration.ofSeconds(10));
		CollisionRiskRule disabled = new CollisionRiskRule(off, properties(), new ConflictDetector(off), conflicts,
				clock);
		assertThat(disabled.evaluate(List.of(fly(1, 0, 0, 0), fly(2, 30, 0, 0)))).isEmpty();
	}

	// --- Helpers -------------------------------------------------------------------------

	private void evaluateAt(int second, DroneLiveState... droneStates) {
		clock.now = T0.plusSeconds(second);
		states = List.of(droneStates);
		engine.evaluate();
	}

	/** A drone x metres east of the reference point, z metres above it, flying east at ve m/s (no age). */
	private static DroneLiveState fly(int droneId, double x, double z, double ve) {
		return drone(droneId).at(lat(0), lon(x), ALT0 + z).ned(0, ve, 0).link(LinkStatus.ONLINE, Duration.ZERO)
				.build();
	}

	private static double lat(double northM) {
		return LAT0 + Math.toDegrees(northM / 6_371_000);
	}

	private static double lon(double eastM) {
		return LON0 + Math.toDegrees(eastM / (6_371_000 * Math.cos(Math.toRadians(LAT0))));
	}

	private static final class MutableClock extends Clock {

		Instant now = T0;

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
