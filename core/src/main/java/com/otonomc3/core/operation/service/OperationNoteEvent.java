package com.otonomc3.core.operation.service;

/** Something the schedule of an operation did, for its log; published inside the transaction of the change. */
public record OperationNoteEvent(long operationId, OperationEventSeverity severity, String summary) {
}
