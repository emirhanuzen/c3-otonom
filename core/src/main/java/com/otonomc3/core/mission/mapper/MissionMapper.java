package com.otonomc3.core.mission.mapper;

import java.util.List;

import com.otonomc3.core.mission.dto.MissionAssignmentDto;
import com.otonomc3.core.mission.dto.MissionDto;
import com.otonomc3.core.mission.dto.MissionWaypointDto;
import com.otonomc3.core.mission.persistence.DroneMissionEntity;
import com.otonomc3.core.mission.persistence.MissionEntity;
import com.otonomc3.core.mission.service.MissionCodec;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/**
 * MissionEntity to MissionDto (the waypoints read from their JSON by MissionCodec), and an assignment
 * with its mission to MissionAssignmentDto. Values the service works out (a fixed waypoint list, the
 * waypoint count, whether the drone flies an old version) come in as parameters.
 */
@Mapper(uses = MissionCodec.class)
public interface MissionMapper {

	MissionDto toDto(MissionEntity entity);

	/** The stored mission with other waypoints, e.g. a preview of autofix that is not saved. */
	@Mapping(target = "waypoints", source = "waypoints", qualifiedByName = "sameWaypoints")
	MissionDto toDto(MissionEntity entity, List<MissionWaypointDto> waypoints);

	/**
	 * @param waypointCount the mission's number of waypoints
	 * @param outdated      MissionAssignmentDto.outdated for the assignment's and the mission's version
	 */
	@Mapping(target = "droneId", source = "assignment.droneId")
	@Mapping(target = "missionId", source = "mission.id")
	@Mapping(target = "missionName", source = "mission.name")
	@Mapping(target = "waypointCount", source = "waypointCount")
	@Mapping(target = "loop", source = "mission.loop")
	@Mapping(target = "assignedAt", source = "assignment.assignedAt")
	@Mapping(target = "lastSeq", source = "assignment.lastSeq")
	@Mapping(target = "missionVersion", source = "assignment.missionVersion")
	@Mapping(target = "outdated", source = "outdated")
	MissionAssignmentDto toAssignmentDto(DroneMissionEntity assignment, MissionEntity mission, int waypointCount,
			boolean outdated);

	/** The given list, passed on as it is rather than copied. */
	@Named("sameWaypoints")
	default List<MissionWaypointDto> sameWaypoints(List<MissionWaypointDto> waypoints) {
		return waypoints;
	}

}
