package com.otonomc3.core.command.service;

import com.otonomc3.core.drone.service.LinkStatus;

/** The drone is known but its link is not ONLINE, so a command would not reach it. */
public class DroneNotOnlineException extends RuntimeException {

	private final int droneId;
	private final LinkStatus linkStatus;

	public DroneNotOnlineException(int droneId, LinkStatus linkStatus) {
		super("İHA " + droneId + " bağlantısı " + linkText(linkStatus) + "; komut ulaşmaz");
		this.droneId = droneId;
		this.linkStatus = linkStatus;
	}

	private static String linkText(LinkStatus linkStatus) {
		return switch (linkStatus) {
			case STALE -> "gecikmeli (STALE)";
			case LOST -> "kopuk (LOST)";
			case null, default -> String.valueOf(linkStatus);
		};
	}

	public int getDroneId() {
		return droneId;
	}

	public LinkStatus getLinkStatus() {
		return linkStatus;
	}

}
