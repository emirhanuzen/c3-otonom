package com.otonomc3.core.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.otonomc3.core.testsupport.LoggedInUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/**
 * In the whole application the Cesium ion token leaves only through GET /api/ui/config: the actuator endpoints that print
 * settings stay closed (docs/design/3d-gorunum.md 4.5). The token of the tests is a made-up one (config/application.properties).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(LoggedInUser.class)
class ConfigExposureTest {

	@Autowired
	private MockMvc mvc;

	@Test
	void theSettingReachesThePage() throws Exception {
		mvc.perform(get("/api/ui/config"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.cesiumIonToken").value("sahte-test-token"))
				.andExpect(jsonPath("$.terrainSource").value("ION"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "env", "configprops", "env/otonom.ui.cesium-ion-token", "heapdump", "loggers" })
	void theActuatorShowsNoSettings(String endpoint) throws Exception {
		mvc.perform(get("/actuator/" + endpoint)).andExpect(status().isNotFound());
	}

}
