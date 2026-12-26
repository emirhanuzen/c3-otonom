package com.otonomc3.core.command.dto;

import java.util.Map;

import com.otonomc3.core.command.service.CommandType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * Body of POST /api/drones/{droneId}/commands.
 *
 * @param params type-specific params; may be omitted for types without params
 */
public record CommandRequestDto(
		@Schema(description = "Komut tipi", example = "GOTO")
		@NotNull CommandType type,
		@Schema(description = "Tipe göre parametreler. GOTO: lat (-90..90), lon (-180..180), alt (30..500 m, eve göre); "
				+ "TAKEOFF: alt (30..300 m, eve göre, verilmezse 60); "
				+ "ROUTE: waypoints ([[lat, lon, alt], ...], 1..100 nokta, alt 30..500 m; sonuncusu hedef); "
				+ "FENCE_UPLOAD: version (metin), action (RTL veya REPORT), polygons ([[[lat, lon], ...], ...]; "
				+ "çekirdek bunu kendisi gönderir, bkz. GET /api/drones/{droneId}/fence); "
				+ "FAULT_GPS_LOSS: enabled (true = GPS kaybı); FAULT_GPS_SPOOF: enabled (true = GPS sahteciliği); FAULT_LINK_DROP: seconds (1..60). "
				+ "Diğer tipler parametre almaz (FAULT_BATTERY_DRAIN_OFF, FAULT_LOW_ALTITUDE_OFF, FAULT_LINK_DROP_OFF ve "
				+ "FAULT_BATTERY_CAPACITY_OFF birer arızayı kapatır, diğerlerine ve bataryanın şarjına dokunmaz).",
				example = "{\"lat\": 38.6063, \"lon\": 39.2914, \"alt\": 120}")
		Map<String, Object> params) {
}
