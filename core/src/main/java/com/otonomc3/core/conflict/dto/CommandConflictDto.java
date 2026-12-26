package com.otonomc3.core.conflict.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A command's target (or its loiter circle) too near another airborne drone's (docs/design/carpisma-uyarisi.md,
 * section 3.7). It does not block the command; the confirmation shows it and offers to send it higher.
 *
 * @param droneId       the commanded drone
 * @param peerDroneId   the airborne drone whose target or circle it is near
 * @param kind          TARGET: the targets themselves are nearer than otonom.conflict.command-check-m; CIRCLE: the
 *                      loiter circles (otonom.conflict.loiter-radius-m around each target) are
 * @param distanceM     between the targets (TARGET) or the edges of the circles (CIRCLE), m
 * @param verticalM     the altitude difference of the targets, m (absolute)
 * @param raiseM        otonom.conflict.command-check-raise-m: how much higher the confirmation offers to send it
 * @param raisedClear   true: with the target raiseM higher it is no conflict any more
 */
@Schema(description = "Komut öncesi çakışma uyarısı: hedef ya da bekleme dairesi havadaki başka bir İHA'nınkine yakın "
		+ "(engellemez)")
public record CommandConflictDto(
		@Schema(description = "Komut gönderilen İHA", example = "3") int droneId,
		@Schema(description = "Hedefine/dairesine yaklaşılan havadaki İHA", example = "2") int peerDroneId,
		@Schema(description = "TARGET: hedefler birbirine yakın; CIRCLE: bekleme daireleri birbirine yakın",
				example = "CIRCLE") String kind,
		@Schema(description = "Hedefler (TARGET) ya da daire kenarları (CIRCLE) arası yatay uzaklık, m", example = "40")
		double distanceM,
		@Schema(description = "Hedeflerin irtifa farkı, m", example = "0") double verticalM,
		@Schema(description = "Onay kutusunun önerdiği yükseltme (otonom.conflict.command-check-raise-m), m",
				example = "30") double raiseM,
		@Schema(description = "true: hedef raiseM kadar yükseltilince çakışma kalmıyor")
		boolean raisedClear,
		@Schema(description = "Operatöre gösterilen metin", example = "IHA-2'nin bekleme dairesine 40 m, aynı irtifa")
		String message) {

	public static final String TARGET = "TARGET";
	public static final String CIRCLE = "CIRCLE";

}
