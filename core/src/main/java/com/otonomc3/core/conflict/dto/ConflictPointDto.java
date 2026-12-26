package com.otonomc3.core.conflict.dto;

/**
 * Where a drone is predicted to be at the pair's closest approach (t_cpa).
 *
 * @param lat    degrees
 * @param lon    degrees
 * @param altMsl metres above mean sea level
 */
public record ConflictPointDto(double lat, double lon, double altMsl) {
}
