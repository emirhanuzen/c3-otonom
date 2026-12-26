package com.otonomc3.core.conflict.service;

/** How dangerous a pair's predicted approach is: inside which protection cylinder it comes, and when. */
public enum ConflictLevel {

	NONE,

	/** The warn cylinder is entered within the lookahead (or the pair is inside it now). */
	WARNING,

	/** The critical cylinder is entered within the critical time (or the pair is inside it now). */
	CRITICAL;

	public boolean atLeast(ConflictLevel other) {
		return compareTo(other) >= 0;
	}

}
