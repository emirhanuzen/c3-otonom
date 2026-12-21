package com.otonomc3.core.operation.service;

import com.otonomc3.core.operation.dto.OperationDto;

/**
 * Published by OperationService inside the transaction of the change; listen to it after the commit.
 *
 * @param operation the operation after the change; for DELETED as it was before
 * @param action    what was done, for STATUS_CHANGED; null otherwise
 * @param droneId   the drone, for DRONE_JOINED and DRONE_LEFT; null otherwise
 */
public record OperationChangedEvent(Change change, OperationDto operation, OperationAction action, Integer droneId) {

	public enum Change {
		CREATED, EDITED, DELETED, STATUS_CHANGED, DRONE_JOINED, DRONE_LEFT
	}

	static OperationChangedEvent of(Change change, OperationDto operation) {
		return new OperationChangedEvent(change, operation, null, null);
	}

	static OperationChangedEvent status(OperationDto operation, OperationAction action) {
		return new OperationChangedEvent(Change.STATUS_CHANGED, operation, action, null);
	}

	static OperationChangedEvent drone(Change change, OperationDto operation, int droneId) {
		return new OperationChangedEvent(change, operation, null, droneId);
	}

}
