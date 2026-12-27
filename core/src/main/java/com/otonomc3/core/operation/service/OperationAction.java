package com.otonomc3.core.operation.service;

/** What an operator can do to an operation's status; see {@link OperationRules}. */
public enum OperationAction {

	SUBMIT("onaya gönderilemez", "onaya gönderildi"),
	APPROVE("onaylanamaz", "onaylandı"),
	/** Also takes an approval back. */
	REJECT("reddedilemez", "reddedildi"),
	START("başlatılamaz", "başlatıldı"),
	PAUSE("duraklatılamaz", "duraklatıldı"),
	RESUME("devam ettirilemez", "devam ettirildi"),
	COMPLETE("tamamlanamaz", "tamamlandı"),
	ABORT("iptal edilemez", "iptal edildi");

	private final String refusal;
	private final String done;

	OperationAction(String refusal, String done) {
		this.refusal = refusal;
		this.done = done;
	}

	/** "cannot be started" and so on in Turkish, for the 409 answer. */
	String refusal() {
		return refusal;
	}

	/** "started" and so on in Turkish, for the operation's log. */
	String done() {
		return done;
	}

}
