package com.otonomc3.core.operation.mapper;

import java.util.List;

import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDto;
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

	OperationDto toDto(OperationEntity entity, List<OperationDroneEntity> drones);

	OperationDroneDto toDto(OperationDroneEntity entity);

	@Mapping(target = "droneLabel", expression = "java(DroneLabel.of(entity.getDroneId()))")
	OperationEventDto toDto(OperationEventEntity entity);

}
