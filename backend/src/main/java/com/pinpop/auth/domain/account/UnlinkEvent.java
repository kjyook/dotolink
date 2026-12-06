package com.pinpop.auth.domain.account;

import java.time.Instant;
import java.util.UUID;

import com.pinpop.auth.domain.model.SubjectLookup;

/** Pseudonymous strict Rabbit envelope; process time is audit/retention only. */
public record UnlinkEvent(UUID eventId, int deliveryAttempt, SubjectLookup subjectLookup,
		Instant receivedAt, UnlinkReferrer referrer) {

	public UnlinkEvent {
		if (eventId == null || deliveryAttempt < 0 || deliveryAttempt > 3
				|| subjectLookup == null || receivedAt == null || referrer == null
				|| receivedAt.getNano() % 1_000 != 0) {
			throw new IllegalArgumentException("invalid unlink event");
		}
	}

	public UnlinkEvent nextAttempt() {
		if (this.deliveryAttempt == 3) {
			throw new IllegalStateException("unlink event retry budget is exhausted");
		}
		return new UnlinkEvent(this.eventId, this.deliveryAttempt + 1, this.subjectLookup,
				this.receivedAt, this.referrer);
	}
}
