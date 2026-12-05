package com.otonomc3.core.alarm.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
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
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.command.service.DroneNotOnlineException;
import com.otonomc3.core.config.SafetyProperties;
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
class CriticalBatteryRtlTest {

	private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
	private static final long ALARM = 42;

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private CommandRepository commandRepository;

	@Mock
	private CommandService commandService;

	@Mock
	private AlarmService alarmService;

	private CriticalBatteryRtl rtl;

	@BeforeEach
	void setUp() {
		rtl = service(true);
		lenient().when(commandRepository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(anyInt(), any(), any()))
				.thenReturn(false);
	}

	private CriticalBatteryRtl service(boolean enabled) {
		return new CriticalBatteryRtl(new SafetyProperties(enabled, Duration.ofSeconds(30)), liveStateService,
				new FlightPhaseResolver(), commandRepository, commandService, alarmService, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void criticalBatteryInTheAirSendsRtlWithANoteAndSaysSoInTheAlarm() {
		flying();
		when(commandService.issue(1, CommandType.RTL, null, CriticalBatteryRtl.COMMAND_NOTE)).thenReturn(
				new CommandDto(UUID.randomUUID(), 1, CommandType.RTL, Map.of(), CommandStatus.PENDING, null, NOW, null,
						null, CriticalBatteryRtl.COMMAND_NOTE));

		rtl.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService).issue(1, CommandType.RTL, null, CriticalBatteryRtl.COMMAND_NOTE);
		verify(alarmService).appendMessage(ALARM, " · Otomatik eve dönüş (RTL) gönderildi");
		verify(commandRepository).existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(eq(1), any(),
				eq(NOW.minusSeconds(30)));
	}

	@Test
	void anRtlOrLandWithinThirtySecondsIsEnough() {
		flying();
		when(commandRepository.existsByDroneIdAndTypeInAndIssuedAtGreaterThanEqual(anyInt(), any(), any()))
				.thenReturn(true);

		rtl.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), anyString());
	}

	@Test
	void aWarningOrADroneOnTheGroundOrLandingGetsNoRtl() {
		flying();
		rtl.onAlarm(event(AlarmSeverity.WARNING));

		when(liveStateService.find(1)).thenReturn(Optional.of(drone().armed(false).altRel(0.0).state()));
		rtl.onAlarm(event(AlarmSeverity.CRITICAL));

		when(liveStateService.find(1)).thenReturn(Optional.of(drone().mode("QLAND").armed(true).altRel(20.0).state()));
		rtl.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService, never()).appendMessage(anyLong(), any());
	}

	@Test
	void turnedOffDoesNothing() {
		service(false).onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
	}

	@Test
	void anRtlThatCannotBeSentIsWrittenToTheAlarm() {
		flying();
		when(commandService.issue(eq(1), eq(CommandType.RTL), isNull(), anyString()))
				.thenThrow(new DroneNotOnlineException(1, LinkStatus.STALE));

		rtl.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(alarmService).appendMessage(eq(ALARM), startsWith(" · Otomatik eve dönüş (RTL) gönderilemedi: İHA 1"));
	}

	private void flying() {
		lenient().when(liveStateService.find(1)).thenReturn(Optional.of(Telemetry.drone().mode("AUTO").armed(true)
				.altRel(150.0).battery(12).state()));
	}

	private static AlarmService.AlarmRaisedEvent event(AlarmSeverity severity) {
		return new AlarmService.AlarmRaisedEvent(new AlarmDto(ALARM, 1, AlarmType.LOW_BATTERY, severity,
				"Batarya kritik: %12", NOW, NOW, null, null, null, true, false));
	}

}
