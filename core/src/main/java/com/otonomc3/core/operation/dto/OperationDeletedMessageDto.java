package com.otonomc3.core.operation.dto;

/** Sent to /topic/operations after an operation was deleted. */
public record OperationDeletedMessageDto(Long deletedId) {
}
