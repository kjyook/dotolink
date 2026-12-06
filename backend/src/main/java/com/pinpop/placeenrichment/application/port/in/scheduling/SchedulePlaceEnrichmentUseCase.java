package com.pinpop.placeenrichment.application.port.in.scheduling;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Schedules durable enrichment only for mutations committed by a first save execution. */
@FunctionalInterface
public interface SchedulePlaceEnrichmentUseCase {

	ScheduleResult schedule(ScheduleCommand command);

	record ScheduleCommand(Admission admission, List<Item> items) {

		public ScheduleCommand {
			Objects.requireNonNull(admission, "admission");
			Objects.requireNonNull(items, "items");
			items = List.copyOf(items);
			if (items.isEmpty() || items.size() > 10) {
				throw new IllegalArgumentException("items must contain between one and ten values");
			}
			boolean[] ordinals = new boolean[items.size()];
			for (Item item : items) {
				if (item.selectionIndex() >= items.size() || ordinals[item.selectionIndex()]) {
					throw new IllegalArgumentException("item ordinals must be unique and contiguous");
				}
				ordinals[item.selectionIndex()] = true;
			}
		}
	}

	record Item(int selectionIndex, UUID providerPlaceId, Outcome outcome) {

		public Item {
			if (selectionIndex < 0 || selectionIndex > 9) {
				throw new IllegalArgumentException("selectionIndex is outside the batch bound");
			}
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(outcome, "outcome");
		}
	}

	record ScheduleResult(int eligible, int created, int existing) {

		public ScheduleResult {
			if (eligible < 0 || created < 0 || existing < 0
					|| created + existing != eligible) {
				throw new IllegalArgumentException("inconsistent scheduling result counts");
			}
		}

		public static ScheduleResult none() {
			return new ScheduleResult(0, 0, 0);
		}
	}

	enum Admission {
		FIRST_EXECUTION,
		REPLAY
	}

	enum Outcome {
		CREATED,
		SOURCE_ATTACHED,
		ALREADY_SAVED
	}
}
