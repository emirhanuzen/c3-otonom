package com.otonomc3.core.alarm.rule;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.otonomc3.core.config.AlarmProperties;
import com.otonomc3.core.config.ConflictProperties;
import com.otonomc3.core.conflict.dto.ConflictDto;
import com.otonomc3.core.conflict.service.ConflictAssessment;
import com.otonomc3.core.conflict.service.ConflictDetector;
import com.otonomc3.core.conflict.service.ConflictLevel;
import com.otonomc3.core.conflict.service.ConflictService;
import com.otonomc3.core.conflict.service.ConflictService.ClosestApproach;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.LinkStatus;
import org.springframework.stereotype.Component;

/**
 * COLLISION_RISK, one alarm per pair of airborne drones that are predicted to come too close
 * (docs/design/carpisma-uyarisi.md, section 4). The prediction is {@link ConflictDetector}'s; this rule adds the
 * hysteresis (4.4), all of it here so the engine stays as it is:
 * <ul>
 * <li>none to WARNING: the warn condition in raise-confirmations evaluations in a row (one noisy sample does not
 * raise anything);</li>
 * <li>none or WARNING to CRITICAL: the critical condition once;</li>
 * <li>CRITICAL to WARNING: the critical condition, with the thresholds widened by release-factor, not seen for
 * otonom.conflict.critical-hold (10 s), so one approach is one alarm that stays CRITICAL through a short gap in
 * the prediction (ISA-18.2: no flapping);</li>
 * <li>WARNING to cleared: the widened warn condition not seen for otonom.conflict.clear-after. The rule keeps
 * reporting WARNING for clear-after minus the engine's otonom.alarm.clear-after, and the engine clears after its
 * own delay, so the alarm goes after clear-after in all.</li>
 * </ul>
 * The widened (release) conditions count when either the straight line or the turn prediction sees them
 * ({@link ConflictAssessment#releaseLevel()}): an active alarm clears only when both say safe.
 * Which pairs have an alarm, and of which severity, the rule learns from the engine after every evaluation.
 *
 * <p>Old data raises nothing (decision 8): a drone that is not ONLINE is left out of the prediction. While a drone
 * of a pair with an alarm is not ONLINE, the engine freezes the alarm and the rule keeps its timers moving
 * with it, so once the link is back the condition gets the full clear-after on fresh data.
 *
 * <p>After every evaluation the live geometry of the pairs with an alarm goes to {@link ConflictService}
 * (/topic/conflicts), with each alarm's closest approach so far. The rule only warns: nothing is sent to a drone.
 */
@Component
public class CollisionRiskRule implements FleetAlarmRule {

	private final ConflictProperties properties;
	private final ConflictDetector detector;
	private final ConflictService conflicts;
	private final Clock clock;
	/** How long the rule keeps reporting a WARNING whose widened condition is gone, before the engine's delay. */
	private final Duration holdBeforeClear;

	// Only touched by the alarm evaluation, which never runs concurrently.
	private final Map<DronePair, PairState> pairs = new HashMap<>();
	private Map<DronePair, PairAlarm> active = Map.of();
	private Map<Integer, LinkStatus> links = Map.of();
	/** Drones that were not ONLINE in the previous evaluation: the engine still holds their pairs once. */
	private Set<Integer> previouslyNotOnline = Set.of();

	public CollisionRiskRule(ConflictProperties properties, AlarmProperties alarmProperties, ConflictDetector detector,
			ConflictService conflicts, Clock clock) {
		this.properties = properties;
		this.detector = detector;
		this.conflicts = conflicts;
		this.clock = clock;
		Duration hold = properties.clearAfter().minus(alarmProperties.clearAfter());
		this.holdBeforeClear = hold.isNegative() ? Duration.ZERO : hold;
	}

