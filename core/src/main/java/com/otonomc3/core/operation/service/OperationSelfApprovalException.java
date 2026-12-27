package com.otonomc3.core.operation.service;

import lombok.Getter;

/** Four eyes: whoever sent an operation for approval cannot approve it. */
@Getter
public class OperationSelfApprovalException extends RuntimeException {

	private final long operationId;

	public OperationSelfApprovalException(long operationId) {
		super("Kendi onaya gönderdiğiniz operasyonu onaylayamazsınız; başka bir ONAYLAYICI onaylamalı");
		this.operationId = operationId;
	}

}
