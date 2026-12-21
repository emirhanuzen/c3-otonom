package com.otonomc3.core.operation.dto;

/** Sent to /topic/operations after an event was added to an operation's log. */
public record OperationEventMessageDto(OperationEventDto event) {
}
