package com.otonomc3.core.testsupport;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;

/**
 * With @Import on a test: every MockMvc request comes from the administrator "ali" with a CSRF token. A request's own
 * .with(user(...)) goes before it. Who may do what is AccessMatrixTest's subject.
 */
@TestConfiguration
public class LoggedInUser {

	public static final String NAME = "ali";

	@Bean
	MockMvcBuilderCustomizer everyRequestIsLoggedIn() {
		return builder -> builder.defaultRequest(get("/").with(user(NAME).roles("YONETICI")).with(csrf()));
	}

}
