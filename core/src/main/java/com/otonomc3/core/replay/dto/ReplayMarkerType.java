package com.otonomc3.core.replay.dto;

/** What a timeline marker stands for. */
public enum ReplayMarkerType {

	ALARM_RAISED,

	ALARM_ESCALATED,

	ALARM_ACKNOWLEDGED,

	ALARM_CLEARED,

	/** An alarm row of the log whose text is not one the core writes (e.g. an older version's). */
	ALARM,

	STARTED,

	PAUSED,

	RESUMED,

	COMPLETED,

	ABORTED

}
