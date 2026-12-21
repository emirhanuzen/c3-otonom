package com.otonomc3.core.operation.dto;

/**
 * Sent to /topic/operations after an operation was created or changed. The messages of that topic are
 * told apart by their only field: {@code operation}, {@code deletedId} or {@code event}.
 */
public record OperationMessageDto(OperationDto operation) {
}
