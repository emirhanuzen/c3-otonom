package com.otonomc3.core.operation.service;

/** The drone is already in this operation. */
public class DroneAlreadyInOperationException extends RuntimeException {

	private final long operationId;
	private final int droneId;

	public DroneAlreadyInOperationException(long operationId, int droneId) {
		super("IHA-" + droneId + " zaten bu operasyonda");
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
