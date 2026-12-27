package com.otonomc3.core.conflict.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import com.otonomc3.core.alarm.rule.AlarmSeverity;
import com.otonomc3.core.conflict.dto.ConflictDto;
import com.otonomc3.core.conflict.dto.ConflictPointDto;
import com.otonomc3.core.conflict.service.ConflictService;
import com.otonomc3.core.testsupport.LoggedInUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ConflictController.class)
@Import(LoggedInUser.class)
class ConflictControllerTest {

	private static final Instant AT = Instant.parse("2026-12-26T10:00:00Z");

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private ConflictService service;

	@Test
	void returnsThePairsWithAnActiveAlarm() throws Exception {
		when(service.current()).thenReturn(List.of(new ConflictDto(1, 2, 41L, AlarmSeverity.CRITICAL, 18.0, 12.3,
				790.0, 6.0, 35.0, 5.0, new ConflictPointDto(38.6, 39.3, 1000), new ConflictPointDto(38.6, 39.3004, 1005),
				false, AT)));

		mvc.perform(get("/api/conflicts"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(1))
				.andExpect(jsonPath("$[0].droneId").value(1))
				.andExpect(jsonPath("$[0].peerDroneId").value(2))
				.andExpect(jsonPath("$[0].alarmId").value(41))
				.andExpect(jsonPath("$[0].severity").value("CRITICAL"))
				.andExpect(jsonPath("$[0].tCpaS").value(18.0))
				.andExpect(jsonPath("$[0].tLosS").value(12.3))
				.andExpect(jsonPath("$[0].cpa2.lon").value(39.3004))
				.andExpect(jsonPath("$[0].stale").value(false))
				.andExpect(jsonPath("$[0].computedAt").value("2026-12-26T10:00:00Z"));
	}

	@Test
	void noPairAtRiskIsAnEmptyList() throws Exception {
		when(service.current()).thenReturn(List.of());

		mvc.perform(get("/api/conflicts"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));
	}

}
