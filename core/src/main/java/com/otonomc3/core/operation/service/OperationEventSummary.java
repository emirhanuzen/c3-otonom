package com.otonomc3.core.operation.service;

import java.util.Map;

import com.otonomc3.core.alarm.dto.AlarmDto;
import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.alarm.rule.AlarmType;
import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.service.CommandDetailTranslator;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.operation.dto.OperationApprovalDto;
import com.otonomc3.core.operation.dto.OperationDroneDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationDroneResultDto;

/** The Turkish one-line texts of an operation's log. */
final class OperationEventSummary {

	static final String RESTARTED = "Sunucu yeniden başladı";

	// The middle part of an alarm row ("<drones>: <what>: <message>"); OperationEventKinds reads them back.
	static final String RAISED_CRITICAL = "Kritik alarm";
	static final String RAISED_WARNING = "Uyarı";
	static final String PAIR_RAISED_SUFFIX = " oluştu";
	/** A pair's alarm that was CRITICAL from the start; the alarm itself keeps only its last severity. */
	static final String PAIR_RAISED_CRITICAL_SUFFIX = " oluştu (kritik)";
	static final String ESCALATED = "Alarm kritik seviyeye yükseldi";
	static final String PAIR_ESCALATED_SUFFIX = " kritik";
	static final String ACKNOWLEDGED = "Alarm onaylandı";
	static final String CLEARED = "Alarm kapandı";
	/** The labels pairLabel gives. */
	static final String COLLISION_LABEL = "Çarpışma riski";
	static final String PAIR_LABEL = "Alarm";
	/** A status row is this + the action's done(). */
	static final String STATUS_PREFIX = "Operasyon ";

	/** The names the UI shows (static/js/commands.js). */
	private static final Map<CommandType, String> COMMANDS = Map.ofEntries(
			Map.entry(CommandType.RTL, "Eve dön"),
			Map.entry(CommandType.RESUME_MISSION, "Göreve devam"),
			Map.entry(CommandType.LOITER, "Bekle"),
			Map.entry(CommandType.GOTO, "Noktaya git"),
			Map.entry(CommandType.ROUTE, "Rotayla git"),
			Map.entry(CommandType.MISSION_UPLOAD, "Görev yükle"),
			Map.entry(CommandType.LAND, "İniş yap"),
			Map.entry(CommandType.TAKEOFF, "Kalkış"),
			Map.entry(CommandType.DISARM, "Motoru kapat"),
			Map.entry(CommandType.FENCE_UPLOAD, "Otopilot bölgeleri"),
			Map.entry(CommandType.FAULT_BATTERY_DRAIN, "Bataryayı boşalt"),
			Map.entry(CommandType.FAULT_GPS_LOSS, "GPS arızası"),
			Map.entry(CommandType.FAULT_GPS_SPOOF, "GPS sahteciliği"),
			Map.entry(CommandType.FAULT_LOW_ALTITUDE, "Alçak irtifa"),
			Map.entry(CommandType.FAULT_LINK_DROP, "Bağlantıyı kes"),
			Map.entry(CommandType.FAULT_RESET, "Sıfırla"),
			Map.entry(CommandType.FAULT_BATTERY_DRAIN_OFF, "Boşaltmayı durdur"),
			Map.entry(CommandType.FAULT_LOW_ALTITUDE_OFF, "Alçak dönüşü kapat"),
			Map.entry(CommandType.FAULT_LINK_DROP_OFF, "Bağlantı kesmeyi bitir"),
			Map.entry(CommandType.FAULT_BATTERY_CAPACITY_OFF, "Batarya kapasitesini düzelt"));

	private OperationEventSummary() {
	}

	static String status(OperationAction action) {
		return STATUS_PREFIX + action.done();
	}

	/** A rejection also says why. Who did it is the event's actor. */
	static String status(OperationAction action, OperationDto operation) {
		OperationApprovalDto approval = operation.approval();
		return action != OperationAction.REJECT || approval == null ? status(action)
				: oneLine(status(action) + ": " + approval.rejectionReason());
	}

