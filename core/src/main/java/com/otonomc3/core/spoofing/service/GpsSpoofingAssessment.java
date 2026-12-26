package com.otonomc3.core.spoofing.service;

import java.util.List;
import java.util.stream.Collectors;

import com.otonomc3.core.alarm.rule.AlarmSeverity;

/**
 * The symptoms of GPS spoofing that count on a drone now, and the level they make.
 *
 * @param level    WARNING with one symptom, CRITICAL with otonom.gps-spoofing.critical-symptoms or more
 * @param findings at least one, in {@link GpsSpoofSymptom} order
 */
public record GpsSpoofingAssessment(AlarmSeverity level, List<Finding> findings) {

	public static final String WARNING_TITLE = "GPS sahteciliği şüphesi";
	public static final String CRITICAL_TITLE = "GPS sahteciliği olası";

	public GpsSpoofingAssessment {
		findings = List.copyOf(findings);
	}

	/** "GPS sahteciliği şüphesi" or "GPS sahteciliği olası". */
	public String title() {
		return level == AlarmSeverity.CRITICAL ? CRITICAL_TITLE : WARNING_TITLE;
	}

	/** The alarm message: the title and every finding, e.g. "GPS sahteciliği olası: Konum sıçraması: …; …". */
	public String message() {
		return title() + ": " + findings.stream().map(Finding::text).collect(Collectors.joining("; "));
	}

	/**
	 * One symptom that counts now.
	 *
	 * @param text the label with the values that showed it, e.g. "Konum sıçraması: 420 m / 1,0 sn (en fazla 83 m)";
	 *             " · 6 sn önce" at the end while it is held but not seen in this evaluation
	 */
	public record Finding(GpsSpoofSymptom symptom, String text) {
	}

}
