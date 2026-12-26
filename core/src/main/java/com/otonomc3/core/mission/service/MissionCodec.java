package com.otonomc3.core.mission.service;

import java.util.List;
import java.util.Map;

import com.otonomc3.core.mission.dto.MissionWaypointDto;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON of mission.waypoints: [{"lat": .., "lon": .., "alt": ..}, ...]; also reads the params of a stored
 * MISSION_UPLOAD (command.params), to see what it put on board.
 */
@Component
public class MissionCodec {

	private static final TypeReference<List<MissionWaypointDto>> WAYPOINTS = new TypeReference<>() {
	};
	private static final TypeReference<Map<String, Object>> PARAMS = new TypeReference<>() {
	};

	private final JsonMapper jsonMapper;

	public MissionCodec(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	public String write(List<MissionWaypointDto> waypoints) {
		return jsonMapper.writeValueAsString(waypoints);
	}

	public List<MissionWaypointDto> read(String json) {
		return jsonMapper.readValue(json, WAYPOINTS);
	}

	/** The params JSON of a command; an empty map for null. */
	public Map<String, Object> readParams(String json) {
		return json == null ? Map.of() : jsonMapper.readValue(json, PARAMS);
	}

}
