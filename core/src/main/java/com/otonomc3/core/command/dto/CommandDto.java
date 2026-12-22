package com.otonomc3.core.command.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.command.service.CommandDetailTranslator;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;

/**
 * One command as returned by the REST API and sent to /topic/commands.
 *
 * @param id          the contract's commandId
 * @param params      the validated params that were sent
 * @param detail      human-readable reason from the edge adapter or the core; null while PENDING
 * @param completedAt when the command left PENDING; null while PENDING
 * @param issuedBy    "SYSTEM" (CommandService.SYSTEM) for a command of the core's own upkeep (the fence
 *                    sync's FENCE_UPLOAD), null for any other command. Filled in later; clients ignoring
 *                    it are unaffected
 * @param note        the core's note on how the command was sent, for the operator (e.g. the terrain
 *                    fallback); null when there is none. Added later; clients ignoring it are unaffected
 * @param detailText  detail in Turkish for the operator (CommandDetailTranslator): each known part
 *                    translated with its original in parentheses, an unknown part as it is; null while
 *                    detail is null. Added later; clients ignoring it are unaffected
 */
public record CommandDto(
		UUID id,
		Integer droneId,
		CommandType type,
		Map<String, Object> params,
		CommandStatus status,
		String detail,
		Instant issuedAt,
		Instant completedAt,
		String issuedBy,
		String note,
		String detailText) {

	/** detailText translated from detail. */
	public CommandDto(UUID id, Integer droneId, CommandType type, Map<String, Object> params, CommandStatus status,
			String detail, Instant issuedAt, Instant completedAt, String issuedBy, String note) {
		this(id, droneId, type, params, status, detail, issuedAt, completedAt, issuedBy, note,
				CommandDetailTranslator.translate(detail));
	}

	/** A command without a note. */
	public CommandDto(UUID id, Integer droneId, CommandType type, Map<String, Object> params, CommandStatus status,
			String detail, Instant issuedAt, Instant completedAt, String issuedBy) {
		this(id, droneId, type, params, status, detail, issuedAt, completedAt, issuedBy, null);
	}

}
