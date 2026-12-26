package com.otonomc3.core.drone.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.util.Optional;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.bingo.dto.ImpactPointDto;
import com.otonomc3.core.bingo.service.BatteryConsumptionTracker;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.bingo.service.ReturnEstimate;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.config.GpsSpoofingProperties;
import com.otonomc3.core.config.SimProperties;
import com.otonomc3.core.drone.dto.DroneStateResponseDto;
import com.otonomc3.core.drone.mapper.DroneMapperImpl;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import com.otonomc3.core.mission.service.MissionProgress;
import com.otonomc3.core.mission.service.MissionProgressService;
import com.otonomc3.core.spoofing.dto.GpsSpoofingDto;
import com.otonomc3.core.spoofing.service.GpsSpoofSymptom;
import com.otonomc3.core.spoofing.service.GpsSpoofingDetector;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** The card's fields: flight phase, available commands, status line and main button. */
@ExtendWith(MockitoExtension.class)
class DroneStateAssemblerTest {

	@Mock
	private MissionProgressService missionProgress;

	@Mock
	private LandingService landingService;

	private DroneStateAssembler assembler;

	@BeforeEach
	void setUp() {
		assembler = new DroneStateAssembler(new FlightPhaseResolver(), missionProgress, new SimProperties(false),
				new DroneMapperImpl(), new ReturnBatteryEstimator(BingoProperties.defaults(),
				new BatteryConsumptionTracker(BingoProperties.defaults()), landingService),
				new GpsSpoofingDetector(GpsSpoofingProperties.defaults()));
		lenient().when(missionProgress.progress(any())).thenReturn(Optional.empty());
		lenient().when(missionProgress.assigned(1)).thenReturn(Optional.empty());
	}

	@Test
	void inTheAirTheCardGetsTheBatteryNeededToFlyHome() {
		lenient().when(landingService.home(any())).thenReturn(Optional.of(new LandingPlan(38.60, 39.30,
				LandingPlan.HomeSource.AUTOPILOT, 38.589, 39.30, 60, 0)));

		// 11.1 km at 22 m/s with 6 %/min: 61 % needed; 75 % is below 61 x 1.3.
		DroneStateResponseDto flying = assembler.assemble(drone().mode("AUTO").armed(true).altRel(150.0)
				.at(38.70, 39.30).groundSpeed(22.0).battery(75).state());
		assertThat(flying.returnBattery()).isNotNull();
		assertThat(flying.returnBattery().requiredPercent()).isEqualTo(61);
		assertThat(flying.returnBattery().level()).isEqualTo(ReturnEstimate.Level.WARNING);
		assertThat(flying.returnBattery().consumptionMeasured()).isFalse();

		// On the ground and while landing there is no way home to fly.
		assertThat(assembler.assemble(drone().armed(false).altRel(0.0).battery(75).state()).returnBattery()).isNull();
		assertThat(assembler.assemble(drone().mode("LAND").armed(true).altRel(80.0).battery(75).state())
				.returnBattery()).isNull();
	}

	@Test
	void theSimulatorFaultsArePassedOnOnlyInTheSimProfile() {
		TelemetryMessageDto.SimFaults faults = new TelemetryMessageDto.SimFaults(true, 4.0, false, 0.0, false, false,
				100.0);
		DroneLiveState state = drone().armed(false).altRel(0.0).simFaults(faults).state();

		assertThat(assembler.assemble(state).simFaults()).isNull();

		DroneStateAssembler sim = new DroneStateAssembler(new FlightPhaseResolver(), missionProgress,
				new SimProperties(true), new DroneMapperImpl(), new ReturnBatteryEstimator(BingoProperties.defaults(),
				new BatteryConsumptionTracker(BingoProperties.defaults()), landingService),
				new GpsSpoofingDetector(GpsSpoofingProperties.defaults()));
		assertThat(sim.assemble(state).simFaults()).isEqualTo(faults);
		// An adapter that read none of them (or an older one): none.
		assertThat(sim.assemble(drone().armed(false).altRel(0.0).state()).simFaults()).isNull();
	}

