package com.otonomc3.core.operation.service;

/** The name the UI gives a drone, as the operation's log writes it. */
public final class DroneLabel {

	private DroneLabel() {
	}

	/** Null for null: an event about the whole operation has no drone. */
	public static String of(Integer droneId) {
		return droneId == null ? null : "IHA-" + droneId;
	}

}
