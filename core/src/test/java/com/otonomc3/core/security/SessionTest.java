package com.otonomc3.core.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.lang.reflect.Type;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.otonomc3.core.user.persistence.UserEntity;
import com.otonomc3.core.user.persistence.UserRepository;
import com.otonomc3.core.user.service.UserService;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * The session over real HTTP and a real WebSocket: cookies, timeout, and that a WebSocket does not outlive its login.
 * The users are in a mocked repository, so nothing is written.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SessionTest {

	private static final String PASSWORD = "dogru-parola";
	private static final int EIGHT_HOURS_S = 8 * 60 * 60;

	@TestConfiguration
	static class Sessions {

		@Bean
		HttpSessionListener recordingSessionListener() {
			return new HttpSessionListener() {
				@Override
				public void sessionCreated(HttpSessionEvent event) {
					SESSIONS.add(event.getSession());
				}
			};
		}

	}

	private static final List<HttpSession> SESSIONS = new CopyOnWriteArrayList<>();

	@Value("${local.server.port}")
	private int port;

	@Autowired
	private PasswordEncoder encoder;

	@Autowired
	private UserService service;

	@Autowired
	private SimpMessagingTemplate messaging;

	@MockitoBean
	private UserRepository users;

	private final CookieManager cookies = new CookieManager();
	private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

	@BeforeEach
	void aUser() {
		UserEntity user = new UserEntity();
		user.setId(1L);
		user.setUsername("ayse");
		user.setPasswordHash(encoder.encode(PASSWORD));
		user.setRole(Role.OPERATOR);
		user.setEnabled(true);
		user.setCreatedAt(Instant.now());
		when(users.findByUsername(anyString())).thenReturn(Optional.empty());
		when(users.findByUsername("ayse")).thenReturn(Optional.of(user));
		when(users.findByUsernameForUpdate("ayse")).thenReturn(Optional.of(user));
		when(users.findById(1L)).thenReturn(Optional.of(user));
		when(users.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
		SESSIONS.clear();
	}

	@Test
	void theCookieIsOutOfReachAndTheSessionLivesEightHoursWithoutARequest() throws Exception {
		HttpResponse<String> response = login();

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().allValues("Set-Cookie")).filteredOn(c -> c.startsWith("JSESSIONID"))
				.singleElement().satisfies(c -> assertThat(c).contains("HttpOnly").containsIgnoringCase("SameSite=Lax"));
		assertThat(SESSIONS).singleElement()
				.satisfies(s -> assertThat(s.getMaxInactiveInterval()).isEqualTo(EIGHT_HOURS_S));
	}

	@Test
	void anIdleSessionEndsWithItsWebSocket() throws Exception {
		login();
		Client client = connect(true);
		assertThat(get("/api/auth/me").statusCode()).isEqualTo(200);

		SESSIONS.getFirst().setMaxInactiveInterval(1);
		Thread.sleep(2_500);

		HttpResponse<String> answer = get("/api/auth/me");
		assertThat(answer.statusCode()).isEqualTo(401);
		assertThat(answer.body()).contains(SecurityProblems.LOGIN_NEEDED);
		client.closed.get(5, TimeUnit.SECONDS);
	}

	@Test
	void logoutClosesTheWebSocket() throws Exception {
		login();
		Client client = connect(true);

		assertThat(post("/logout", "").statusCode()).isEqualTo(204);

		client.closed.get(5, TimeUnit.SECONDS);
		assertThat(get("/api/auth/me").statusCode()).isEqualTo(401);
	}

	@Test
	void aDisabledUserIsOutAtOnce() throws Exception {
		login();
		Client client = connect(true);

		service.setEnabled(1L, false);

		client.closed.get(5, TimeUnit.SECONDS);
		assertThat(get("/api/auth/me").statusCode()).isEqualTo(401);
		assertThat(login().statusCode()).isEqualTo(401);
	}

	@Test
	void theWebSocketNeedsALoginAndTheCsrfToken() throws Exception {
		get("/login.html");
		assertThatThrownBy(() -> connect(true)).hasStackTraceContaining("401");
		login();
		assertThatThrownBy(() -> connect(false)).isInstanceOf(Exception.class);
	}

	@Test
	void aClientReceivesTheTopicsButCannotWriteToThem() throws Exception {
		login();
		Client reader = connect(true);
		BlockingQueue<String> received = new LinkedBlockingQueue<>();
		reader.session.subscribe("/topic/deneme", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders headers) {
				return String.class;
			}

			@Override
			public void handleFrame(StompHeaders headers, Object payload) {
				received.add((String) payload);
			}
		});
		String first = null;
		// The subscription may still be on its way.
		for (int i = 0; i < 50 && first == null; i++) {
			messaging.convertAndSend("/topic/deneme", "sunucudan");
			first = received.poll(100, TimeUnit.MILLISECONDS);
		}
		assertThat(first).contains("sunucudan");
		while (received.poll(300, TimeUnit.MILLISECONDS) != null) {
			// The rest of the attempts above.
		}

		Client writer = connect(true);
		writer.session.send("/topic/deneme", "sahte");
		writer.closed.get(5, TimeUnit.SECONDS);
		assertThat(received.poll(500, TimeUnit.MILLISECONDS)).isNull();

		Client curious = connect(true);
		curious.session.subscribe("/queue/baska", new StompSessionHandlerAdapter() {
		});
		curious.closed.get(5, TimeUnit.SECONDS);
	}

	// --- Helpers ---------------------------------------------------------------------------

	private static final class Client extends StompSessionHandlerAdapter {

		private final CompletableFuture<Void> closed = new CompletableFuture<>();
		private StompSession session;

		@Override
		public void handleTransportError(StompSession session, Throwable exception) {
			closed.complete(null);
		}

	}

	private Client connect(boolean withToken) throws Exception {
		WebSocketHttpHeaders handshake = new WebSocketHttpHeaders();
		handshake.add("Cookie", cookies.getCookieStore().getCookies().stream()
				.map(c -> c.getName() + "=" + c.getValue()).collect(Collectors.joining("; ")));
		StompHeaders connect = new StompHeaders();
		if (withToken) {
			connect.add("X-XSRF-TOKEN", token());
		}
		WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
		stomp.setMessageConverter(new StringMessageConverter());
		Client client = new Client();
		client.session = stomp.connectAsync(URI.create("ws://localhost:" + port + "/ws"), handshake, connect, client)
				.get(5, TimeUnit.SECONDS);
		return client;
	}

	private HttpResponse<String> login() throws Exception {
		get("/login.html");
		return post("/login", "username=ayse&password=" + PASSWORD);
	}

	private HttpResponse<String> get(String path) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpResponse<String> post(String path, String form) throws Exception {
		return http.send(HttpRequest.newBuilder(uri(path)).header("X-XSRF-TOKEN", token())
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8)).build(),
				HttpResponse.BodyHandlers.ofString());
	}

	private String token() {
		return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("XSRF-TOKEN"))
				.map(HttpCookie::getValue).findFirst().orElseThrow();
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

}
