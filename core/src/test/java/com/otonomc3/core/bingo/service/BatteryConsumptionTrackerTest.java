package com.otonomc3.core.bingo.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;

import com.otonomc3.core.config.BingoProperties;
import org.junit.jupiter.api.Test;

/** Window 60 s, measured once it spans 20 s (the defaults). */
class BatteryConsumptionTrackerTest {

	private static final Instant T0 = Instant.parse("2026-12-01T12:00:00Z");

	private final BatteryConsumptionTracker tracker = new BatteryConsumptionTracker(BingoProperties.defaults());

	@Test
	void theFallOverTheWindowIsTheRatePerMinute() {
		tracker.record(1, T0, 80);
		tracker.record(1, T0.plusSeconds(15), 79);
		tracker.record(1, T0.plusSeconds(30), 77);

		assertThat(tracker.measuredRate(1)).hasValueCloseTo(6.0, within(1e-9));
	}

	@Test
	void aWindowShorterThanTheMinimumIsNotAMeasurement() {
		tracker.record(1, T0, 80);
		tracker.record(1, T0.plusSeconds(19), 78);

		assertThat(tracker.measuredRate(1)).isEmpty();
		assertThat(tracker.measuredRate(2)).isEmpty();
	}

	@Test
	void samplesOlderThanTheWindowAreDropped() {
		// 10 %/min for the first minute, then 2 %/min: only the second minute counts.
		tracker.record(1, T0, 90);
		tracker.record(1, T0.plusSeconds(60), 80);
		tracker.record(1, T0.plusSeconds(90), 79);
		tracker.record(1, T0.plusSeconds(120), 78);   // the window starts at 60 s: 80 -> 78

		assertThat(tracker.measuredRate(1)).hasValueCloseTo(2.0, within(1e-9));
	}

	@Test
	void aRisingPercentageStartsAgain() {
		tracker.record(1, T0, 40);
		tracker.record(1, T0.plusSeconds(30), 37);
		tracker.record(1, T0.plusSeconds(31), 100);     // FAULT_RESET: battery reset to 100 %

		assertThat(tracker.measuredRate(1)).isEmpty();
		tracker.record(1, T0.plusSeconds(61), 99);
		assertThat(tracker.measuredRate(1)).hasValueCloseTo(2.0, within(1e-9));
	}

	@Test
	void theSameMessageReadTwiceCountsOnce() {
		tracker.record(1, T0, 80);
		tracker.record(1, T0.plusSeconds(30), 77);
		tracker.record(1, T0.plusSeconds(30), 70);     // not after the newest: ignored

		assertThat(tracker.measuredRate(1)).hasValueCloseTo(6.0, within(1e-9));
	}

	@Test
	void anUnchangedPercentageIsAZeroRateAndForgetEndsTheFlight() {
		tracker.record(1, T0, 80);
		tracker.record(1, T0.plusSeconds(30), 80);
		assertThat(tracker.measuredRate(1)).hasValue(0.0);

		tracker.forget(1);
		assertThat(tracker.measuredRate(1)).isEmpty();
	}

}
