package com.otonomc3.core.operation.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.persistence.OperationEntity;
import com.otonomc3.core.operation.service.OperationStatus;
import org.junit.jupiter.api.Test;

class OperationMapperTest {

	@Test
	void everyFieldIsCopied() {
		Instant created = Instant.parse("2026-12-21T08:00:00Z");
		OperationEntity entity = new OperationEntity();
		entity.setId(3L);
		entity.setName("Şafak");
		entity.setObjective("Gözetleme");
		entity.setStatus(OperationStatus.ABORTED);
		entity.setStartedAt(created.plusSeconds(1));
		entity.setEndedAt(created.plusSeconds(2));
		entity.setCreatedAt(created);
		entity.setUpdatedAt(created.plusSeconds(3));

		assertThat(new OperationMapperImpl().toDto(entity)).isEqualTo(new OperationDto(3L, "Şafak", "Gözetleme",
				OperationStatus.ABORTED, created.plusSeconds(1), created.plusSeconds(2), created, created.plusSeconds(3)));
	}

}
