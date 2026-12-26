package com.otonomc3.core.replay.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.otonomc3.core.command.service.CommandType;
import io.swagger.v3.oas.annotations.media.Schema;

public record ReplayRouteDto(
		@Schema(description = "İHA'nın kimliği", example = "2") int droneId,
		@Schema(description = "Rotanın geçerli olmaya başladığı an (komutun kabulü), pencereye kırpılmış") Instant from,
		@Schema(description = "Sonraki hareket komutu (GOTO, ROUTE, MISSION_UPLOAD, RTL, LOITER, LAND, TAKEOFF, DISARM) "
				+ "ya da pencerenin sonu") Instant to,
		@Schema(description = "Rotayı veren komut; RESUME_MISSION'da görevi yükleyen komut") UUID commandId,
		@Schema(description = "GOTO, ROUTE ya da MISSION_UPLOAD") CommandType type,
		@Schema(description = "Noktaların irtifa çerçevesi: RELATIVE (eve göre) ya da TERRAIN (zeminden); bilinmiyorsa "
				+ "RELATIVE", example = "RELATIVE") String altFrame,
		@Schema(description = "Döngülü görev mi (yalnız MISSION_UPLOAD)") boolean loop,
		@Schema(description = "Yol noktaları [enlem, boylam, irtifa m]; GOTO'da tek nokta")
		List<List<Double>> waypoints) {
}
