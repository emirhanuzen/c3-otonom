package com.otonomc3.core.command.messaging;

import com.otonomc3.core.command.dto.CommandMessageDto;

/**
 * Sends a command to the edge adapter (docs/contracts/command-v1.md).
 *
 * <p>{@link RabbitCommandPublisher} is the implementation, unless RabbitMQ is turned off
 * with otonom.rabbit.enabled=false (the tests do so; they supply a fake that records
 * the commands instead of sending them to a running adapter).
 */
public interface CommandPublisher {

	/** Returns once the command is on its way; throws when it could not be handed over. */
	void publish(CommandMessageDto command) throws CommandPublishException;

}
