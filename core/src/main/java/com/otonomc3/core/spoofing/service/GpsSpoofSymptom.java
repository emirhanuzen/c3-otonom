package com.otonomc3.core.spoofing.service;

/**
 * One way an airborne drone's GPS can contradict its other sources (docs/design/gps-sahteciligi.md, section 3).
 * The order is the order of the alarm message and the tooltip.
 */
public enum GpsSpoofSymptom {

	/** The raw GPS position moved further between two evaluations than the speed allows. */
	POSITION_JUMP("Konum sıçraması"),

	/** The GPS ground speed and the airspeed differ by more than the wind explains. */
	SPEED_MISMATCH("Yer/hava hızı uyumsuz"),

	/** The difference between the GPS altitude and the barometric (EKF) altitude grew since take-off. */
	ALTITUDE_DIVERGENCE("GPS/barometrik irtifa farkı büyüyor"),

	/** The EKF flags GPS glitching, or its velocity / horizontal position test ratio is high. */
	EKF_REJECTION("EKF GPS'i reddediyor"),

	/** The satellite count or the HDOP changed suddenly. */
	SATELLITE_ANOMALY("Uydu/HDOP ani değişimi");

	private final String label;

	GpsSpoofSymptom(String label) {
		this.label = label;
	}

	/** The Turkish name the operator sees. */
	public String label() {
		return label;
	}

}
