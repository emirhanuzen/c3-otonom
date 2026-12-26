package com.otonomc3.core.replay.api;

import java.time.Instant;

import com.otonomc3.core.replay.dto.ReplayDto;
import com.otonomc3.core.replay.dto.ReplayTrackDto;
import com.otonomc3.core.replay.service.ReplayService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Uçuş tekrarı",
		description = "Biten ya da süren bir operasyonun kayıtlı uçuşu: özet (İHA'lar, zaman çubuğu işaretleri, "
				+ "rotalar, home'lar) ve örneklenmiş izler. Yalnız okur; WebSocket'e bir şey yayınlamaz, komut göndermez.")
@RestController
public class ReplayController {

	private static final String PROBLEM = "application/problem+json";

	private final ReplayService service;

	public ReplayController(ReplayService service) {
		this.service = service;
	}

	@Operation(summary = "Operasyonun tekrar özeti",
			description = "Tekrar penceresi (başlatıldığı andan bittiği ana; süren operasyonda şimdiye), İHA'ların "
					+ "operasyonda oldukları aralıklar, duraklatmalar, alarm ve durum işaretleri, kabul edilmiş "
					+ "komutlardan planlı rotalar ve home'lar.")
	@ApiResponse(responseCode = "200", description = "Tekrar özeti")
	@ApiResponse(responseCode = "404", description = "Operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon henüz başlatılmadı; tekrar edilecek uçuş yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations/{id}/replay")
	public ReplayDto replay(@Parameter(description = "Operasyonun kimliği", example = "1") @PathVariable long id) {
		return service.replay(id);
	}

	@Operation(summary = "Operasyonun örneklenmiş izleri",
			description = "İHA'ların [from, to) aralığındaki telemetrisi, sütunlu biçimde, hz ile örneklenmiş: her "
					+ "zaman kovasının en yeni kaydı. Kovalar operasyonun başlangıcından sayılır, ardışık pencereler "
					+ "aynı kovaları verir. Yalnız İHA'nın operasyonda olduğu aralıklar döner. 3 sn'den uzun "
					+ "boşluklar doldurulmaz. Yanıt başına en fazla otonom.replay.max-samples örnek.")
	@ApiResponse(responseCode = "200", description = "İzler")
	@ApiResponse(responseCode = "400", description = "Geçersiz parametre: izin verilmeyen hz, from to'dan önce değil, "
			+ "aralık tekrar penceresinin dışında ya da çok uzun",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon henüz başlatılmadı",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations/{id}/replay/track")
	public ReplayTrackDto track(
			@Parameter(description = "Operasyonun kimliği", example = "1") @PathVariable long id,
			@Parameter(description = "Aralığın başlangıcı (dahil), ISO 8601; verilmezse tekrarın başlangıcı. "
					+ "Tekrar penceresine kırpılır.") @RequestParam(required = false) Instant from,
			@Parameter(description = "Aralığın sonu (hariç), ISO 8601; verilmezse tekrarın sonu.")
			@RequestParam(required = false) Instant to,
			@Parameter(description = "Örnekleme hızı (Hz): 0.2, 1, 2 ya da 10; verilmezse 2",
					schema = @Schema(type = "number", defaultValue = "2")) @RequestParam(required = false) Double hz) {
		return service.track(id, from, to, hz);
	}

}
