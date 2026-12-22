package com.otonomc3.core.operation.service;

import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.operation.dto.OperationDroneResultDto.Outcome;

/** How serious a line of an operation's log is; the UI marks the ERROR lines. */
public enum OperationEventSeverity {

	INFO,

	/** Nothing was sent to a drone (yet): its command was deferred or the drone was skipped. */
	WARN,

	/** A command was refused, failed, expired or timed out. */
	ERROR;

	/** Of a command's result: ERROR unless it was accepted (or has no result yet). */
	public static OperationEventSeverity of(CommandStatus status) {
		return switch (status) {
			case PENDING, ACCEPTED -> INFO;
			case REJECTED, FAILED, EXPIRED, TIMEOUT -> ERROR;
		};
	}

	/** Of a change of the operation that sent the drone nothing. */
	public static OperationEventSeverity of(Outcome outcome) {
		return switch (outcome) {
			case SENT -> INFO;
			case SKIPPED, DEFERRED -> WARN;
			case REJECTED -> ERROR;
		};
	}

}
