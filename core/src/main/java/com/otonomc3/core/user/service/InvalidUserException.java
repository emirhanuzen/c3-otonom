package com.otonomc3.core.user.service;

/** A user name, password or role that breaks a rule; the message never has the password. */
public class InvalidUserException extends RuntimeException {

	public InvalidUserException(String message) {
		super(message);
	}

}
