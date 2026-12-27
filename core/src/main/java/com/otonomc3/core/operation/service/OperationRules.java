package com.otonomc3.core.operation.service;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The one table of an operation's life cycle: which action leads from which status to which.
 *
 * <pre>
 *            PLANNED        ONAY_BEKLIYOR  ONAYLANDI  ACTIVE     PAUSED     COMPLETED  ABORTED
 * SUBMIT     ONAY_BEKLIYOR  -              -          -          -          -          -
 * APPROVE    -              ONAYLANDI      -          -          -          -          -
 * REJECT     -              PLANNED        PLANNED    -          -          -          -
 * START      -              -              ACTIVE     -          -          -          -
 * PAUSE      -              -              -          PAUSED     -          -          -
 * RESUME     -              -              -          -          ACTIVE     -          -
 * COMPLETE   -              -              -          COMPLETED  COMPLETED  -          -
 * ABORT      -              -              -          ABORTED    ABORTED    -          -
 * edit,
 * delete     x              -              -          -          -          -          -
 * add and
 * remove
 * drones     x              -              -          x          x          -          -
 * </pre>
 */
public final class OperationRules {

	/** A drone is in at most one operation of these statuses. */
	public static final Set<OperationStatus> RUNNING = Collections.unmodifiableSet(
			EnumSet.of(OperationStatus.ACTIVE, OperationStatus.PAUSED));

	private OperationRules() {
	}

	/** The status the action leads to, or empty when it is not allowed in this one. */
	public static Optional<OperationStatus> next(OperationStatus from, OperationAction action) {
		return Optional.ofNullable(switch (action) {
			case SUBMIT -> from == OperationStatus.PLANNED ? OperationStatus.ONAY_BEKLIYOR : null;
			case APPROVE -> from == OperationStatus.ONAY_BEKLIYOR ? OperationStatus.ONAYLANDI : null;
			case REJECT -> from == OperationStatus.ONAY_BEKLIYOR || from == OperationStatus.ONAYLANDI
					? OperationStatus.PLANNED : null;
			case START -> from == OperationStatus.ONAYLANDI ? OperationStatus.ACTIVE : null;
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

	/** Whether drones can be added and removed. */
	public static boolean areDronesEditable(OperationStatus status) {
		return status == OperationStatus.PLANNED || isRunning(status);
	}

	private static boolean isRunning(OperationStatus status) {
		return RUNNING.contains(status);
	}

}
