package com.otonomc3.core.user.service;

/** A change of the users that is not allowed now, e.g. disabling the last administrator. */
public class UserConflictException extends RuntimeException {

	public UserConflictException(String message) {
		super(message);
	}

}
