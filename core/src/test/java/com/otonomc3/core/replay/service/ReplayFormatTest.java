package com.otonomc3.core.replay.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.otonomc3.core.replay.dto.ReplayDroneTrackDto;
import com.otonomc3.core.replay.persistence.ReplayRepository.SampleRow;
import org.junit.jupiter.api.Test;

class ReplayFormatTest {

	private static final Instant FROM = Instant.parse("2026-12-27T10:00:00Z");

	@Test
	void samplesBecomeColumnsWithFixedDecimalsAndSharedModeIndexes() {
		Map<String, Integer> modes = new LinkedHashMap<>();
		ReplayDroneTrackDto first = ReplayFormat.columns(1, List.of(
				sample(0, 38.612345678, 39.28, 1210.04, 25.04, "AUTO"),
				sample(500, null, null, null, null, "RTL")), FROM, modes);
		ReplayDroneTrackDto second = ReplayFormat.columns(2, List.of(sample(1500, 38.6, 39.2, 0.0, -3.06, "AUTO"),
				sample(2000, 38.6, 39.2, 0.0, 0.0, null)), FROM, modes);

		assertThat(first.t()).containsExactly(0L, 500L);
		assertThat(first.lat()).containsExactly(38.612346, null);
		assertThat(first.altMsl()).containsExactly(1210.0, null);
		assertThat(first.roll()).containsExactly(25.0, null);
		assertThat(first.mode()).containsExactly(0, 1);
		assertThat(second.mode()).containsExactly(0, null);
		assertThat(second.roll()).containsExactly(-3.1, 0.0);
		assertThat(modes).containsExactly(Map.entry("AUTO", 0), Map.entry("RTL", 1));
	}

	@Test
	void roundingKeepsNullAndDropsNotANumber() {
		assertThat(ReplayFormat.round(null, 1)).isNull();
		assertThat(ReplayFormat.round(Double.NaN, 1)).isNull();
		assertThat(ReplayFormat.round(Double.POSITIVE_INFINITY, 1)).isNull();
		assertThat(ReplayFormat.round(-0.04, 1)).isEqualTo(0.0);
		assertThat(ReplayFormat.round(1.25, 1)).isEqualTo(1.3);
	}

	@Test
	void hzIsWrittenTheTurkishWay() {
		assertThat(ReplayFormat.hz(2)).isEqualTo("2 Hz");
		assertThat(ReplayFormat.hz(0.2)).isEqualTo("0,2 Hz");
		assertThat(ReplayFormat.hz(10)).isEqualTo("10 Hz");
	}

	private static SampleRow sample(long ms, Double lat, Double lon, Double altMsl, Double roll, String mode) {
		return new SampleRow(FROM.plusMillis(ms), lat, lon, altMsl, 100.0, 90.0, 22.0, 0.5, 21.9, -0.4, roll, 2.0, mode,
				true, 76, 4, false);
	}

}
