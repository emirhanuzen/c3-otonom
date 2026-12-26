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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandCompletedEvent;
import com.otonomc3.core.command.service.CommandService;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.SafetyProperties;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.DroneLiveStateService;
import com.otonomc3.core.drone.service.FlightPhaseResolver;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.drone.service.Telemetry;
import com.otonomc3.core.landing.service.LandingBlockedException;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Home at 38.60, 39.30; 0.01° of latitude is about 1112 m. */
@ExtendWith(MockitoExtension.class)
class CriticalBatteryLandingTest {

	private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");
	private static final long ALARM = 42;
	private static final double HOME_LAT = 38.60;
	private static final double HOME_LON = 39.30;

	@Mock
	private DroneLiveStateService liveStateService;

	@Mock
	private LandingService landingService;

	@Mock
	private CommandRepository commandRepository;

	@Mock
	private CommandService commandService;

	@Mock
	private AlarmService alarmService;

	private final FlightPhaseResolver phaseResolver = new FlightPhaseResolver();
	private CriticalBatteryLanding landing;

	@BeforeEach
	void setUp() {
		landing = service(true);
		lenient().when(landingService.home(any())).thenReturn(Optional.of(new LandingPlan(HOME_LAT, HOME_LON,
				LandingPlan.HomeSource.AUTOPILOT, 38.589, HOME_LON, 60, 0)));
		lenient().when(commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(anyInt(), any()))
				.thenReturn(Optional.empty());
		lenient().when(commandService.issue(eq(1), eq(CommandType.LAND), isNull(), anyString())).thenReturn(
				new CommandDto(UUID.randomUUID(), 1, CommandType.LAND, Map.of(), CommandStatus.PENDING, null, NOW, null,
						null, CriticalBatteryLanding.COMMAND_NOTE));
	}

	private CriticalBatteryLanding service(boolean enabled) {
		return new CriticalBatteryLanding(new SafetyProperties(enabled, 300), liveStateService, phaseResolver,
				landingService, commandRepository, commandService, alarmService, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	// --- near home: LAND at once, once --------------------------------------------------

	@Test
	void nearHomeLandGoesOnceWithANoteAndTheAlarmSaysSo() {
		flying(drone().mode("RTL").at(HOME_LAT + 0.002, HOME_LON));   // about 220 m from home

		landing.onAlarm(event(AlarmSeverity.CRITICAL));
		landing.onAlarm(event(AlarmSeverity.CRITICAL));               // WARNING and back: the same alarm
		landing.checkWatched();

		verify(commandService, times(1)).issue(1, CommandType.LAND, null, CriticalBatteryLanding.COMMAND_NOTE);
		verify(alarmService).appendMessage(ALARM, " · Ev yakınında; otomatik iniş (LAND) gönderildi");
		verify(commandService, never()).issue(anyInt(), eq(CommandType.RTL), any(), any());
	}

	@Test
	void aLandThatCannotBeSentIsWrittenToTheAlarmAndNotTriedAgain() {
		flying(drone().mode("RTL").at(HOME_LAT, HOME_LON));
		when(commandService.issue(eq(1), eq(CommandType.LAND), isNull(), anyString())).thenThrow(
				new LandingBlockedException(LandingBlockedException.Reason.LANDING_BLOCKED, List.of("Orduevi")));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));
		landing.checkWatched();

		verify(commandService, times(1)).issue(eq(1), eq(CommandType.LAND), isNull(), anyString());
		verify(alarmService).appendMessage(ALARM,
				" · Otomatik iniş (LAND) gönderilemedi: İniş bacağı yasak bölgeden geçiyor: Orduevi");
	}

	// --- already landing: nothing --------------------------------------------------------

	@Test
	void aDroneInALandingModeGetsNothing() {
		flying(drone().mode("QLAND").at(HOME_LAT, HOME_LON));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · İHA zaten iniyor; komut gönderilmedi");
	}

