package com.otonomc3.core.operation.service;

/** What a line of an operation's log is about. */
public enum OperationEventType {

	STATUS_CHANGED,

	DRONE_JOINED,

	DRONE_LEFT,

	/** A command was issued to a drone; refId is its UUID. */
	COMMAND,

	/**
	 * How a command ended (refId is its UUID), or, without a refId, why a change of the operation sent
	 * a drone nothing (yet): skipped, refused or deferred.
	 */
	COMMAND_RESULT,

	/** An alarm was raised, became critical, was acknowledged or cleared; refId is its id. */
	ALARM,

	NOTE

}
