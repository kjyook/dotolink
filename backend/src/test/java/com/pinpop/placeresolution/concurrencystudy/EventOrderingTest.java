package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

class EventOrderingTest {

	@Test
	void exactPriorityAndFullStableKeyDefineOneTotalOrder() {
		assertThat(StudyProtocol.EVENT_PRIORITY).containsExactly(
				"EXPLICIT_CANCEL", "STAGE_TASK_COMPLETE", "CLEANUP_COMPLETE",
				"FINAL_TERMINAL_COMMIT", "DEADLINE_EXPIRE", "WAITER_REMOVE",
				"PERMIT_RELEASE", "EXISTING_WAITER_GRANT", "NEW_OFFER_ENQUEUE",
				"ACQUIRE", "TASK_CREATE", "PROVIDER_DISPATCH");

		List<EventSimulator.EventKey> keys = new ArrayList<>();
		for (int priority = 11; priority >= 0; priority--) {
			keys.add(new EventSimulator.EventKey(100, priority, 3, 2, 1, 0, 0));
		}
		keys.add(new EventSimulator.EventKey(100, 11, 3, 2, 1, 0, 2));
		keys.add(new EventSimulator.EventKey(100, 11, 3, 2, 1, 0, 1));
		Collections.sort(keys);

		assertThat(keys.subList(0, 12)).extracting(EventSimulator.EventKey::priorityOrdinal)
				.containsExactlyElementsOf(java.util.stream.IntStream.range(0, 12)
						.boxed().toList());
		assertThat(keys.get(12).stableEventOrdinal()).isEqualTo(1);
		assertThat(keys.get(13).stableEventOrdinal()).isEqualTo(2);
	}
}
