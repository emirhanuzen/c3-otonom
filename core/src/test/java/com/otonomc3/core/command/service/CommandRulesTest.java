package com.otonomc3.core.command.service;

import static com.otonomc3.core.drone.service.Telemetry.drone;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.drone.service.FlightPhase;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The flight phase × command table of CommandRules, and CommandValidator.checkAllowed on top of it. */
class CommandRulesTest {

	/** The card's buttons. */
	private static final List<CommandType> BUTTONS = List.of(CommandType.TAKEOFF, CommandType.LOITER, CommandType.GOTO,
			CommandType.RESUME_MISSION, CommandType.LAND, CommandType.DISARM, CommandType.RTL);

	/** A drone standing still, so DISARM's movement check does not get in the way. */
	private static final TelemetryMessageDto STILL = drone().armed(true).altRel(0.0).groundSpeed(0.0).message();

	static Stream<Arguments> table() {
		return Stream.of(
				// phase, then the enabled buttons
				Arguments.of(FlightPhase.GROUND_SAFE, EnumSet.of(CommandType.TAKEOFF)),
				Arguments.of(FlightPhase.GROUND_ARMED, EnumSet.of(CommandType.TAKEOFF, CommandType.DISARM)),
				Arguments.of(FlightPhase.TAKING_OFF, EnumSet.of(CommandType.RTL)),
				Arguments.of(FlightPhase.AIRBORNE, EnumSet.of(CommandType.LOITER, CommandType.GOTO,
						CommandType.RESUME_MISSION, CommandType.LAND, CommandType.RTL)),
				Arguments.of(FlightPhase.LANDING, EnumSet.of(CommandType.RTL)),
				// Unknown: only the safe way out.
				Arguments.of(FlightPhase.UNKNOWN, EnumSet.of(CommandType.RTL)));
	}

	@ParameterizedTest
	@MethodSource("table")
	void everyPhaseEnablesExactlyItsButtons(FlightPhase phase, EnumSet<CommandType> enabled) {
		Map<CommandType, CommandAvailabilityDto> availability = CommandRules.availability(phase, LinkStatus.ONLINE,
				STILL, false);

		assertThat(availability).containsOnlyKeys(CommandType.values());
		Map<CommandType, Boolean> buttons = new EnumMap<>(CommandType.class);
		BUTTONS.forEach(type -> buttons.put(type, availability.get(type).enabled()));
		Map<CommandType, Boolean> expected = new EnumMap<>(CommandType.class);
		BUTTONS.forEach(type -> expected.put(type, enabled.contains(type)));
		assertThat(buttons).isEqualTo(expected);
		// Every disabled button says why, in Turkish; an enabled one has no reason.
		availability.values().forEach(value -> assertThat(value.reason() == null).isEqualTo(value.enabled()));
	}

	@Test
	void reasonsTellTheOperatorWhy() {
		assertThat(reason(CommandType.LOITER, FlightPhase.GROUND_SAFE)).isEqualTo("İHA yerde, önce kalkış yapılmalı");
		assertThat(reason(CommandType.TAKEOFF, FlightPhase.AIRBORNE)).isEqualTo("İHA zaten havada");
		assertThat(reason(CommandType.TAKEOFF, FlightPhase.TAKING_OFF)).isEqualTo("Kalkış zaten sürüyor");
		assertThat(reason(CommandType.GOTO, FlightPhase.TAKING_OFF))
				.isEqualTo("Kalkış sürüyor, İHA görev irtifasına çıkmadı");
		assertThat(reason(CommandType.LAND, FlightPhase.LANDING)).isEqualTo("İniş zaten sürüyor");
		assertThat(reason(CommandType.RESUME_MISSION, FlightPhase.LANDING)).isEqualTo("İHA iniş yapıyor");
		assertThat(reason(CommandType.DISARM, FlightPhase.GROUND_SAFE)).isEqualTo("Motorlar zaten kapalı");
		assertThat(reason(CommandType.DISARM, FlightPhase.AIRBORNE)).isEqualTo("İHA havadayken motor kapatılamaz");
		assertThat(reason(CommandType.RTL, FlightPhase.GROUND_ARMED)).isEqualTo("İHA yerde");
		for (CommandType type : List.of(CommandType.TAKEOFF, CommandType.LOITER, CommandType.GOTO,
				CommandType.RESUME_MISSION, CommandType.LAND, CommandType.DISARM, CommandType.ROUTE,
				CommandType.MISSION_UPLOAD)) {
			assertThat(reason(type, FlightPhase.UNKNOWN)).as("%s", type).isEqualTo("İHA'nın uçuş durumu bilinmiyor");
		}
	}

	@Test
	void unknownPhaseAllowsOnlyRtlFenceUploadAndTheSimFaults() {
		Map<CommandType, CommandAvailabilityDto> availability = CommandRules.availability(FlightPhase.UNKNOWN,
				LinkStatus.ONLINE, STILL, true);

		availability.forEach((type, value) -> assertThat(value.enabled()).as("%s", type)
				.isEqualTo(type == CommandType.RTL || type == CommandType.FENCE_UPLOAD || type.isSimFault()));
		assertThat(CommandRules.availability(CommandType.FAULT_RESET, FlightPhase.UNKNOWN, STILL, false).reason())
				.isEqualTo("Simülasyon kapalı");
	}