	@Test
	void aDroneOnTheLandingSequenceOfItsMissionGetsNothing() {
		// The battery failsafe jumped to the landing sequence of a 3-waypoint ROUTE: items 4..7.
		routeWithLandingAccepted();
		flying(drone().mode("AUTO").missionSeq(5).at(HOME_LAT + 0.002, HOME_LON));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · İHA zaten iniyor; komut gönderilmedi");
	}

	// --- far from home: no RTL, watch, LAND on arrival ---------------------------------------

	@Test
	void aReturningDroneFarFromHomeGetsNoRtlAndLandWhenItArrives() {
		flying(drone().mode("RTL").at(HOME_LAT + 0.02, HOME_LON));    // about 2.2 km

		landing.onAlarm(event(AlarmSeverity.CRITICAL));
		landing.checkWatched();

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM,
				" · İHA zaten eve dönüyor; evin 300 m yakınında iniş başlatılacak");

		flying(drone().mode("RTL").at(HOME_LAT + 0.0025, HOME_LON));  // about 280 m
		landing.checkWatched();
		landing.checkWatched();

		verify(commandService, times(1)).issue(1, CommandType.LAND, null, CriticalBatteryLanding.COMMAND_NOTE);
		verify(alarmService).appendMessage(ALARM, " · Eve yaklaştı; otomatik iniş (LAND) gönderildi");
	}

	@Test
	void aDroneFarFromHomeInItsMissionIsLeftToTheAutopilotWithTheDistance() {
		flying(drone().mode("AUTO").missionSeq(2).at(HOME_LAT + 0.02, HOME_LON));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · İHA evden 2224 m uzakta, otopilotun batarya korumasına "
				+ "bırakıldı; evin 300 m yakınına girince iniş başlatılacak");
	}

	@Test
	void aWatchedDroneThatStartsLandingByItselfGetsNothing() {
		routeWithLandingAccepted();
		flying(drone().mode("AUTO").missionSeq(2).at(HOME_LAT + 0.02, HOME_LON));
		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		flying(drone().mode("AUTO").missionSeq(5).at(HOME_LAT + 0.001, HOME_LON));   // the failsafe's landing
		landing.checkWatched();
		landing.checkWatched();

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · İHA inişe geçti; komut gönderilmedi");
	}

	@Test
	void aWatchedDroneWithoutACurrentLinkGetsLandOnceTheLinkIsBack() {
		flying(drone().mode("RTL").at(HOME_LAT + 0.02, HOME_LON));
		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		when(liveStateService.find(1)).thenReturn(Optional.of(airborne(drone().mode("RTL").at(HOME_LAT, HOME_LON))
				.state(LinkStatus.STALE)));
		landing.checkWatched();
		verify(commandService, never()).issue(anyInt(), any(), any(), any());

		flying(drone().mode("RTL").at(HOME_LAT, HOME_LON));
		landing.checkWatched();
		verify(commandService, times(1)).issue(1, CommandType.LAND, null, CriticalBatteryLanding.COMMAND_NOTE);
	}

	@Test
	void aClearedAlarmEndsTheWatch() {
		flying(drone().mode("RTL").at(HOME_LAT + 0.02, HOME_LON));
		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		landing.onAlarmCleared(new AlarmService.AlarmClearedEvent(alarm(AlarmSeverity.CRITICAL, NOW)));
		flying(drone().mode("RTL").at(HOME_LAT, HOME_LON));
		landing.checkWatched();

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
	}

	// --- once per flight, also after a restart ------------------------------------------

	@Test
	void anAutomaticLandOfThisFlightIsNotSentAgainAfterARestart() {
		Instant takeoff = NOW.minusSeconds(900);
		CommandEntity takeoffCommand = new CommandEntity();
		takeoffCommand.setIssuedAt(takeoff);
		when(commandRepository.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(1, Set.of(CommandType.TAKEOFF)))
				.thenReturn(Optional.of(takeoffCommand));
		when(commandRepository.existsByDroneIdAndTypeAndNoteStartingWithAndIssuedAtGreaterThanEqual(1,
				CommandType.LAND, CriticalBatteryLanding.COMMAND_NOTE, takeoff)).thenReturn(true);
		flying(drone().mode("AUTO").at(HOME_LAT, HOME_LON));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(ALARM, " · Otomatik iniş bu uçuşta zaten gönderilmişti; tekrar gönderilmedi");
	}

	@Test
	void withoutAnyTakeoffAnAutomaticLandOfTheLastTwoHoursCounts() {
		flying(drone().mode("AUTO").at(HOME_LAT, HOME_LON));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandRepository).existsByDroneIdAndTypeAndNoteStartingWithAndIssuedAtGreaterThanEqual(1,
				CommandType.LAND, CriticalBatteryLanding.COMMAND_NOTE, NOW.minus(CriticalBatteryLanding.FLIGHT_MEMORY));
		verify(commandService).issue(1, CommandType.LAND, null, CriticalBatteryLanding.COMMAND_NOTE);
	}

	// --- nothing to do ---------------------------------------------------------------------

	@Test
	void withoutAHomeNothingIsSentAndTheAlarmSaysWhy() {
		when(landingService.home(any())).thenReturn(Optional.empty());
		flying(drone().mode("RTL").at(HOME_LAT, HOME_LON));

		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService).appendMessage(eq(ALARM), startsWith(" · İHA'nın home noktası ya da konumu bilinmiyor"));
	}

	@Test
	void aWarningOrADroneOnTheGroundGetsNothing() {
		flying(drone().mode("AUTO").at(HOME_LAT, HOME_LON));
		landing.onAlarm(event(AlarmSeverity.WARNING));

		when(liveStateService.find(1)).thenReturn(Optional.of(drone().armed(false).altRel(0.0).state()));
		landing.onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
		verify(alarmService, never()).appendMessage(anyLong(), any());
	}

	@Test
	void turnedOffDoesNothing() {
		flying(drone().mode("AUTO").at(HOME_LAT, HOME_LON));

		service(false).onAlarm(event(AlarmSeverity.CRITICAL));

		verify(commandService, never()).issue(anyInt(), any(), any(), any());
	}

	// --- helpers -------------------------------------------------------------------------

	private void flying(Telemetry telemetry) {
		lenient().when(liveStateService.find(1)).thenReturn(Optional.of(airborne(telemetry).state()));
	}

	private static Telemetry airborne(Telemetry telemetry) {
		return telemetry.armed(true).altRel(150.0).battery(12).home(HOME_LAT, HOME_LON);
	}

	/** A 3-waypoint ROUTE with its landing sequence was accepted: the sequence is items 4..7. */
	private void routeWithLandingAccepted() {
		Map<String, Object> params = Map.of("waypoints", List.of(List.of(38.61, 39.28, 120.0),
				List.of(38.62, 39.30, 120.0), List.of(38.63, 39.31, 120.0)), "landing",
				Map.of("approach", List.of(38.589, HOME_LON, 60.0), "land", List.of(HOME_LAT, HOME_LON)));
		phaseResolver.onCommandCompleted(new CommandCompletedEvent(new CommandDto(UUID.randomUUID(), 1,
				CommandType.ROUTE, params, CommandStatus.ACCEPTED, "done", NOW, NOW, null, null)));
	}

	private static AlarmService.AlarmRaisedEvent event(AlarmSeverity severity) {
		return new AlarmService.AlarmRaisedEvent(alarm(severity, null));
	}

	private static AlarmDto alarm(AlarmSeverity severity, Instant clearedAt) {
		return new AlarmDto(ALARM, 1, AlarmType.LOW_BATTERY, severity, "Batarya kritik: %12", NOW, NOW, clearedAt, null,
				null, clearedAt == null, false);
	}

}
