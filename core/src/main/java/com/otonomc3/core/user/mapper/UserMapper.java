package com.otonomc3.core.user.mapper;

import com.otonomc3.core.user.dto.UserDto;
import com.otonomc3.core.user.persistence.UserEntity;
import org.mapstruct.Mapper;

@Mapper
public interface UserMapper {

	UserDto toDto(UserEntity entity);

}
