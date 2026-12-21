package com.otonomc3.core.operation.mapper;

import java.util.List;

import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.persistence.OperationDroneEntity;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.persistence.OperationEventEntity;
import org.mapstruct.Mapper;

/** OperationEntity with its drones to OperationDto, and the events of its log. */
@Mapper
public interface OperationMapper {

	OperationDto toDto(OperationEntity entity, List<OperationDroneEntity> drones);

	OperationDroneDto toDto(OperationDroneEntity entity);

	OperationEventDto toDto(OperationEventEntity entity);

}
