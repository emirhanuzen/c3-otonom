package com.otonomc3.core.alarm.mapper;

import java.time.Instant;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.persistence.AlarmEntity;
import com.otonomc3.core.alarm.rule.AlarmCondition;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/** AlarmEntity to AlarmDto, and a new alarm's entity from the condition that raised it. */
@Mapper
public interface AlarmMapper {

	@Mapping(target = "active", source = "clearedAt", qualifiedByName = "isNull")
	@Mapping(target = "acknowledged", source = "acknowledgedAt", qualifiedByName = "isNotNull")
	AlarmDto toDto(AlarmEntity entity);

	/** A new active alarm: raisedAt and updatedAt are both {@code now}; the id comes from the sequence on save. */
	@Mapping(target = "id", ignore = true)
	@Mapping(target = "type", source = "condition.type")
	@Mapping(target = "severity", source = "condition.severity")
	@Mapping(target = "message", source = "condition.message")
	@Mapping(target = "raisedAt", source = "now")
	@Mapping(target = "updatedAt", source = "now")
	@Mapping(target = "clearedAt", ignore = true)
	@Mapping(target = "acknowledgedAt", ignore = true)
	@Mapping(target = "acknowledgedBy", ignore = true)
	AlarmEntity toNewEntity(int droneId, Integer peerDroneId, AlarmCondition condition, Instant now);

	/** A new alarm about one drone (no peer). */
	default AlarmEntity toNewEntity(int droneId, AlarmCondition condition, Instant now) {
		return toNewEntity(droneId, null, condition, now);
	}

	/** active: the alarm is not cleared yet. */
	@Named("isNull")
	default boolean isNull(Instant instant) {
		return instant == null;
	}

	/** acknowledged: an operator acknowledged the alarm. */
	@Named("isNotNull")
	default boolean isNotNull(Instant instant) {
		return instant != null;
	}

}
