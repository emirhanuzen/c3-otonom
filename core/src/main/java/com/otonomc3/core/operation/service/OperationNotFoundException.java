package com.otonomc3.core.operation.service;

/** No operation exists with the given id. */
public class OperationNotFoundException extends RuntimeException {

	private final long operationId;

	public OperationNotFoundException(long operationId) {
		super(operationId + " numaralı operasyon yok");
		this.operationId = operationId;
	}

	public long getOperationId() {
		return operationId;
	}

}
