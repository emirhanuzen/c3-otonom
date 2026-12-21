package com.otonomc3.core.operation.service;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Marks the commands the current thread issues as those of an operation. An abort or a completion is
 * stored before its RTLs go out, so by then the operation no longer runs and OperationEventRecorder
 * could not tell from the drone alone which operation they belong to.
 */
final class OperationCommandScope {

	private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

	private OperationCommandScope() {
	}

	/** Calls must not be nested. */
	static <T> T call(long operationId, Supplier<T> action) {
		CURRENT.set(operationId);
		try {
			return action.get();
		} finally {
			CURRENT.remove();
		}
	}

	static Optional<Long> current() {
		return Optional.ofNullable(CURRENT.get());
	}

}
