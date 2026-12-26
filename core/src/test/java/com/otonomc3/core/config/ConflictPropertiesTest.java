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
				confirmations, clearAfter, true, 5, 2, 180, 150, 80, 30, Duration.ofSeconds(10));
	}

	private static ConflictProperties withTurn(double rateDegS, int confirmations, double limitDeg) {
		return new ConflictProperties(true, S30, 150, 20, 50, 15, S15, 1.25, 2, S5, true, rateDegS, confirmations,
				limitDeg, 150, 80, 30, Duration.ofSeconds(10));
	}

	private static ConflictProperties withCheck(double checkM, double loiterRadiusM, double raiseM) {
		return new ConflictProperties(true, S30, 150, 20, 50, 15, S15, 1.25, 2, S5, true, 5, 2, 180, checkM,
				loiterRadiusM, raiseM, Duration.ofSeconds(10));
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

	@Test
	void theDefaultsMatchApplicationProperties() {
		ConflictProperties defaults = ConflictProperties.defaults();
		assertThat(defaults.turnPrediction()).isTrue();
		assertThat(defaults.turnRateDegS()).isEqualTo(5);
		assertThat(defaults.turnConfirmations()).isEqualTo(2);
		assertThat(defaults.turnLimitDeg()).isEqualTo(180);
		assertThat(defaults.commandCheckM()).isEqualTo(150);
		assertThat(defaults.loiterRadiusM()).isEqualTo(80);
		assertThat(defaults.commandCheckRaiseM()).isEqualTo(30);
		assertThat(defaults.withTurnPrediction(false).turnPrediction()).isFalse();
	}

	@Test
	void wrongTurnAndCommandCheckSettingsAreRejected() {
		assertThatThrownBy(() -> withTurn(0, 2, 180)).hasMessageContaining("turn-rate-deg-s");
		assertThatThrownBy(() -> withTurn(5, 0, 180)).hasMessageContaining("turn-confirmations");
		assertThatThrownBy(() -> withTurn(5, 2, 0)).hasMessageContaining("turn-limit-deg");
		assertThatThrownBy(() -> withTurn(5, 2, 400)).hasMessageContaining("turn-limit-deg");
		assertThatThrownBy(() -> withCheck(0, 80, 30)).hasMessageContaining("command-check-m");
		assertThatThrownBy(() -> withCheck(150, -1, 30)).hasMessageContaining("loiter-radius-m");
		assertThatThrownBy(() -> withCheck(150, 80, 0)).hasMessageContaining("command-check-raise-m");
		assertThatThrownBy(() -> ConflictProperties.defaults().withCriticalHold(Duration.ZERO))
				.hasMessageContaining("critical-hold");
		assertThat(ConflictProperties.defaults().criticalHold()).isEqualTo(Duration.ofSeconds(10));
	}

}
