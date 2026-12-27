package com.otonomc3.core.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

/** What a user may do; each role includes the ones before it (AccessRules has the table). */
public enum Role {

	IZLEYICI("İZLEYİCİ"),
	OPERATOR("OPERATÖR"),
	ONAYLAYICI("ONAYLAYICI"),
	YONETICI("YÖNETİCİ");

	private static final String AUTHORITY_PREFIX = "ROLE_";

	private final String label;

	Role(String label) {
		this.label = label;
	}

	/** As shown to the user. */
	public String label() {
		return label;
	}

	public boolean includes(Role other) {
		return compareTo(other) >= 0;
	}

	public String authority() {
		return AUTHORITY_PREFIX + name();
	}

	/** The highest role of the authentication, or null when it has none. */
	public static Role of(Authentication authentication) {
		Role highest = null;
		for (GrantedAuthority granted : authentication.getAuthorities()) {
			for (Role role : values()) {
				if (role.authority().equals(granted.getAuthority()) && (highest == null || role.includes(highest))) {
					highest = role;
				}
			}
		}
		return highest;
	}

}
