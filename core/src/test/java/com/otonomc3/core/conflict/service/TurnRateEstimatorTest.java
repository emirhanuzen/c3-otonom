package com.otonomc3.core.conflict.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.Test;

class TurnRateEstimatorTest {

	private static final Instant T0 = Instant.parse("2026-12-26T19:48:00Z");
	private static final double SPEED = 23;

	private final TurnRateEstimator estimator = new TurnRateEstimator(5, 2);

	@Test
	void aSteadyTurnIsUsedOnlyFromTheSecondSampleAboveTheThreshold() {
		// 13 °/s to the right, as when circling a GOTO target at 23 m/s.
		assertThat(sample(1, 0, 0)).isZero(); // first course: no rate yet
		assertThat(sample(1, 1, 13)).isZero(); // one sample above 5 °/s
		assertThat(Math.toDegrees(sample(1, 2, 26))).isCloseTo(13, within(0.01));
		assertThat(Math.toDegrees(sample(1, 3, 39))).isCloseTo(13, within(0.01));
	}

	@Test
	void aLeftTurnIsNegative() {
		sample(1, 0, 90);
		sample(1, 1, 80);
		assertThat(Math.toDegrees(sample(1, 2, 70))).isCloseTo(-10, within(0.01));
	}

	@Test
	void aSlowCourseChangeStaysAStraightLine() {
		sample(1, 0, 0);
		sample(1, 1, 3);
		sample(1, 2, 6);
		assertThat(sample(1, 3, 9)).isZero();
	}

	@Test
	void theSmoothingStopsOneJumpFromCounting() {
		sample(1, 0, 0);
		sample(1, 1, 0);
		// A single 12° jump: smoothed 6 °/s, then 3 °/s: only one sample above the threshold.
		assertThat(sample(1, 2, 12)).isZero();
		assertThat(sample(1, 3, 12)).isZero();
	}

	@Test
	void changingSidesStartsTheCountAgain() {
		sample(1, 0, 0);
		sample(1, 1, 20);
		assertThat(sample(1, 2, 40)).isPositive();
		sample(1, 3, 12); // smoothed (-28 + 20) / 2 = -4: not above, the count is gone
		assertThat(sample(1, 4, -20)).isZero(); // smoothed -18: first sample to the left
		assertThat(sample(1, 5, -50)).isNegative();
	}

	@Test
	void theCourseIsWrappedThroughNorth() {
		sample(1, 0, 350);
		sample(1, 1, 0);
		assertThat(Math.toDegrees(sample(1, 2, 10))).isCloseTo(10, within(0.01));
	}

	@Test
	void slowGapsAndForgottenDronesStartAgain() {
		sample(1, 0, 0);
		sample(1, 1, 10);
		assertThat(sample(1, 2, 20)).isPositive();
		assertThat(estimator.update(1, T0.plusSeconds(3), 0.5, 0)).isZero(); // too slow for a course
		assertThat(sample(1, 4, 30)).isZero();
		assertThat(sample(1, 5, 40)).isZero();
		assertThat(sample(1, 9, 50)).isZero(); // 4 s gap
		sample(1, 10, 60);
		assertThat(sample(1, 11, 70)).isPositive();
		estimator.retain(Set.of(2));
		assertThat(sample(1, 12, 80)).isZero();
	}

	@Test
	void theSameMessageAgainChangesNothing() {
		sample(1, 0, 0);
		sample(1, 1, 10);
		double rate = sample(1, 2, 20);
		assertThat(sample(1, 2, 20)).isEqualTo(rate);
		assertThat(Math.toDegrees(sample(1, 3, 30))).isCloseTo(10, within(0.01));
	}

	@Test
	void wrapKeepsAnglesWithinHalfATurn() {
		assertThat(Math.toDegrees(TurnRateEstimator.wrap(Math.toRadians(190)))).isCloseTo(-170, within(1e-9));
		assertThat(Math.toDegrees(TurnRateEstimator.wrap(Math.toRadians(-190)))).isCloseTo(170, within(1e-9));
		assertThat(TurnRateEstimator.wrap(0)).isZero();
	}

	private double sample(int droneId, int second, double courseDeg) {
		double course = Math.toRadians(courseDeg);
		return estimator.update(droneId, T0.plusSeconds(second), SPEED * Math.cos(course), SPEED * Math.sin(course));
	}

}
