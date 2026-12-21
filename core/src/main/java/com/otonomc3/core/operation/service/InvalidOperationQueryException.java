package com.otonomc3.core.operation.service;

/** The status filter of the operation list is not an OperationStatus, or the limit of the event log is out of range. */
public class InvalidOperationQueryException extends RuntimeException {

	public InvalidOperationQueryException(String message) {
		super(message);
	}

}
