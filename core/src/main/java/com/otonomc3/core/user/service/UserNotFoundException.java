package com.otonomc3.core.user.service;

public class UserNotFoundException extends RuntimeException {

	public UserNotFoundException(long id) {
		super("Kullanıcı bulunamadı: " + id);
	}

}
