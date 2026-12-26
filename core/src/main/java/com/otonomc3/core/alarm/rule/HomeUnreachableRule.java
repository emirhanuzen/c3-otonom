package com.otonomc3.core.alarm.rule;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.bingo.service.ImpactPoint;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.bingo.service.ReturnEstimate;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import org.springframework.stereotype.Component;

/**
 * HOME_UNREACHABLE (CRITICAL): a drone in the air (AIRBORNE, TAKING_OFF) needs clearly more battery to fly home and
 * land than it has, i.e. more than the remaining plus otonom.bingo.unreachable-margin-percent
 * (ReturnBatteryEstimator#unreachable). It comes on top of the CRITICAL BINGO alarm, which keeps its automatic RTL
 * (BingoReturn); this one sends nothing, because the way home will not do and where to put the drone down instead
 * is the operator's call. Off with otonom.bingo.enabled=false, like BINGO. Old data (link not ONLINE), a landing
 * drone or an unknown battery, position or home: no alarm. The consumption measurement is fed by BingoRule only.
 * When the estimated impact point (ReturnEstimate#impactPoint) lies in a no-fly zone, the text names the zone;
 * like the rest of the text, it is the one of the evaluation that raised the alarm.
 */
@Component
public class HomeUnreachableRule implements AlarmRule {

	private static final Set<FlightPhase> IN_THE_AIR = EnumSet.of(FlightPhase.AIRBORNE, FlightPhase.TAKING_OFF);

	private final BingoProperties properties;
	private final FlightPhaseResolver phaseResolver;
	private final ReturnBatteryEstimator estimator;

	public HomeUnreachableRule(BingoProperties properties, FlightPhaseResolver phaseResolver,
			ReturnBatteryEstimator estimator) {
		this.properties = properties;
		this.phaseResolver = phaseResolver;
		this.estimator = estimator;
	}

	@Override
	public Optional<AlarmCondition> evaluate(DroneLiveState state) {
		if (!properties.enabled() || state.linkStatus() != LinkStatus.ONLINE
				|| !IN_THE_AIR.contains(phaseResolver.resolve(state))) {
			return Optional.empty();
		}
		return estimator.estimate(state).filter(ReturnEstimate::unreachable).map(HomeUnreachableRule::condition);
	}

	private static AlarmCondition condition(ReturnEstimate estimate) {
		return new AlarmCondition(AlarmType.HOME_UNREACHABLE, AlarmSeverity.CRITICAL,
				"Eve ulaşamaz: dönüş için %" + estimate.requiredPercent() + " gerekli, kalan %"
						+ estimate.remainingPercent() + ". Batarya eve dönüp inmeye yetmiyor; nereye ineceğine "
						+ "operatör karar vermeli (otomatik eylem yok)" + impactText(estimate.impactPoint()));
	}

	/** "; tahmini düşme noktası: <zone> bölgesi" while the estimated impact point lies in a no-fly zone. */
	private static String impactText(ImpactPoint impact) {
		return impact != null && impact.insideZone() ? "; tahmini düşme noktası: " + impact.zoneName() + " bölgesi"
				: "";
	}

}
