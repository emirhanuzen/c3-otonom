package com.otonomc3.core.replay.service;

/** The operation was never started, so there is no flight to replay. */
public class ReplayNotAvailableException extends RuntimeException {

	private final long operationId;

	public ReplayNotAvailableException(long operationId) {
		super(operationId + " numaralı operasyon henüz başlatılmadı; tekrar edilecek uçuş yok");
		this.operationId = operationId;
	}

	public long getOperationId() {
		return operationId;
	}

}
