package com.otonomc3.core.bingo.service;

import java.util.Optional;
import java.util.OptionalDouble;

import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * The bingo estimate (otonom.bingo.*): the battery a drone needs to fly the straight line to its home
 * (LandingService#home) and land there,
 *
 * <pre>
 * required = distance / return speed x consumption + landing reserve + safety margin
 * </pre>
 *
 * The return speed is the measured ground speed, but never more than cruise-speed-ms (the way home may be
 * against the wind that pushes the drone now) and cruise-speed-ms when the ground speed is unknown or below
 * min-ground-speed-ms. The consumption is the one measured in this flight (BatteryConsumptionTracker), never
 * below min-consumption-percent-per-min, else default-consumption-percent-per-min.
 */
@Component
public class ReturnBatteryEstimator {

	/** Mean Earth radius (m). */
	private static final double EARTH_RADIUS_M = 6_371_008.8;
	private static final double SECONDS_PER_MINUTE = 60;

	private final BingoProperties properties;
	private final BatteryConsumptionTracker tracker;
	private final LandingService landingService;

	public ReturnBatteryEstimator(BingoProperties properties, BatteryConsumptionTracker tracker,
			LandingService landingService) {
		this.properties = properties;
		this.tracker = tracker;
		this.landingService = landingService;
	}

	/** Empty when the drone's position or its home is unknown. */
	public Optional<ReturnEstimate> estimate(DroneLiveState state) {
		TelemetryMessageDto message = state.message();
		TelemetryMessageDto.Position position = message.position();
		if (position == null || position.lat() == null || position.lon() == null) {
			return Optional.empty();
		}
		Optional<LandingPlan> home = landingService.home(state);
		if (home.isEmpty()) {
			return Optional.empty();
		}
		double distance = distanceM(position.lat(), position.lon(), home.get().homeLat(), home.get().homeLon());
		double speed = returnSpeed(message.velocity() == null ? null : message.velocity().groundSpeed());
		OptionalDouble measured = tracker.measuredRate(state.droneId());
		double consumption = consumption(measured);
		int required = requiredPercent(distance, speed, consumption);
		Integer remaining = message.battery() == null ? null : message.battery().percent();
		return Optional.of(new ReturnEstimate(distance, speed, consumption, measured.isPresent(), required, remaining,
				level(remaining, required), unreachable(remaining, required)));
	}

	/** The drone's home [lat, lon] (LandingService#home); empty when unknown. */
	public Optional<double[]> home(DroneLiveState state) {
		return landingService.home(state).map(plan -> new double[] { plan.homeLat(), plan.homeLon() });
	}

	/** The cruise speed the missions are estimated with (otonom.bingo.cruise-speed-ms). */
	public double cruiseSpeed() {
		return properties.cruiseSpeedMs();
	}

	/** The default consumption (%/min), for a mission validated without a drone. */
	public double defaultConsumption() {
		return properties.defaultConsumptionPercentPerMin();
	}

	/** The measured consumption of the drone (not below the minimum), else the default; %/min. */
	public double consumption(int droneId) {
		return consumption(tracker.measuredRate(droneId));
	}

	/**
	 * The battery (%) to fly distanceM at speedMs with consumptionPerMin, plus the landing reserve and the
	 * safety margin, rounded up.
	 */
	public int requiredPercent(double distanceM, double speedMs, double consumptionPerMin) {
		double minutes = distanceM / speedMs / SECONDS_PER_MINUTE;
		// A hair below an integer (floating-point noise) is not rounded up to the next one.
		return (int) Math.ceil(minutes * consumptionPerMin + properties.reservePercent() - 1e-9);
	}

	/** CRITICAL at or below the required, WARNING below the required times warn-factor; NORMAL when unknown. */
	public ReturnEstimate.Level level(Integer remainingPercent, int requiredPercent) {
		if (remainingPercent == null) {
			return ReturnEstimate.Level.NORMAL;
		}
		if (remainingPercent <= requiredPercent) {
			return ReturnEstimate.Level.CRITICAL;
		}
		return remainingPercent < requiredPercent * properties.warnFactor() ? ReturnEstimate.Level.WARNING
				: ReturnEstimate.Level.NORMAL;
	}

	/**
	 * The drone cannot make it home: the required is more than the remaining plus unreachable-margin-percent
	 * (the margin keeps an estimate a little too high from calling it). False when the remaining is unknown.
	 */
	public boolean unreachable(Integer remainingPercent, int requiredPercent) {
		return remainingPercent != null && requiredPercent > remainingPercent + properties.unreachableMarginPercent();
	}

	/** The measured ground speed up to the cruise speed; the cruise speed when it is unknown or too low. */
	public double returnSpeed(Double groundSpeed) {
		if (groundSpeed == null || !Double.isFinite(groundSpeed) || groundSpeed < properties.minGroundSpeedMs()) {
			return properties.cruiseSpeedMs();
		}
		return Math.min(groundSpeed, properties.cruiseSpeedMs());
	}

	private double consumption(OptionalDouble measured) {
		return measured.isPresent() ? Math.max(measured.getAsDouble(), properties.minConsumptionPercentPerMin())
				: properties.defaultConsumptionPercentPerMin();
	}

	/** Haversine distance (m). */
	public static double distanceM(double lat1, double lon1, double lat2, double lon2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLon = Math.toRadians(lon2 - lon1);
		double h = Math.pow(Math.sin(dLat / 2), 2)
				+ Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLon / 2), 2);
		return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
	}

}
