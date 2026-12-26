package com.otonomc3.core.bingo.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;

import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import org.junit.jupiter.api.Test;

/**
 * The defaults: 6 %/min unmeasured, at least 1 %/min measured, 22 m/s cruise, 5 m/s minimum ground speed,
 * 5 % landing reserve + 5 % safety margin, warn factor 1.3. Home at 38.60, 39.30.
 */
class ReturnBatteryEstimatorTest {

	private static final double HOME_LAT = 38.60;
	private static final double HOME_LON = 39.30;

	private final LandingService landingService = mock(LandingService.class);
	private final BatteryConsumptionTracker tracker = new BatteryConsumptionTracker(BingoProperties.defaults());
	private final ReturnBatteryEstimator estimator = new ReturnBatteryEstimator(BingoProperties.defaults(), tracker,
			landingService);

	@Test
	void requiredIsTheFlightTimeTimesTheConsumptionPlusTheReserves() {
		// 13.2 km at 22 m/s = 10 min; x 6 %/min = 60 %, + 5 + 5.
		assertThat(estimator.requiredPercent(13_200, 22, 6)).isEqualTo(70);
		// Rounded up: 10.1 min x 6 = 60.6 -> 71.
		assertThat(estimator.requiredPercent(13_332, 22, 6)).isEqualTo(71);
		// At home only the reserves remain.
		assertThat(estimator.requiredPercent(0, 22, 6)).isEqualTo(10);
	}

	@Test
	void unreachableIsMoreThanTheRemainingPlusTheMargin() {
		// Required 40 with the 10-point margin: unreachable with 29 % or less; 30 % is CRITICAL but not unreachable.
		assertThat(estimator.unreachable(29, 40)).isTrue();
		assertThat(estimator.unreachable(30, 40)).isFalse();
		assertThat(estimator.level(30, 40)).isEqualTo(ReturnEstimate.Level.CRITICAL);
		assertThat(estimator.unreachable(null, 40)).isFalse();
	}

	@Test
	void theReturnSpeedIsTheGroundSpeedUpToTheCruiseSpeed() {
		assertThat(estimator.returnSpeed(15.0)).isEqualTo(15.0);
		assertThat(estimator.returnSpeed(30.0)).isEqualTo(22.0);   // a tail wind now may be a head wind home
		assertThat(estimator.returnSpeed(3.0)).isEqualTo(22.0);    // circling or taking off: not a cruise speed
		assertThat(estimator.returnSpeed(null)).isEqualTo(22.0);
	}

	@Test
	void levelsAreCriticalAtTheRequiredAndWarningBelowItTimesTheFactor() {
		// Required 20: CRITICAL at 20 or less, WARNING below 26, NORMAL from 26.
		assertThat(estimator.level(20, 20)).isEqualTo(ReturnEstimate.Level.CRITICAL);
		assertThat(estimator.level(21, 20)).isEqualTo(ReturnEstimate.Level.WARNING);
		assertThat(estimator.level(25, 20)).isEqualTo(ReturnEstimate.Level.WARNING);
		assertThat(estimator.level(26, 20)).isEqualTo(ReturnEstimate.Level.NORMAL);
		assertThat(estimator.level(null, 20)).isEqualTo(ReturnEstimate.Level.NORMAL);
	}

	@Test
	void theEstimateUsesTheDistanceToTheHomeAndTheDefaultConsumption() {
		home();
		ReturnEstimate estimate = estimator.estimate(flying().at(HOME_LAT + 0.1, HOME_LON).groundSpeed(22.0)
				.battery(75).state()).orElseThrow();

		assertThat(estimate.distanceM()).isCloseTo(11_119.5, within(1.0));
		assertThat(estimate.consumptionMeasured()).isFalse();
		assertThat(estimate.consumptionPerMin()).isEqualTo(6.0);
		// 11119.5 m / 22 m/s = 8.42 min x 6 = 50.5 + 10 -> 61; 75 < 61 x 1.3 = 79.3.
		assertThat(estimate.requiredPercent()).isEqualTo(61);
		assertThat(estimate.remainingPercent()).isEqualTo(75);
		assertThat(estimate.level()).isEqualTo(ReturnEstimate.Level.WARNING);
		assertThat(estimate.unreachable()).isFalse();
	}

	@Test
	void aMeasuredConsumptionIsUsedButNotBelowTheMinimum() {
		home();
		tracker.record(1, Telemetry.T0, 80);
		tracker.record(1, Telemetry.T0.plusSeconds(30), 74);      // 12 %/min
		ReturnEstimate estimate = estimator.estimate(flying().at(HOME_LAT + 0.1, HOME_LON).battery(74).state())
				.orElseThrow();
		assertThat(estimate.consumptionMeasured()).isTrue();
		assertThat(estimate.consumptionPerMin()).isCloseTo(12.0, within(1e-9));
		// 8.42 min x 12 = 101.1 + 10 -> 112: CRITICAL.
		assertThat(estimate.requiredPercent()).isEqualTo(112);
		assertThat(estimate.level()).isEqualTo(ReturnEstimate.Level.CRITICAL);
		assertThat(estimate.unreachable()).isTrue();                // 112 > 74 + 10

		tracker.forget(1);
		tracker.record(1, Telemetry.T0, 74);
		tracker.record(1, Telemetry.T0.plusSeconds(30), 74);      // gliding: 0 %/min, taken as 1
		assertThat(estimator.consumption(1)).isEqualTo(1.0);
	}

	@Test
	void anUnknownHomeOrPositionGivesNoEstimate() {
		assertThat(estimator.estimate(flying().battery(50).state())).isEmpty();   // no home
		home();
		assertThat(estimator.estimate(drone().armed(true).battery(50).state())).isEmpty();  // no position
	}

	private void home() {
		when(landingService.home(any())).thenReturn(Optional.of(new LandingPlan(HOME_LAT, HOME_LON,
				LandingPlan.HomeSource.AUTOPILOT, 38.589, HOME_LON, 60, 0)));
	}

	private static Telemetry flying() {
		return drone().armed(true).altRel(150.0);
	}

}
