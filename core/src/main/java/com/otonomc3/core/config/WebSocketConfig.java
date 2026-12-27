package com.otonomc3.core.config;

import java.util.List;

import com.otonomc3.core.security.WebSocketSessions;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;

/**
 * STOMP over WebSocket at /ws, with Spring's in-memory broker for /topic
 * destinations. The map page is served by this application, so the default
 * same-origin policy is enough; who may connect is WebSocketSecurityConfig's business.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

	public static final String ENDPOINT = "/ws";
	public static final String TOPIC_PREFIX = "/topic";

	private final WebSocketSessions sessions;

	public WebSocketConfig(WebSocketSessions sessions) {
		this.sessions = sessions;
	}

	@Override
	public void registerStompEndpoints(StompEndpointRegistry registry) {
		// Copies the HTTP session's id, by which WebSocketSessions finds the connection again.
		registry.addEndpoint(ENDPOINT).addInterceptors(new HttpSessionHandshakeInterceptor(List.of()));
	}

	@Override
	public void configureWebSocketTransport(WebSocketTransportRegistration registry) {
		registry.addDecoratorFactory(sessions);
	}

	@Override
	public void configureMessageBroker(MessageBrokerRegistry registry) {
		registry.enableSimpleBroker(TOPIC_PREFIX);
	}

}
