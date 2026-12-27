package com.otonomc3.core.user.api;

import com.otonomc3.core.user.dto.CurrentUserDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Oturum", description = "Giriş POST /login (username, password) ve çıkış POST /logout ile; ikisi de "
		+ "X-XSRF-TOKEN başlığı ister.")
@RestController
public class AuthController {

	@Operation(summary = "Oturumdaki kullanıcı")
	@ApiResponse(responseCode = "200", description = "Kullanıcının adı ve rolü")
	@GetMapping("/api/auth/me")
	public ResponseEntity<CurrentUserDto> me(Authentication authentication) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(CurrentUserDto.of(authentication));
	}

}
