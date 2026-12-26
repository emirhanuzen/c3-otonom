package com.otonomc3.core.command.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the details of command results (written in English by the edge adapter and the core, see
 * docs/contracts/command-v1.md) into the Turkish text shown to the operator.
 *
 * <p>A detail is made of parts separated by "; " (a refused arm: the refusal, then one part per
 * "PreArm:" reason); each part is translated on its own and the parts are joined with "; " again.
 * A translated part ends with its original in parentheses, shortened to {@link #ORIGINAL_MAX_LENGTH}
 * characters ("Arazi verisi bekleniyor (PreArm: Waiting for Terrain data)"); a part without a
 * translation is left as it is.
 *
 * <p>The original detail is kept unchanged in the database and in CommandDto.detail; this is only for
 * display (CommandDto.detailText).
 */
public final class CommandDetailTranslator {

	/** The longest original kept in the parentheses after a translation; a longer one is cut with "…". */
	static final int ORIGINAL_MAX_LENGTH = 80;
	private static final String PART_SEPARATOR = "; ";
	private static final String PREARM_PREFIX = "PreArm:";

	/** MAV_RESULT names, with or without the MAV_RESULT_ prefix. */
	private static final Map<String, String> MAV_RESULTS = Map.of(
			"ACCEPTED", "kabul edildi",
			"TEMPORARILY_REJECTED", "geçici olarak reddedildi",
			"DENIED", "reddedildi",
			"UNSUPPORTED", "desteklenmiyor",
			"FAILED", "başarısız",
			"IN_PROGRESS", "sürüyor",
			"CANCELLED", "iptal edildi",
			"COMMAND_LONG_ONLY", "yalnızca COMMAND_LONG ile kabul ediliyor",
			"COMMAND_INT_ONLY", "yalnızca COMMAND_INT ile kabul ediliyor");

	/** The MAV_CMDs the edge adapter sends, by name without the MAV_CMD_ prefix. */
	private static final Map<String, String> MAV_COMMANDS = Map.of(
			"DO_SET_MODE", "Mod değişikliği",
			"NAV_RETURN_TO_LAUNCH", "Eve dönüş (RTL)",
			"COMPONENT_ARM_DISARM", "Motor kurma/kapatma (arm/disarm)",
			"DO_REPOSITION", "Konuma gitme",
			"BATTERY_RESET", "Batarya sıfırlama",
			"RUN_PREARM_CHECKS", "Kalkış öncesi kontroller");

	private static final Map<String, String> STATUSES = Map.of(
			"PENDING", "bekliyor",
			"ACCEPTED", "kabul edildi",
			"REJECTED", "reddedildi",
			"FAILED", "başarısız",
			"TIMEOUT", "zaman aşımı",
			"EXPIRED", "süresi doldu");

	private static final Map<String, String> UPLOAD_LABELS = Map.of(
			"mission", "Görev",
			"fence", "Yasak bölge (fence)");
	/** The kinds of mission the adapter clears before a take-off ("<kind> mission cleared"). */
	private static final Map<String, String> CLEARED_MISSION_LABELS = Map.of(
			"landing", "Eski iniş görevi",
			"terrain", "Arazi verisi gerektiren eski görev");

	/** Rules for one part of a detail, tried in order; the first whose pattern matches the whole part wins. */
	private static final List<Rule> RULES = List.of(
			rule("the autopilot reported no reason, see the MAVProxy console",
					m -> "Otopilot sebep bildirmedi, MAVProxy konsoluna bakın"),
			rule("arming refused by the aircraft: (\\w+)",
					m -> "Otopilot motorları kurmayı (arm) reddetti: " + mavResult(m.group(1))),
			rule("(MAV_CMD_\\w+) refused by the aircraft: (\\w+)",
					m -> mavCommand(m.group(1)) + " otopilot tarafından reddedildi: " + mavResult(m.group(2))),
			rule("(MAV_CMD_\\w+) accepted", m -> mavCommand(m.group(1)) + " kabul edildi"),
			rule("no result from the edge adapter within (\\d+) s",
					m -> "Kenar adaptöründen " + m.group(1) + " sn içinde sonuç gelmedi"),
			rule("no (.+) within ([\\d.]+) s",
					m -> "Otopilottan " + m.group(2) + " sn içinde cevap gelmedi"),
			rule("issued ([\\d.]+) s ago, the limit is ([\\d.]+) s",
					m -> "Komutun süresi doldu: " + m.group(1) + " sn önce verildi, sınır " + m.group(2) + " sn"),
			rule("unknown drone (\\d+) \\(no MAVLink link\\)",
					m -> "İHA " + m.group(1) + " bilinmiyor (MAVLink bağlantısı yok)"),
			rule("MAVLink link to drone (\\d+) lost", m -> "İHA " + m.group(1) + " ile MAVLink bağlantısı koptu"),
			rule("sending to the aircraft failed: .*", m -> "İHA'ya gönderilemedi"),
			rule("could not be sent: .*", m -> "Komut kenar adaptörüne gönderilemedi"),
			rule("(mission|fence) upload refused by the aircraft: (\\w+)",
					m -> UPLOAD_LABELS.get(m.group(1)) + " yüklemesi otopilot tarafından reddedildi: " + m.group(2)),
			rule("the aircraft ended the (mission|fence) upload after (\\d+) of (\\d+) items",
					m -> UPLOAD_LABELS.get(m.group(1)) + " yüklemesi " + m.group(3) + " öğenin " + m.group(2)
							+ " tanesinde kesildi"),
			rule("reading the mission on board refused by the aircraft: (\\w+)",
					m -> "İHA'daki görev okunamadı, otopilot reddetti: " + m.group(1)),
			rule("clearing the (landing|terrain) mission refused by the aircraft: (\\w+)",
					m -> CLEARED_MISSION_LABELS.get(m.group(1)) + " silinemedi, otopilot reddetti: " + m.group(2)),
			rule("the aircraft asked for (mission|fence) item (\\d+) of (\\d+)",
					m -> "Otopilot olmayan bir öğe istedi (" + m.group(2) + "/" + m.group(3) + ")"),
			rule("unsupported command type (\\w+)", m -> "Desteklenmeyen komut türü: " + m.group(1)),
			rule("unknown command type.*", m -> "Kenar adaptörü bu komut türünü tanımıyor"),
			rule("(\\w+) is ([-\\d.e+]+), expected ([-\\d.e+]+)",
					m -> m.group(1) + " parametresi " + m.group(2) + " oldu, beklenen " + m.group(3)),
			// Results of accepted commands.
			// Before the take-off the adapter clears the landing mission an earlier LAND left on board, and
			// without onboard terrain a mission that needs terrain data (items in a terrain frame).
			rule("(?:(landing|terrain) mission cleared, )?(\\w+)=([\\d.]+), mode TAKEOFF set, armed",
					m -> (m.group(1) == null ? "K" : CLEARED_MISSION_LABELS.get(m.group(1)) + " silindi; k")
							+ "alkış başladı: hedef irtifa " + m.group(3) + " m, TAKEOFF modu, motorlar kuruldu"),
			rule("mode (\\w+) set", m -> m.group(1) + " moduna geçildi"),
			rule("disarmed", m -> "Motorlar kapatıldı"),
			rule("repositioning to ([-\\d.]+), ([-\\d.]+) at ([\\d.]+) m( above the terrain)?",
					m -> "Konuma gidiliyor: " + m.group(3) + " m " + (m.group(4) != null ? "yerden" : "kalkışa göre")),
			rule("(?:.*, )?route of (\\d+) waypoint\\(s\\) uploaded as the mission( with altitudes above the terrain)?, "
					+ "item 1 current, mode AUTO set",
					m -> m.group(1) + " noktalı rota yüklendi" + terrain(m.group(2)) + ", AUTO moduna geçildi"),
			rule("(?:.*, )?(looped )?mission of (\\d+) waypoint\\(s\\) uploaded( with altitudes above the terrain)?, "
					+ "item (\\d+) current, mode AUTO set",
					m -> (m.group(1) != null ? "Döngülü görev" : "Görev") + " yüklendi (" + m.group(2) + " nokta"
							+ terrain(m.group(3)) + "), " + m.group(4) + ". noktadan başlıyor, AUTO moduna geçildi"),
			rule("landing uploaded: approach .* at ([\\d.]+) m( above the terrain)?, land .*, mode AUTO set",
					m -> "İniş yüklendi: yaklaşma " + m.group(1) + " m "
							+ (m.group(2) != null ? "yerden" : "kalkışa göre") + ", AUTO moduna geçildi"),
			rule("fence (\\S+): (\\d+) polygon\\(s\\) with (\\d+) vertices uploaded, .*",
					m -> "Yasak bölgeler yüklendi: " + m.group(2) + " poligon, " + m.group(3) + " köşe, fence açık"),
			rule("fence (\\S+): fence items cleared, .*", m -> "Yasak bölgeler temizlendi, fence kapatıldı"),
			rule("telemetry of drone (\\d+) is not published for ([\\d.]+) s",
					m -> "İHA " + m.group(1) + " telemetrisi " + m.group(2) + " sn yayınlanmayacak"),
			rule("telemetry of drone (\\d+) is published again",
					m -> "İHA " + m.group(1) + " telemetrisi yeniden yayınlanıyor"),
			rule("faults reset: .*", m -> "Arızalar sıfırlandı"),
			// The single fault offs (FAULT_*_OFF).
			rule("battery drain off: .*", m -> "Batarya boşaltma durduruldu (batarya doldurulmadı)"),
			// The adapter puts back the drone's staggered RTL altitude: 100 m + 30 m x (droneId - 1) by default, as
			// RTL_ALTITUDE (metres, ArduPlane 4.5 and later) or ALT_HOLD_RTL (centimetres, older firmware).
			rule("low RTL altitude off: RTL_ALTITUDE=([\\d.]+)",
					m -> "Eve dönüş irtifası " + m.group(1) + " m'ye döndürüldü"),
			rule("low RTL altitude off: ALT_HOLD_RTL=(\\d+)",
					m -> "Eve dönüş irtifası " + Long.parseLong(m.group(1)) / 100 + " m'ye döndürüldü"),
			rule("low RTL altitude off: .*", m -> "Eve dönüş irtifası normal değerine döndürüldü"),
			rule("battery capacity unlimited: .*", m -> "Simülasyon batarya kapasitesi sınırsıza döndürüldü"),
			rule("battery drain x(\\d+): .*",
					m -> "Batarya tüketimi " + m.group(1) + " kat hızlandırıldı"),
			rule("SIM_BATT_CAP_AH=([\\d.]+)", m -> "Simülasyon batarya kapasitesi " + m.group(1) + " Ah yapıldı"),
			rule("SIM_GPS1_ENABLE=0|SIM_GPS_DISABLE=1", m -> "Simülasyonda GPS kapatıldı"),
			rule("SIM_GPS1_ENABLE=1|SIM_GPS_DISABLE=0", m -> "Simülasyonda GPS açıldı"),
			rule("(?:ALT_HOLD_RTL|RTL_ALTITUDE)=([\\d.]+), MAV_CMD_NAV_RETURN_TO_LAUNCH accepted",
					m -> "RTL irtifası düşürüldü, eve dönülüyor"),
			rule("RTL altitude parameter not found .*",
					m -> "Eve dönüş irtifası parametresi bulunamadı (otopilot RTL_ALTITUDE'a da ALT_HOLD_RTL'ye de cevap vermedi)"),
			rule(Pattern.quote(PREARM_PREFIX) + "\\s*(.*)", m -> prearm(m.group(1))));

	/** Common ArduPilot pre-arm failures (the text after "PreArm: "), tried in order; case is ignored. */
	private static final List<Rule> PREARM_RULES = List.of(
			prearmRule(".*waiting for terrain data.*", "Arazi verisi bekleniyor"),
			prearmRule(".*terrain.*", "Arazi verisi hazır değil"),
			prearmRule(".*(bad fix|need 3d fix|no fix|bad gps position|gps.*not healthy).*",
					"GPS konumu yok ya da zayıf (3B fix bekleniyor)"),
			prearmRule(".*gps.*", "GPS hazır değil"),
			prearmRule(".*waiting for home.*", "Ev konumu bekleniyor (EKF/AHRS)"),
			prearmRule(".*(ekf|ahrs|attitude|gyros? (still settling|inconsistent)|accels? inconsistent).*",
					"EKF/AHRS hazır değil (konum ve duruş kestirimi oturmadı)"),
			prearmRule(".*(outside.*fence|fence.*breach|breach.*fence).*", "İHA fence (sanal sınır) dışında"),
			prearmRule(".*fence.*", "Fence (sanal sınır) hazır değil"),
			prearmRule(".*(battery|batt).*", "Batarya kontrolü başarısız (seviye düşük ya da arıza)"),
			prearmRule(".*airspeed.*", "Hava hızı sensörü hazır değil"),
			prearmRule(".*compass.*(calibrat|offsets).*", "Pusula kalibre edilmemiş"),
			prearmRule(".*(compass|mag field|magnetometer).*", "Pusula hazır değil"),
			prearmRule(".*throttle.*", "Gaz (throttle) konumu uygun değil"),
			prearmRule(".*mission.*", "Görevde sorun var (eksik ya da hatalı görev)"),
			prearmRule(".*logging.*", "Kayıt (logging) başlatılamadı"),
			prearmRule(".*(radio failsafe|rc not calibrated|rc failsafe|throttle failsafe).*",
					"Kumanda (RC) hazır değil"),
			prearmRule(".*safety switch.*", "Donanım emniyet anahtarı açık değil"));

	private CommandDetailTranslator() {
	}

	/**
	 * The detail as shown to the operator; null for a null detail.
	 *
	 * @param detail the detail of a command result
	 */
	public static String translate(String detail) {
		if (detail == null || detail.isBlank()) {
			return detail;
		}
		List<String> parts = new ArrayList<>();
		for (String part : detail.split(Pattern.quote(PART_SEPARATOR))) {
			parts.add(translatePart(part.strip()));
		}
		return String.join(PART_SEPARATOR, parts);
	}

	/** A command status in Turkish ("reddedildi"); the name itself when unknown. */
	public static String status(CommandStatus status) {
		return status == null ? null : STATUSES.getOrDefault(status.name(), status.name());
	}

	/** A MAV_RESULT name ("MAV_RESULT_DENIED" or "DENIED") in Turkish; the name itself when unknown. */
	public static String mavResult(String name) {
		String key = name.startsWith("MAV_RESULT_") ? name.substring("MAV_RESULT_".length()) : name;
		return MAV_RESULTS.getOrDefault(key, name);
	}

	static String translatePart(String part) {
		for (Rule rule : RULES) {
			Matcher matcher = rule.pattern().matcher(part);
			if (matcher.matches()) {
				String translated = rule.text().apply(matcher);
				return translated == null ? part : translated + " (" + shorten(part) + ")";
			}
		}
		return part;
	}

	/** The Turkish of a pre-arm failure, or null when it is not a known one. */
	private static String prearm(String reason) {
		String lower = reason.toLowerCase(Locale.ROOT);
		for (Rule rule : PREARM_RULES) {
			if (rule.pattern().matcher(lower).matches()) {
				return rule.text().apply(null);
			}
		}
		return null;
	}

	private static String mavCommand(String name) {
		String key = name.substring("MAV_CMD_".length());
		return MAV_COMMANDS.getOrDefault(key, name);
	}

	private static String terrain(String aboveTerrain) {
		return aboveTerrain != null ? ", irtifalar yerden" : "";
	}

	private static String shorten(String original) {
		return original.length() <= ORIGINAL_MAX_LENGTH ? original
				: original.substring(0, ORIGINAL_MAX_LENGTH - 1).stripTrailing() + "…";
	}

	private static Rule rule(String regex, Function<Matcher, String> text) {
		return new Rule(Pattern.compile(regex), text);
	}

	private static Rule prearmRule(String regex, String text) {
		return new Rule(Pattern.compile(regex), m -> text);
	}

	private record Rule(Pattern pattern, Function<Matcher, String> text) {
	}

}
