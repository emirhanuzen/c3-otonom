package com.otonomc3.core.command.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Whether a command can be given to a drone now (CommandRules), for the card's buttons.
 *
 * @param enabled whether the button is active
 * @param reason  why it is not (Turkish, shown to the operator); null while enabled
 */
public record CommandAvailabilityDto(
		@Schema(description = "Buton etkin mi", example = "false") boolean enabled,
		@Schema(description = "Etkin değilse sebebi; etkinse null", example = "İHA yerde, önce kalkış yapılmalı")
		String reason) {

	public static final CommandAvailabilityDto ENABLED = new CommandAvailabilityDto(true, null);

	public static CommandAvailabilityDto disabled(String reason) {
		return new CommandAvailabilityDto(false, reason);
	}

}