	@Override
	public Map<DronePair, AlarmCondition> evaluate(List<DroneLiveState> states) {
		Instant now = clock.instant();
		Map<Integer, LinkStatus> linkStatuses = new HashMap<>();
		states.forEach(state -> linkStatuses.put(state.droneId(), state.linkStatus()));
		Set<Integer> notOnline = new HashSet<>();
		links.forEach((droneId, status) -> {
			if (status != LinkStatus.ONLINE) {
				notOnline.add(droneId);
			}
		});
		previouslyNotOnline = notOnline;
		links = linkStatuses;
		if (!properties.enabled()) {
			return Map.of();
		}
		Map<DronePair, ConflictAssessment> assessed = detector.assess(detector.tracks(states), now);
		Set<DronePair> candidates = new LinkedHashSet<>(assessed.keySet());
		candidates.addAll(active.keySet());
		candidates.addAll(pairs.keySet());

		Map<DronePair, AlarmCondition> conditions = new HashMap<>();
		for (DronePair pair : candidates) {
			PairState state = pairs.computeIfAbsent(pair, key -> new PairState());
			ConflictAssessment assessment = assessed.get(pair);
			state.fresh = assessment != null;
			if (assessment != null) {
				state.last = assessment;
			}
			PairAlarm alarm = active.get(pair);
			AlarmSeverity severity = alarm == null ? raise(state, assessment, now) : keep(pair, state, alarm, assessment, now);
			if (severity != null) {
				conditions.put(pair, new AlarmCondition(AlarmType.COLLISION_RISK, severity, message(state.last)));
			}
		}
		return conditions;
	}

	/** A pair without an alarm: CRITICAL at once, WARNING after raise-confirmations evaluations in a row. */
	private AlarmSeverity raise(PairState state, ConflictAssessment assessment, Instant now) {
		ConflictLevel level = assessment == null ? ConflictLevel.NONE : assessment.level();
		if (level == ConflictLevel.CRITICAL) {
			state.start(assessment, now, true);
			return AlarmSeverity.CRITICAL;
		}
		if (level == ConflictLevel.WARNING && ++state.warningsInRow >= properties.raiseConfirmations()) {
			state.start(assessment, now, false);
			return AlarmSeverity.WARNING;
		}
		if (level == ConflictLevel.NONE) {
			state.warningsInRow = 0;
		}
		return null;
	}

	/** A pair with an alarm: its severity now, or null when the rule lets the engine clear it. */
	private AlarmSeverity keep(DronePair pair, PairState state, PairAlarm alarm, ConflictAssessment assessment,
			Instant now) {
		if (isHeld(pair)) {
			// The engine holds the alarm; the condition counts as seen, as the engine counts it.
			state.lastWarningSeen = now;
			if (alarm.severity() == AlarmSeverity.CRITICAL) {
				state.lastCriticalSeen = now;
			}
			return null;
		}
		if (assessment != null) {
			state.observe(assessment);
			if (assessment.releaseLevel() == ConflictLevel.CRITICAL) {
				state.lastCriticalSeen = now;
			}
			if (assessment.releaseLevel() != ConflictLevel.NONE) {
				state.lastWarningSeen = now;
			}
		}
		if (assessment != null && assessment.level() == ConflictLevel.CRITICAL) {
			return AlarmSeverity.CRITICAL;
		}
		if (alarm.severity() == AlarmSeverity.CRITICAL) {
			if (state.lastCriticalSeen != null
					&& Duration.between(state.lastCriticalSeen, now).compareTo(properties.criticalHold()) < 0) {
				return AlarmSeverity.CRITICAL;
			}
			// Down to WARNING first; the clearing then counts from here.
			state.lastWarningSeen = now;
			return AlarmSeverity.WARNING;
		}
		if (state.lastWarningSeen != null && Duration.between(state.lastWarningSeen, now).compareTo(holdBeforeClear) <= 0) {
			return AlarmSeverity.WARNING;
		}
		return null;
	}

	/** As the engine: frozen now, or in the previous evaluation (the evaluation of a thaw still holds). */
	private boolean isHeld(DronePair pair) {
		return isFrozen(pair) || previouslyNotOnline.contains(pair.low()) || previouslyNotOnline.contains(pair.high());
	}

	/** One of the pair is not ONLINE now (or not known at all). */
	private boolean isFrozen(DronePair pair) {
		return links.get(pair.low()) != LinkStatus.ONLINE || links.get(pair.high()) != LinkStatus.ONLINE;
	}

