package com.otonomc3.core.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every endpoint with every role and without a login: 200, 403 or 401. The filter chain and the mapping to the
 * controller are the real ones, but the controller itself is not called (an interceptor answers 200 in its place), so
 * nothing is written and no drone gets a command.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "otonom.sim.enabled=true")
class AccessMatrixTest {

	@TestConfiguration
	static class NoController implements WebMvcConfigurer {

		@Override
		public void addInterceptors(InterceptorRegistry registry) {
			registry.addInterceptor(new HandlerInterceptor() {
				@Override
				public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
					return !(handler instanceof HandlerMethod method
							&& method.getBeanType().getName().startsWith("com.otonomc3"));
				}
			});
		}

	}

	/** @param pattern as the controller maps it; the variables are filled with 1 */
	record Endpoint(String method, String pattern, Role needed) {

		String path() {
			return pattern.replaceAll("\\{[^}]+}", "1");
		}

		@Override
		public String toString() {
			return method + " " + pattern + " (" + needed + ")";
		}

	}

	private static final String TABLE = """
			GET    /api/alarms                                IZLEYICI
			POST   /api/alarms/{id}/ack                       OPERATOR
			GET    /api/auth/me                               IZLEYICI
			GET    /api/ui/config                             IZLEYICI
			GET    /api/sim/status                            IZLEYICI
			GET    /api/conflicts                             IZLEYICI
			GET    /api/drones                                IZLEYICI
			GET    /api/drones/{droneId}                      IZLEYICI
			GET    /api/drones/{droneId}/telemetry            IZLEYICI
			GET    /api/drones/{droneId}/fence                IZLEYICI
			GET    /api/drones/{droneId}/commands             IZLEYICI
			POST   /api/drones/{droneId}/commands             OPERATOR
			POST   /api/drones/{droneId}/route/preview        OPERATOR
			GET    /api/commands/{commandId}                  IZLEYICI
			GET    /api/geofences                             IZLEYICI
			POST   /api/geofences                             YONETICI
			PATCH  /api/geofences/{id}                        YONETICI
			DELETE /api/geofences/{id}                        YONETICI
			POST   /api/geofences/import                      YONETICI
			GET    /api/missions                              IZLEYICI
			GET    /api/missions/assignments                  IZLEYICI
			GET    /api/missions/launches                     IZLEYICI
			GET    /api/missions/settings                     IZLEYICI
			GET    /api/missions/{id}                         IZLEYICI
			POST   /api/missions                              OPERATOR
			PUT    /api/missions/{id}                         OPERATOR
			DELETE /api/missions/{id}                         OPERATOR
			POST   /api/missions/import                       OPERATOR
			POST   /api/missions/validate                     OPERATOR
			POST   /api/missions/{id}/validate                OPERATOR
			POST   /api/missions/autofix                      OPERATOR
			POST   /api/missions/{id}/autofix                 OPERATOR
			POST   /api/missions/{id}/assign                  OPERATOR
			POST   /api/missions/{id}/reload                  OPERATOR
			POST   /api/missions/{id}/launch                  OPERATOR
			GET    /api/operations                            IZLEYICI
			GET    /api/operations/{id}                       IZLEYICI
			GET    /api/operations/{id}/events                IZLEYICI
			GET    /api/operations/{id}/conflicts             IZLEYICI
			GET    /api/operations/{id}/replay                IZLEYICI
			GET    /api/operations/{id}/replay/track          IZLEYICI
			GET    /api/operations/{id}/report                IZLEYICI
			POST   /api/operations                            OPERATOR
			PUT    /api/operations/{id}                       OPERATOR
			DELETE /api/operations/{id}                       OPERATOR
			POST   /api/operations/{id}/submit                OPERATOR
			POST   /api/operations/{id}/approve               ONAYLAYICI
			POST   /api/operations/{id}/reject                ONAYLAYICI
			POST   /api/operations/{id}/start                 OPERATOR
			POST   /api/operations/{id}/pause                 OPERATOR
			POST   /api/operations/{id}/resume                OPERATOR
			POST   /api/operations/{id}/complete              OPERATOR
			POST   /api/operations/{id}/abort                 OPERATOR
			POST   /api/operations/{id}/drones                OPERATOR
			DELETE /api/operations/{id}/drones/{droneId}      OPERATOR
			GET    /api/users                                 YONETICI
			POST   /api/users                                 YONETICI
			PUT    /api/users/{id}/role                       YONETICI
			PUT    /api/users/{id}/enabled                    YONETICI
			PUT    /api/users/{id}/password                   YONETICI
			""";

	/** Pages, scripts and what other libraries serve; a page without a login goes to the login page. */
	private static final String OTHERS = """
			GET    /index.html                                IZLEYICI
			GET    /report.html                               IZLEYICI
			GET    /js/map.js                                 IZLEYICI
			GET    /test.html                                 OPERATOR
			GET    /js/test.js                                OPERATOR
			GET    /swagger-ui/index.html                     YONETICI
			GET    /v3/api-docs                               YONETICI
			GET    /actuator                                  YONETICI
			""";

	@Autowired
	private MockMvc mvc;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	private RequestMappingHandlerMapping mappings;

	static List<Endpoint> endpoints() {
		return parse(TABLE);
	}

	static List<Endpoint> others() {
		return parse(OTHERS);
	}

	private static List<Endpoint> parse(String table) {
		return table.lines().map(line -> line.split("\\s+"))
				.map(cells -> new Endpoint(cells[0], cells[1], Role.valueOf(cells[2]))).toList();
	}

	@ParameterizedTest
	@MethodSource("endpoints")
	void anApiEndpointAnswers200Or403ByRoleAnd401WithoutALogin(Endpoint endpoint) throws Exception {
		checkRoles(endpoint);
		mvc.perform(call(endpoint).with(csrf())).andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(SecurityProblems.LOGIN_NEEDED));
	}

	@ParameterizedTest
	@MethodSource("others")
	void pagesScriptsSwaggerAndActuatorNeedTheirRole(Endpoint endpoint) throws Exception {
		checkRoles(endpoint);
		int anonymous = mvc.perform(call(endpoint)).andReturn().getResponse().getStatus();
		assertThat(anonymous).isEqualTo(endpoint.pattern().endsWith(".html") ? 302 : 401);
	}

	private void checkRoles(Endpoint endpoint) throws Exception {
		for (Role role : Role.values()) {
			var result = mvc.perform(call(endpoint).with(user("ali").roles(role.name())).with(csrf()));
			if (role.includes(endpoint.needed())) {
				result.andExpect(status().isOk());
			} else {
				result.andExpect(status().isForbidden())
						.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
						.andExpect(jsonPath("$.requiredRole").value(endpoint.needed().name()))
						.andExpect(jsonPath("$.detail").value("Bu işlem için " + endpoint.needed().label()
								+ " rolü gerekir"));
			}
		}
	}

	/** A new endpoint must be added to the table. */
	@Test
	void theTableHasEveryEndpoint() {
		Set<String> mapped = new TreeSet<>();
		mappings.getHandlerMethods().forEach((info, method) -> {
			if (method.getBeanType().getName().startsWith("com.otonomc3")) {
				info.getMethodsCondition().getMethods().forEach(verb -> info.getPatternValues()
						.forEach(pattern -> mapped.add(verb + " " + pattern.replaceAll("\\{[^}]+}", "{}"))));
			}
		});
		Set<String> listed = new TreeSet<>();
		endpoints().forEach(e -> listed.add(e.method() + " " + e.pattern().replaceAll("\\{[^}]+}", "{}")));
		assertThat(listed).isEqualTo(mapped);
	}

	/** An endpoint nobody thought of here is not open to everybody. */
	@Test
	void anUnknownWriteNeedsAnAdministrator() throws Exception {
		mvc.perform(post("/api/yeni").with(user("ali").roles("ONAYLAYICI")).with(csrf()))
				.andExpect(status().isForbidden());
		mvc.perform(post("/api/yeni").with(user("ali").roles("YONETICI")).with(csrf()))
				.andExpect(status().isNotFound());
	}

	@ParameterizedTest
	@ValueSource(strings = { "/login.html", "/css/map.css", "/css/login.css", "/js/theme.js", "/js/auth-logic.js", "/js/login.js",
			"/favicon.svg" })
	void theLoginPageIsOpen(String path) throws Exception {
		mvc.perform(get(path)).andExpect(status().isOk());
	}

	@Test
	void aPageWithoutALoginComesBackAfterIt() throws Exception {
		mvc.perform(get("/index.html?replay=3")).andExpect(redirectedUrl("/login.html?next=%2Findex.html%3Freplay%3D3"));
		mvc.perform(get("/")).andExpect(redirectedUrl("/login.html?next=%2F"));
	}

	@ParameterizedTest
	@MethodSource("writes")
	void aWriteWithoutTheCsrfTokenIsRefused(Endpoint endpoint) throws Exception {
		for (MockHttpServletRequestBuilder call : List.of(call(endpoint), call(endpoint).with(csrf().useInvalidToken()))) {
			mvc.perform(call.with(user("ali").roles("YONETICI"))).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.detail").value(SecurityProblems.CSRF));
		}
	}

	static Stream<Endpoint> writes() {
		List<Endpoint> writes = new ArrayList<>(endpoints());
		writes.add(new Endpoint("POST", "/logout", Role.IZLEYICI));
		return writes.stream().filter(endpoint -> !endpoint.method().equals("GET"));
	}

	private static MockHttpServletRequestBuilder call(Endpoint endpoint) {
		MediaType type = endpoint.pattern().equals("/api/missions/import") ? MediaType.TEXT_PLAIN
				: MediaType.APPLICATION_JSON;
		return request(HttpMethod.valueOf(endpoint.method()), endpoint.path()).contentType(type);
	}

}
