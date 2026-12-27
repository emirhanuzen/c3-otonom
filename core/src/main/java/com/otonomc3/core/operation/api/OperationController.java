package com.otonomc3.core.operation.api;

import java.net.URI;
import java.security.Principal;
import java.util.List;

import com.otonomc3.core.conflict.dto.CommandConflictDto;
import com.otonomc3.core.operation.dto.OperationChangeDto;
import com.otonomc3.core.operation.dto.OperationRejectRequestDto;
import com.otonomc3.core.operation.dto.OperationCompleteRequestDto;
import com.otonomc3.core.operation.dto.OperationDroneRequestDto;
import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationEventDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.dto.OperationStartRequestDto;
import com.otonomc3.core.operation.service.OperationCommandService;
import com.otonomc3.core.operation.service.OperationConflictService;
import com.otonomc3.core.operation.service.OperationEventService;
import com.otonomc3.core.operation.service.OperationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operations: stored, edited while PLANNED and moved through their life cycle (OperationRules). */
@Tag(name = "Operasyonlar",
		description = "Adı, amacı ve yaşam döngüsü olan operasyonlar: PLANNED, ONAY_BEKLIYOR, ONAYLANDI, ACTIVE, PAUSED, COMPLETED, ABORTED. "
				+ "Geçişler operasyondaki İHA'lara komut gönderir; cevap her İHA'nın sonucunu içerir. Yerdeki, inen ya da "
				+ "eve dönen İHA'lar atlanır; bir İHA'nın reddi diğerlerini durdurmaz. Değişiklikler ve "
				+ "günlüğe eklenen olaylar /topic/operations kanalına da gönderilir.")
@RestController
public class OperationController {

	private static final String PROBLEM = "application/problem+json";

	private final OperationService service;
	private final OperationCommandService commandService;
	private final OperationEventService eventService;
	private final OperationConflictService conflictService;

	public OperationController(OperationService service, OperationCommandService commandService,
			OperationEventService eventService, OperationConflictService conflictService) {
		this.service = service;
		this.commandService = commandService;
		this.eventService = eventService;
		this.conflictService = conflictService;
	}

