package com.otonomc3.core.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.otonomc3.core.config.SimProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.util.ServletRequestPathUtils;

class TestPageClosedTest {

	@ParameterizedTest
	@ValueSource(strings = { "/test.html", "/js/test.js" })
	void withoutTheSimProfileNobodyGetsTheTestPage(String path) {
		assertThat(access(false, path).kind()).isEqualTo(AccessRules.Kind.CLOSED);
		assertThat(access(true, path).role()).isEqualTo(Role.OPERATOR);
	}

	private static AccessRules.Access access(boolean sim, String path) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
		ServletRequestPathUtils.parseAndCache(request);
		return new AccessRules(new SimProperties(sim)).access(request);
	}

}