	@Test
	void theGpsSpoofingSymptomsOfTheLastEvaluationArePassedOn() {
		GpsSpoofingDetector detector = new GpsSpoofingDetector(GpsSpoofingProperties.defaults());
		DroneStateAssembler withDetector = new DroneStateAssembler(new FlightPhaseResolver(), missionProgress,
				new SimProperties(false), new DroneMapperImpl(), new ReturnBatteryEstimator(BingoProperties.defaults(),
				new BatteryConsumptionTracker(BingoProperties.defaults()), landingService), detector);
		DroneLiveState state = drone().mode("AUTO").armed(true).altRel(150.0).groundSpeed(22.0).battery(75).state();
		assertThat(withDetector.assemble(state).gpsSpoofing()).isNull();

		// Two raw GPS positions 1 s and 500 m apart at 22 m/s: a position jump, one symptom.
		detector.evaluate(1, gpsAt(state.message(), 38.6, 0), Telemetry.T0);
		detector.evaluate(1, gpsAt(state.message(), 38.6045, 1), Telemetry.T0.plusSeconds(1));
		GpsSpoofingDto spoofing = withDetector.assemble(state).gpsSpoofing();
		assertThat(spoofing.level()).isEqualTo(AlarmSeverity.WARNING);
		assertThat(spoofing.title()).isEqualTo("GPS sahteciliği şüphesi");
		assertThat(spoofing.symptoms()).extracting(GpsSpoofingDto.SymptomDto::code)
				.containsExactly(GpsSpoofSymptom.POSITION_JUMP);
		assertThat(spoofing.symptoms().get(0).text()).startsWith("Konum sıçraması: 500 m / 1,0 sn");
	}

	/** The message with a raw GPS fix at (lat, 39.3), seconds after its timestamp. */
	private static TelemetryMessageDto gpsAt(TelemetryMessageDto m, double lat, int seconds) {
		return new TelemetryMessageDto(m.schemaVersion(), m.sessionId(), m.droneId(), m.seq(),
				m.timestamp().plusSeconds(seconds), m.position(), m.velocity(), m.battery(),
				new TelemetryMessageDto.Gps(3, 12, lat, 39.3, null, 22.0, 0.8), m.status(), m.home(), m.attitude(),
				m.terrain(), m.navigation(), m.simFaults());
	}

	@Test
	void anUnreachableHomeGivesTheEstimatedImpactPoint() {
		lenient().when(landingService.home(any())).thenReturn(Optional.of(new LandingPlan(38.60, 39.30,
				LandingPlan.HomeSource.AUTOPILOT, 38.589, 39.30, 60, 0)));

		// 11.1 km out with 5 %: 61 % needed. 5 / 6 %/min = 50 s x 22 m/s = 1100 m, + 150 m x 8 = 1200 m gliding.
		DroneStateResponseDto dto = assembler.assemble(drone().mode("AUTO").armed(true).altRel(150.0)
				.at(38.70, 39.30).groundSpeed(22.0).battery(5).state());

		assertThat(dto.returnBattery().unreachable()).isTrue();
		ImpactPointDto impact = dto.returnBattery().impactPoint();
		assertThat(impact).isNotNull();
		assertThat(impact.distanceM()).isEqualTo(2300);
		assertThat(impact.secondsToImpact()).isEqualTo(105.0);   // 50 s + 1200 m / 22 m/s
		// Not measured: 20 % of 2300 m = 460 m, x 2 = 920 m.
		assertThat(impact.radiusM()).isEqualTo(920);
		assertThat(impact.insideZone()).isFalse();
		assertThat(impact.zoneName()).isNull();
		assertThat(impact.lat()).isBetween(38.60, 38.70);
		assertThat(impact.lon()).isEqualTo(39.30);

		// Reachable: no impact point.
		assertThat(assembler.assemble(drone().mode("AUTO").armed(true).altRel(150.0).at(38.70, 39.30)
				.groundSpeed(22.0).battery(75).state()).returnBattery().impactPoint()).isNull();
	}

	@Test
	void withoutAKnownHomeThereIsNoReturnBattery() {
		assertThat(assembler.assemble(drone().mode("AUTO").armed(true).altRel(150.0).battery(75).state())
				.returnBattery()).isNull();
	}

	@Test
	void onTheGroundWithMotorsOffTheMainButtonIsTakeoff() {
		DroneStateResponseDto dto = assembler.assemble(drone().armed(false).altRel(0.0).state());

		assertThat(dto.flightPhase()).isEqualTo(FlightPhase.GROUND_SAFE);
		assertThat(dto.statusText()).isEqualTo("Yerde, motorlar kapalı");
		assertThat(dto.primaryCommand()).isEqualTo(CommandType.TAKEOFF);
		assertThat(dto.availableCommands().get(CommandType.TAKEOFF).enabled()).isTrue();
		assertThat(dto.availableCommands().get(CommandType.LOITER).reason()).isEqualTo("İHA yerde, önce kalkış yapılmalı");
	}

