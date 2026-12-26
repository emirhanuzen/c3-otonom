package com.otonomc3.core.conflict.service;

import java.time.Instant;

import com.otonomc3.core.alarm.rule.DronePair;
import com.otonomc3.core.conflict.dto.ConflictPointDto;

/**
 * One evaluation of a pair (ConflictDetector).
 *
 * @param horizontalM    horizontal distance now
 * @param verticalM      vertical distance now
 * @param tCpaS          seconds to the horizontal closest approach within the lookahead; 0 when not approaching
 * @param cpaHorizontalM horizontal distance at t_cpa
 * @param cpaVerticalM   vertical distance at t_cpa
 * @param cpaLow         where the pair's smaller id is at t_cpa
 * @param cpaHigh        where the pair's larger id is at t_cpa
 * @param tLosWarningS   seconds until the warn cylinder is entered, null when it is not within the lookahead
 * @param tLosCriticalS  seconds until the critical cylinder is entered, null when it is not within the lookahead
 * @param level          by the thresholds
 * @param releaseLevel   by the thresholds widened by the release factor: an active alarm is kept while this holds;
 *                       while a drone of the pair turns, the higher of the arc's and the straight line's
 * @param predicted      false: a velocity was unknown, only the distance now was checked
 */
public record ConflictAssessment(
		DronePair pair,
		Instant computedAt,
		double horizontalM,
		double verticalM,
		double tCpaS,
		double cpaHorizontalM,
		double cpaVerticalM,
		ConflictPointDto cpaLow,
		ConflictPointDto cpaHigh,
		Double tLosWarningS,
		Double tLosCriticalS,
		ConflictLevel level,
		ConflictLevel releaseLevel,
		boolean predicted) {
}
