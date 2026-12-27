package com.otonomc3.core.operation.mapper;

import java.util.List;

import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationApprovalDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationScheduleDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.persistence.OperationDroneEntity;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationEventEntity;
import com.otonomc3.core.operation.service.DroneLabel;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

/** OperationEntity with its drones to OperationDto, and the events of its log. */
@Mapper(imports = DroneLabel.class)
public interface OperationMapper {

	@Mapping(target = "schedule", source = "entity")
	@Mapping(target = "approval", source = "entity")
	OperationDto toDto(OperationEntity entity, List<OperationDroneEntity> drones);

	@Mapping(target = "state", source = "scheduleState")
	@Mapping(target = "preflightFailures", expression = "java(lines(entity.getPreflightFailures()))")
	OperationScheduleDto toSchedule(OperationEntity entity);

	OperationApprovalDto toApproval(OperationEntity entity);

	default List<String> lines(String text) {
		return text == null ? List.of() : text.lines().toList();
	}

	OperationDroneDto toDto(OperationDroneEntity entity);

	@Mapping(target = "droneLabel", expression = "java(DroneLabel.of(entity.getDroneId()))")
	OperationEventDto toDto(OperationEventEntity entity);

}
