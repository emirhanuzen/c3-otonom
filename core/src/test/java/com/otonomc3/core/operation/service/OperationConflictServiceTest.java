package com.otonomc3.core.operation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.conflict.dto.CommandConflictDto;
import com.otonomc3.core.conflict.service.CommandConflictChecker;
import com.otonomc3.core.mission.dto.MissionDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.service.MissionService;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDto;
import org.junit.jupiter.api.Test;

class OperationConflictServiceTest {

	private static final Instant T0 = Instant.parse("2026-12-26T19:00:00Z");
	private static final List<MissionWaypointDto> OPEN = List.of(new MissionWaypointDto(38.60, 39.30, 100.0),
			new MissionWaypointDto(38.61, 39.30, 120.0));
	private static final List<MissionWaypointDto> LOOP = List.of(new MissionWaypointDto(38.62, 39.30, 100.0),
			new MissionWaypointDto(38.63, 39.30, 100.0));

	private final OperationService operations = mock(OperationService.class);
	private final MissionService missions = mock(MissionService.class);
	private final CommandConflictChecker checker = mock(CommandConflictChecker.class);
	private final OperationConflictService service = new OperationConflictService(operations, missions, checker);

	@Test
	void theTargetsOfTheStartedMissionsAreCheckedTogether() {
		when(operations.find(3)).thenReturn(new OperationDto(3L, "Şafak", "Gözetleme", OperationStatus.PLANNED, null,
				null, T0, T0, List.of(new OperationDroneDto(1, 5L, T0), new OperationDroneDto(2, 6L, T0),
						new OperationDroneDto(4, null, T0)), null, null));
		when(missions.find(5)).thenReturn(new MissionDto(5L, "Açık", OPEN, false, T0, T0));
		when(missions.find(6)).thenReturn(new MissionDto(6L, "Döngü", LOOP, true, T0, T0));
		CommandConflictChecker.Target target = new CommandConflictChecker.Target(1, 38.61, 39.30, 1020);
		when(checker.missionTarget(1, OPEN, false)).thenReturn(Optional.of(target));
		when(checker.missionTarget(2, LOOP, true)).thenReturn(Optional.empty());
		List<CommandConflictDto> found = List.of(new CommandConflictDto(1, 4, CommandConflictDto.TARGET, 60, 0, 30, true,
				"IHA-4'ün hedefine 60 m, aynı irtifa"));
		when(checker.check(List.of(target), Set.of(1, 2))).thenReturn(found);

		assertThat(service.conflicts(3)).isEqualTo(found);
		// The looped drone is not compared as airborne; the spare IHA-4 is.
		verify(checker).check(List.of(target), Set.of(1, 2));
	}

}
