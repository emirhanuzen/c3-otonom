package com.otonomc3.core.operation.service;

/** The drone is not in this operation. */
public class OperationDroneNotFoundException extends RuntimeException {

	private final long operationId;
	private final int droneId;

	public OperationDroneNotFoundException(long operationId, int droneId) {
		super("IHA-" + droneId + " bu operasyonda değil");
		this.operationId = operationId;
		this.droneId = droneId;
	}

	public long getOperationId() {
		return operationId;
	}

	public int getDroneId() {
		return droneId;
	}

}
