package com.otonomc3.core.operation.mapper;

import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.persistence.OperationEntity;
import org.mapstruct.Mapper;

/** OperationEntity to OperationDto. */
@Mapper
public interface OperationMapper {

	OperationDto toDto(OperationEntity entity);

}
