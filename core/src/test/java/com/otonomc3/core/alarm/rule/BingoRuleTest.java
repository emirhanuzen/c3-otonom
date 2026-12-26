package com.otonomc3.core.alarm.rule;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import com.otonomc3.core.bingo.service.BatteryConsumptionTracker;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Home at 38.60, 39.30; the drone 0.1° north of it (11.1 km) at 22 m/s with the default 6 %/min needs
 * 8.42 min x 6 + 10 = 61 %: CRITICAL at 61 or less, WARNING below 79.3.
 */
@ExtendWith(MockitoExtension.class)
class BingoRuleTest {

	private static final double HOME_LAT = 38.60;
	private static final double HOME_LON = 39.30;

	@Mock
	private LandingService landingService;

	private final BatteryConsumptionTracker tracker = new BatteryConsumptionTracker(BingoProperties.defaults());
	private BingoRule rule;

	@BeforeEach
	void setUp() {
		rule = rule(BingoProperties.defaults());
		lenient().when(landingService.home(any())).thenReturn(Optional.of(new LandingPlan(HOME_LAT, HOME_LON,
				LandingPlan.HomeSource.AUTOPILOT, 38.589, HOME_LON, 60, 0)));
	}

	private BingoRule rule(BingoProperties properties) {
		return new BingoRule(properties, new FlightPhaseResolver(), tracker,
				new ReturnBatteryEstimator(properties, tracker, landingService));
	}

	@Test
	void enoughBatteryIsNoAlarm() {
		assertThat(rule.evaluate(far(80).state())).isEmpty();
	}

	@Test
	void belowTheRequiredTimesTheFactorIsAWarning() {
		assertThat(rule.evaluate(far(79).state())).hasValueSatisfying(condition -> {
			assertThat(condition.type()).isEqualTo(AlarmType.BINGO);
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.WARNING);
			assertThat(condition.message()).isEqualTo("Bingo yaklaşıyor: dönüş için %61 gerekli, kalan %79");
		});
		assertThat(rule.evaluate(far(62).state())).map(AlarmCondition::severity).hasValue(AlarmSeverity.WARNING);
	}

	@Test
	void atTheRequiredIsCritical() {
		assertThat(rule.evaluate(far(61).state())).hasValueSatisfying(condition -> {
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.CRITICAL);
			assertThat(condition.message()).isEqualTo("Bingo: dönüş için %61 gerekli, kalan %61");
		});
	}

	@Test
	void nearHomeTheReservesAreWhatIsNeeded() {
		// 1.1 km: 0.84 min x 6 = 5.1 + 10 -> 16; 20 < 20.8 is a WARNING, 16 CRITICAL.
		Telemetry near = flying().at(HOME_LAT + 0.01, HOME_LON).groundSpeed(22.0);
		assertThat(rule.evaluate(near.battery(20).state())).map(AlarmCondition::severity)
				.hasValue(AlarmSeverity.WARNING);
		assertThat(rule.evaluate(near.battery(16).state())).map(AlarmCondition::severity)
				.hasValue(AlarmSeverity.CRITICAL);
	}

	@Test
	void theMeasuredConsumptionRaisesTheRequirement() {
		// 70 % is enough at 6 %/min; a drain of 12 %/min needs 112 %.
		assertThat(rule.evaluate(far(80).at(Telemetry.T0))).isEmpty();
		assertThat(rule.evaluate(far(76).at(Telemetry.T0.plusSeconds(20)))).hasValueSatisfying(condition -> {
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.CRITICAL);
			assertThat(condition.message()).isEqualTo("Bingo: dönüş için %112 gerekli, kalan %76");
		});
	}

	@Test
	void onlyDronesInTheAirAndOnlyWithKnownValues() {
		// On the ground (and the measurement is forgotten).
		assertThat(rule.evaluate(drone().armed(false).altRel(0.0).at(HOME_LAT + 0.1, HOME_LON).battery(20).state()))
				.isEmpty();
		// Landing: on its way down already.
		assertThat(rule.evaluate(flying().mode("LAND").at(HOME_LAT + 0.1, HOME_LON).battery(20).state())).isEmpty();
		// Unknown battery.
		assertThat(rule.evaluate(flying().at(HOME_LAT + 0.1, HOME_LON).state())).isEmpty();
		// Old data.
		assertThat(rule.evaluate(far(20).state(LinkStatus.STALE))).isEmpty();
	}

	@Test
	void anUnknownHomeIsNoAlarm() {
		lenient().when(landingService.home(any())).thenReturn(Optional.empty());
		assertThat(rule.evaluate(far(20).state())).isEmpty();
	}

	@Test
	void disabledItRaisesNothingButStillMeasures() {
		BingoProperties defaults = BingoProperties.defaults();
		BingoRule disabled = rule(new BingoProperties(false, true, defaults.defaultConsumptionPercentPerMin(),
				defaults.minConsumptionPercentPerMin(), defaults.consumptionWindow(), defaults.minMeasurement(),
				defaults.cruiseSpeedMs(), defaults.minGroundSpeedMs(), defaults.landingReservePercent(),
				defaults.safetyMarginPercent(), defaults.warnFactor(), defaults.unreachableMarginPercent(),
				defaults.glideRatio(), defaults.impactRadiusFraction(), defaults.impactRadiusMinM(),
				defaults.unmeasuredRadiusFactor()));

		assertThat(disabled.evaluate(far(20).at(Telemetry.T0))).isEmpty();
		assertThat(disabled.evaluate(far(18).at(Telemetry.T0.plusSeconds(20)))).isEmpty();
		assertThat(tracker.measuredRate(1)).hasValue(6.0);
	}

	private static Telemetry flying() {
		return drone().armed(true).altRel(150.0);
	}

	private static Bound far(int battery) {
		return new Bound(flying().at(HOME_LAT + 0.1, HOME_LON).groundSpeed(22.0).battery(battery));
	}

	/** A telemetry received at a chosen time, for the consumption measurement. */
	private record Bound(Telemetry telemetry) {

		DroneLiveState state() {
			return telemetry.state();
		}

		DroneLiveState state(LinkStatus link) {
			return telemetry.state(link);
		}

		DroneLiveState at(Instant receivedAt) {
			return new DroneLiveState(telemetry.message(), receivedAt, Duration.ZERO, LinkStatus.ONLINE);
		}

		Bound at(double lat, double lon) {
			return new Bound(telemetry.at(lat, lon));
		}

	}

}
