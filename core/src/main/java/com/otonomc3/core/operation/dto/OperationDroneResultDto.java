package com.otonomc3.core.operation.dto;

import java.util.UUID;

import com.otonomc3.core.command.service.CommandType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What a change of the operation did for one of its drones. SENT means the command left the core; what
 * the aircraft answered follows on /topic/commands and, for a launch, on /topic/missions.
 */
@Schema(description = "Operasyon değişikliğinin bir İHA için sonucu")
public record OperationDroneResultDto(
		@Schema(description = "İHA'nın kimliği", example = "1") int droneId,
		@Schema(description = "SENT (komut gönderildi), REJECTED (gönderilemedi), SKIPPED (komut gerekmedi), "
				+ "DEFERRED (komut, sürmekte olan kalkış ya da görev yüklemesinden sonra gönderilecek)") Outcome outcome,
		@Schema(description = "Gönderilen ya da gönderilmek istenen komut; yoksa null. Görev başlatmada, yerdeki "
				+ "İHA için TAKEOFF, havadaki için MISSION_UPLOAD", example = "LOITER") CommandType command,
		@Schema(description = "Gönderilen komutun kimliği; yoksa null") UUID commandId,
		@Schema(description = "Süren bir görev başlatması bu değişiklikle iptal edildi") boolean launchCancelled,
		@Schema(description = "Türkçe sebep; SENT için null", example = "İHA yerde") String reason) {

	public enum Outcome {
		SENT, REJECTED, SKIPPED, DEFERRED
	}

	public static OperationDroneResultDto sent(int droneId, CommandType command, UUID commandId) {
		return new OperationDroneResultDto(droneId, Outcome.SENT, command, commandId, false, null);
	}

	public static OperationDroneResultDto rejected(int droneId, CommandType command, String reason) {
		return new OperationDroneResultDto(droneId, Outcome.REJECTED, command, null, false, reason);
	}

	public static OperationDroneResultDto skipped(int droneId, String reason) {
		return new OperationDroneResultDto(droneId, Outcome.SKIPPED, null, null, false, reason);
	}

	public static OperationDroneResultDto deferred(int droneId, CommandType command, String reason) {
		return new OperationDroneResultDto(droneId, Outcome.DEFERRED, command, null, false, reason);
	}

	public OperationDroneResultDto withLaunchCancelled(boolean cancelled) {
		return new OperationDroneResultDto(droneId, outcome, command, commandId, cancelled, reason);
	}

}
