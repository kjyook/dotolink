package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** V6-first, bounded-V5-fill, V5-only-fallback display policy. */
public final class SavedPlaceLibraryKeywordPolicy {

	private static final Comparator<FactKeyword> FACT_ORDER = Comparator
			.comparingInt(FactKeyword::itemOrdinal)
			.thenComparingInt(FactKeyword::arrayOrdinal);
	private static final Comparator<V5SourceContext> OTHER_CONTEXT_ORDER = Comparator
			.comparing(V5SourceContext::linkedAt).reversed()
			.thenComparing(context -> context.sourceId().toString(), Comparator.reverseOrder());

	private SavedPlaceLibraryKeywordPolicy() {
	}

	public static Selection select(
			UUID providerPlaceId,
			EnrichmentGraph enrichment,
			List<V5SourceContext> v5Contexts) {
		List<FactKeyword> terminal = terminalKeywords(providerPlaceId, enrichment);
		LinkedHashSet<String> v6ExactFirst = new LinkedHashSet<>();
		terminal.stream().sorted(FACT_ORDER).map(FactKeyword::value)
				.filter(SavedPlaceLibraryKeywordPolicy::eligibleFactDisplay)
				.forEach(v6ExactFirst::add);
		List<String> v6 = v6ExactFirst.stream().limit(3).toList();
		if (v6.size() == 3) {
			return new Selection(Namespace.FACT_DERIVED, v6);
		}
		List<String> v5 = selectV5Group(v5Contexts);
		if (v6.isEmpty()) {
			return new Selection(Namespace.V5_FALLBACK,
					v5.stream().limit(3).toList());
		}
		LinkedHashSet<String> mixed = new LinkedHashSet<>(v6);
		for (String value : v5) {
			mixed.add(value);
			if (mixed.size() == 3) {
				break;
			}
		}
		return new Selection(Namespace.V6_WITH_V5_FILL, List.copyOf(mixed));
	}

	public static List<FactKeyword> terminalKeywords(
			UUID providerPlaceId, EnrichmentGraph graph) {
		Objects.requireNonNull(providerPlaceId, "providerPlaceId");
		Objects.requireNonNull(graph, "graph");
		if (graph.job() == null) {
			if (!graph.snapshots().isEmpty()) {
				throw invariant();
			}
			return List.of();
		}
		EnrichmentJob job = graph.job();
		if (!providerPlaceId.equals(job.providerPlaceId()) || (job.enrichmentVersion() != 1 && job.enrichmentVersion() != 2)) {
			throw invariant();
		}
		if (!job.status().terminal()) {
			if (!graph.snapshots().isEmpty()) {
				throw invariant();
			}
			return List.of();
		}
		if (graph.snapshots().size() != 1) {
			throw invariant();
		}
		EnrichmentSnapshot snapshot = graph.snapshots().getFirst();
		if (!snapshot.jobId().equals(job.jobId())
				|| !snapshot.providerPlaceId().equals(job.providerPlaceId())
				|| snapshot.enrichmentVersion() != job.enrichmentVersion()
				|| !snapshot.status().name().equals(job.status().name())) {
			throw invariant();
		}
		Set<String> ordinals = new HashSet<>();
		for (FactKeyword keyword : snapshot.keywords()) {
			if (job.enrichmentVersion() == 1 && keyword.itemOrdinal() > 14 || job.enrichmentVersion() == 2 && keyword.arrayOrdinal() != 1) throw invariant();
			if (!ordinals.add(keyword.itemOrdinal() + ":" + keyword.arrayOrdinal())) {
				throw invariant();
			}
		}
		return snapshot.keywords().stream().sorted(FACT_ORDER).toList();
	}

	private static boolean eligibleFactDisplay(String value) {
		int bytes = SavedPlaceLibraryBounds.utf8Length(value);
		return bytes >= 1 && bytes <= 64
				&& !SavedPlaceLibrarySearchNormalizer.normalize(value).isEmpty();
	}

	private static List<String> selectV5Group(List<V5SourceContext> contexts) {
		Objects.requireNonNull(contexts, "contexts");
		List<V5SourceContext> copied = List.copyOf(contexts);
		Set<UUID> sourceIds = new HashSet<>();
		V5SourceContext representative = null;
		for (V5SourceContext context : copied) {
			if (!sourceIds.add(context.sourceId())) {
				throw invariant();
			}
			validateV5Keywords(context.keywords());
			if (context.representative()) {
				if (representative != null) {
					throw invariant();
				}
				representative = context;
			}
		}
		if (representative != null && hasNonblankKeyword(representative)) {
			return eligibleV5Values(representative);
		}
		return copied.stream()
				.filter(context -> !context.representative())
				.filter(SavedPlaceLibraryKeywordPolicy::hasNonblankKeyword)
				.sorted(OTHER_CONTEXT_ORDER)
				.findFirst()
				.map(SavedPlaceLibraryKeywordPolicy::eligibleV5Values)
				.orElseGet(List::of);
	}

