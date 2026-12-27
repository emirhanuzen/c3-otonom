package com.otonomc3.core.operation.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** The names are typed by hand until there are users (RBAC). */
@Schema(description = "Onay bilgisi")
public record OperationApprovalDto(Instant submittedAt, String submittedBy, Instant approvedAt, String approvedBy,
		Instant rejectedAt, String rejectedBy,
		@Schema(description = "Son reddin sebebi; yoksa null") String rejectionReason) {
}
