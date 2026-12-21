package com.otonomc3.core.operation.api;

import java.net.URI;
import java.util.List;

import com.otonomc3.core.operation.dto.OperationDto;
import com.otonomc3.core.operation.dto.OperationRequestDto;
import com.otonomc3.core.operation.service.OperationAction;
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
		description = "Adı, amacı ve yaşam döngüsü olan operasyonlar: PLANNED, ACTIVE, PAUSED, COMPLETED, ABORTED. "
				+ "Durum geçişleri şimdilik yalnızca kaydı değiştirir, İHA'lara komut göndermez.")
@RestController
public class OperationController {

	private static final String PROBLEM = "application/problem+json";

	private final OperationService service;

	public OperationController(OperationService service) {
		this.service = service;
	}

	@Operation(summary = "Operasyonlar", description = "Kimliğe göre sıralı; istenirse tek bir duruma göre süzülür.")
	@ApiResponse(responseCode = "200", description = "Operasyonlar (boş olabilir)",
			content = @Content(array = @ArraySchema(schema = @Schema(implementation = OperationDto.class))))
	@ApiResponse(responseCode = "400", description = "Bilinmeyen durum",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations")
	public List<OperationDto> findAll(
			@Parameter(description = "Yalnızca bu durumdakiler; verilmezse hepsi", example = "ACTIVE",
					schema = @Schema(allowableValues = { "PLANNED", "ACTIVE", "PAUSED", "COMPLETED", "ABORTED" }))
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

	@Operation(summary = "Operasyonu başlat", description = "PLANNED -> ACTIVE; başlangıç anı yazılır.")
	@ApiResponse(responseCode = "202", description = "Yeni durumuyla operasyon",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon PLANNED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/start")
	public ResponseEntity<OperationDto> start(@PathVariable long id) {
		return transition(id, OperationAction.START);
	}

	@Operation(summary = "Operasyonu duraklat", description = "ACTIVE -> PAUSED.")
	@ApiResponse(responseCode = "202", description = "Yeni durumuyla operasyon",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon ACTIVE durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/pause")
	public ResponseEntity<OperationDto> pause(@PathVariable long id) {
		return transition(id, OperationAction.PAUSE);
	}

	@Operation(summary = "Operasyonu devam ettir", description = "PAUSED -> ACTIVE; başlangıç anı değişmez.")
	@ApiResponse(responseCode = "202", description = "Yeni durumuyla operasyon",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon PAUSED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/resume")
	public ResponseEntity<OperationDto> resume(@PathVariable long id) {
		return transition(id, OperationAction.RESUME);
	}

	@Operation(summary = "Operasyonu tamamla", description = "ACTIVE ya da PAUSED -> COMPLETED; bitiş anı yazılır.")
	@ApiResponse(responseCode = "202", description = "Yeni durumuyla operasyon",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon ACTIVE ya da PAUSED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/complete")
	public ResponseEntity<OperationDto> complete(@PathVariable long id) {
		return transition(id, OperationAction.COMPLETE);
	}

	@Operation(summary = "Operasyonu iptal et", description = "ACTIVE ya da PAUSED -> ABORTED; bitiş anı yazılır.")
	@ApiResponse(responseCode = "202", description = "Yeni durumuyla operasyon",
			content = @Content(schema = @Schema(implementation = OperationDto.class)))
	@ApiResponse(responseCode = "404", description = "Bu kimlikte operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon ACTIVE ya da PAUSED durumunda değil",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping("/api/operations/{id}/abort")
	public ResponseEntity<OperationDto> abort(@PathVariable long id) {
		return transition(id, OperationAction.ABORT);
	}

	private ResponseEntity<OperationDto> transition(long id, OperationAction action) {
		return ResponseEntity.accepted().body(service.transition(id, action));
	}

}