	private static void validateV5Keywords(List<V5Keyword> keywords) {
		Set<Integer> ordinals = new HashSet<>();
		for (V5Keyword keyword : keywords) {
			if (!ordinals.add(keyword.ordinal())) {
				throw invariant();
			}
			String normalized = SavedPlaceLibrarySearchNormalizer.normalize(keyword.value());
			int bytes = SavedPlaceLibraryBounds.utf8Length(keyword.value());
			if (!normalized.isEmpty() && (bytes < 1 || bytes > 64)) {
				throw invariant();
			}
		}
	}

	private static boolean hasNonblankKeyword(V5SourceContext context) {
		return context.keywords().stream().anyMatch(keyword ->
				!SavedPlaceLibrarySearchNormalizer.normalize(keyword.value()).isEmpty());
	}

	private static List<String> eligibleV5Values(V5SourceContext context) {
		List<String> selected = new ArrayList<>();
		context.keywords().stream().sorted(Comparator.comparingInt(V5Keyword::ordinal))
				.filter(keyword -> !SavedPlaceLibrarySearchNormalizer
						.normalize(keyword.value()).isEmpty())
				.forEach(keyword -> selected.add(keyword.value()));
		return List.copyOf(selected);
	}

	private static StoredResultInvariantException invariant() {
		return new StoredResultInvariantException();
	}

	public record EnrichmentGraph(
			EnrichmentJob job, List<EnrichmentSnapshot> snapshots) {

		public EnrichmentGraph {
			snapshots = List.copyOf(snapshots);
		}

		public static EnrichmentGraph absent() {
			return new EnrichmentGraph(null, List.of());
		}
	}

	public record EnrichmentJob(
			UUID jobId,
			UUID providerPlaceId,
			int enrichmentVersion,
			JobStatus status) {

		public EnrichmentJob {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(status, "status");
		}
	}

	public record EnrichmentSnapshot(
			UUID snapshotId,
			UUID jobId,
			UUID providerPlaceId,
			int enrichmentVersion,
			SnapshotStatus status,
			List<FactKeyword> keywords) {

		public EnrichmentSnapshot {
			Objects.requireNonNull(snapshotId, "snapshotId");
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(status, "status");
			keywords = List.copyOf(keywords);
		}
	}

	public record FactKeyword(int itemOrdinal, int arrayOrdinal, String value) {

		public FactKeyword {
			if (itemOrdinal < 0 || itemOrdinal > 15
					|| arrayOrdinal < 1 || arrayOrdinal > 3) {
				throw new IllegalArgumentException("fact keyword ordinal is invalid");
			}
			SavedPlaceLibraryBounds.requireScalarText(value, "value");
		}
	}

	public record V5SourceContext(
			UUID sourceId,
			Instant linkedAt,
			boolean representative,
			List<V5Keyword> keywords) {

		public V5SourceContext {
			Objects.requireNonNull(sourceId, "sourceId");
			SavedPlaceLibraryBounds.requireMicrosecondInstant(linkedAt, "linkedAt");
			keywords = List.copyOf(keywords);
		}
	}

	public record V5Keyword(int ordinal, String value) {

		public V5Keyword {
			if (ordinal < 1 || ordinal > 5) {
				throw new IllegalArgumentException("V5 keyword ordinal is invalid");
			}
			SavedPlaceLibraryBounds.requireScalarText(value, "value");
		}
	}

	public record Selection(Namespace namespace, List<String> values) {

		public Selection {
			Objects.requireNonNull(namespace, "namespace");
			values = List.copyOf(values);
			if (values.size() > 3) {
				throw new IllegalArgumentException("display keywords exceed three values");
			}
		}
	}

	public enum Namespace {
		FACT_DERIVED,
		V6_WITH_V5_FILL,
		V5_FALLBACK
	}

	public enum JobStatus {
		PENDING(false),
		PROCESSING(false),
		RETRY_WAIT(false),
		READY(true),
		PARTIAL(true),
		FAILED(false);

		private final boolean terminal;

		JobStatus(boolean terminal) {
			this.terminal = terminal;
		}

		boolean terminal() {
			return this.terminal;
		}
	}

	public enum SnapshotStatus {
		READY,
		PARTIAL
	}

	public static final class StoredResultInvariantException extends RuntimeException {

		public StoredResultInvariantException() {
			super("saved-place library stored result is inconsistent");
		}
	}
}
