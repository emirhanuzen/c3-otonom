package com.otonomc3.core.operation.persistence;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One drone of an operation; the schema is in db/migration/V10__create_operation_drone.sql. */
@Entity
@Table(name = "operation_drone")
@IdClass(OperationDroneKey.class)
@Getter
@Setter
@NoArgsConstructor
public class OperationDroneEntity {

	@Id
	@Column(name = "operation_id", nullable = false)
	private Long operationId;

	@Id
	@Column(name = "drone_id", nullable = false)
	private Integer droneId;

	/** The mission the drone flies in the operation; null for a spare. */
	@Column(name = "mission_id")
	private Long missionId;

	@Column(name = "joined_at", nullable = false, columnDefinition = "timestamptz")
	private Instant joinedAt;

}
