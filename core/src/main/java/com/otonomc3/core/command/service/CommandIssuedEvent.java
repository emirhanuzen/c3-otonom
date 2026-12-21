package com.otonomc3.core.command.service;

import com.otonomc3.core.command.dto.CommandDto;

/**
 * Published by CommandService, in the thread that issues it, when a command is stored (PENDING) and
 * before it is sent to the edge adapter; so it always comes before the command's CommandCompletedEvent.
 */
public record CommandIssuedEvent(CommandDto command) {
}
