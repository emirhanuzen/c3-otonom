package com.otonomc3.core.operation.service;

/** A scheduled operation that must not start: its window closed or a preflight check fails. */
public class OperationStartRefusedException extends RuntimeException {

	private final long operationId;

	public OperationStartRefusedException(long operationId, String message) {
		super(message);
		this.operationId = operationId;
	}

	public long getOperationId() {
		return operationId;
	}

}
