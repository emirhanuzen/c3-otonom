package com.otonomc3.core.command.mapper;

import java.util.Map;

import org.mapstruct.Named;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The JSON text of command.params (CommandEntity.params) as the params map of CommandDto. */
@Component
public class CommandParamsCodec {

	private static final TypeReference<Map<String, Object>> PARAMS_TYPE = new TypeReference<>() {
	};

	private final JsonMapper jsonMapper;

	public CommandParamsCodec(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	@Named("readParams")
	public Map<String, Object> read(String json) {
		return jsonMapper.readValue(json, PARAMS_TYPE);
	}

}
