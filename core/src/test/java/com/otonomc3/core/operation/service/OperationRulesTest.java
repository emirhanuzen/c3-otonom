package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The whole status × action table: the pairs listed here are allowed, every other pair is refused. */
class OperationRulesTest {

	record Step(OperationStatus from, OperationAction action) {
	}

	static final Map<Step, OperationStatus> ALLOWED = Map.ofEntries(
			entry(OperationStatus.PLANNED, OperationAction.SUBMIT, OperationStatus.ONAY_BEKLIYOR),
			entry(OperationStatus.ONAY_BEKLIYOR, OperationAction.APPROVE, OperationStatus.ONAYLANDI),
			entry(OperationStatus.ONAY_BEKLIYOR, OperationAction.REJECT, OperationStatus.PLANNED),
			entry(OperationStatus.ONAYLANDI, OperationAction.REJECT, OperationStatus.PLANNED),
			entry(OperationStatus.ONAYLANDI, OperationAction.START, OperationStatus.ACTIVE),
			entry(OperationStatus.ACTIVE, OperationAction.PAUSE, OperationStatus.PAUSED),
			entry(OperationStatus.PAUSED, OperationAction.RESUME, OperationStatus.ACTIVE),
			entry(OperationStatus.ACTIVE, OperationAction.COMPLETE, OperationStatus.COMPLETED),
			entry(OperationStatus.PAUSED, OperationAction.COMPLETE, OperationStatus.COMPLETED),
			entry(OperationStatus.ACTIVE, OperationAction.ABORT, OperationStatus.ABORTED),
			entry(OperationStatus.PAUSED, OperationAction.ABORT, OperationStatus.ABORTED));

	private static Map.Entry<Step, OperationStatus> entry(OperationStatus from, OperationAction action,
			OperationStatus to) {
		return Map.entry(new Step(from, action), to);
	}

	/** Every status with every action, and the expected next status (null: refused). */
	static Stream<Arguments> table() {
		return Arrays.stream(OperationStatus.values())
				.flatMap(from -> Arrays.stream(OperationAction.values())
						.map(action -> Arguments.of(from, action, ALLOWED.get(new Step(from, action)))));
	}

	@ParameterizedTest(name = "{0} + {1} -> {2}")
	@MethodSource("table")
	void everyActionInEveryStatus(OperationStatus from, OperationAction action, OperationStatus expected) {
		assertThat(OperationRules.next(from, action).orElse(null)).isEqualTo(expected);
	}

	@ParameterizedTest
	@EnumSource(OperationStatus.class)
	void onlyAPlannedOperationIsEditable(OperationStatus status) {
		assertThat(OperationRules.isEditable(status)).isEqualTo(status == OperationStatus.PLANNED);
	}

	@ParameterizedTest
	@EnumSource(OperationStatus.class)
	void dronesDoNotChangeWhileWaitingForOrHoldingAnApproval(OperationStatus status) {
		assertThat(OperationRules.areDronesEditable(status))
				.isEqualTo(status == OperationStatus.PLANNED || status == OperationStatus.ACTIVE
				|| status == OperationStatus.PAUSED);
	}

}
