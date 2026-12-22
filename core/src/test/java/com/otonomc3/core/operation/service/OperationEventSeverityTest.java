package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.operation.dto.OperationDroneResultDto.Outcome;
import org.junit.jupiter.api.Test;

class OperationEventSeverityTest {

	@Test
	void aCommandThatDidNotGoThroughIsAnError() {
		assertThat(OperationEventSeverity.of(CommandStatus.PENDING)).isEqualTo(OperationEventSeverity.INFO);
		assertThat(OperationEventSeverity.of(CommandStatus.ACCEPTED)).isEqualTo(OperationEventSeverity.INFO);
		assertThat(OperationEventSeverity.of(CommandStatus.REJECTED)).isEqualTo(OperationEventSeverity.ERROR);
		assertThat(OperationEventSeverity.of(CommandStatus.FAILED)).isEqualTo(OperationEventSeverity.ERROR);
		assertThat(OperationEventSeverity.of(CommandStatus.EXPIRED)).isEqualTo(OperationEventSeverity.ERROR);
		assertThat(OperationEventSeverity.of(CommandStatus.TIMEOUT)).isEqualTo(OperationEventSeverity.ERROR);
	}

	@Test
	void aDeferredOrSkippedDroneIsAWarningAndARefusedOneAnError() {
		assertThat(OperationEventSeverity.of(Outcome.SENT)).isEqualTo(OperationEventSeverity.INFO);
		assertThat(OperationEventSeverity.of(Outcome.DEFERRED)).isEqualTo(OperationEventSeverity.WARN);
		assertThat(OperationEventSeverity.of(Outcome.SKIPPED)).isEqualTo(OperationEventSeverity.WARN);
		assertThat(OperationEventSeverity.of(Outcome.REJECTED)).isEqualTo(OperationEventSeverity.ERROR);
	}

}
