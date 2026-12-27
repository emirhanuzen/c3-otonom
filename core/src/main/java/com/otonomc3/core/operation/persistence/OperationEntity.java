package com.otonomc3.core.operation.persistence;

import java.time.Instant;

import com.otonomc3.core.operation.service.OperationStatus;
import com.otonomc3.core.operation.service.ScheduleState;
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

	/** When the operator wants it to start; null: not scheduled. */
	@Column(name = "planned_start_at", columnDefinition = "timestamptz")
	private Instant plannedStartAt;

	/** The end of the start window, set at approval; null while not approved or not scheduled. */
	@Column(name = "start_deadline_at", columnDefinition = "timestamptz")
	private Instant startDeadlineAt;

	@Column(name = "auto_start", nullable = false)
	private boolean autoStart;

	@Enumerated(EnumType.STRING)
	@Column(name = "schedule_state", length = 16)
	private ScheduleState scheduleState;

	/** One failed preflight check per line; null when none. */
	@Column(name = "preflight_failures", columnDefinition = "text")
	private String preflightFailures;

	@Column(name = "preflight_at", columnDefinition = "timestamptz")
	private Instant preflightAt;

	@Column(name = "submitted_at", columnDefinition = "timestamptz")
	private Instant submittedAt;

	@Column(name = "submitted_by", columnDefinition = "text")
	private String submittedBy;

	@Column(name = "approved_at", columnDefinition = "timestamptz")
	private Instant approvedAt;

	@Column(name = "approved_by", columnDefinition = "text")
	private String approvedBy;

	@Column(name = "rejected_at", columnDefinition = "timestamptz")
	private Instant rejectedAt;

	@Column(name = "rejected_by", columnDefinition = "text")
	private String rejectedBy;

	@Column(name = "rejection_reason", columnDefinition = "text")
	private String rejectionReason;

	@Column(name = "created_at", nullable = false, columnDefinition = "timestamptz")
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false, columnDefinition = "timestamptz")
	private Instant updatedAt;

}