	@Test
	void onTheGroundWithMotorsOnDisarmIsPossible() {
		DroneStateResponseDto dto = assembler.assemble(drone().mode("MANUAL").armed(true).altRel(0.2).groundSpeed(0.0)
				.state());

		assertThat(dto.flightPhase()).isEqualTo(FlightPhase.GROUND_ARMED);
		assertThat(dto.statusText()).isEqualTo("Yerde, motorlar açık");
		assertThat(dto.primaryCommand()).isEqualTo(CommandType.TAKEOFF);
		assertThat(dto.availableCommands().get(CommandType.DISARM).enabled()).isTrue();
		assertThat(dto.availableCommands().get(CommandType.RTL).enabled()).isFalse();
	}

	@Test
	void flyingItsMissionShowsTheMissionAndTheMainButtonIsLoiter() {
		when(MissionProgress.Phase.ACTIVE, false);

		DroneStateResponseDto dto = assembler.assemble(drone().mode("AUTO").armed(true).altRel(120.0).state());

		assertThat(dto.flightPhase()).isEqualTo(FlightPhase.AIRBORNE);
		assertThat(dto.statusText()).isEqualTo("Görevde · Şafak Operasyonu");
		assertThat(dto.primaryCommand()).isEqualTo(CommandType.LOITER);
		assertThat(dto.missionName()).isEqualTo("Şafak Operasyonu");
		assertThat(dto.missionOutdated()).isFalse();
	}

	@Test
	void approachingTheFirstWaypointIsOnTheMissionToo() {
		when(MissionProgress.Phase.APPROACH, true);

		DroneStateResponseDto dto = assembler.assemble(drone().mode("AUTO").armed(true).altRel(120.0).state());

		assertThat(dto.statusText()).isEqualTo("Görevde · Şafak Operasyonu");
		assertThat(dto.missionOutdated()).isTrue();
	}

	@Test
	void inTheAirOffTheMissionTheMainButtonIsResume() {
		when(MissionProgress.Phase.STOPPED, false);

		DroneStateResponseDto loiter = assembler.assemble(drone().mode("LOITER").armed(true).altRel(120.0).state());
		DroneStateResponseDto rtl = assembler.assemble(drone().mode("RTL").armed(true).altRel(120.0).state());
		DroneStateResponseDto fbwa = assembler.assemble(drone().mode("FBWA").armed(true).altRel(120.0).state());

		assertThat(loiter.statusText()).isEqualTo("Bekliyor");
		assertThat(loiter.primaryCommand()).isEqualTo(CommandType.RESUME_MISSION);
		assertThat(rtl.statusText()).isEqualTo("Eve dönüyor");
		assertThat(fbwa.statusText()).isEqualTo("Havada · FBWA");
	}

	@Test
	void takingOffAndLandingHaveNoMainButton() {
		DroneStateResponseDto takeoff = assembler.assemble(drone().mode("TAKEOFF").armed(true).altRel(20.0).state());
		DroneStateResponseDto landing = assembler.assemble(drone().mode("QLAND").armed(true).altRel(20.0).state());

		assertThat(takeoff.statusText()).isEqualTo("Kalkıyor");
		assertThat(takeoff.primaryCommand()).isNull();
		assertThat(landing.statusText()).isEqualTo("İniyor");
		assertThat(landing.primaryCommand()).isNull();
		assertThat(landing.availableCommands().get(CommandType.RTL).enabled()).isTrue();
	}

	@Test
	void unknownStateSaysSo() {
		DroneStateResponseDto dto = assembler.assemble(drone().mode(null).state());

		assertThat(dto.flightPhase()).isEqualTo(FlightPhase.UNKNOWN);
		assertThat(dto.statusText()).isEqualTo("Durum bilinmiyor");
		assertThat(dto.primaryCommand()).isNull();
	}

	@Test
	void aLostLinkDisablesEverything() {
		DroneStateResponseDto dto = assembler.assemble(drone().armed(true).altRel(120.0).state(LinkStatus.LOST));

		assertThat(dto.availableCommands().values()).noneMatch(value -> value.enabled());
	}

	private void when(MissionProgress.Phase phase, boolean outdated) {
		org.mockito.Mockito.when(missionProgress.progress(any())).thenReturn(Optional.of(
				new MissionProgress(0.4, null, null, phase, null)));
		org.mockito.Mockito.when(missionProgress.assigned(1)).thenReturn(Optional.of(
				new MissionProgressService.AssignedMission(3, "Şafak Operasyonu", outdated)));
	}

}
