package com.otonomc3.core.drone.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.util.Optional;

import com.otonomc3.core.bingo.service.BatteryConsumptionTracker;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.bingo.service.ReturnEstimate;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.BingoProperties;
import com.otonomc3.core.config.SimProperties;
import com.otonomc3.core.drone.dto.DroneStateResponseDto;
import com.otonomc3.core.drone.mapper.DroneMapperImpl;
import com.otonomc3.core.landing.service.LandingPlan;
import com.otonomc3.core.landing.service.LandingService;
import com.otonomc3.core.mission.service.MissionProgress;
import com.otonomc3.core.mission.service.MissionProgressService;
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
				new BatteryConsumptionTracker(BingoProperties.defaults()), landingService));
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
