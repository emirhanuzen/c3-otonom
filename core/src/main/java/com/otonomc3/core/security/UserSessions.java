package com.otonomc3.core.security;

import com.otonomc3.core.user.service.UserAccessChangedEvent;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Ends a user's open sessions when a role, a password or being enabled changed: the session still has the old rights. */
@Component
public class UserSessions {

	private final SessionRegistry registry;
	private final WebSocketSessions webSockets;

	public UserSessions(SessionRegistry registry, WebSocketSessions webSockets) {
		this.registry = registry;
		this.webSockets = webSockets;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void onAccessChanged(UserAccessChangedEvent event) {
		for (Object principal : registry.getAllPrincipals()) {
			if (principal instanceof UserDetails user && user.getUsername().equals(event.username())) {
				for (SessionInformation session : registry.getAllSessions(principal, false)) {
					session.expireNow();
					webSockets.close(session.getSessionId());
				}
			}
		}
	}

}
