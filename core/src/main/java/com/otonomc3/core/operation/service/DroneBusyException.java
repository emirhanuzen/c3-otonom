package com.otonomc3.core.operation.service;

import java.util.List;

/** A drone would be in two ACTIVE or PAUSED operations at once. */
public class DroneBusyException extends RuntimeException {

	private final long operationId;
	private final List<Integer> droneIds;

	/** @param busy one text per drone, e.g. IHA-1 ("Şafak") */
	public DroneBusyException(long operationId, List<Integer> droneIds, List<String> busy) {
		super("İHA başka bir aktif ya da duraklatılmış operasyonda: " + String.join(", ", busy));
		this.operationId = operationId;
		this.droneIds = List.copyOf(droneIds);
	}

	public long getOperationId() {
		return operationId;
	}

	public List<Integer> getDroneIds() {
		return droneIds;
	}

}
