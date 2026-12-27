package com.otonomc3.core.user.service;

import java.time.Clock;

import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

/** The users of the database for Spring Security's login. */
@Service
public class AccountDetailsService implements UserDetailsService {

	private final UserRepository users;
	private final Clock clock;

	public AccountDetailsService(UserRepository users, Clock clock) {
		this.users = users;
		this.clock = clock;
	}

	@Override
	public UserDetails loadUserByUsername(String username) {
		UserEntity user = users.findByUsername(UserRules.normalize(username))
				.orElseThrow(() -> new UsernameNotFoundException("unknown user"));
		return User.withUsername(user.getUsername())
				.password(user.getPasswordHash())
				.authorities(user.getRole().authority())
				.disabled(!user.isEnabled())
				.accountLocked(user.isLockedAt(clock.instant()))
				.build();
	}

}
