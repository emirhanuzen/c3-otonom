package com.otonomc3.core.report.service;

/** Only a completed or aborted operation has a report. */
public class ReportNotAvailableException extends RuntimeException {

	private final long operationId;

	public ReportNotAvailableException(long operationId) {
		super("Rapor yalnız tamamlanan ya da iptal edilen operasyon için hazırlanır");
		this.operationId = operationId;
	}

	public long getOperationId() {
		return operationId;
	}

}