	static String joined(OperationDroneDto drone) {
		return drone(drone.droneId()) + " operasyona eklendi ("
				+ (drone.missionId() == null ? "yedek" : "görev " + drone.missionId()) + ")";
	}

	static String left(int droneId) {
		return drone(droneId) + " operasyondan çıkarıldı";
	}

	static String issued(CommandDto command) {
		return oneLine(drone(command.droneId()) + ": " + label(command.type()) + " komutu verildi"
				+ (command.note() == null ? "" : " (" + command.note() + ")"));
	}

	/** An accepted command needs no reason; the others carry the translated one (CommandDetailTranslator). */
	static String completed(CommandDto command) {
		String text = drone(command.droneId()) + ": " + label(command.type()) + " "
				+ CommandDetailTranslator.status(command.status());
		String reason = CommandDetailTranslator.translate(command.detail());
		return oneLine(command.status() == CommandStatus.ACCEPTED || reason == null || reason.isBlank() ? text
				: text + ": " + reason);
	}

	/** Why a change of the operation sent the drone nothing (yet); a sent command is told by the command itself. */
	static String notSent(OperationDroneResultDto result) {
		String command = result.command() == null ? "Komut" : label(result.command());
		String what = switch (result.outcome()) {
			case SKIPPED -> " atlandı";
			case DEFERRED -> ": " + command + " ertelendi";
			case REJECTED -> ": " + command + " reddedildi";
			case SENT -> throw new IllegalArgumentException("SENT is not logged as a result");
		};
		return oneLine(drone(result.droneId()) + what + (result.reason() == null ? "" : ": " + result.reason()));
	}

	static String raised(AlarmDto alarm) {
		if (alarm.peerDroneId() != null) {
			return alarm(alarm, pairLabel(alarm) + (alarm.severity() == AlarmSeverity.CRITICAL
					? PAIR_RAISED_CRITICAL_SUFFIX : PAIR_RAISED_SUFFIX));
		}
		return alarm(alarm, alarm.severity() == AlarmSeverity.CRITICAL ? RAISED_CRITICAL : RAISED_WARNING);
	}

	static String escalated(AlarmDto alarm) {
		return alarm(alarm, alarm.peerDroneId() != null ? pairLabel(alarm) + PAIR_ESCALATED_SUFFIX : ESCALATED);
	}

	static String acknowledged(AlarmDto alarm) {
		return alarm(alarm, ACKNOWLEDGED);
	}

	static String cleared(AlarmDto alarm) {
		return alarm(alarm, CLEARED);
	}

	/**
	 * A pair's alarm that cleared, with the closest the pair came while it was active:
	 * "IHA-1 ↔ IHA-2: Alarm kapandı (en yakın 41 m / 4 m): …".
	 */
	static String cleared(AlarmDto alarm, double closestHorizontalM, double closestVerticalM) {
		return alarm(alarm, CLEARED + " (en yakın " + Math.round(closestHorizontalM) + " m / "
				+ Math.round(closestVerticalM) + " m)");
	}

	/** "IHA-2: …", or "IHA-1 ↔ IHA-2: …" for an alarm about a pair of drones. */
	private static String alarm(AlarmDto alarm, String what) {
		String drones = alarm.peerDroneId() == null ? drone(alarm.droneId())
				: drone(alarm.droneId()) + " ↔ " + drone(alarm.peerDroneId());
		return oneLine(drones + ": " + what + ": " + alarm.message());
	}

	/** The UI's name of a pair alarm's type (static/js/map.js). */
	private static String pairLabel(AlarmDto alarm) {
		return alarm.type() == AlarmType.COLLISION_RISK ? COLLISION_LABEL : PAIR_LABEL;
	}

	private static String drone(int droneId) {
		return DroneLabel.of(droneId);
	}

	private static String label(CommandType type) {
		return COMMANDS.getOrDefault(type, type.name());
	}

	private static String oneLine(String text) {
		return text.replaceAll("\\s+", " ").strip();
	}

}
