package com.otonomc3.core.alarm.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.command.service.DroneNotOnlineException;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.drone.service.Telemetry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class BingoReturnTest {

	private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
	private static final long ALARM = 7;
	private static final String ALARM_FAILED_PREFIX = " · Otomatik eve dönüş (RTL) gönderilemedi: ";

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private CommandRepository commandRepository;

	@Mock
	private CommandService commandService;

	@Mock
	private AlarmService alarmService;

	private BingoReturn bingoReturn;

	@BeforeEach
	void setUp() {
		bingoReturn = service(true);
		lenient().when(commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(anyInt(), any()))
				.thenReturn(Optional.empty());
		lenient().when(commandService.issue(eq(1), eq(CommandType.RTL), isNull(), anyString())).thenReturn(
				new CommandDto(UUID.randomUUID(), 1, CommandType.RTL, Map.of(), CommandStatus.PENDING, null, NOW, null,
						null, BingoReturn.COMMAND_NOTE));
	}

	private BingoReturn service(boolean autoRtl) {
		BingoProperties d = BingoProperties.defaults();
		BingoProperties properties = new BingoProperties(true, autoRtl, d.defaultConsumptionPercentPerMin(),
				d.minConsumptionPercentPerMin(), d.consumptionWindow(), d.minMeasurement(), d.cruiseSpeedMs(),
				d.minGroundSpeedMs(), d.landingReservePercent(), d.safetyMarginPercent(), d.warnFactor(),
				d.unreachableMarginPercent(), d.glideRatio(), d.impactRadiusFraction(), d.impactRadiusMinM(),
				d.unmeasuredRadiusFactor());
		return new BingoReturn(properties, liveStateService, new FlightPhaseResolver(), commandRepository,
				commandService, alarmService, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void aCriticalBingoSendsRtlOnceWithANote() {
		flying(drone().mode("AUTO"));

		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));
		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));   // WARNING and back: the same alarm

		verify(commandService, times(1)).issue(1, CommandType.RTL, null, BingoReturn.COMMAND_NOTE);
		verify(alarmService).appendMessage(ALARM, " · Otomatik eve dönüş (RTL) gönderildi");
	}

	@Test
	void aWarningOrAnotherAlarmSendsNothing() {
		flying(drone().mode("AUTO"));

		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.WARNING));
		bingoReturn.onAlarm(event(AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService, never()).appendMessage(anyLongValue(), anyString());
	}

	@Test
	void aDroneInRtlAlreadyGetsNothing() {
		flying(drone().mode("RTL"));

		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · İHA zaten eve dönüyor; RTL gönderilmedi");
	}

	@Test
	void aLandingDroneGetsNothing() {
		flying(drone().mode("LAND"));

		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · İHA iniyor; RTL gönderilmedi");
	}

	@Test
	void anRtlOfThisFlightIsNotSentAgainAfterARestart() {
		flying(drone().mode("GUIDED"));
		when(commandRepository.existsByDroneIdAndTypeAndNoteStartingWithAndIssuedAtGreaterThanEqual(eq(1),
				eq(CommandType.RTL), eq(BingoReturn.COMMAND_NOTE), any())).thenReturn(true);

		// A new core: the alarm comes again with a new id.
		service(true).onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM,
				" · Otomatik eve dönüş bu uçuşta zaten gönderilmişti; tekrar gönderilmedi");
	}

	@Test
	void afterTheCriticalBatteryLandNoRtlOverridesIt() {
		flying(drone().mode("GUIDED"));
		lenient().when(commandRepository.existsByDroneIdAndTypeAndNoteStartingWithAndIssuedAtGreaterThanEqual(eq(1),
				eq(CommandType.LAND), eq(CriticalBatteryLanding.COMMAND_NOTE), any())).thenReturn(true);

		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · Kritik batarya inişi gönderilmişti; RTL gönderilmedi");
	}

	@Test
	void aDroneOnTheGroundOrUnknownGetsNothingAndTheAlarmIsLeftAlone() {
		lenient().when(liveStateService.find(1)).thenReturn(Optional.of(drone().armed(false).altRel(0.0).state()));
		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));
		lenient().when(liveStateService.find(1)).thenReturn(Optional.empty());
		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService, never()).appendMessage(anyLongValue(), anyString());
	}

	@Test
	void anRtlThatCannotBeSentIsWrittenToTheAlarm() {
		flying(drone().mode("AUTO"));
		when(commandService.issue(eq(1), eq(CommandType.RTL), isNull(), anyString()))
				.thenThrow(new DroneNotOnlineException(1, LinkStatus.STALE));

		bingoReturn.onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(alarmService).appendMessage(ALARM,
				ALARM_FAILED_PREFIX + new DroneNotOnlineException(1, LinkStatus.STALE).getMessage());
	}

	@Test
	void offWithAutoRtlFalse() {
		flying(drone().mode("AUTO"));

		service(false).onAlarm(event(AlarmType.BINGO, AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
	}

	private void flying(Telemetry telemetry) {
		lenient().when(liveStateService.find(1)).thenReturn(Optional.of(telemetry.armed(true).altRel(150.0)
				.battery(40).home(38.6, 39.3).state()));
	}

	private static long anyLongValue() {
		return org.mockito.ArgumentMatchers.anyLong();
	}

	private static AlarmService.AlarmRaisedEvent event(AlarmType type, AlarmSeverity severity) {
		return new AlarmService.AlarmRaisedEvent(new AlarmDto(ALARM, 1, type, severity,
				"Bingo: dönüş için %41 gerekli, kalan %40", NOW, NOW, null, null, null, true, false));
	}

}
