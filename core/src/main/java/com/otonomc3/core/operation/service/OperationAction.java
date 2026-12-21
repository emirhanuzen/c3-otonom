package com.otonomc3.core.operation.service;

/** What an operator can do to an operation's status; see {@link OperationRules}. */
public enum OperationAction {

	START("başlatılamaz"),
	PAUSE("duraklatılamaz"),
	RESUME("devam ettirilemez"),
	COMPLETE("tamamlanamaz"),
	ABORT("iptal edilemez");

	private final String refusal;

	OperationAction(String refusal) {
		this.refusal = refusal;
	}

	/** "cannot be started" and so on in Turkish, for the 409 answer. */
	String refusal() {
		return refusal;
	}

}
