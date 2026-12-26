package com.otonomc3.core.replay.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One drone's samples as columns: element i of every list belongs to sample i. A value is null when the
 * sample did not have it (e.g. rows stored before V14 have no vn/ve/vd, roll, pitch or missionSeq).
 */
public record ReplayDroneTrackDto(
		@Schema(description = "İHA'nın kimliği", example = "2") int droneId,
		@Schema(description = "Örneğin anı, iz yanıtının from'undan itibaren milisaniye") List<Long> t,
		@Schema(description = "Enlem (6 ondalık)") List<Double> lat,
		@Schema(description = "Boylam (6 ondalık)") List<Double> lon,
		@Schema(description = "Deniz seviyesinden irtifa, m") List<Double> altMsl,
		@Schema(description = "Eve göre irtifa, m") List<Double> altRel,
		@Schema(description = "Yön, derece (0 = kuzey)") List<Double> heading,
		@Schema(description = "Yer hızı, m/s") List<Double> groundSpeed,
		@Schema(description = "Kuzey hızı, m/s") List<Double> vn,
		@Schema(description = "Doğu hızı, m/s") List<Double> ve,
		@Schema(description = "Aşağı hızı, m/s (alçalırken pozitif)") List<Double> vd,
		@Schema(description = "Yatış, derece (sağ kanat aşağı pozitif)") List<Double> roll,
		@Schema(description = "Yunuslama, derece (burun yukarı pozitif)") List<Double> pitch,
		@Schema(description = "Uçuş modu: iz yanıtının modes listesindeki sıra") List<Integer> mode,
		List<Boolean> armed,
		@Schema(description = "Batarya, %") List<Integer> battery,
		@Schema(description = "Uçulan görev öğesi") List<Integer> missionSeq,
		@Schema(description = "Mesaj geç mi gelmişti (canlı duruma girmemişti)") List<Boolean> late) {
}
