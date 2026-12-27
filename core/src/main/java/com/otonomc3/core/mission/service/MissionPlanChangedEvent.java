package com.otonomc3.core.mission.service;

/**
 * Published by MissionService before it stores a change, so that a failure in between leaves an approval dropped
 * rather than standing for a plan nobody approved.
 *
 * @param droneId null: the mission itself was edited or deleted; else it is assigned to this drone
 */
public record MissionPlanChangedEvent(long missionId, Integer droneId) {
}
