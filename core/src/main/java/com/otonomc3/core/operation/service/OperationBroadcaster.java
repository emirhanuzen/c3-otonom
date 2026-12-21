package com.otonomc3.core.operation.service;

import com.otonomc3.core.config.WebSocketConfig;
import com.otonomc3.core.operation.dto.OperationDeletedMessageDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.dto.OperationEventMessageDto;
import com.otonomc3.core.operation.dto.OperationMessageDto;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends the changes of the operations and the new events of their logs to /topic/operations, each after
 * its commit (docs/contracts/operation-events-v1.md).
 */
@Component
public class OperationBroadcaster {

	public static final String TOPIC = WebSocketConfig.TOPIC_PREFIX + "/operations";

	private final SimpMessageSendingOperations messagingTemplate;

	public OperationBroadcaster(SimpMessageSendingOperations messagingTemplate) {
		this.messagingTemplate = messagingTemplate;
	}

	/** Before the recorder, so a client gets the operation's new state before the event telling about it. */
	@Order(Ordered.HIGHEST_PRECEDENCE)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onOperationChanged(OperationChangedEvent event) {
		Object message = event.change() == OperationChangedEvent.Change.DELETED
				? new OperationDeletedMessageDto(event.operation().id())
				: new OperationMessageDto(event.operation());
		messagingTemplate.convertAndSend(TOPIC, message);
	}

	public void send(OperationEventDto event) {
		messagingTemplate.convertAndSend(TOPIC, new OperationEventMessageDto(event));
	}

}
