package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.operation.service.OperationEventKinds.AlarmEvent;
import com.otonomc3.core.operation.service.OperationEventKinds.AlarmEventKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * OperationEventKinds reads back exactly what OperationEventSummary writes: every summary the log can hold for
 * an alarm or a status change, through the writer and back. Messages with ": " in them must not confuse it.
 */
class OperationEventKindsTest {

	private static final Instant T0 = Instant.parse("2026-12-27T10:00:00Z");

	@Test
	void aSingleDronesAlarmTellsItsKindAndSeverity() {
		AlarmDto warning = alarm(null, AlarmType.LOW_BATTERY, AlarmSeverity.WARNING, "Batarya %28: dönüş önerilir");
		AlarmDto critical = alarm(null, AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL, "Batarya %12");

		assertThat(OperationEventKinds.alarm(OperationEventSummary.raised(warning)))
				.contains(new AlarmEvent(AlarmEventKind.RAISED, AlarmSeverity.WARNING));
		assertThat(OperationEventKinds.alarm(OperationEventSummary.raised(critical)))
				.contains(new AlarmEvent(AlarmEventKind.RAISED, AlarmSeverity.CRITICAL));
		assertThat(OperationEventKinds.alarm(OperationEventSummary.escalated(critical)))
				.contains(new AlarmEvent(AlarmEventKind.ESCALATED, AlarmSeverity.CRITICAL));
		assertThat(OperationEventKinds.alarm(OperationEventSummary.acknowledged(critical)))
				.contains(new AlarmEvent(AlarmEventKind.ACKNOWLEDGED, null));
		assertThat(OperationEventKinds.alarm(OperationEventSummary.cleared(critical)))
				.contains(new AlarmEvent(AlarmEventKind.CLEARED, null));
	}

	@Test
	void aPairsAlarmTellsItsKind() {
		for (AlarmType type : new AlarmType[] { AlarmType.COLLISION_RISK, AlarmType.LOW_ALTITUDE }) {
			AlarmDto pair = alarm(4, type, AlarmSeverity.CRITICAL, "18 sn: 35 m / 5 m");

			assertThat(OperationEventKinds.alarm(OperationEventSummary.raised(pair)))
					.contains(new AlarmEvent(AlarmEventKind.RAISED, AlarmSeverity.CRITICAL));
			// The text of a pair's WARNING, and of every pair's alarm logged before "(kritik)", does not say it.
			assertThat(OperationEventKinds.alarm(OperationEventSummary.raised(
					alarm(4, type, AlarmSeverity.WARNING, "18 sn: 35 m / 5 m"))))
					.contains(new AlarmEvent(AlarmEventKind.RAISED, null));
			assertThat(OperationEventKinds.alarm(OperationEventSummary.escalated(pair)))
					.contains(new AlarmEvent(AlarmEventKind.ESCALATED, AlarmSeverity.CRITICAL));
			assertThat(OperationEventKinds.alarm(OperationEventSummary.acknowledged(pair)))
					.contains(new AlarmEvent(AlarmEventKind.ACKNOWLEDGED, null));
			assertThat(OperationEventKinds.alarm(OperationEventSummary.cleared(pair)))
					.contains(new AlarmEvent(AlarmEventKind.CLEARED, null));
			assertThat(OperationEventKinds.alarm(OperationEventSummary.cleared(pair, 41.2, 4.4)))
					.contains(new AlarmEvent(AlarmEventKind.CLEARED, null));
		}
	}

	@Test
	void otherTextsAreNotAlarms() {
		assertThat(OperationEventKinds.alarm(null)).isEmpty();
		assertThat(OperationEventKinds.alarm("Operasyon başlatıldı")).isEmpty();
		assertThat(OperationEventKinds.alarm("IHA-2: Bilinmeyen: metin")).isEmpty();
		assertThat(OperationEventKinds.alarm(OperationEventSummary.RESTARTED)).isEmpty();
	}

	@ParameterizedTest
	@EnumSource(OperationAction.class)
	void aStatusRowTellsItsAction(OperationAction action) {
		assertThat(OperationEventKinds.status(OperationEventSummary.status(action))).contains(action);
	}

	@Test
	void otherTextsAreNoStatus() {
		assertThat(OperationEventKinds.status(null)).isEmpty();
		assertThat(OperationEventKinds.status("Operasyon uçtu")).isEmpty();
		assertThat(OperationEventKinds.status(OperationEventSummary.RESTARTED)).isEmpty();
	}

	private static AlarmDto alarm(Integer peer, AlarmType type, AlarmSeverity severity, String message) {
		return new AlarmDto(7L, 3, peer, type, severity, message, T0, T0, null, null, null, true, false);
	}

}
