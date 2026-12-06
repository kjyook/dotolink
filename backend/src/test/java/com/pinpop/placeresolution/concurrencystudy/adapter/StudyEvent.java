package com.pinpop.placeresolution.concurrencystudy.adapter;

import java.util.Comparator;
import java.util.List;

/** Sanitized event vocabulary and full protocol-owned total-order identity. */
public record StudyEvent(
		long logicalTimeMillis,
		Kind kind,
		String stage,
		String resource,
		int requestOrdinal,
		int providerCallOrdinal,
		int stableEventOrdinal) {

	private static final List<String> STAGES = List.of(
			"ADMISSION", "APIFY", "CLEANUP", "GEMINI", "KAKAO", "TERMINAL");
	private static final List<String> RESOURCES = List.of(
			"NONE", "ADMISSION", "APIFY", "GEMINI", "KAKAO");

	public StudyEvent {
		if (logicalTimeMillis < 0 || kind == null || stage == null || stage.isBlank()
				|| resource == null || resource.isBlank()
				|| !STAGES.contains(stage) || !RESOURCES.contains(resource)
				|| requestOrdinal < -1 || providerCallOrdinal < -1
				|| stableEventOrdinal < 0) {
			throw new IllegalArgumentException("invalid sanitized study event");
		}
	}

	public StudyEvent(
			long logicalTimeMillis,
			Kind kind,
			String stage,
			int requestOrdinal,
			int providerCallOrdinal) {
		this(logicalTimeMillis, kind, stage, resourceFor(stage), requestOrdinal,
				providerCallOrdinal, 0);
	}

	public TotalOrderKey totalOrderKey() {
		return new TotalOrderKey(
				this.logicalTimeMillis,
				this.kind.priorityOrdinal(),
				this.requestOrdinal,
				STAGES.indexOf(this.stage),
				RESOURCES.indexOf(this.resource),
				this.providerCallOrdinal,
				this.stableEventOrdinal);
	}

	private static String resourceFor(String stage) {
		return RESOURCES.contains(stage) ? stage : "NONE";
	}

	public enum Kind {
		OFFERED(8),
		ADMITTED(9),
		QUEUED(8),
		REJECTED(8),
		ACQUIRED(9),
		TASK_CREATED(10),
		PROVIDER_DISPATCHED(11),
		TASK_COMPLETED(1),
		CLEANUP_COMPLETED(2),
		TERMINAL_COMMITTED(3),
		CANCELLED(0),
		DEADLINE_EXPIRED(4),
		WAITER_REMOVED(5),
		WAITER_GRANTED(7),
		PERMIT_RELEASED(6);

		private final int priorityOrdinal;

		Kind(int priorityOrdinal) {
			this.priorityOrdinal = priorityOrdinal;
		}

		public int priorityOrdinal() {
			return this.priorityOrdinal;
		}
	}

	public record TotalOrderKey(
			long logicalTimeMillis,
			int priorityOrdinal,
			int requestTraceOrdinal,
			int stageOrdinal,
			int resourceOrdinal,
			int providerCallOrdinal,
			int stableEventOrdinal) implements Comparable<TotalOrderKey> {

		@Override
		public int compareTo(TotalOrderKey other) {
			return Comparator.comparingLong(TotalOrderKey::logicalTimeMillis)
					.thenComparingInt(TotalOrderKey::priorityOrdinal)
					.thenComparingInt(TotalOrderKey::requestTraceOrdinal)
					.thenComparingInt(TotalOrderKey::stageOrdinal)
					.thenComparingInt(TotalOrderKey::resourceOrdinal)
					.thenComparingInt(TotalOrderKey::providerCallOrdinal)
					.thenComparingInt(TotalOrderKey::stableEventOrdinal)
					.compare(this, other);
		}
	}
}
