package com.otonomc3.core.security;

import com.otonomc3.core.config.WebSocketConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.socket.EnableWebSocketSecurity;
import org.springframework.security.messaging.access.intercept.MessageMatcherDelegatingAuthorizationManager;
import org.springframework.security.messaging.web.csrf.CsrfChannelInterceptor;

/**
 * The STOMP side: the handshake needs the login session (AccessRules), CONNECT the CSRF token, and a client may only
 * subscribe to the topics. Anything it would SEND is refused: the simple broker would pass it on to everybody.
 */
@Configuration
@EnableWebSocketSecurity
public class WebSocketSecurityConfig {

	@Bean
	AuthorizationManager<Message<?>> messageAuthorizationManager(
			MessageMatcherDelegatingAuthorizationManager.Builder messages) {
		return messages
				.simpTypeMatchers(SimpMessageType.CONNECT, SimpMessageType.HEARTBEAT, SimpMessageType.UNSUBSCRIBE,
						SimpMessageType.DISCONNECT).authenticated()
				.simpSubscribeDestMatchers(WebSocketConfig.TOPIC_PREFIX + "/**").authenticated()
				.anyMessage().denyAll()
				.build();
	}

	/** Found by this name: compares the plain token of the cookie, as the page sends it. */
	@Bean
	ChannelInterceptor csrfChannelInterceptor() {
		return new CsrfChannelInterceptor();
	}

}