	@Test
	void disarmIsRefusedWhileStillRollingOrHigh() {
		TelemetryMessageDto rolling = drone().armed(true).altRel(0.0).groundSpeed(3.0).message();
		TelemetryMessageDto high = drone().armed(true).altRel(5.0).groundSpeed(0.0).message();

		assertThat(CommandRules.availability(CommandType.DISARM, FlightPhase.GROUND_ARMED, rolling, false).reason())
				.isEqualTo("İHA havadayken motor kapatılamaz");
		assertThat(CommandRules.availability(CommandType.DISARM, FlightPhase.GROUND_ARMED, high, false).enabled())
				.isFalse();
	}

	@Test
	void uploadsAreAllowedWhileTakingOffForTheMissionLaunch() {
		for (CommandType type : List.of(CommandType.MISSION_UPLOAD, CommandType.ROUTE)) {
			assertThat(CommandRules.availability(type, FlightPhase.TAKING_OFF, STILL, false).enabled()).isTrue();
			assertThat(CommandRules.availability(type, FlightPhase.AIRBORNE, STILL, false).enabled()).isTrue();
			assertThat(CommandRules.availability(type, FlightPhase.GROUND_ARMED, STILL, false).enabled()).isFalse();
		}
	}

	@ParameterizedTest
	@EnumSource(LinkStatus.class)
	void onlyAnOnlineDroneTakesCommands(LinkStatus link) {
		Map<CommandType, CommandAvailabilityDto> availability = CommandRules.availability(FlightPhase.AIRBORNE, link,
				STILL, true);

		if (link == LinkStatus.ONLINE) {
			assertThat(availability.get(CommandType.RTL).enabled()).isTrue();
		} else {
			availability.forEach((type, value) -> {
				if (type == CommandType.FAULT_LINK_DROP_OFF) {
					// The link drop is what made the drone STALE or LOST: it can still be ended early.
					assertThat(value.enabled()).as("%s", type).isTrue();
				} else {
					assertThat(value.enabled()).as("%s", type).isFalse();
					assertThat(value.reason()).isEqualTo("Bağlantı yok, komut gönderilemez");
				}
			});
		}
	}

	@Test
	void everySimFaultIsExemptFromThePhaseTable() {
		for (CommandType type : CommandType.values()) {
			assertThat(CommandRules.API_EXEMPT.contains(type)).as("%s", type)
					.isEqualTo(type.isSimFault() || type == CommandType.RTL || type == CommandType.FENCE_UPLOAD);
		}
		assertThat(CommandRules.LINK_EXEMPT).containsExactly(CommandType.FAULT_LINK_DROP_OFF);
	}

	@Test
	void simFaultsFollowTheSimulationSetting() {
		assertThat(CommandRules.availability(CommandType.FAULT_RESET, FlightPhase.GROUND_SAFE, STILL, true).enabled())
				.isTrue();
		assertThat(CommandRules.availability(CommandType.FAULT_RESET, FlightPhase.AIRBORNE, STILL, false).reason())
				.isEqualTo("Simülasyon kapalı");
	}

	// --- CommandValidator.checkAllowed: the same table for the API ----------------------------

	@ParameterizedTest
	@MethodSource("table")
	void theApiRefusesExactlyWhatTheCardDisables(FlightPhase phase, EnumSet<CommandType> enabled) {
		for (CommandType type : BUTTONS) {
			if (enabled.contains(type) || type == CommandType.RTL) {
				assertThatNoException().as("%s in %s", type, phase)
						.isThrownBy(() -> CommandValidator.checkAllowed(1, type, phase, STILL));
			} else {
				assertThatThrownBy(() -> CommandValidator.checkAllowed(1, type, phase, STILL)).as("%s in %s", type, phase)
						.hasMessage(reason(type, phase));
			}
		}
	}

	@Test
	void rtlStaysAllowedInTheApiOnTheGround() {
		assertThatNoException().isThrownBy(() ->
				CommandValidator.checkAllowed(1, CommandType.RTL, FlightPhase.GROUND_SAFE, STILL));
		assertThatNoException().isThrownBy(() ->
				CommandValidator.checkAllowed(1, CommandType.FENCE_UPLOAD, FlightPhase.LANDING, STILL));
	}

	@Test
	void refusalsKeepTheirExceptionTypes() {
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.GOTO, FlightPhase.GROUND_ARMED, STILL))
				.isInstanceOf(DroneOnGroundException.class);
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.MISSION_UPLOAD, FlightPhase.GROUND_SAFE,
				STILL)).isInstanceOf(DroneOnGroundException.class);
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.TAKEOFF, FlightPhase.AIRBORNE, STILL))
				.isInstanceOf(DroneInFlightException.class);
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.DISARM, FlightPhase.AIRBORNE, STILL))
				.isInstanceOf(DroneInFlightException.class);
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.LOITER, FlightPhase.LANDING, STILL))
				.isInstanceOfSatisfying(CommandNotAllowedException.class, e -> {
					assertThat(e.getPhase()).isEqualTo(FlightPhase.LANDING);
					assertThat(e.getType()).isEqualTo(CommandType.LOITER);
				});
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.DISARM, FlightPhase.GROUND_SAFE, STILL))
				.isInstanceOf(CommandNotAllowedException.class).hasMessage("Motorlar zaten kapalı");
		assertThatThrownBy(() -> CommandValidator.checkAllowed(1, CommandType.GOTO, FlightPhase.UNKNOWN, STILL))
				.isInstanceOfSatisfying(CommandNotAllowedException.class,
						e -> assertThat(e.getPhase()).isEqualTo(FlightPhase.UNKNOWN))
				.hasMessage("İHA'nın uçuş durumu bilinmiyor");
	}

	private static String reason(CommandType type, FlightPhase phase) {
		return CommandRules.availability(type, phase, STILL, false).reason();
	}

}
