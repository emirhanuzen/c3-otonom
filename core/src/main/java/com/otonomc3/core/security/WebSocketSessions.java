package com.otonomc3.core.security;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.security.web.session.HttpSessionDestroyedEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;

/**
 * The open WebSockets by the login session they were opened with. A WebSocket outlives its HTTP session by itself, so
 * it is closed here when that session ends (logout, timeout) or is ended (UserSessions).
 */
@Slf4j
@Component
public class WebSocketSessions implements WebSocketHandlerDecoratorFactory {

	private final Map<String, Set<WebSocketSession>> byHttpSession = new ConcurrentHashMap<>();

	@Override
	public WebSocketHandler decorate(WebSocketHandler handler) {
		return new WebSocketHandlerDecorator(handler) {

			@Override
			public void afterConnectionEstablished(WebSocketSession session) throws Exception {
				String id = httpSessionId(session);
				if (id != null) {
					byHttpSession.computeIfAbsent(id, key -> ConcurrentHashMap.newKeySet()).add(session);
				}
				super.afterConnectionEstablished(session);
			}

			@Override
			public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
				String id = httpSessionId(session);
				if (id != null) {
					byHttpSession.computeIfPresent(id, (key, open) -> {
						open.remove(session);
						return open.isEmpty() ? null : open;
					});
				}
				super.afterConnectionClosed(session, status);
			}

		};
	}

	@EventListener
	public void onHttpSessionDestroyed(HttpSessionDestroyedEvent event) {
		close(event.getId());
	}

	public void close(String httpSessionId) {
		Set<WebSocketSession> open = byHttpSession.remove(httpSessionId);
		if (open == null) {
			return;
		}
		for (WebSocketSession session : open) {
			try {
				session.close(CloseStatus.POLICY_VIOLATION);
			} catch (IOException e) {
				log.debug("WebSocket {} could not be closed: {}", session.getId(), e.toString());
			}
		}
	}

	private static String httpSessionId(WebSocketSession session) {
		return (String) session.getAttributes().get(HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME);
	}

}
