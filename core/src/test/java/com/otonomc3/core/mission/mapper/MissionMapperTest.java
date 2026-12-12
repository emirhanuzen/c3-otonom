package com.otonomc3.core.mission.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.mission.dto.MissionAssignmentDto;
import com.otonomc3.core.mission.dto.MissionDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.persistence.DroneMissionEntity;
import com.otonomc3.core.mission.persistence.MissionEntity;
import com.otonomc3.core.mission.service.MissionCodec;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** MissionMapper gives exactly what MissionService built itself before the move to MapStruct. */
class MissionMapperTest {

	private static final Instant CREATED = Instant.parse("2026-11-08T12:00:00Z");
	private static final Instant UPDATED = Instant.parse("2026-11-09T08:30:00.123456Z");
	private static final List<MissionWaypointDto> WAYPOINTS = List.of(new MissionWaypointDto(38.61, 39.28, 120.0),
			new MissionWaypointDto(38.62, 39.29, 150.0), new MissionWaypointDto(38.63, 39.27, 100.0));

	private final MissionCodec codec = new MissionCodec(JsonMapper.builder().build());
	private final MissionMapper mapper = new MissionMapperImpl(codec);

	@Test
	void storedMissionEqualsTheOldConversion() {
		MissionEntity entity = mission(true);

		MissionDto dto = mapper.toDto(entity);

		assertThat(dto).isEqualTo(legacyToDto(entity));
		assertThat(dto.waypoints()).isEqualTo(WAYPOINTS);
	}

	@Test
	void missionWithoutWaypointsEqualsTheOldConversion() {
		MissionEntity entity = mission(false);
		entity.setWaypoints("[]");

		assertThat(mapper.toDto(entity)).isEqualTo(legacyToDto(entity));
	}

	@Test
	void previewWithOtherWaypointsEqualsTheOldConversion() {
		MissionEntity entity = mission(false);
		List<MissionWaypointDto> fixed = List.of(new MissionWaypointDto(38.61, 39.28, 120.0),
				new MissionWaypointDto(38.615, 39.285, 135.0), new MissionWaypointDto(38.62, 39.29, 150.0));

		MissionDto dto = mapper.toDto(entity, fixed);

		assertThat(dto).isEqualTo(new MissionDto(entity.getId(), entity.getName(), fixed, entity.isLoop(),
				entity.getCreatedAt(), entity.getUpdatedAt()));
		assertThat(dto.waypoints()).isSameAs(fixed);
	}

	@Test
	void assignmentEqualsTheOldConversion() {
		MissionEntity mission = mission(true);
		DroneMissionEntity assignment = assignment(UPDATED.minusSeconds(60), 3);

		assertThat(toAssignmentDto(assignment, mission)).isEqualTo(legacyAssignment(assignment, mission));
		assertThat(toAssignmentDto(assignment, mission).outdated()).isTrue();
	}

	@Test
	void assignmentWithUnknownVersionAndNoSeqEqualsTheOldConversion() {
		MissionEntity mission = mission(false);
		DroneMissionEntity assignment = assignment(null, null);

		assertThat(toAssignmentDto(assignment, mission)).isEqualTo(legacyAssignment(assignment, mission));
		assertThat(toAssignmentDto(assignment, mission).outdated()).isFalse();
	}

	/** What MissionService.assignments now does: the count and outdated are worked out there. */
	private MissionAssignmentDto toAssignmentDto(DroneMissionEntity assignment, MissionEntity mission) {
		return mapper.toAssignmentDto(assignment, mission, codec.read(mission.getWaypoints()).size(),
				MissionAssignmentDto.outdated(assignment.getMissionVersion(), mission.getUpdatedAt()));
	}

	private MissionEntity mission(boolean loop) {
		MissionEntity entity = new MissionEntity();
		entity.setId(7L);
		entity.setName("Şafak Operasyonu");
		entity.setWaypoints(codec.write(WAYPOINTS));
		entity.setLoop(loop);
		entity.setCreatedAt(CREATED);
		entity.setUpdatedAt(UPDATED);
		return entity;
	}

	private static DroneMissionEntity assignment(Instant version, Integer lastSeq) {
		DroneMissionEntity assignment = new DroneMissionEntity();
		assignment.setDroneId(2);
		assignment.setMissionId(7L);
		assignment.setAssignedAt(CREATED.plusSeconds(3600));
		assignment.setLastSeq(lastSeq);
		assignment.setMissionVersion(version);
		return assignment;
	}

	/** The body of the removed MissionService.toDto, kept as the reference. */
	private MissionDto legacyToDto(MissionEntity entity) {
		return new MissionDto(entity.getId(), entity.getName(), codec.read(entity.getWaypoints()), entity.isLoop(),
				entity.getCreatedAt(), entity.getUpdatedAt());
	}

	/** The DTO MissionService.assignments built itself before the move, kept as the reference. */
	private MissionAssignmentDto legacyAssignment(DroneMissionEntity assignment, MissionEntity mission) {
		return new MissionAssignmentDto(assignment.getDroneId(), mission.getId(), mission.getName(),
				codec.read(mission.getWaypoints()).size(), mission.isLoop(), assignment.getAssignedAt(),
				assignment.getLastSeq(), assignment.getMissionVersion(),
				MissionAssignmentDto.outdated(assignment.getMissionVersion(), mission.getUpdatedAt()));
	}

}
