package com.otonomc3.core.command.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** CommandMapper gives exactly what CommandService.toDto gave before the move to MapStruct. */
class CommandMapperTest {

	private static final Instant T0 = Instant.parse("2026-11-08T12:00:00Z");
	private static final TypeReference<Map<String, Object>> PARAMS_TYPE = new TypeReference<>() {
	};

	private final JsonMapper jsonMapper = JsonMapper.builder().build();
	private final CommandMapper mapper = new CommandMapperImpl(new CommandParamsCodec(jsonMapper));

	@Test
	void completedCommandEqualsTheOldConversion() {
		CommandEntity entity = entity(CommandStatus.REJECTED);
		entity.setParams("{\"lat\":38.61,\"lon\":39.28,\"alt\":120.0,\"altFrame\":\"RELATIVE\","
				+ "\"waypoints\":[[38.6,39.2],[38.7,39.3]],\"loop\":true}");
		entity.setDetail("COMPONENT_ARM_DISARM: MAV_RESULT_DENIED; PreArm: Waiting for Terrain data");
		entity.setCompletedAt(T0.plusSeconds(2));
		entity.setNote("Arazi verisi yok");
		entity.setIssuedBy("operator");

		CommandDto dto = mapper.toDto(entity);

		assertThat(dto).isEqualTo(legacyToDto(entity));
		assertThat(dto.detailText()).isNotNull().isNotEqualTo(dto.detail());
	}

	@Test
	void pendingCommandWithoutOptionalFieldsEqualsTheOldConversion() {
		CommandEntity entity = entity(CommandStatus.PENDING);
		entity.setParams("{}");

		CommandDto dto = mapper.toDto(entity);

		assertThat(dto).isEqualTo(legacyToDto(entity));
		assertThat(dto.detail()).isNull();
		assertThat(dto.detailText()).isNull();
		assertThat(dto.params()).isEmpty();
	}

	@Test
	void unknownDetailIsKeptAsItIs() {
		CommandEntity entity = entity(CommandStatus.FAILED);
		entity.setParams("{\"mode\":\"LOITER\"}");
		entity.setDetail("something the translator does not know");

		assertThat(mapper.toDto(entity)).isEqualTo(legacyToDto(entity));
	}

	@Test
	void nullEntityGivesNull() {
		assertThat(mapper.toDto(null)).isNull();
	}

	private static CommandEntity entity(CommandStatus status) {
		CommandEntity entity = new CommandEntity();
		entity.setId(UUID.fromString("7d0b2a3e-1c55-4f7a-9a4e-2f1d6c0b9e11"));
		entity.setDroneId(3);
		entity.setType(CommandType.GOTO);
		entity.setStatus(status);
		entity.setIssuedAt(T0);
		return entity;
	}

	/** The body of the removed CommandService.toDto, kept as the reference. */
	private CommandDto legacyToDto(CommandEntity entity) {
		return new CommandDto(entity.getId(), entity.getDroneId(), entity.getType(),
				jsonMapper.readValue(entity.getParams(), PARAMS_TYPE), entity.getStatus(), entity.getDetail(),
				entity.getIssuedAt(), entity.getCompletedAt(), entity.getIssuedBy(), entity.getNote());
	}

}
