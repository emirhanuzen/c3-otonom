package com.otonomc3.core.conflict.api;

import java.util.List;

import com.otonomc3.core.conflict.dto.ConflictDto;
import com.otonomc3.core.conflict.service.ConflictService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The live geometry of the pairs of drones with an active collision warning. */
@Tag(name = "Çarpışma uyarısı",
		description = "Havadaki İHA çiftleri her saniye 30 sn ileriye doğrusal olarak tahmin edilir. Koruma silindirine "
				+ "girecek çift için çift başına tek bir COLLISION_RISK alarmı açılır (bkz. /api/alarms). Bu uç nokta, "
				+ "yalnız etkin alarmı olan çiftlerin anlık mesafesini, en yakın yaklaşma noktasını ve kalan süreyi döner. "
				+ "Aynı liste her değerlendirmede WebSocket üzerinden /topic/conflicts kanalına gönderilir; liste "
				+ "boşalınca bir kez boş liste gönderilir. Core hiçbir komut göndermez, yalnız uyarır.")
@RestController
@RequestMapping("/api/conflicts")
public class ConflictController {

	private final ConflictService service;

	public ConflictController(ConflictService service) {
		this.service = service;
	}

	@Operation(summary = "Etkin çarpışma uyarıları",
			description = "Etkin COLLISION_RISK alarmı olan çiftler, önce kritikler, sonra en yakın yaklaşmaya kalan "
					+ "süreye göre. Değerler son alarm değerlendirmesinden gelir (en fazla 1 sn önce). Çiftin bir İHA'sı "
					+ "çevrimiçi değilse stale true olur ve değerler son taze hesaptandır. Sayfa açılışı ve yeniden "
					+ "bağlanma içindir; canlı güncellemeler /topic/conflicts üzerinden gelir.")
	@ApiResponse(responseCode = "200", description = "Çiftler (boş olabilir)",
			content = @Content(array = @ArraySchema(schema = @Schema(implementation = ConflictDto.class))))
	@GetMapping
	public List<ConflictDto> find() {
		return service.current();
	}

}
