package com.otonomc3.core.operation.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationApprovalDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationScheduleDto;
import com.otonomc3.core.operation.persistence.OperationDroneEntity;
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

		OperationDroneEntity drone = new OperationDroneEntity();
		drone.setOperationId(3L);
		drone.setDroneId(2);
		drone.setMissionId(9L);
		drone.setJoinedAt(created.plusSeconds(4));

		assertThat(new OperationMapperImpl().toDto(entity, List.of(drone))).isEqualTo(new OperationDto(3L, "Şafak", "Gözetleme",
				OperationStatus.ABORTED, created.plusSeconds(1), created.plusSeconds(2), created, created.plusSeconds(3),
				List.of(new OperationDroneDto(2, 9L, created.plusSeconds(4))),
				new OperationScheduleDto(null, null, false, null, List.of(), null),
				new OperationApprovalDto(null, null, null, null, null, null, null)));
	}

}
