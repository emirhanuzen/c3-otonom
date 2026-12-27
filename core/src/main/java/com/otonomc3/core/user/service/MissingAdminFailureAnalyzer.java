package com.otonomc3.core.user.service;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Prints the reason and what to do instead of a stack trace (META-INF/spring.factories). */
class MissingAdminFailureAnalyzer extends AbstractFailureAnalyzer<MissingAdminException> {

	@Override
	protected FailureAnalysis analyze(Throwable rootFailure, MissingAdminException cause) {
		return new FailureAnalysis("İlk yönetici oluşturulamadı: " + cause.getMessage() + ".",
				"Henüz hiç kullanıcı yok. Proje kökündeki .env dosyasına OTONOM_ADMIN_USERNAME ve OTONOM_ADMIN_PASSWORD "
						+ "değerlerini yazıp core'u yeniden başlatın (README, \"İlk kurulum\").", cause);
	}

}
