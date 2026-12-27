package com.otonomc3.core.operation.persistence;

import java.time.Instant;

import com.otonomc3.core.operation.service.OperationEventSeverity;
import com.otonomc3.core.operation.service.OperationEventType;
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

/** One line of an operation's log; the schema is in db/migration/V11__create_operation_event.sql. */
@Entity
@Table(name = "operation_event")
@Getter
@Setter
@NoArgsConstructor
public class OperationEventEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "operation_id", nullable = false)
	private Long operationId;

	/** When the core recorded the event, by the core's clock. */
	@Column(name = "at", nullable = false, columnDefinition = "timestamptz")
	private Instant at;

	@Enumerated(EnumType.STRING)
	@Column(name = "type", nullable = false, length = 32)
	private OperationEventType type;

	/** Added by V12; the events logged before are INFO. */
	@Enumerated(EnumType.STRING)
	@Column(name = "severity", nullable = false, length = 8)
	private OperationEventSeverity severity;

	/** Null when the event is about the whole operation. */
	@Column(name = "drone_id")
	private Integer droneId;

	/** The command's UUID or the alarm's id; null when there is none. */
	@Column(name = "ref_id", columnDefinition = "text")
	private String refId;

	/** The user who caused it (added by V17); null for what the core did by itself. */
	@Column(name = "actor", columnDefinition = "text")
	private String actor;

	@Column(name = "summary", nullable = false, columnDefinition = "text")
	private String summary;

}
