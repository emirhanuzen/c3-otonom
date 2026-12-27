package com.otonomc3.core.report.api;

import com.otonomc3.core.report.dto.ReportDto;
import com.otonomc3.core.report.service.ReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Operasyon raporu", description = "Biten operasyonun özeti; yalnız okur.")
@RestController
public class ReportController {

	private static final String PROBLEM = "application/problem+json";

	private final ReportService service;

	public ReportController(ReportService service) {
		this.service = service;
	}

	@Operation(summary = "Operasyon raporu")
	@ApiResponse(responseCode = "200", description = "Rapor")
	@ApiResponse(responseCode = "404", description = "Operasyon yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Operasyon bitmedi",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@GetMapping("/api/operations/{id}/report")
	public ReportDto report(@PathVariable long id) {
		return service.report(id);
	}

}
