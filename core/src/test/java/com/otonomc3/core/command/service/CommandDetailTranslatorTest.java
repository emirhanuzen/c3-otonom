package com.otonomc3.core.command.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CommandDetailTranslatorTest {

	@Test
	void translatesAPartAndKeepsTheOriginalInParentheses() {
		assertThat(CommandDetailTranslator.translate("PreArm: Waiting for Terrain data"))
				.isEqualTo("Arazi verisi bekleniyor (PreArm: Waiting for Terrain data)");
	}

	@Test
	void translatesEveryPartOfARefusedArm() {
		String detail = "arming refused by the aircraft: MAV_RESULT_TEMPORARILY_REJECTED; PreArm: GPS 1: Bad fix; "
				+ "PreArm: Something new from the firmware";

		assertThat(CommandDetailTranslator.translate(detail)).isEqualTo(
				"Otopilot motorları kurmayı (arm) reddetti: geçici olarak reddedildi "
						+ "(arming refused by the aircraft: MAV_RESULT_TEMPORARILY_REJECTED); "
						+ "GPS konumu yok ya da zayıf (3B fix bekleniyor) (PreArm: GPS 1: Bad fix); "
						// No translation: the original as it is.
						+ "PreArm: Something new from the firmware");
	}

	@Test
	void translatesTheBatteryDrain() {
		assertThat(CommandDetailTranslator.translate("battery drain x4: BATT_AMP_PERVLT=68"))
				.isEqualTo("Batarya tüketimi 4 kat hızlandırıldı (battery drain x4: BATT_AMP_PERVLT=68)");
	}

	@Test
	void translatesTheSingleFaultOffs() {
		assertThat(CommandDetailTranslator.translate("battery drain off: BATT_AMP_PERVLT=17"))
				.isEqualTo("Batarya boşaltma durduruldu (batarya doldurulmadı) (battery drain off: BATT_AMP_PERVLT=17)");
		assertThat(CommandDetailTranslator.translate("low RTL altitude off: ALT_HOLD_RTL=10000"))
				.startsWith("Eve dönüş irtifası 100 m'ye döndürüldü (");
		// Staggered RTL altitudes: drone 3 goes back to 160 m.
		assertThat(CommandDetailTranslator.translate("low RTL altitude off: ALT_HOLD_RTL=16000"))
				.startsWith("Eve dönüş irtifası 160 m'ye döndürüldü (");
		// ArduPlane 4.5 and later: RTL_ALTITUDE, in metres.
		assertThat(CommandDetailTranslator.translate("low RTL altitude off: RTL_ALTITUDE=160"))
				.startsWith("Eve dönüş irtifası 160 m'ye döndürüldü (");
		assertThat(CommandDetailTranslator.translate("battery capacity unlimited: SIM_BATT_CAP_AH=0"))
				.startsWith("Simülasyon batarya kapasitesi sınırsıza döndürüldü (");
		assertThat(CommandDetailTranslator.translate("telemetry of drone 2 is published again"))
				.startsWith("İHA 2 telemetrisi yeniden yayınlanıyor (");
	}

	@Test
	void translatesTheLowRtlAltitudeUnderEitherParameterName() {
		assertThat(CommandDetailTranslator.translate("ALT_HOLD_RTL=2000, MAV_CMD_NAV_RETURN_TO_LAUNCH accepted"))
				.startsWith("RTL irtifası düşürüldü, eve dönülüyor (");
		assertThat(CommandDetailTranslator.translate("RTL_ALTITUDE=20, MAV_CMD_NAV_RETURN_TO_LAUNCH accepted"))
				.startsWith("RTL irtifası düşürüldü, eve dönülüyor (");
		assertThat(CommandDetailTranslator.translate(
				"RTL altitude parameter not found (no answer for RTL_ALTITUDE or ALT_HOLD_RTL)"))
				.startsWith("Eve dönüş irtifası parametresi bulunamadı");
	}

	@Test
	void saysWhenTheAutopilotGaveNoReason() {
		assertThat(CommandDetailTranslator.translate("arming refused by the aircraft: MAV_RESULT_DENIED; "
				+ "the autopilot reported no reason, see the MAVProxy console"))
				.contains("Otopilot motorları kurmayı (arm) reddetti: reddedildi")
				.contains("; Otopilot sebep bildirmedi, MAVProxy konsoluna bakın (");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"ACCEPTED|kabul edildi",
			"MAV_RESULT_TEMPORARILY_REJECTED|geçici olarak reddedildi",
			"DENIED|reddedildi",
			"MAV_RESULT_UNSUPPORTED|desteklenmiyor",
			"FAILED|başarısız",
			"IN_PROGRESS|sürüyor",
			"MAV_RESULT_CANCELLED|iptal edildi",
			"MAV_RESULT_SOMETHING_ELSE|MAV_RESULT_SOMETHING_ELSE",
	})
	void translatesMavResults(String name, String turkish) {
		assertThat(CommandDetailTranslator.mavResult(name)).isEqualTo(turkish);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"PreArm: GPS not healthy|GPS konumu yok ya da zayıf (3B fix bekleniyor)",
			"PreArm: Need 3D Fix|GPS konumu yok ya da zayıf (3B fix bekleniyor)",
			"PreArm: GPS and AHRS differ by 12m|GPS hazır değil",
			"PreArm: AHRS: waiting for home|Ev konumu bekleniyor (EKF/AHRS)",
			"PreArm: EKF3 IMU0 yaw inconsistent by 30 deg|EKF/AHRS hazır değil (konum ve duruş kestirimi oturmadı)",
			"PreArm: AHRS: EKF3 not started|EKF/AHRS hazır değil (konum ve duruş kestirimi oturmadı)",
			"PreArm: Waiting for Terrain data|Arazi verisi bekleniyor",
			"PreArm: Terrain: 3 pending|Arazi verisi hazır değil",
			"PreArm: Fence requires position|Fence (sanal sınır) hazır değil",
			"PreArm: Vehicle outside fence|İHA fence (sanal sınır) dışında",
			"PreArm: Battery 1 below minimum arming voltage|Batarya kontrolü başarısız (seviye düşük ya da arıza)",
			"PreArm: Airspeed 1 not healthy|Hava hızı sensörü hazır değil",
			"PreArm: Compass not calibrated|Pusula kalibre edilmemiş",
			"PreArm: Compasses inconsistent|Pusula hazır değil",
			"PreArm: Throttle (RC3) is not neutral|Gaz (throttle) konumu uygun değil",
			"PreArm: Mode requires mission|Görevde sorun var (eksik ya da hatalı görev)",
			"PreArm: Logging failed|Kayıt (logging) başlatılamadı",
	})
	void translatesCommonPreArmMessages(String original, String turkish) {
		assertThat(CommandDetailTranslator.translate(original)).isEqualTo(turkish + " (" + original + ")");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"MAV_CMD_DO_SET_MODE refused by the aircraft: MAV_RESULT_DENIED|Mod değişikliği otopilot tarafından reddedildi: reddedildi",
			"no COMMAND_ACK for MAV_CMD_DO_SET_MODE within 5 s|Otopilottan 5 sn içinde cevap gelmedi",
			"no result from the edge adapter within 10 s|Kenar adaptöründen 10 sn içinde sonuç gelmedi",
			"issued 12.3 s ago, the limit is 10 s|Komutun süresi doldu: 12.3 sn önce verildi, sınır 10 sn",
			"unknown drone 3 (no MAVLink link)|İHA 3 bilinmiyor (MAVLink bağlantısı yok)",
			"mission upload refused by the aircraft: MAV_MISSION_NO_SPACE|Görev yüklemesi otopilot tarafından reddedildi: MAV_MISSION_NO_SPACE",
			"TKOFF_ALT=60, mode TAKEOFF set, armed|Kalkış başladı: hedef irtifa 60 m, TAKEOFF modu, motorlar kuruldu",
			"landing mission cleared, TKOFF_ALT=60, mode TAKEOFF set, armed|Eski iniş görevi silindi; kalkış başladı: hedef irtifa 60 m, TAKEOFF modu, motorlar kuruldu",
			"reading the mission on board refused by the aircraft: MAV_MISSION_DENIED|İHA'daki görev okunamadı, otopilot reddetti: MAV_MISSION_DENIED",
			"clearing the landing mission refused by the aircraft: MAV_MISSION_DENIED|Eski iniş görevi silinemedi, otopilot reddetti: MAV_MISSION_DENIED",
			"terrain mission cleared, TKOFF_ALT=80, mode TAKEOFF set, armed|Arazi verisi gerektiren eski görev silindi; kalkış başladı: hedef irtifa 80 m, TAKEOFF modu, motorlar kuruldu",
			"clearing the terrain mission refused by the aircraft: MAV_MISSION_ERROR|Arazi verisi gerektiren eski görev silinemedi, otopilot reddetti: MAV_MISSION_ERROR",
			"mode LOITER set|LOITER moduna geçildi",
			"WP_RADIUS=40, NAVL1_PERIOD=15, mission of 12 waypoint(s) uploaded with altitudes above the terrain, item 1 current, mode AUTO set|Görev yüklendi (12 nokta, irtifalar yerden), 1. noktadan başlıyor, AUTO moduna geçildi",
	})
	void translatesTheDetailsOfTheAdapterAndTheCore(String original, String turkish) {
		String translated = CommandDetailTranslator.translate(original);

		assertThat(translated).startsWith(turkish + " (");
		assertThat(translated).endsWith(")");
	}

	@Test
	void shortensALongOriginal() {
		String original = "WP_RADIUS=40, NAVL1_PERIOD=15, mission of 12 waypoint(s) uploaded with altitudes above the "
				+ "terrain, item 1 current, mode AUTO set";

		String translated = CommandDetailTranslator.translate(original);
		String inParentheses = translated.substring(translated.lastIndexOf(" (") + 2, translated.length() - 1);

		assertThat(inParentheses).hasSizeLessThanOrEqualTo(CommandDetailTranslator.ORIGINAL_MAX_LENGTH).endsWith("…");
	}

	@Test
	void leavesAnUnknownDetailAndNullAsTheyAre() {
		assertThat(CommandDetailTranslator.translate("something only a newer adapter says"))
				.isEqualTo("something only a newer adapter says");
		assertThat(CommandDetailTranslator.translate(null)).isNull();
	}

	@Test
	void translatesStatuses() {
		assertThat(CommandDetailTranslator.status(CommandStatus.REJECTED)).isEqualTo("reddedildi");
		assertThat(CommandDetailTranslator.status(CommandStatus.TIMEOUT)).isEqualTo("zaman aşımı");
	}

	@Test
	void commandDtoCarriesTheTranslationNextToTheOriginal() {
		CommandDto command = new CommandDto(UUID.randomUUID(), 1, CommandType.TAKEOFF, Map.of(), CommandStatus.REJECTED,
				"PreArm: Logging failed", Instant.EPOCH, Instant.EPOCH, null);

		assertThat(command.detail()).isEqualTo("PreArm: Logging failed");
		assertThat(command.detailText()).isEqualTo("Kayıt (logging) başlatılamadı (PreArm: Logging failed)");
	}

}
