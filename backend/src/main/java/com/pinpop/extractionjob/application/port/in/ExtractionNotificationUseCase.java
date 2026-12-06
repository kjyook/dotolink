package com.pinpop.extractionjob.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ExtractionNotificationUseCase {

	Page list(UUID ownerId, int limit, String cursor);
	Summary summary(UUID ownerId);
	Resolution resolve(UUID ownerId, String resumeId);
	Reason markRead(UUID ownerId, UUID jobId, long notificationRevision);

	record Item(UUID jobId, long notificationRevision, Kind kind, Instant createdAt,
			Instant occurredAt, Instant expiresAt, boolean unread) {}
	record Page(List<Item> items, String nextCursor, Reason failure) {
		public Page { items = items == null ? List.of() : List.copyOf(items); }
	}
	record Summary(long processingCount, long readyCount, long attentionCount,
			long unreadCount, Item highlight, Reason failure) {}
	record Resolution(UUID jobId, Reason failure) {}
	enum Kind { PROCESSING, READY, FAILED, NO_CANDIDATE, EXPIRED }
	enum Reason { REQUEST_INVALID, NOT_FOUND, EXPIRED, FEATURE_UNAVAILABLE, PLACE_DATA_EPOCH_EXPIRED, PLACE_CAPABILITY_UNAVAILABLE, OK }
}
