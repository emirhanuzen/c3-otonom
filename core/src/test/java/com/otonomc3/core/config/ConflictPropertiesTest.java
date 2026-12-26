package com.otonomc3.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** Wrong collision warning settings stop the start-up (docs/design/carpisma-uyarisi.md, 8.1). */
class ConflictPropertiesTest {

	private static ConflictProperties with(double warnH, double warnV, double critH, double critV, Duration lookahead,
			Duration criticalTime, double releaseFactor, int confirmations, Duration clearAfter) {
		return new ConflictProperties(true, lookahead, warnH, warnV, critH, critV, criticalTime, releaseFactor,
				confirmations, clearAfter);
	}

	private static final Duration S30 = Duration.ofSeconds(30);
	private static final Duration S15 = Duration.ofSeconds(15);
	private static final Duration S5 = Duration.ofSeconds(5);

	@Test
	void theDefaultsAreAccepted() {
		ConflictProperties properties = with(150, 20, 50, 15, S30, S15, 1.25, 2, S5);
		assertThat(properties.lookaheadS()).isEqualTo(30);
		assertThat(properties.criticalTimeS()).isEqualTo(15);
	}

	@Test
	void criticalThresholdsMustBeBelowTheWarningOnes() {
		assertThatThrownBy(() -> with(150, 20, 150, 15, S30, S15, 1.25, 2, S5))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("less than the warning");
		assertThatThrownBy(() -> with(150, 15, 50, 20, S30, S15, 1.25, 2, S5))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("less than the warning");
	}

	@Test
	void theCriticalTimeMustFitInTheLookahead() {
		assertThatThrownBy(() -> with(150, 20, 50, 15, S15, S30, 1.25, 2, S5))
				.isInstanceOf(IllegalArgumentException.class).hasMessageContaining("critical-time");
	}

	@Test
	void otherWrongValuesAreRejected() {
		assertThatThrownBy(() -> with(150, 20, 50, 15, S30, S15, 0.9, 2, S5)).hasMessageContaining("release-factor");
		assertThatThrownBy(() -> with(150, 20, 50, 15, S30, S15, 1.25, 0, S5)).hasMessageContaining("raise-confirmations");
		assertThatThrownBy(() -> with(150, 20, 50, 15, S30, S15, 1.25, 2, Duration.ZERO)).hasMessageContaining("positive");
		assertThatThrownBy(() -> with(150, 20, 0, 15, S30, S15, 1.25, 2, S5)).hasMessageContaining("positive");
	}

}
