package com.otonomc3.core.alarm.rule;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.bingo.service.BatteryConsumptionTracker;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.bingo.service.ReturnEstimate;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * BINGO: a drone in the air (AIRBORNE, TAKING_OFF) has little more battery than it needs to fly home and land
 * (ReturnBatteryEstimator). WARNING while the remaining is below the required times otonom.bingo.warn-factor
 * ("Bingo yaklaşıyor: dönüş için %18 gerekli, kalan %22"), CRITICAL at or below the required; BingoReturn
 * sends the RTL of a CRITICAL one. A landing drone gets none: it is on its way down already.
 *
 * <p>It also feeds the consumption measurement (BatteryConsumptionTracker), once per evaluation, whenever the
 * drone is in the air or landing, and makes it forget the flight once the drone is on the ground; the
 * measurement runs while otonom.bingo.enabled is false too, for the card and the mission check. Unknown
 * battery, position or home: no alarm; old data (link not ONLINE): nothing at all.
 */
@Component
public class BingoRule implements AlarmRule {

	private static final Set<FlightPhase> IN_THE_AIR = EnumSet.of(FlightPhase.AIRBORNE, FlightPhase.TAKING_OFF);

	private final BingoProperties properties;
	private final FlightPhaseResolver phaseResolver;
	private final BatteryConsumptionTracker tracker;
	private final ReturnBatteryEstimator estimator;

	public BingoRule(BingoProperties properties, FlightPhaseResolver phaseResolver, BatteryConsumptionTracker tracker,
			ReturnBatteryEstimator estimator) {
		this.properties = properties;
		this.phaseResolver = phaseResolver;
		this.tracker = tracker;
		this.estimator = estimator;
	}

	@Override
	public Optional<AlarmCondition> evaluate(DroneLiveState state) {
		if (state.linkStatus() != LinkStatus.ONLINE) {
			return Optional.empty();
		}
		FlightPhase phase = phaseResolver.resolve(state);
		if (phase.onGround()) {
			tracker.forget(state.droneId());
			return Optional.empty();
		}
		TelemetryMessageDto.Battery battery = state.message().battery();
		Integer percent = battery == null ? null : battery.percent();
		if (percent == null) {
			return Optional.empty();
		}
		if (IN_THE_AIR.contains(phase) || phase == FlightPhase.LANDING) {
			tracker.record(state.droneId(), state.lastSeenAt(), percent);
		}
		if (!properties.enabled() || !IN_THE_AIR.contains(phase)) {
			return Optional.empty();
		}
		return estimator.estimate(state).flatMap(BingoRule::condition);
	}

	private static Optional<AlarmCondition> condition(ReturnEstimate estimate) {
		return switch (estimate.level()) {
			case NORMAL -> Optional.empty();
			case WARNING -> Optional.of(new AlarmCondition(AlarmType.BINGO, AlarmSeverity.WARNING,
					"Bingo yaklaşıyor: dönüş için %" + estimate.requiredPercent() + " gerekli, kalan %"
							+ estimate.remainingPercent()));
			case CRITICAL -> Optional.of(new AlarmCondition(AlarmType.BINGO, AlarmSeverity.CRITICAL,
					"Bingo: dönüş için %" + estimate.requiredPercent() + " gerekli, kalan %"
							+ estimate.remainingPercent()));
		};
	}

}
