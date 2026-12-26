package com.otonomc3.core.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The "bingo" (return energy) estimate, under {@code otonom.bingo.*}: how much battery a drone needs to fly
 * home and land (ReturnBatteryEstimator), the BINGO alarm (BingoRule), its automatic RTL (BingoReturn) and the
 * range warning of a mission (MissionChecker):
 *
 * <pre>
 * required % = distance home / return speed (min) x consumption (%/min) + landingReservePercent + safetyMarginPercent
 * </pre>
 *
 * @param enabled                         the BINGO alarm is raised; the consumption is measured either way
 * @param autoRtl                         a drone whose BINGO alarm turns CRITICAL gets RTL once (BingoReturn)
 * @param defaultConsumptionPercentPerMin the consumption when it is not measured (yet), and of missions
 *                                        validated without a measurement; SITL's plane at cruise uses about 6
 * @param minConsumptionPercentPerMin     a measured consumption is never taken as lower than this (a reading
 *                                        that did not change in the window is not "free flight")
 * @param consumptionWindow               the consumption is the battery percentage's fall over this sliding window
 * @param minMeasurement                  the window must span at least this long before it counts as measured
 * @param cruiseSpeedMs                   the return speed; also the most the measured ground speed is taken as,
 *                                        because the way home may be against the wind that pushes the drone now
 * @param minGroundSpeedMs                a ground speed below this (circling, taking off) is not used: the
 *                                        cruise speed is
 * @param landingReservePercent           the landing at the home: approach, circling down, touchdown
 * @param safetyMarginPercent             on top of everything, for wind and the estimate's error
 * @param warnFactor                      WARNING ("bingo yaklaşıyor") while the remaining battery is below the
 *                                        required times this; CRITICAL at or below the required
 * @param unreachableMarginPercent        HOME_UNREACHABLE (HomeUnreachableRule) while the required battery is more
 *                                        than the remaining plus this many percentage points: the drone cannot
 *                                        make it home even with the estimate's error; no automatic action
 * @param glideRatio                      for the estimated impact point of a drone that cannot make it home
 *                                        (ReturnBatteryEstimator#impactPoint): once the battery is spent the
 *                                        motor stops and the plane glides this many metres per metre of height
 *                                        above home
 * @param impactRadiusFraction            the impact point's uncertainty radius is this fraction of the distance
 *                                        flown to it (powered and gliding) ...
 * @param impactRadiusMinM                ... but never less than this many metres ...
 * @param unmeasuredRadiusFactor          ... and this many times larger while the consumption is not measured
 *                                        in this flight (the default one is used)
 */
@ConfigurationProperties("otonom.bingo")
public record BingoProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("true") boolean autoRtl,
		@DefaultValue("6") double defaultConsumptionPercentPerMin,
		@DefaultValue("1") double minConsumptionPercentPerMin,
		@DefaultValue("60s") Duration consumptionWindow,
		@DefaultValue("20s") Duration minMeasurement,
		@DefaultValue("22") double cruiseSpeedMs,
		@DefaultValue("5") double minGroundSpeedMs,
		@DefaultValue("5") double landingReservePercent,
		@DefaultValue("5") double safetyMarginPercent,
		@DefaultValue("1.3") double warnFactor,
		@DefaultValue("10") double unreachableMarginPercent,
		@DefaultValue("8") double glideRatio,
		@DefaultValue("0.2") double impactRadiusFraction,
		@DefaultValue("150") double impactRadiusMinM,
		@DefaultValue("2") double unmeasuredRadiusFactor) {

	public BingoProperties {
		if (!(defaultConsumptionPercentPerMin > 0) || !(minConsumptionPercentPerMin > 0)
				|| !(cruiseSpeedMs > 0) || minGroundSpeedMs < 0) {
			throw new IllegalArgumentException("otonom.bingo.*-consumption-percent-per-min and cruise-speed-ms must "
					+ "be positive, min-ground-speed-ms not negative");
		}
		if (landingReservePercent < 0 || safetyMarginPercent < 0) {
			throw new IllegalArgumentException(
					"otonom.bingo.landing-reserve-percent and safety-margin-percent must not be negative");
		}
		if (!(unreachableMarginPercent >= 0)) {
			throw new IllegalArgumentException(
					"otonom.bingo.unreachable-margin-percent must not be negative, was " + unreachableMarginPercent);
		}
		if (!(glideRatio >= 0) || !(impactRadiusFraction >= 0) || !(impactRadiusMinM >= 0)
				|| !(unmeasuredRadiusFactor >= 1)) {
			throw new IllegalArgumentException("otonom.bingo.glide-ratio, impact-radius-fraction and "
					+ "impact-radius-min-m must not be negative, unmeasured-radius-factor must be at least 1");
		}
		if (!(warnFactor >= 1)) {
			throw new IllegalArgumentException("otonom.bingo.warn-factor must be at least 1, was " + warnFactor);
		}
		if (consumptionWindow.isNegative() || consumptionWindow.isZero() || minMeasurement.isNegative()
				|| minMeasurement.compareTo(consumptionWindow) > 0) {
			throw new IllegalArgumentException("otonom.bingo.consumption-window must be positive and min-measurement "
					+ "between 0 and it");
		}
	}

	/** The defaults of application.properties, for tests. */
	public static BingoProperties defaults() {
		return new BingoProperties(true, true, 6, 1, Duration.ofSeconds(60), Duration.ofSeconds(20), 22, 5, 5, 5, 1.3,
				10, 8, 0.2, 150, 2);
	}

	/** The part of the required battery that does not depend on the distance. */
	public double reservePercent() {
		return landingReservePercent + safetyMarginPercent;
	}

}
