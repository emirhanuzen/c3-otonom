package com.otonomc3.core.alarm.rule;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.otonomc3.core.drone.service.DroneLiveState;

/**
 * Checks a problem between drones on the whole fleet's live state (CollisionRiskRule). Implementations are
 * Spring beans; the alarm engine runs them after the rules of one drone, and keeps one alarm per pair and type.
 *
 * <p>As with {@link AlarmRule}: unknown (null) values never trigger, and data that is not ONLINE must not raise
 * anything. The engine freezes a pair's alarm while either drone is not ONLINE, whatever the rule reports.
 */
public interface FleetAlarmRule {

	/** @return the condition of every pair that has the problem now; pairs without it are left out */
	Map<DronePair, AlarmCondition> evaluate(List<DroneLiveState> states);

	/**
	 * Called at the end of every evaluation with the active alarms about pairs, all types, after the engine
	 * raised, updated and cleared them. A rule with hysteresis can use it to know which of its pairs have an
	 * alarm. Does nothing by default.
	 */
	default void afterEvaluation(List<PairAlarm> active, Instant now) {
	}

	/** An active alarm about a pair of drones, as the engine holds it. */
	record PairAlarm(DronePair pair, AlarmType type, long alarmId, AlarmSeverity severity) {
	}

}
