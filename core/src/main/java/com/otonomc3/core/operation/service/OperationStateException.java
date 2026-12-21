package com.otonomc3.core.operation.service;

/** The operation's status does not allow what was asked: a transition (OperationRules), an edit or a delete. */
public class OperationStateException extends RuntimeException {

	private final long operationId;
	private final OperationStatus status;

	private OperationStateException(long operationId, OperationStatus status, String refusal) {
		super("Operasyon " + refusal + ": durumu \"" + status.label() + "\"");
		this.operationId = operationId;
		this.status = status;
	}

	public static OperationStateException transition(long operationId, OperationStatus status, OperationAction action) {
		return new OperationStateException(operationId, status, action.refusal());
	}

	public static OperationStateException edit(long operationId, OperationStatus status) {
		return new OperationStateException(operationId, status, "düzenlenemez");
	}

	public static OperationStateException delete(long operationId, OperationStatus status) {
		return new OperationStateException(operationId, status, "silinemez");
	}

	public static OperationStateException drones(long operationId, OperationStatus status) {
		return new OperationStateException(operationId, status, "İHA listesi değiştirilemez");
	}

	public long getOperationId() {
		return operationId;
	}

	public OperationStatus getStatus() {
		return status;
	}

}
