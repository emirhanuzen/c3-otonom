package com.otonomc3.core.user.service;

import com.otonomc3.core.config.LoginProperties;
import com.otonomc3.core.security.Role;
import com.otonomc3.core.user.persistence.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * Creates the first administrator from .env while there is no user at all. Runs while the beans are created, so a core
 * without one stops before it takes requests, telemetry or scheduled jobs.
 */
@Slf4j
@Component
public class AdminBootstrap implements InitializingBean {

	private final UserRepository users;
	private final UserService service;
	private final LoginProperties properties;

	public AdminBootstrap(UserRepository users, UserService service, LoginProperties properties) {
		this.users = users;
		this.service = service;
		this.properties = properties;
	}

	@Override
	public void afterPropertiesSet() {
		if (properties.adminBootstrap()) {
			createFirstAdmin();
		}
	}

	/** @throws MissingAdminException when there is no user and no usable name and password */
	void createFirstAdmin() {
		if (users.count() > 0) {
			return;
		}
		requireSet("OTONOM_ADMIN_USERNAME", properties.adminUsername());
		requireSet("OTONOM_ADMIN_PASSWORD", properties.adminPassword());
		try {
			service.create(properties.adminUsername(), properties.adminPassword(), Role.YONETICI);
		} catch (InvalidUserException e) {
			throw new MissingAdminException(e.getMessage());
		}
		log.info("First administrator created from .env");
	}

	private static void requireSet(String name, String value) {
		if (value == null || value.isBlank()) {
			throw new MissingAdminException(name + " boş");
		}
	}

}
