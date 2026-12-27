package com.otonomc3.core.operation.service;

/** Where an operation is in its life cycle; the allowed changes are the table of {@link OperationRules}. */
public enum OperationStatus {

	/** Being prepared: the only status in which it can be edited or deleted; a rejected operation comes back here. */
	PLANNED("planlandı"),

	/** Submitted for approval: nothing about it can be changed until it is approved or rejected. */
	ONAY_BEKLIYOR("onay bekliyor"),

	/** Approved: the only status an operation is started from. */
	ONAYLANDI("onaylandı"),

	ACTIVE("aktif"),

	PAUSED("duraklatıldı"),

	/** Final. */
	COMPLETED("tamamlandı"),

	/** Final. */
	ABORTED("iptal edildi");

	private final String label;

	OperationStatus(String label) {
		this.label = label;
	}

	/** The status in Turkish, for messages to the operator. */
	public String label() {
		return label;
	}

}
