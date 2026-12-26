package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OperationEventSummaryTest {

	@Test
	void aGpsSpoofingAlarmGoesToTheLogWithItsSymptoms() {
		// docs/design/gps-sahteciligi.md, section 4: raised as a warning, then escalated with the second symptom.
		Instant t0 = Instant.parse("2026-12-27T10:00:00Z");
		AlarmDto warning = new AlarmDto(7L, 2, AlarmType.GPS_SPOOFING, AlarmSeverity.WARNING,
				"GPS sahteciliği şüphesi: Konum sıçraması: 400 m / 1,0 sn (en fazla 83 m)", t0, t0, null, null, null, true,
				false);
		assertThat(OperationEventSummary.raised(warning))
				.isEqualTo("IHA-2: Uyarı: GPS sahteciliği şüphesi: Konum sıçraması: 400 m / 1,0 sn (en fazla 83 m)");
		AlarmDto critical = new AlarmDto(7L, 2, AlarmType.GPS_SPOOFING, AlarmSeverity.CRITICAL,
				"GPS sahteciliği olası: Konum sıçraması: 400 m; EKF GPS'i reddediyor: varyans 0,95", t0,
				t0.plusSeconds(5), null, null, null, true, false);
		assertThat(OperationEventSummary.escalated(critical)).isEqualTo("IHA-2: Alarm kritik seviyeye yükseldi: "
				+ "GPS sahteciliği olası: Konum sıçraması: 400 m; EKF GPS'i reddediyor: varyans 0,95");
	}

	@Test
	void anAcceptedCommandNeedsNoReason() {
		assertThat(OperationEventSummary.completed(command(CommandStatus.ACCEPTED, "MAV_CMD_NAV_RETURN_TO_LAUNCH accepted")))
				.isEqualTo("IHA-2: Eve dön kabul edildi");
	}

	@Test
	void theReasonsOfTheOthersAreTranslated() {
		assertThat(OperationEventSummary.completed(command(CommandStatus.REJECTED,
				"MAV_CMD_NAV_RETURN_TO_LAUNCH refused by the aircraft: DENIED")))
				.startsWith("IHA-2: Eve dön reddedildi: Eve dönüş (RTL) otopilot tarafından reddedildi: reddedildi");
		assertThat(OperationEventSummary.completed(command(CommandStatus.TIMEOUT,
				"no result from the edge adapter within 12 s")))
				.startsWith("IHA-2: Eve dön zaman aşımı: Kenar adaptöründen 12 sn içinde sonuç gelmedi");
	}

	@Test
	void aSummaryIsOneLine() {
		assertThat(OperationEventSummary.completed(command(CommandStatus.FAILED, "bir\r\niki\tüç")))
				.isEqualTo("IHA-2: Eve dön başarısız: bir iki üç");
	}

	@Test
	void whatWasNotSentCarriesItsReason() {
		assertThat(OperationEventSummary.notSent(OperationDroneResultDto.skipped(2, "İHA yerde")))
				.isEqualTo("IHA-2 atlandı: İHA yerde");
		assertThat(OperationEventSummary.notSent(OperationDroneResultDto.rejected(2, CommandType.LOITER, "Sebep")))
				.isEqualTo("IHA-2: Bekle reddedildi: Sebep");
		assertThat(OperationEventSummary.notSent(OperationDroneResultDto.rejected(2, null, null)))
				.isEqualTo("IHA-2: Komut reddedildi");
		assertThat(OperationEventSummary.notSent(OperationDroneResultDto.deferred(2, CommandType.RTL, "Sebep")))
				.isEqualTo("IHA-2: Eve dön ertelendi: Sebep");
	}

	/** A new command type needs a name here too. */
	@ParameterizedTest
	@EnumSource(CommandType.class)
	void everyCommandHasATurkishName(CommandType type) {
		CommandDto command = new CommandDto(UUID.randomUUID(), 2, type, Map.of(), CommandStatus.PENDING, null,
				Instant.EPOCH, null, null);
		assertThat(OperationEventSummary.issued(command)).doesNotContain(type.name()).endsWith(" komutu verildi");
	}

	private static CommandDto command(CommandStatus status, String detail) {
		return new CommandDto(UUID.randomUUID(), 2, CommandType.RTL, Map.of(), status, detail, Instant.EPOCH,
				Instant.EPOCH, null);
	}

}
