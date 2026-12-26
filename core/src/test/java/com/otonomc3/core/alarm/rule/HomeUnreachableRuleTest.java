package com.otonomc3.core.alarm.rule;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;

import com.otonomc3.core.bingo.service.BatteryConsumptionTracker;
import com.otonomc3.core.bingo.service.ImpactZoneLocator;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.config.BingoProperties;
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
 * As in BingoRuleTest: home at 38.60, 39.30, the drone 11.1 km north of it at 22 m/s needs 61 %. With the 10-point
 * margin it cannot make it home with 50 % or less; 51 to 61 % is a CRITICAL BINGO only.
 */
@ExtendWith(MockitoExtension.class)
class HomeUnreachableRuleTest {

	private static final double HOME_LAT = 38.60;
	private static final double HOME_LON = 39.30;

	@Mock
	private LandingService landingService;

	private final BatteryConsumptionTracker tracker = new BatteryConsumptionTracker(BingoProperties.defaults());
	private HomeUnreachableRule rule;

	@BeforeEach
	void setUp() {
		rule = rule(BingoProperties.defaults());
		lenient().when(landingService.home(any())).thenReturn(Optional.of(new LandingPlan(HOME_LAT, HOME_LON,
				LandingPlan.HomeSource.AUTOPILOT, 38.589, HOME_LON, 60, 0)));
	}

	private HomeUnreachableRule rule(BingoProperties properties) {
		return new HomeUnreachableRule(properties, new FlightPhaseResolver(),
				new ReturnBatteryEstimator(properties, tracker, landingService));
	}

	@Test
	void requiredClearlyAboveTheRemainingIsCriticalAndSaysSo() {
		assertThat(rule.evaluate(far(50).state())).hasValueSatisfying(condition -> {
			assertThat(condition.type()).isEqualTo(AlarmType.HOME_UNREACHABLE);
			assertThat(condition.severity()).isEqualTo(AlarmSeverity.CRITICAL);
			assertThat(condition.message()).isEqualTo("Eve ulaşamaz: dönüş için %61 gerekli, kalan %50. Batarya eve "
					+ "dönüp inmeye yetmiyor; nereye ineceğine operatör karar vermeli (otomatik eylem yok)");
		});
	}

	@Test
	void anImpactPointInANoFlyZoneIsNamedInTheText() {
		ImpactZoneLocator locator = mock(ImpactZoneLocator.class);
		when(locator.zoneAt(anyDouble(), anyDouble())).thenReturn(Optional.of("Elazığ Havaalanı"));
		HomeUnreachableRule withZones = new HomeUnreachableRule(BingoProperties.defaults(), new FlightPhaseResolver(),
				new ReturnBatteryEstimator(BingoProperties.defaults(), tracker, landingService, locator));

		assertThat(withZones.evaluate(far(5).state())).hasValueSatisfying(condition -> assertThat(condition.message())
				.endsWith("(otomatik eylem yok); tahmini düşme noktası: Elazığ Havaalanı bölgesi"));
	}

	@Test
	void anImpactPointOutsideTheZonesAddsNothing() {
		ImpactZoneLocator locator = mock(ImpactZoneLocator.class);
		when(locator.zoneAt(anyDouble(), anyDouble())).thenReturn(Optional.empty());
		HomeUnreachableRule withZones = new HomeUnreachableRule(BingoProperties.defaults(), new FlightPhaseResolver(),
				new ReturnBatteryEstimator(BingoProperties.defaults(), tracker, landingService, locator));

		assertThat(withZones.evaluate(far(5).state())).hasValueSatisfying(condition -> assertThat(condition.message())
				.endsWith("(otomatik eylem yok)").doesNotContain("tahmini düşme"));
	}

	@Test
	void withinTheMarginItIsOnlyBingo() {
		assertThat(rule.evaluate(far(51).state())).isEmpty();      // 61 is not more than 51 + 10
		assertThat(rule.evaluate(far(61).state())).isEmpty();
		assertThat(rule.evaluate(far(80).state())).isEmpty();
	}

	@Test
	void theMarginComesFromTheSettings() {
		BingoProperties d = BingoProperties.defaults();
		HomeUnreachableRule strict = rule(new BingoProperties(true, true, d.defaultConsumptionPercentPerMin(),
				d.minConsumptionPercentPerMin(), d.consumptionWindow(), d.minMeasurement(), d.cruiseSpeedMs(),
				d.minGroundSpeedMs(), d.landingReservePercent(), d.safetyMarginPercent(), d.warnFactor(), 0,
				d.glideRatio(), d.impactRadiusFraction(), d.impactRadiusMinM(), d.unmeasuredRadiusFactor()));
		assertThat(strict.evaluate(far(60).state())).map(AlarmCondition::type).hasValue(AlarmType.HOME_UNREACHABLE);
		assertThat(strict.evaluate(far(61).state())).isEmpty();
	}

	@Test
	void onlyDronesInTheAirWithFreshKnownValues() {
		// On the ground.
		assertThat(rule.evaluate(drone().armed(false).altRel(0.0).at(HOME_LAT + 0.1, HOME_LON).battery(5).state()))
				.isEmpty();
		// Landing: already on its way down.
		assertThat(rule.evaluate(flying().mode("LAND").at(HOME_LAT + 0.1, HOME_LON).battery(5).state())).isEmpty();
		// Unknown battery.
		assertThat(rule.evaluate(flying().at(HOME_LAT + 0.1, HOME_LON).state())).isEmpty();
		// Old data.
		assertThat(rule.evaluate(far(5).state(LinkStatus.STALE))).isEmpty();
	}

	@Test
	void anUnknownHomeIsNoAlarm() {
		lenient().when(landingService.home(any())).thenReturn(Optional.empty());
		assertThat(rule.evaluate(far(5).state())).isEmpty();
	}

	@Test
	void offWithTheBingoProtection() {
		BingoProperties d = BingoProperties.defaults();
		HomeUnreachableRule disabled = rule(new BingoProperties(false, true, d.defaultConsumptionPercentPerMin(),
				d.minConsumptionPercentPerMin(), d.consumptionWindow(), d.minMeasurement(), d.cruiseSpeedMs(),
				d.minGroundSpeedMs(), d.landingReservePercent(), d.safetyMarginPercent(), d.warnFactor(),
				d.unreachableMarginPercent(), d.glideRatio(), d.impactRadiusFraction(), d.impactRadiusMinM(),
				d.unmeasuredRadiusFactor()));
		assertThat(disabled.evaluate(far(5).state())).isEmpty();
	}

	private static Telemetry flying() {
		return drone().armed(true).altRel(150.0);
	}

	private static Telemetry far(int battery) {
		return flying().at(HOME_LAT + 0.1, HOME_LON).groundSpeed(22.0).battery(battery);
	}

}
