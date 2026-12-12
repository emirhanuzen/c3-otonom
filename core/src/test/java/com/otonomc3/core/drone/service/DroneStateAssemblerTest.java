package com.otonomc3.core.drone.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.util.Optional;

import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.SimProperties;
import com.otonomc3.core.drone.dto.DroneStateResponseDto;
import com.otonomc3.core.drone.mapper.DroneMapperImpl;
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

	private DroneStateAssembler assembler;

	@BeforeEach
	void setUp() {
		assembler = new DroneStateAssembler(new FlightPhaseResolver(), missionProgress, new SimProperties(false),
				new DroneMapperImpl());
		lenient().when(missionProgress.progress(any())).thenReturn(Optional.empty());
		lenient().when(missionProgress.assigned(1)).thenReturn(Optional.empty());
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
