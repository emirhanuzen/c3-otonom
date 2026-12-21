package com.otonomc3.core.operation.service;

import com.otonomc3.core.operation.dto.OperationDroneResultDto;

/** Published by OperationCommandService: what a change of a running or just ended operation did for one drone. */
public record OperationDroneResultEvent(long operationId, OperationDroneResultDto result) {
}
