package com.otonomc3.core.alarm.service;

import static com.otonomc3.core.alarm.AlarmTestData.T0;
import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static com.otonomc3.core.alarm.AlarmTestData.properties;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmCondition;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.alarm.rule.DronePair;
import com.otonomc3.core.alarm.rule.FleetAlarmRule;
import com.otonomc3.core.alarm.rule.FleetAlarmRule.PairAlarm;
import com.otonomc3.core.alarm.rule.LinkRule;
import com.otonomc3.core.alarm.rule.LowBatteryRule;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.config.LiveProperties;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.geofence.service.GeofenceChecker;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlarmEngineTest {

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private AlarmService alarmService;

	@Mock
	private GeofenceChecker geofenceChecker;

	private StepClock clock;
	private AlarmEngine engine;
	private List<DroneLiveState> states = List.of();
	private final AtomicLong nextId = new AtomicLong(1);

	@BeforeEach
	void setUp() {
		clock = new StepClock(T0);
		engine = new AlarmEngine(liveStateService, geofenceChecker,
				List.of(new LinkRule(), new LowBatteryRule(properties())),
				alarmService, clock, properties());
		when(liveStateService.findAll()).thenAnswer(invocation -> states);
		when(geofenceChecker.check(any())).thenReturn(true);
		when(alarmService.raise(anyInt(), any(), any())).thenAnswer(invocation -> {
			int droneId = invocation.getArgument(0);
			AlarmCondition condition = invocation.getArgument(1);
			Instant at = invocation.getArgument(2);
			return new AlarmDto(nextId.getAndIncrement(), droneId, condition.type(), condition.severity(),
					condition.message(), at, at, null, null, null, true, false);
		});
	}

	@Test
	void raisesAlarmWhenConditionAppears() {
		evaluateAt(0, drone(1).battery(25).build());

		verify(alarmService).raise(eq(1), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING), eq(T0));
	}

	@Test
	void doesNotRaiseAgainWhileConditionPersists() {
		for (int second = 0; second < 5; second++) {
			evaluateAt(second, drone(1).battery(25).build());
		}

		verify(alarmService, times(1)).raise(anyInt(), any(), any());
		verify(alarmService, never()).updateSeverity(anyLong(), any(), any());
		verify(alarmService, never()).clear(anyLong(), any());
	}

	@Test
	void severityChangeUpdatesTheSameAlarm() {
		evaluateAt(0, drone(1).battery(25).build());
		evaluateAt(1, drone(1).battery(10).build());

		verify(alarmService, times(1)).raise(anyInt(), any(), any());
		verify(alarmService).updateSeverity(eq(1L), condition(AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL),
				eq(T0.plusSeconds(1)));

		evaluateAt(2, drone(1).battery(10).build());
		verify(alarmService, times(1)).updateSeverity(anyLong(), any(), any());

		evaluateAt(3, drone(1).battery(20).build());
		verify(alarmService).updateSeverity(eq(1L), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING),
				eq(T0.plusSeconds(3)));
		verify(alarmService, times(1)).raise(anyInt(), any(), any());
	}

	@Test
	void clearsAfterThreeSecondsWithoutTheCondition() {
		evaluateAt(0, drone(1).battery(25).build());
		evaluateAt(1, drone(1).battery(80).build());
		evaluateAt(2, drone(1).battery(80).build());

		verify(alarmService, never()).clear(anyLong(), any());

		evaluateAt(3, drone(1).battery(80).build());

		verify(alarmService).clear(1L, T0.plusSeconds(3));

		// Once cleared, a new occurrence raises a new alarm.
		evaluateAt(4, drone(1).battery(25).build());
		verify(alarmService, times(2)).raise(anyInt(), any(), any());
	}

	@Test
	void conditionComingBackWithinThreeSecondsKeepsTheAlarm() {
		evaluateAt(0, drone(1).battery(25).build());
		evaluateAt(1, drone(1).battery(80).build());
		evaluateAt(2, drone(1).battery(80).build());
		evaluateAt(3, drone(1).battery(25).build());
		evaluateAt(5, drone(1).battery(80).build());

		verify(alarmService, times(1)).raise(anyInt(), any(), any());
		verify(alarmService, never()).clear(anyLong(), any());

		evaluateAt(6, drone(1).battery(80).build());
		verify(alarmService).clear(1L, T0.plusSeconds(6));
	}

	@Test
	void lowBatteryAlarmSurvivesLinkLossAndClearsAfterLinkReturns() {
		evaluateAt(0, drone(1).battery(25).build());
		verify(alarmService).raise(eq(1), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING), eq(T0));

		// 20 s of lost link: only the LINK alarm (id 2) changes; LOW_BATTERY (id 1) is frozen.
		for (int second = 1; second <= 20; second++) {
			evaluateAt(second, drone(1).battery(25).link(LinkStatus.LOST).build());
		}
		verify(alarmService).raise(eq(1), condition(AlarmType.LINK, AlarmSeverity.CRITICAL), eq(T0.plusSeconds(1)));
		verify(alarmService, never()).clear(eq(1L), any());
		verify(alarmService, never()).updateSeverity(eq(1L), any(), any());

		// Link back, battery normal: the frozen alarm still needs the full 3 s to clear.
		evaluateAt(21, drone(1).battery(80).build());
		evaluateAt(22, drone(1).battery(80).build());
		evaluateAt(23, drone(1).battery(80).build());
		verify(alarmService, never()).clear(eq(1L), any());

		evaluateAt(24, drone(1).battery(80).build());
		verify(alarmService).clear(1L, T0.plusSeconds(24));
		verify(alarmService, times(2)).raise(anyInt(), any(), any());
	}

	@Test
	void nonLinkConditionsAreIgnoredWhileLinkIsNotOnline() {
		evaluateAt(0, drone(1).battery(25).build());

		// Even data that would mean CRITICAL does not change the frozen alarm.
		evaluateAt(1, drone(1).battery(5).link(LinkStatus.STALE).build());
		evaluateAt(2, drone(1).battery(5).link(LinkStatus.STALE).build());

		verify(alarmService, never()).updateSeverity(eq(1L), any(), any());
		verify(alarmService, never()).raise(anyInt(), condition(AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL), any());
	}

	@Test
	void keepsOneAlarmPerDroneAndType() {
		evaluateAt(0, drone(1).battery(25).build(), drone(2).battery(25).build());

		verify(alarmService).raise(eq(1), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING), any());
		verify(alarmService).raise(eq(2), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING), any());
	}

	/**
	 * Uses the real live state service: the link status must come from the time
	 * since the last message was received, with no new message (update call)
	 * needed to notice that the drone went silent.
	 */
	@Test
	void linkAlarmIsRaisedAndEscalatedWhileNoMessagesArrive() {
		DroneLiveStateService liveState = new DroneLiveStateService(clock, new LiveProperties(Duration.ofSeconds(3),
				Duration.ofSeconds(10), Duration.ofSeconds(5), 1000, Duration.ofSeconds(2), Duration.ofSeconds(2)));
		AlarmEngine linkEngine = new AlarmEngine(liveState, geofenceChecker, List.of(new LinkRule(), new LowBatteryRule(properties())),
				alarmService, clock, properties());
		liveState.update(new TelemetryMessageDto(2, UUID.fromString("6f1c2a4e-9b1d-4c3e-8a7f-2d5e6b7c8d9e"), 1, 1L, T0,
				null, null, new TelemetryMessageDto.Battery(80, 15.8), null, null));

		// Under stale-after (3 s): nothing.
		evaluateEachSecond(linkEngine, 0, 2);
		verify(alarmService, never()).raise(anyInt(), any(), any());

		// 4 s without a message: a WARNING is active (raised as soon as the link became STALE at 3 s).
		evaluateEachSecond(linkEngine, 3, 4);
		verify(alarmService).raise(eq(1), condition(AlarmType.LINK, AlarmSeverity.WARNING), eq(T0.plusSeconds(3)));

		// Under lost-after (10 s): still the same WARNING.
		evaluateEachSecond(linkEngine, 5, 9);
		verify(alarmService, never()).updateSeverity(anyLong(), any(), any());

		// 11 s without a message: the alarm is CRITICAL (escalated when the link became LOST at 10 s).
		evaluateEachSecond(linkEngine, 10, 11);
		verify(alarmService).updateSeverity(eq(1L), condition(AlarmType.LINK, AlarmSeverity.CRITICAL),
				eq(T0.plusSeconds(10)));
		verify(alarmService, times(1)).raise(anyInt(), any(), any());
		verify(alarmService, times(1)).updateSeverity(anyLong(), any(), any());
		verify(alarmService, never()).clear(anyLong(), any());
	}

	private void evaluateEachSecond(AlarmEngine target, int fromSecond, int toSecond) {
		for (int second = fromSecond; second <= toSecond; second++) {
			clock.set(T0.plusSeconds(second));
			target.evaluate();
		}
	}

	@Test
	void geofenceAlarmIsHeldWhileTheGeofenceCheckFails() {
		AlarmCondition violation = new AlarmCondition(AlarmType.GEOFENCE_VIOLATION, AlarmSeverity.CRITICAL,
				"Yasak bölge ihlali: Test");
		boolean[] inside = { true };
		AlarmEngine geofenceEngine = new AlarmEngine(liveStateService, geofenceChecker,
				List.of(state -> inside[0] ? Optional.of(violation) : Optional.empty(),
						new LowBatteryRule(properties())),
				alarmService, clock, properties());
		evaluateAt(geofenceEngine, 0, drone(1).build());
		verify(alarmService).raise(eq(1), condition(AlarmType.GEOFENCE_VIOLATION, AlarmSeverity.CRITICAL), eq(T0));

		// The check fails for longer than clear-after: the rule sees nothing, but the alarm stays.
		inside[0] = false;
		when(geofenceChecker.check(any())).thenReturn(false);
		for (int second = 1; second <= 6; second++) {
			evaluateAt(geofenceEngine, second, drone(1).battery(25).build());
		}
		verify(alarmService, never()).clear(anyLong(), any());
		// Other rules keep running.
		verify(alarmService).raise(eq(1), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING), any());

		// The check works again and the drone is outside: cleared after clear-after.
		when(geofenceChecker.check(any())).thenReturn(true);
		for (int second = 7; second <= 9; second++) {
			evaluateAt(geofenceEngine, second, drone(1).battery(25).build());
		}
		verify(alarmService).clear(eq(1L), eq(T0.plusSeconds(9)));
	}

	@Test
	void clearsAlarmsLeftByPreviousRunOnStartup() {
		engine.clearLeftoverAlarms();

		verify(alarmService).clearAllActive(T0);
	}

	// --- Alarms about a pair of drones (FleetAlarmRule) --------------------------------------

	/** Reports the pair (1, 2) while {@link #atRisk} is set, and records what the engine tells it afterwards. */
	private static final class PairRule implements FleetAlarmRule {

		boolean atRisk;
		AlarmSeverity severity = AlarmSeverity.WARNING;
		boolean fail;
		List<PairAlarm> lastActive = List.of();

		@Override
		public Map<DronePair, AlarmCondition> evaluate(List<DroneLiveState> states) {
			if (fail) {
				throw new IllegalStateException("broken rule");
			}
			return atRisk ? Map.of(DronePair.of(2, 1), new AlarmCondition(AlarmType.COLLISION_RISK, severity, "yakın"))
					: Map.of();
		}

		@Override
		public void afterEvaluation(List<PairAlarm> active, Instant now) {
			lastActive = active;
		}

	}

	private AlarmEngine pairEngine(PairRule pairRule) {
		when(alarmService.raise(anyInt(), any(), any(), any())).thenAnswer(invocation -> {
			int droneId = invocation.getArgument(0);
			Integer peer = invocation.getArgument(1);
			AlarmCondition condition = invocation.getArgument(2);
			Instant at = invocation.getArgument(3);
			return new AlarmDto(nextId.getAndIncrement(), droneId, peer, condition.type(), condition.severity(),
					condition.message(), at, at, null, null, null, true, false);
		});
		return new AlarmEngine(liveStateService, geofenceChecker, List.of(new LinkRule(), new LowBatteryRule(properties())),
				List.of(pairRule), alarmService, clock, properties());
	}

	@Test
	void aPairIsOneAlarmWithBothDrones() {
		PairRule pairRule = new PairRule();
		AlarmEngine pairs = pairEngine(pairRule);
		pairRule.atRisk = true;
		for (int second = 0; second < 5; second++) {
			evaluateAt(pairs, second, drone(1).build(), drone(2).build());
		}

		verify(alarmService, times(1)).raise(eq(1), eq(2), condition(AlarmType.COLLISION_RISK, AlarmSeverity.WARNING),
				eq(T0));
		verify(alarmService, never()).raise(anyInt(), any(), any());
		assertThat(pairRule.lastActive).containsExactly(
				new PairAlarm(new DronePair(1, 2), AlarmType.COLLISION_RISK, 1L, AlarmSeverity.WARNING));

		pairRule.severity = AlarmSeverity.CRITICAL;
		evaluateAt(pairs, 5, drone(1).build(), drone(2).build());
		verify(alarmService).updateSeverity(eq(1L), condition(AlarmType.COLLISION_RISK, AlarmSeverity.CRITICAL),
				eq(T0.plusSeconds(5)));

		pairRule.atRisk = false;
		for (int second = 6; second <= 8; second++) {
			evaluateAt(pairs, second, drone(1).build(), drone(2).build());
		}
		verify(alarmService).clear(1L, T0.plusSeconds(8));
		assertThat(pairRule.lastActive).isEmpty();
	}

	@Test
	void aPairAlarmIsHeldWhileEitherDroneIsFrozenAndClearsAfterTheFullDelay() {
		PairRule pairRule = new PairRule();
		AlarmEngine pairs = pairEngine(pairRule);
		pairRule.atRisk = true;
		evaluateAt(pairs, 0, drone(1).build(), drone(2).build());

		// Drone 2 lost for 20 s, the rule no longer reports the pair: held, not cleared.
		pairRule.atRisk = false;
		for (int second = 1; second <= 20; second++) {
			evaluateAt(pairs, second, drone(1).build(), drone(2).link(LinkStatus.LOST).build());
		}
		verify(alarmService, never()).clear(eq(1L), any());

		// The rule reports the pair while drone 1 is stale: no new alarm, no change.
		pairRule.atRisk = true;
		pairRule.severity = AlarmSeverity.CRITICAL;
		evaluateAt(pairs, 21, drone(1).link(LinkStatus.STALE).build(), drone(2).build());
		verify(alarmService, never()).updateSeverity(eq(1L), any(), any());

		pairRule.atRisk = false;
		for (int second = 22; second <= 24; second++) {
			evaluateAt(pairs, second, drone(1).build(), drone(2).build());
		}
		verify(alarmService, never()).clear(eq(1L), any());
		evaluateAt(pairs, 25, drone(1).build(), drone(2).build());
		verify(alarmService).clear(1L, T0.plusSeconds(25));
		verify(alarmService, times(1)).raise(anyInt(), any(), any(), any());
	}

	@Test
	void aPairOfAFrozenDroneRaisesNothing() {
		PairRule pairRule = new PairRule();
		AlarmEngine pairs = pairEngine(pairRule);
		pairRule.atRisk = true;
		evaluateAt(pairs, 0, drone(1).build(), drone(2).link(LinkStatus.STALE).build());

		verify(alarmService, never()).raise(anyInt(), any(), any(), any());
	}

	@Test
	void aFailingFleetRuleLeavesTheOtherAlarmsAlone() {
		PairRule pairRule = new PairRule();
		pairRule.fail = true;
		AlarmEngine pairs = pairEngine(pairRule);
		evaluateAt(pairs, 0, drone(1).battery(25).build(), drone(2).build());

		verify(alarmService).raise(eq(1), condition(AlarmType.LOW_BATTERY, AlarmSeverity.WARNING), eq(T0));
	}

	private void evaluateAt(int second, DroneLiveState... droneStates) {
		evaluateAt(engine, second, droneStates);
	}

	private void evaluateAt(AlarmEngine target, int second, DroneLiveState... droneStates) {
		clock.set(T0.plusSeconds(second));
		states = List.of(droneStates);
		target.evaluate();
	}

	private static AlarmCondition condition(AlarmType type, AlarmSeverity severity) {
		return argThat(c -> c != null && c.type() == type && c.severity() == severity);
	}

	private static final class StepClock extends Clock {

		private Instant now;

		StepClock(Instant now) {
			this.now = now;
		}

		void set(Instant now) {
			this.now = now;
		}

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

	}

}
