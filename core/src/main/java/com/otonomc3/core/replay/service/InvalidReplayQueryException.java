package com.otonomc3.core.replay.service;

/** The parameters of a replay track query are out of range; the message is the Turkish reason. */
public class InvalidReplayQueryException extends RuntimeException {

	public InvalidReplayQueryException(String message) {
		super(message);
	}

}