	@Operation(summary = "Operasyonlar", description = "Kimliğe göre sıralı; istenirse tek bir duruma göre süzülür.")
	@ApiResponse(responseCode = "200", description = "Operasyonlar (boş olabilir)",
			content = @Content(array = @ArraySchema(schema = @Schema(implementation = OperationDto.class))))
	@ApiResponse(responseCode = "400", description = "Bilinmeyen durum",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations")
	public List<OperationDto> findAll(
			@Parameter(description = "Yalnızca bu durumdakiler; verilmezse hepsi", example = "ACTIVE",
					schema = @Schema(allowableValues = { "PLANNED", "ONAY_BEKLIYOR", "ONAYLANDI", "ACTIVE", "PAUSED", "COMPLETED", "ABORTED" }))
			@RequestParam(required = false) String status) {
		return service.findAll(status);
	}

	@Operation(summary = "Tek operasyon")
	@ApiResponse(responseCode = "200", description = "Operasyon",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations/{id}")
	public OperationDto find(@PathVariable long id) {
		return service.find(id);
	}

	@Operation(summary = "Operasyonun olay günlüğü", description = "Yeniden eskiye: durum değişiklikleri, eklenen ve "
			+ "çıkarılan İHA'lar, komutlar ve sonuçları, alarmlar ve notlar.")
	@ApiResponse(responseCode = "200", description = "Olaylar (boş olabilir)",
			content = @Content(array = @ArraySchema(schema = @Schema(implementation = OperationEventDto.class))))
	@ApiResponse(responseCode = "400", description = "limit 1 ile 1000 arasında değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations/{id}/events")
	public List<OperationEventDto> findEvents(@PathVariable long id,
			@Parameter(description = "En fazla olay sayısı (1-1000); verilmezse 200", example = "200")
			@RequestParam(required = false) Integer limit) {
		return eventService.find(id, limit);
	}

	@Operation(summary = "Operasyon oluştur", description = "Operasyon PLANNED durumunda oluşur.")
	@ApiResponse(responseCode = "201", description = "Operasyon kaydedildi",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "400", description = "Ad boş ya da 100, amaç 500 karakterden uzun",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations")
	public ResponseEntity<OperationDto> create(@Valid @RequestBody OperationRequestDto request) {
		OperationDto operation = service.create(request);
		return ResponseEntity.created(URI.create("/api/operations/" + operation.id())).body(operation);
	}

	@Operation(summary = "Operasyonu düzenle", description = "Ad ve amaç birlikte değiştirilir; yalnızca PLANNED durumunda.")
	@ApiResponse(responseCode = "200", description = "Operasyon güncellendi",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "400", description = "Oluşturmadaki kurallar",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon PLANNED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PutMapping("/api/operations/{id}")
	public OperationDto update(@PathVariable long id, @Valid @RequestBody OperationRequestDto request) {
		return service.update(id, request);
	}

	@Operation(summary = "Operasyonu sil", description = "Yalnızca PLANNED durumunda; biten operasyonlar geçmiş olarak kalır.")
	@ApiResponse(responseCode = "204", description = "Operasyon silindi")
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon PLANNED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@DeleteMapping("/api/operations/{id}")
	public ResponseEntity<Void> delete(@PathVariable long id) {
		service.delete(id);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "Başlatma öncesi çakışma kontrolü",
			description = "Görevi olan her İHA'nın hedefi (açık görevin son noktası; döngülü görevin hedefi yok) havadaki "
					+ "diğer İHA'ların ve operasyonun önceki İHA'larının hedefine ya da bekleme dairesine aynı irtifa "
					+ "bandında otonom.conflict.command-check-m'den yakın mı. Engellemez; onay kutusu gösterir.")
	@ApiResponse(responseCode = "200", description = "Uyarılar (boş olabilir)",
			content = @Content(array = @ArraySchema(schema = @Schema(implementation = CommandConflictDto.class))))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations/{id}/conflicts")
	public List<CommandConflictDto> conflicts(@PathVariable long id) {
		return conflictService.conflicts(id);
	}

	@Operation(summary = "Onaya gönder", description = "PLANNED -> ONAY_BEKLIYOR. Gönderilen operasyon düzenlenemez.")
	@ApiResponse(responseCode = "200", description = "Operasyon")
	@ApiResponse(responseCode = "409", description = "PLANNED değil ya da planlanan zamanı geçmiş",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/submit")
	public OperationDto submit(@PathVariable long id, Principal principal) {
		return service.submit(id, principal.getName());
	}

	@Operation(summary = "Onayla", description = "ONAY_BEKLIYOR -> ONAYLANDI. ONAYLAYICI rolü gerekir; "
			+ "onaya gönderen kişi onaylayamaz (403).")
	@ApiResponse(responseCode = "200", description = "Operasyon")
	@ApiResponse(responseCode = "409", description = "Onay beklemiyor ya da planlanan zamanı geçmiş",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/approve")
	public OperationDto approve(@PathVariable long id, Principal principal) {
		return service.approve(id, principal.getName());
	}

	@Operation(summary = "Reddet ya da onayı geri al", description = "ONAY_BEKLIYOR ya da ONAYLANDI -> PLANNED, sebebiyle.")
	@ApiResponse(responseCode = "200", description = "Operasyon")
	@ApiResponse(responseCode = "409", description = "Onayda ya da onaylı değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/reject")
	public OperationDto reject(@PathVariable long id, @Valid @RequestBody OperationRejectRequestDto request,
			Principal principal) {
		return service.reject(id, principal.getName(), request.reason());
	}

	@Operation(summary = "Operasyonu başlat", description = "ONAYLANDI -> ACTIVE. Saatli operasyonda zamanı gelmişse "
			+ "uçuş öncesi kontroller geçmeli ve pencere kapanmamış olmalı. Görevi olan her İHA'nın görevi başlatılır. "
			+ "İsteğe bağlı gövdedeki altOffsetsM ile verilen İHA'ların görevleri bu başlatmada yükseltilir.")
	@ApiResponse(responseCode = "202", description = "Operasyonun yeni hali ve İHA'ların sonuçları",
			content = @Content(schema = @Schema(implementation = OperationChangeDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon onaylı değil, saatli başlatma reddedildi ya da bir "
			+ "İHA'sı başka bir aktif veya duraklatılmış operasyonda",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/start")
	public ResponseEntity<OperationChangeDto> start(@PathVariable long id,
			@Valid @RequestBody(required = false) OperationStartRequestDto request) {
		boolean raised = request != null && request.altOffsetsM() != null && !request.altOffsetsM().isEmpty();
		return ResponseEntity.accepted().body(raised ? commandService.start(id, request.altOffsetsM())
				: commandService.start(id));
	}

	@Operation(summary = "Operasyonu duraklat", description = "ACTIVE -> PAUSED. Süren görev başlatmaları iptal edilir, havadaki İHA'lara LOITER gider.")
	@ApiResponse(responseCode = "202", description = "Operasyonun yeni hali ve İHA'ların sonuçları",
			content = @Content(schema = @Schema(implementation = OperationChangeDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon ACTIVE durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/pause")
	public ResponseEntity<OperationChangeDto> pause(@PathVariable long id) {
		return ResponseEntity.accepted().body(commandService.pause(id));
	}

	@Operation(summary = "Operasyonu devam ettir", description = "PAUSED -> ACTIVE. Havadaki İHA'lara RESUME_MISSION gider; görevi henüz başlatılmamış İHA'nın görevi başlatılır.")
	@ApiResponse(responseCode = "202", description = "Operasyonun yeni hali ve İHA'ların sonuçları",
			content = @Content(schema = @Schema(implementation = OperationChangeDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon PAUSED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/resume")
	public ResponseEntity<OperationChangeDto> resume(@PathVariable long id) {
		return ResponseEntity.accepted().body(commandService.resume(id));
	}

	@Operation(summary = "Operasyonu tamamla", description = "ACTIVE ya da PAUSED -> COMPLETED. returnHome true ise havadaki İHA'lara RTL gider, değilse komut gitmez.")
	@ApiResponse(responseCode = "202", description = "Operasyonun yeni hali ve İHA'ların sonuçları",
			content = @Content(schema = @Schema(implementation = OperationChangeDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon ACTIVE ya da PAUSED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/complete")
	public ResponseEntity<OperationChangeDto> complete(@PathVariable long id,
			@RequestBody(required = false) OperationCompleteRequestDto request) {
		boolean returnHome = request != null && Boolean.TRUE.equals(request.returnHome());
		return ResponseEntity.accepted().body(commandService.complete(id, returnHome));
	}

	@Operation(summary = "Operasyonu iptal et", description = "ACTIVE ya da PAUSED -> ABORTED. Süren görev başlatmaları iptal edilir, havadaki İHA'lara RTL gider.")
	@ApiResponse(responseCode = "202", description = "Operasyonun yeni hali ve İHA'ların sonuçları",
			content = @Content(schema = @Schema(implementation = OperationChangeDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon ACTIVE ya da PAUSED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/abort")
	public ResponseEntity<OperationChangeDto> abort(@PathVariable long id) {
		return ResponseEntity.accepted().body(commandService.abort(id));
	}

	@Operation(summary = "Operasyona İHA ekle", description = "PLANNED, ACTIVE ve PAUSED durumunda. ACTIVE operasyona "
			+ "eklenen İHA'nın görevi varsa başlatılır.")
	@ApiResponse(responseCode = "201", description = "İHA eklendi; sonuçlarda yalnızca bu İHA var",
			content = @Content(schema = @Schema(implementation = OperationChangeDto.class)))
	@ApiResponse(responseCode = "400", description = "droneId yok ya da pozitif değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon ya da görev yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon bitmiş, İHA zaten bu operasyonda ya da başka bir aktif "
			+ "veya duraklatılmış operasyonda",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/drones")
	public ResponseEntity<OperationChangeDto> addDrone(@PathVariable long id,
			@Valid @RequestBody OperationDroneRequestDto request) {
		OperationChangeDto change = commandService.addDrone(id, request);
		return ResponseEntity.created(URI.create("/api/operations/" + id)).body(change);
	}

	@Operation(summary = "Operasyondan İHA çıkar", description = "PLANNED, ACTIVE ve PAUSED durumunda. İHA'ya komut "
			+ "gönderilmez; süren görev başlatması varsa iptal edilir.")
	@ApiResponse(responseCode = "204", description = "İHA çıkarıldı")
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok ya da İHA operasyonda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon bitmiş",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@DeleteMapping("/api/operations/{id}/drones/{droneId}")
	public ResponseEntity<Void> removeDrone(@PathVariable long id, @PathVariable int droneId) {
		commandService.removeDrone(id, droneId);
		return ResponseEntity.noContent().build();
	}

}
