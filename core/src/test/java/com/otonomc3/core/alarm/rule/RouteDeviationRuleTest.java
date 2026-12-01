package com.otonomc3.core.alarm.rule;

import static com.otonomc3.core.alarm.AlarmTestData.T0;
import static com.otonomc3.core.alarm.AlarmTestData.drone;
import static com.otonomc3.core.alarm.AlarmTestData.properties;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import com.otonomc3.core.drone.service.LinkStatus;
import org.junit.jupiter.api.Test;

/** Default: more than 80 m off the line in AUTO for at least 5 s. */
class RouteDeviationRuleTest {

	private final MutableClock clock = new MutableClock();
	private final RouteDeviationRule rule = new RouteDeviationRule(properties(), clock);

	@Test
	void deviationLastingFiveSecondsIsWarning() {
		assertThat(rule.evaluate(drone(1).xtrackError(95.0).build())).isEmpty();
		clock.advanceMillis(4900);
		assertThat(rule.evaluate(drone(1).xtrackError(-95.0).build())).isEmpty();
		clock.advanceMillis(100);

		assertThat(rule.evaluate(drone(1).xtrackError(95.0).build())).hasValueSatisfying(condition -> {
			assertThat(condition.type()).isEqualTo(AlarmType.ROUTE_DEVIATION);
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.WARNING);
			assertThat(condition.message()).startsWith("Rotadan sapma: 95 m");
		});
	}

	@Test
	void backOnTheLineStartsTheTimeAgain() {
		rule.evaluate(drone(1).xtrackError(95.0).build());
		clock.advanceMillis(4000);
		assertThat(rule.evaluate(drone(1).xtrackError(20.0).build())).isEmpty();
		clock.advanceMillis(1000);
		assertThat(rule.evaluate(drone(1).xtrackError(95.0).build())).isEmpty();
		clock.advanceMillis(4999);
		assertThat(rule.evaluate(drone(1).xtrackError(95.0).build())).isEmpty();
		clock.advanceMillis(1);
		assertThat(rule.evaluate(drone(1).xtrackError(95.0).build())).isPresent();
	}

	@Test
	void onlyInAuto() {
		rule.evaluate(drone(1).status("GUIDED", true).xtrackError(300.0).build());
		clock.advanceMillis(10_000);
		assertThat(rule.evaluate(drone(1).status("GUIDED", true).xtrackError(300.0).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).status("LOITER", true).xtrackError(300.0).build())).isEmpty();
	}

	@Test
	void eightyMetresOrUnknownIsFine() {
		rule.evaluate(drone(1).xtrackError(80.0).build());
		clock.advanceMillis(10_000);
		assertThat(rule.evaluate(drone(1).xtrackError(80.0).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).build())).isEmpty();
	}

	@Test
	void timeIsPerDroneAndOldDataSaysNothing() {
		rule.evaluate(drone(1).xtrackError(95.0).build());
		clock.advanceMillis(6000);
		assertThat(rule.evaluate(drone(2).xtrackError(95.0).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).xtrackError(95.0).link(LinkStatus.STALE).build())).isEmpty();
		assertThat(rule.evaluate(drone(1).xtrackError(95.0).build())).isPresent();
	}

	private static final class MutableClock extends Clock {

		private Instant now = T0;

		void advanceMillis(long millis) {
			now = now.plusMillis(millis);
		}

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
