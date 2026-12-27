package com.otonomc3.core.operation.service;

import java.util.Optional;

import com.otonomc3.core.alarm.rule.AlarmSeverity;

/**
 * Reads back what an ALARM or STATUS_CHANGED row of the operation log tells: the log keeps it only in the
 * summary text, which {@link OperationEventSummary} writes from the same constants (a round trip test ties
 * the two together). Used by the flight replay for its timeline markers and by the operation report for the
 * highest severity of an alarm.
 */
public final class OperationEventKinds {

	/** What happened to an alarm. */
	public enum AlarmEventKind {
		RAISED, ESCALATED, ACKNOWLEDGED, CLEARED
	}

	/**
	 * @param severity the alarm's severity the row tells; null when the row does not say (a pair's alarm
	 *                 raised as a WARNING, or before the text told a CRITICAL one; an acknowledgement or a
	 *                 clearing)
	 */
	public record AlarmEvent(AlarmEventKind kind, AlarmSeverity severity) {
	}

	private static final String SEPARATOR = ": ";

	private OperationEventKinds() {
	}

	/** Empty when the summary is not one OperationEventSummary writes for an alarm (e.g. an older text). */
	public static Optional<AlarmEvent> alarm(String summary) {
		if (summary == null) {
			return Optional.empty();
		}
		// "<drones>: <what>: <message>"; the drone labels hold no ": ".
		int first = summary.indexOf(SEPARATOR);
		if (first < 0) {
			return Optional.empty();
		}
		int start = first + SEPARATOR.length();
		int end = summary.indexOf(SEPARATOR, start);
		String what = end < 0 ? summary.substring(start) : summary.substring(start, end);
		return Optional.ofNullable(alarmWhat(what));
	}

	private static AlarmEvent alarmWhat(String what) {
		if (what.equals(OperationEventSummary.RAISED_CRITICAL)) {
			return new AlarmEvent(AlarmEventKind.RAISED, AlarmSeverity.CRITICAL);
		}
		if (what.equals(OperationEventSummary.RAISED_WARNING)) {
			return new AlarmEvent(AlarmEventKind.RAISED, AlarmSeverity.WARNING);
		}
		if (what.equals(OperationEventSummary.ESCALATED)) {
			return new AlarmEvent(AlarmEventKind.ESCALATED, AlarmSeverity.CRITICAL);
		}
		if (what.equals(OperationEventSummary.ACKNOWLEDGED)) {
			return new AlarmEvent(AlarmEventKind.ACKNOWLEDGED, null);
		}
		// "Alarm kapandı" or, for a pair, "Alarm kapandı (en yakın 41 m / 4 m)".
		if (what.equals(OperationEventSummary.CLEARED) || what.startsWith(OperationEventSummary.CLEARED + " (")) {
			return new AlarmEvent(AlarmEventKind.CLEARED, null);
		}
		for (String label : new String[] { OperationEventSummary.COLLISION_LABEL, OperationEventSummary.PAIR_LABEL }) {
			if (what.equals(label + OperationEventSummary.PAIR_RAISED_SUFFIX)) {
				return new AlarmEvent(AlarmEventKind.RAISED, null);
			}
			if (what.equals(label + OperationEventSummary.PAIR_RAISED_CRITICAL_SUFFIX)) {
				return new AlarmEvent(AlarmEventKind.RAISED, AlarmSeverity.CRITICAL);
			}
			if (what.equals(label + OperationEventSummary.PAIR_ESCALATED_SUFFIX)) {
				return new AlarmEvent(AlarmEventKind.ESCALATED, AlarmSeverity.CRITICAL);
			}
		}
		return null;
	}

	/** The action a STATUS_CHANGED row tells about; empty for any other text. */
	public static Optional<OperationAction> status(String summary) {
		if (summary == null || !summary.startsWith(OperationEventSummary.STATUS_PREFIX)) {
			return Optional.empty();
		}
		String done = summary.substring(OperationEventSummary.STATUS_PREFIX.length());
		for (OperationAction action : OperationAction.values()) {
			if (action.done().equals(done)) {
				return Optional.of(action);
			}
		}
		return Optional.empty();
	}

}
