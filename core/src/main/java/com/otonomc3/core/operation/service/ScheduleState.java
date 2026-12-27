package com.otonomc3.core.operation.service;

/** Where an approved operation with a planned start time is; see docs/design/saatli-operasyon.md. */
public enum ScheduleState {

	/** The planned time has not come yet. */
	WAITING,

	/** The preflight checks passed; the operator is asked to start (or it starts by itself). */
	READY,

	/** A preflight check failed; checked again until the window closes. */
	BLOCKED,

	/** The window closed: it is not started any more ("zamanı geçti"). Final until the approval is taken back. */
	MISSED

}
