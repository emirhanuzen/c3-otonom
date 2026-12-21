package com.otonomc3.core.operation.service;

import java.util.Optional;

/**
 * The one table of an operation's life cycle: which action leads from which status to which.
 *
 * <pre>
 *            PLANNED   ACTIVE      PAUSED      COMPLETED  ABORTED
 * START      ACTIVE    -           -           -          -
 * PAUSE      -         PAUSED      -           -          -
 * RESUME     -         -           ACTIVE      -          -
 * COMPLETE   -         COMPLETED   COMPLETED   -          -
 * ABORT      -         ABORTED     ABORTED     -          -
 * edit,
 * delete     x         -           -           -          -
 * </pre>
 */
public final class OperationRules {

	private OperationRules() {
	}

	/** The status the action leads to, or empty when it is not allowed in this one. */
	public static Optional<OperationStatus> next(OperationStatus from, OperationAction action) {
		return Optional.ofNullable(switch (action) {
			case START -> from == OperationStatus.PLANNED ? OperationStatus.ACTIVE : null;
			case PAUSE -> from == OperationStatus.ACTIVE ? OperationStatus.PAUSED : null;
			case RESUME -> from == OperationStatus.PAUSED ? OperationStatus.ACTIVE : null;
			case COMPLETE -> isRunning(from) ? OperationStatus.COMPLETED : null;
			case ABORT -> isRunning(from) ? OperationStatus.ABORTED : null;
		});
	}

	/** Whether the operation can be edited or deleted. */
	public static boolean isEditable(OperationStatus status) {
		return status == OperationStatus.PLANNED;
	}

	private static boolean isRunning(OperationStatus status) {
		return status == OperationStatus.ACTIVE || status == OperationStatus.PAUSED;
	}

}
