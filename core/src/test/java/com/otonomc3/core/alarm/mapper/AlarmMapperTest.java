package com.otonomc3.core.alarm.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.persistence.AlarmEntity;
import com.otonomc3.core.alarm.rule.AlarmCondition;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import org.junit.jupiter.api.Test;

/** AlarmMapper gives exactly what AlarmDto.from and AlarmService.raise built before the move to MapStruct. */
class AlarmMapperTest {

	private static final Instant T0 = Instant.parse("2026-11-08T12:00:00Z");

	private final AlarmMapper mapper = new AlarmMapperImpl();

	@Test
	void activeUnacknowledgedAlarmEqualsTheOldConversion() {
		AlarmEntity entity = stored();

		AlarmDto dto = mapper.toDto(entity);

		assertThat(dto).isEqualTo(legacyToDto(entity));
		assertThat(dto.active()).isTrue();
		assertThat(dto.acknowledged()).isFalse();
	}

	@Test
	void clearedAcknowledgedAlarmEqualsTheOldConversion() {
		AlarmEntity entity = stored();
		entity.setUpdatedAt(T0.plusSeconds(5));
		entity.setAcknowledgedAt(T0.plusSeconds(10));
		entity.setAcknowledgedBy("operator");
		entity.setClearedAt(T0.plusSeconds(20));

		AlarmDto dto = mapper.toDto(entity);

		assertThat(dto).isEqualTo(legacyToDto(entity));
		assertThat(dto.active()).isFalse();
		assertThat(dto.acknowledged()).isTrue();
	}

	@Test
	void newEntityEqualsTheOneRaiseBuilt() {
		AlarmCondition condition = new AlarmCondition(AlarmType.LOW_BATTERY, AlarmSeverity.CRITICAL, "Batarya %10");

		AlarmEntity entity = mapper.toNewEntity(4, condition, T0);

		assertThat(entity).usingRecursiveComparison().isEqualTo(legacyNewEntity(4, condition, T0));
		assertThat(entity.getId()).isNull();
		assertThat(entity.getClearedAt()).isNull();
	}

	@Test
	void nullEntityGivesNull() {
		assertThat(mapper.toDto(null)).isNull();
	}

	private static AlarmEntity stored() {
		AlarmEntity entity = new AlarmEntity();
		entity.setId(51L);
		entity.setDroneId(2);
		entity.setType(AlarmType.LOW_BATTERY);
		entity.setSeverity(AlarmSeverity.WARNING);
		entity.setMessage("Batarya %25");
		entity.setRaisedAt(T0);
		entity.setUpdatedAt(T0);
		return entity;
	}

	/** The body of the removed AlarmDto.from, kept as the reference. */
	private static AlarmDto legacyToDto(AlarmEntity entity) {
		return new AlarmDto(
				entity.getId(),
				entity.getDroneId(),
				entity.getType(),
				entity.getSeverity(),
				entity.getMessage(),
				entity.getRaisedAt(),
				entity.getUpdatedAt(),
				entity.getClearedAt(),
				entity.getAcknowledgedAt(),
				entity.getAcknowledgedBy(),
				entity.getClearedAt() == null,
				entity.getAcknowledgedAt() != null);
	}

	/** The entity AlarmService.raise built itself before the move, kept as the reference. */
	private static AlarmEntity legacyNewEntity(int droneId, AlarmCondition condition, Instant now) {
		AlarmEntity entity = new AlarmEntity();
		entity.setDroneId(droneId);
		entity.setType(condition.type());
		entity.setSeverity(condition.severity());
		entity.setMessage(condition.message());
		entity.setRaisedAt(now);
		entity.setUpdatedAt(now);
		return entity;
	}

}