	@Override
	public void afterEvaluation(List<PairAlarm> activeAlarms, Instant now) {
		Map<DronePair, PairAlarm> collision = new HashMap<>();
		activeAlarms.stream().filter(alarm -> alarm.type() == AlarmType.COLLISION_RISK)
				.forEach(alarm -> collision.put(alarm.pair(), alarm));
		active = collision;
		// A pair is forgotten once it has no alarm and is not counting towards one.
		pairs.entrySet().removeIf(entry -> !collision.containsKey(entry.getKey()) && entry.getValue().warningsInRow == 0);

		List<ConflictDto> list = new ArrayList<>();
		Map<Long, ClosestApproach> closest = new HashMap<>();
		for (PairAlarm alarm : collision.values()) {
			PairState state = pairs.get(alarm.pair());
			if (state == null || state.last == null) {
				continue;
			}
			list.add(dto(alarm, state));
			if (state.closest != null) {
				closest.put(alarm.alarmId(), state.closest);
			}
		}
		list.sort(Comparator.comparing((ConflictDto conflict) -> conflict.severity() != AlarmSeverity.CRITICAL)
				.thenComparingDouble(ConflictDto::tCpaS).thenComparingInt(ConflictDto::droneId)
				.thenComparingInt(ConflictDto::peerDroneId));
		conflicts.publish(list, closest);
	}

	/**
	 * The pair's live geometry. Stale: from the last fresh computation, as it was. Otherwise t_cpa is 0 once
	 * the condition has gone (passed, apart, or no longer computed) while the alarm waits to clear.
	 */
	private ConflictDto dto(PairAlarm alarm, PairState state) {
		ConflictAssessment a = state.last;
		boolean stale = isFrozen(alarm.pair());
		boolean passing = !stale && (!state.fresh || a.releaseLevel() == ConflictLevel.NONE);
		Double tLos = alarm.severity() == AlarmSeverity.CRITICAL ? a.tLosCriticalS() : a.tLosWarningS();
		return new ConflictDto(alarm.pair().low(), alarm.pair().high(), alarm.alarmId(), alarm.severity(),
				passing ? 0 : round1(a.tCpaS()), passing || tLos == null ? null : round1(tLos), round1(a.horizontalM()),
				round1(a.verticalM()), round1(a.cpaHorizontalM()), round1(a.cpaVerticalM()), a.cpaLow(), a.cpaHigh(),
				stale, a.computedAt());
	}

	/**
	 * The stored message tells the situation when the alarm is raised or changes severity (the seconds then run in
	 * the live list): "18 sn içinde 35 m yatay, 5 m dikey yaklaşacak (şu an 790 m / 6 m)".
	 */
	static String message(ConflictAssessment a) {
		if (a.tCpaS() < 0.5) {
			return String.format(Locale.ROOT, "Şu an %d m yatay, %d m dikey ayrımda; yaklaşmıyorlar",
					Math.round(a.horizontalM()), Math.round(a.verticalM()));
		}
		return String.format(Locale.ROOT, "%d sn içinde %d m yatay, %d m dikey yaklaşacak (şu an %d m / %d m)",
				Math.max(1, Math.round(a.tCpaS())), Math.round(a.cpaHorizontalM()), Math.round(a.cpaVerticalM()),
				Math.round(a.horizontalM()), Math.round(a.verticalM()));
	}

	private static double round1(double value) {
		return Math.round(value * 10) / 10.0;
	}

	/** What the rule keeps of one pair. */
	private static final class PairState {

		/** Evaluations in a row with the warn condition, while the pair has no alarm. */
		int warningsInRow;
		/** The newest fresh assessment. */
		ConflictAssessment last;
		/** last was computed in the latest evaluation. */
		boolean fresh;
		/** The last time the widened conditions held (or the pair was frozen); null before the alarm. */
		Instant lastWarningSeen;
		Instant lastCriticalSeen;
		/** The smallest horizontal distance (and the vertical one then) since the alarm was raised. */
		ClosestApproach closest;

		void start(ConflictAssessment assessment, Instant now, boolean critical) {
			warningsInRow = 0;
			lastWarningSeen = now;
			lastCriticalSeen = critical ? now : null;
			closest = new ClosestApproach(assessment.horizontalM(), assessment.verticalM());
		}

		void observe(ConflictAssessment assessment) {
			if (closest == null || assessment.horizontalM() < closest.horizontalM()) {
				closest = new ClosestApproach(assessment.horizontalM(), assessment.verticalM());
			}
		}

	}

}
