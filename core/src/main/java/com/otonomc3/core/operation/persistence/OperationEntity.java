package com.otonomc3.core.operation.persistence;

import java.time.Instant;

import com.otonomc3.core.operation.service.OperationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One operation; the schema is in db/migration/V9__create_operation.sql. */
@Entity
@Table(name = "operation")
@Getter
@Setter
@NoArgsConstructor
public class OperationEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "name", nullable = false, columnDefinition = "text")
	private String name;

	@Column(name = "objective", columnDefinition = "text")
	private String objective;

	@Enumerated(EnumType.STRING)
	@Column(name = "status", nullable = false, length = 16)
	private OperationStatus status;

	/** Null until the operation is started. */
	@Column(name = "started_at", columnDefinition = "timestamptz")
	private Instant startedAt;

	/** Null until the operation is completed or aborted. */
	@Column(name = "ended_at", columnDefinition = "timestamptz")
	private Instant endedAt;

	@Column(name = "created_at", nullable = false, columnDefinition = "timestamptz")
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false, columnDefinition = "timestamptz")
	private Instant updatedAt;

}
