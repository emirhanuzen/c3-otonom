package com.otonomc3.core.command.mapper;

import com.otonomc3.core.command.dto.CommandDto;
import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.service.CommandDetailTranslator;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/**
 * CommandEntity to CommandDto. Fields are copied as they are; params is read from its JSON text
 * (CommandParamsCodec) and detailText is the Turkish text of detail (CommandDetailTranslator).
 */
@Mapper(uses = CommandParamsCodec.class)
public interface CommandMapper {

	@Mapping(target = "params", source = "params", qualifiedByName = "readParams")
	@Mapping(target = "detailText", source = "detail", qualifiedByName = "detailText")
	CommandDto toDto(CommandEntity entity);

	/** The translation itself stays in CommandDetailTranslator; null for a null detail. */
	@Named("detailText")
	default String detailText(String detail) {
		return CommandDetailTranslator.translate(detail);
	}

}
