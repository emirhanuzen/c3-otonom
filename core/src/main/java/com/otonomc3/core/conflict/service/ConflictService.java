package com.otonomc3.core.conflict.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.otonomc3.core.config.WebSocketConfig;
import com.otonomc3.core.conflict.dto.ConflictDto;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.stereotype.Service;

/**
 * The live list of pairs with an active COLLISION_RISK alarm (docs/design/carpisma-uyarisi.md, 5.1), filled by
 * CollisionRiskRule after every alarm evaluation. Sent on {@value #TOPIC} at every evaluation while the list has
 * entries, then once empty, then nothing until a pair is at risk again. GET /api/conflicts returns the same list
 * for a page that opens or reconnects.
 *
 * <p>Also keeps, per active alarm, the pair's closest approach so far (smallest horizontal distance, with the
 * vertical one at that moment), for the operation log's line when the alarm clears.
 */
@Service
public class ConflictService {

	public static final String TOPIC = WebSocketConfig.TOPIC_PREFIX + "/conflicts";

	/**
	 * The smallest horizontal distance a pair reached while its alarm was active, and the vertical one then.
	 */
	public record ClosestApproach(double horizontalM, double verticalM) {
	}

	private final SimpMessageSendingOperations messagingTemplate;

	private volatile List<ConflictDto> current = List.of();
	private volatile Map<Long, ClosestApproach> closest = Map.of();
	/** Only touched by publish(), called from the alarm evaluation alone. */
	private boolean emptySent = true;

	public ConflictService(SimpMessageSendingOperations messagingTemplate) {
		this.messagingTemplate = messagingTemplate;
	}

	/**
	 * The new list of this evaluation and the closest approaches of its alarms. An alarm that has just cleared
	 * keeps its closest approach until this call, so the listeners of its clearing can still read it.
	 */
	public void publish(List<ConflictDto> conflicts, Map<Long, ClosestApproach> closestByAlarm) {
		List<ConflictDto> list = List.copyOf(conflicts);
		current = list;
		closest = Map.copyOf(closestByAlarm);
		if (list.isEmpty()) {
			if (!emptySent) {
				messagingTemplate.convertAndSend(TOPIC, list);
				emptySent = true;
			}
			return;
		}
		messagingTemplate.convertAndSend(TOPIC, list);
		emptySent = false;
	}

	/** The pairs with an active COLLISION_RISK alarm as of the last evaluation. */
	public List<ConflictDto> current() {
		return current;
	}

	/** The closest approach of this alarm's pair while it was active, as of the last evaluation. */
	public Optional<ClosestApproach> closestApproach(long alarmId) {
		return Optional.ofNullable(closest.get(alarmId));
	}

}
