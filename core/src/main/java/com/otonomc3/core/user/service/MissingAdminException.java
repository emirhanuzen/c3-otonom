package com.otonomc3.core.user.service;

/** There is no user yet and no usable first administrator in .env: nobody could log in, so the core does not start. */
public class MissingAdminException extends RuntimeException {

	/** @param reason in Turkish, without the values */
	public MissingAdminException(String reason) {
		super(reason);
	}

}
