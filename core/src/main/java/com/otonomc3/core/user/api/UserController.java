package com.otonomc3.core.user.api;

import java.net.URI;
import java.security.Principal;
import java.util.List;

import com.otonomc3.core.user.dto.UserCreateRequestDto;
import com.otonomc3.core.user.dto.UserDto;
import com.otonomc3.core.user.dto.UserEnabledRequestDto;
import com.otonomc3.core.user.dto.UserPasswordRequestDto;
import com.otonomc3.core.user.dto.UserRoleRequestDto;
import com.otonomc3.core.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Kullanıcılar", description = "Yalnız YONETICI. Rolü değişen, pasifleşen ya da parolası sıfırlanan "
		+ "kullanıcının açık oturumları kapanır. Kullanıcılar silinmez.")
@RestController
@RequestMapping("/api/users")
public class UserController {

	private static final String PROBLEM = "application/problem+json";

	private final UserService service;

	public UserController(UserService service) {
		this.service = service;
	}

	@Operation(summary = "Kullanıcılar", description = "Ada göre sıralı.")
	@ApiResponse(responseCode = "200", description = "Kullanıcılar")
	@GetMapping
	public List<UserDto> findAll() {
		return service.findAll();
	}

	@Operation(summary = "Kullanıcı ekle")
	@ApiResponse(responseCode = "201", description = "Eklendi")
	@ApiResponse(responseCode = "400", description = "Ad, parola ya da rol kurala aykırı",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Bu adda kullanıcı var",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PostMapping
	public ResponseEntity<UserDto> create(@RequestBody UserCreateRequestDto request) {
		UserDto user = service.create(request.username(), request.password(), request.role());
		return ResponseEntity.created(URI.create("/api/users/" + user.id())).body(user);
	}

	@Operation(summary = "Rolü değiştir")
	@ApiResponse(responseCode = "200", description = "Değişti")
	@ApiResponse(responseCode = "404", description = "Kullanıcı yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Kendi yönetici rolü ya da son etkin yönetici",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PutMapping("/{id}/role")
	public UserDto changeRole(@PathVariable long id, @Valid @RequestBody UserRoleRequestDto request, Principal principal) {
		return service.changeRole(id, request.role(), principal.getName());
	}

	@Operation(summary = "Etkinleştir ya da pasifleştir")
	@ApiResponse(responseCode = "200", description = "Değişti")
	@ApiResponse(responseCode = "404", description = "Kullanıcı yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Son etkin yönetici pasifleştirilemez",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PutMapping("/{id}/enabled")
	public UserDto setEnabled(@PathVariable long id, @Valid @RequestBody UserEnabledRequestDto request) {
		return service.setEnabled(id, request.enabled());
	}

	@Operation(summary = "Parolayı sıfırla", description = "Hatalı deneme kilidini de açar.")
	@ApiResponse(responseCode = "200", description = "Sıfırlandı")
	@ApiResponse(responseCode = "400", description = "Parola kurala aykırı",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "Kullanıcı yok",
			content = @Content(mediaType = PROBLEM, schema = @Schema(implementation = ProblemDetail.class)))
	@PutMapping("/{id}/password")
	public UserDto resetPassword(@PathVariable long id, @RequestBody UserPasswordRequestDto request) {
		return service.resetPassword(id, request.password());
	}

}
