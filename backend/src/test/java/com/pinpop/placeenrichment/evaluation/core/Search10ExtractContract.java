package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Bounded Basic-to-Advanced Extract, URL binding, and layered Search fallback contract. */
public final class Search10ExtractContract {

	public static final String VERSION = "search10-extract-fallback.v1";
	public static final String REQUEST_VERSION = "search10-extract-request.v1";
	public static final Duration DEFAULT_RETRY_BACKOFF = Duration.ofSeconds(1);

	private Search10ExtractContract() {
	}

	public enum ExtractDepth { BASIC, ADVANCED }

	public enum FailureKind {
		TIMEOUT,
		SERVER_ERROR,
		RATE_LIMIT,
		LOGIN_REQUIRED,
		PRIVATE_CONTENT,
		POLICY_BLOCKED,
		CHALLENGE_REQUIRED,
		RESPONSE_TOO_LARGE,
		UNSUPPORTED_CONTENT_TYPE,
		PROVIDER_ERROR;

		public boolean accessBlocked() {
			return this == LOGIN_REQUIRED || this == PRIVATE_CONTENT
					|| this == POLICY_BLOCKED || this == CHALLENGE_REQUIRED;
		}
	}

	public enum AttemptOutcome { SUCCESS, FAILURE, SOURCE_MISMATCH, CONTENT_INVALID }

	public enum EvidenceLayerKind { EXTRACT, SEARCH }

	public enum FlashInputOutcome { READY, INPUT_LIMIT }

	public static Map<String, Object> extractRequest(List<URI> urls, ExtractDepth depth) {
		Objects.requireNonNull(depth, "depth");
		require(urls != null && !urls.isEmpty() && urls.size() <= SELECTED_SOURCE_CAP,
				"Extract request requires one to three URLs");
		if (depth == ExtractDepth.ADVANCED) {
			require(urls.size() == 1, "Advanced retry is URL-scoped");
		}
		List<String> safeUrls = urls.stream()
				.map(value -> safeUrl(value, "Extract URL").toASCIIString()).toList();
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("urls", safeUrls);
		body.put("extract_depth", depth.name().toLowerCase(java.util.Locale.ROOT));
		body.put("format", "markdown");
		body.put("include_images", false);
		body.put("include_favicon", false);
		body.put("include_usage", true);
		return Map.copyOf(body);
	}

	public record ProviderResult(URI requestedUrl, URI returnedUrl, URI finalUrl,
			URI declaredCanonicalUrl, String title, String text, SourceCoverage coverage) {
		public ProviderResult {
			requestedUrl = safeUrl(requestedUrl, "requestedUrl");
			returnedUrl = safeUrl(returnedUrl, "returnedUrl");
			finalUrl = finalUrl == null ? null : safeUrl(finalUrl, "finalUrl");
			declaredCanonicalUrl = declaredCanonicalUrl == null ? null
					: safeUrl(declaredCanonicalUrl, "declaredCanonicalUrl");
			title = clean(title, "title");
			text = clean(text, "text");
			require(!title.isBlank() || !text.isBlank(), "Extract result must contain content");
			Objects.requireNonNull(coverage, "coverage");
		}

		public String searchableText() { return this.title + "\n" + this.text; }

		@Override
		public String toString() {
			return "ProviderResult[urls=<redacted>, content=<redacted>, coverage="
					+ this.coverage + "]";
		}
	}

	public record ProviderFailure(URI requestedUrl, FailureKind kind, Duration retryAfter) {
		public ProviderFailure {
			requestedUrl = safeUrl(requestedUrl, "requestedUrl");
			Objects.requireNonNull(kind, "kind");
			if (retryAfter != null) {
				require(!retryAfter.isNegative(), "Retry-After must not be negative");
			}
		}

		public boolean retryEligible() {
			return this.kind == FailureKind.TIMEOUT || this.kind == FailureKind.SERVER_ERROR
					|| this.kind == FailureKind.RATE_LIMIT;
		}

		@Override
		public String toString() {
			return "ProviderFailure[url=<redacted>, kind=" + this.kind
					+ ", retryAfter=" + this.retryAfter + "]";
		}
	}

	/** The coordinator examines both lists; missing or duplicate ownership fails closed. */
	public record BasicBatch(List<ProviderResult> results,
			List<ProviderFailure> failedResults) {
		public BasicBatch {
			results = List.copyOf(Objects.requireNonNull(results, "results"));
			failedResults = List.copyOf(Objects.requireNonNull(failedResults, "failedResults"));
		}
	}

	public record AdvancedReply(ProviderResult result, ProviderFailure failure) {
		public AdvancedReply {
			require((result != null) != (failure != null),
					"Advanced reply requires exactly one result or failure");
		}

		public static AdvancedReply success(ProviderResult result) {
			return new AdvancedReply(Objects.requireNonNull(result, "result"), null);
		}

		public static AdvancedReply failed(ProviderFailure failure) {
			return new AdvancedReply(null, Objects.requireNonNull(failure, "failure"));
		}
	}

	public interface ExtractTransport {
		BasicBatch basic(List<URI> urls);

		AdvancedReply advanced(URI url);
	}

	/** A fake clock can advance instantly; the later live runner owns real waiting/cancellation. */
	public interface TimeSource {
		Instant now();

		void await(Duration duration);
	}

	public record Attempt(ExtractDepth depth, AttemptOutcome outcome, FailureKind failure,
			Duration retryDelay) {
		public Attempt {
			Objects.requireNonNull(depth, "depth");
			Objects.requireNonNull(outcome, "outcome");
			retryDelay = retryDelay == null ? Duration.ZERO : retryDelay;
			require(!retryDelay.isNegative(), "retry delay must not be negative");
			require((outcome == AttemptOutcome.FAILURE) == (failure != null),
					"attempt failure state is inconsistent");
		}
	}

	public record EvidenceLayer(EvidenceLayerKind kind, String title, String text,
			String publishedDate, SourceCoverage coverage) {
		public EvidenceLayer {
			Objects.requireNonNull(kind, "kind");
			title = clean(title, "title");
			text = clean(text, "text");
			publishedDate = publishedDate == null || publishedDate.isBlank() ? null
					: bounded(publishedDate, "publishedDate", 64, false);
			Objects.requireNonNull(coverage, "coverage");
			require(!title.isBlank() || !text.isBlank(), "evidence layer must contain content");
		}

		public boolean containsQuote(String quote) {
			return EvidenceQuoteMatcher.contains(this.title, quote)
					|| EvidenceQuoteMatcher.contains(this.text, quote);
		}

		String searchableText() { return this.title + "\n" + this.text; }

		@Override
		public String toString() {
			return "EvidenceLayer[kind=" + this.kind + ", content=<redacted>, coverage="
					+ this.coverage + "]";
		}
	}

	public record LayeredEvidence(String sourceId, URI sourceUrl,
			List<EvidenceLayer> layers, boolean potentialConflict) {
		public LayeredEvidence {
			sourceId = token(sourceId, "sourceId", 96);
			sourceUrl = safeUrl(sourceUrl, "sourceUrl");
			layers = List.copyOf(Objects.requireNonNull(layers, "layers"));
			require(!layers.isEmpty() && layers.size() <= 2,
					"layered evidence requires one or two layers");
			if (layers.size() == 2) {
				require(layers.get(0).kind() == EvidenceLayerKind.EXTRACT
							&& layers.get(1).kind() == EvidenceLayerKind.SEARCH,
						"two evidence layers must be Extract-first then Search");
			}
		}

		public boolean containsQuote(String quote) {
			return this.layers.stream().anyMatch(layer -> layer.containsQuote(quote));
		}

		private String flashText() {
			StringBuilder text = new StringBuilder();
			for (EvidenceLayer layer : this.layers) {
				if (!text.isEmpty()) {
					text.append("\n\n");
				}
				text.append("[EVIDENCE_LAYER ").append(layer.kind()).append("]\n")
						.append("TITLE: ").append(layer.title()).append("\n")
						.append("TEXT:\n").append(layer.text());
			}
			return text.toString();
		}

		private SourceDocument toFlashDocument(int providerOrder, String text) {
			EvidenceLayer first = this.layers.getFirst();
			return new SourceDocument(this.sourceId, this.sourceUrl, first.title(),
					text, first.publishedDate(), providerOrder);
		}

		@Override
		public String toString() {
			return "LayeredEvidence[sourceId=" + this.sourceId + ", url=<redacted>, layers="
					+ this.layers.size() + ", potentialConflict=" + this.potentialConflict + "]";
		}
	}

	public record FlashInput(FlashInputOutcome outcome, List<SourceDocument> sources) {
		public FlashInput {
			Objects.requireNonNull(outcome, "outcome");
			sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
			require(outcome == FlashInputOutcome.READY || sources.isEmpty(),
					"limited Flash input cannot contain sources");
			require(outcome != FlashInputOutcome.READY || !sources.isEmpty(),
					"ready Flash input requires usable evidence");
		}
	}

	public record SourceAcquisition(SearchSource source, SourceAcquisitionOutcome outcome,
			SourceCoverage coverage, String reason, List<Attempt> attempts,
			LayeredEvidence evidence) {
		public SourceAcquisition {
			Objects.requireNonNull(source, "source");
			Objects.requireNonNull(outcome, "outcome");
			Objects.requireNonNull(coverage, "coverage");
			reason = token(reason, "reason", 96);
			attempts = List.copyOf(Objects.requireNonNull(attempts, "attempts"));
			require(!attempts.isEmpty() && attempts.size() <= 2,
					"source acquisition requires one or two attempts");
			require(outcome.usable() == (evidence != null),
					"source usability and evidence disagree");
			if (attempts.size() == 2) {
				require(attempts.get(0).depth() == ExtractDepth.BASIC
							&& attempts.get(1).depth() == ExtractDepth.ADVANCED,
						"second Extract attempt must be the one Advanced retry");
			}
		}

		public SourceState toSourceState() {
			return new SourceState(this.source.document().sourceId(), this.outcome,
					this.coverage, this.reason);
		}
	}

	/** Keep a branch first discovered in an accepted Extract layer through Flash and validation. */
	public static String observedBranch(TargetProfile target, SourceAcquisition acquisition) {
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(acquisition, "acquisition");
		String searchBranch = declaredBranch(target, acquisition.source());
		if (acquisition.evidence() == null) return searchBranch;
		for (EvidenceLayer layer : acquisition.evidence().layers()) {
			if (layer.kind() != EvidenceLayerKind.EXTRACT) continue;
			Map<String, String> branches = new LinkedHashMap<>();
			for (String value : inferredBranchSuffixes(layer.title(), target.baseName()))
				branches.putIfAbsent(normalizeBranch(value), value);
			for (String value : explicitBodyBranchSuffixes(layer.text(), target.baseName()))
				branches.putIfAbsent(normalizeBranch(value), value);
			if (!branches.isEmpty()) return branches.size() == 1 ? branches.values().iterator().next() : null;
		}
		return searchBranch;
	}

	public static BranchRelation effectiveBranchRelation(TargetProfile target,
			SourceAcquisition acquisition) {
		BranchRelation searchRelation = branchRelation(target, acquisition.source());
		BranchRelation relation = searchRelation;
		if (acquisition.evidence() != null) for (EvidenceLayer layer : acquisition.evidence().layers()) {
			if (layer.kind() != EvidenceLayerKind.EXTRACT) continue;
			Set<String> observed = new LinkedHashSet<>(inferredBranchSuffixes(layer.title(), target.baseName()));
			observed.addAll(explicitBodyBranchSuffixes(layer.text(), target.baseName()));
			if (observed.size() == 1) relation = target.branchName() == null
					? BranchRelation.TARGET_BRANCH_UNSPECIFIED_SOURCE_BRANCH_KNOWN
					: normalizeBranch(observed.iterator().next()).equals(normalizeBranch(target.branchName()))
							? BranchRelation.SAME_BRANCH : BranchRelation.OTHER_BRANCH_REFERENCE;
			String alias = acquisition.source().selectionProof() == null ? null : acquisition.source().selectionProof().sourceName();
			String address = StoreAddressEvidence.observed(target, alias, layer.title(), layer.text(),
					acquisition.source().selectionProof() != null && acquisition.source().selectionProof().pageKind().equals("MULTI_STORE")
							? PageKind.LIST : acquisition.source().pageKind());
			if (address != null) return corroborateAddress(target, relation, address);
		}
		var source = acquisition.source();
		return corroborateAddress(target, relation, StoreAddressEvidence.observed(target,
				source.selectionProof() == null ? null : source.selectionProof().sourceName(),
				source.document().title(), source.document().text(), source.pageKind()));
	}

	private static String declaredBranch(TargetProfile target, SearchSource source) {
		if (source.selectionProof() != null) return source.selectionProof().sourceBranch();
		ExplicitIdentity identity = source.explicitIdentity();
		return identity.branchName() != null ? identity.branchName()
				: identity.fullName() == null ? null
				: inferredBranchSuffix(identity.fullName(), target.baseName());
	}

	public record AcquisitionBatch(List<SourceAcquisition> sources, int basicCalls,
			int advancedCalls) {
		public AcquisitionBatch {
			sources = List.copyOf(Objects.requireNonNull(sources, "sources"));
			require(!sources.isEmpty() && sources.size() <= SELECTED_SOURCE_CAP,
					"acquisition batch is outside Select3");
			require(basicCalls == 1, "selected sources require one Basic batch call");
			require(advancedCalls >= 0 && advancedCalls <= sources.size(),
					"Advanced call count exceeds the per-source retry cap");
		}

		public List<LayeredEvidence> usableEvidence() {
			return this.sources.stream().map(SourceAcquisition::evidence)
					.filter(Objects::nonNull).toList();
		}

		public FlashInput flashInput() {
			return flashInput(null);
		}

		public FlashInput flashInput(TargetProfile target) {
			List<LayeredEvidence> evidence = usableEvidence();
			require(!evidence.isEmpty(), "Flash input requires usable evidence");
			Map<String, SourceAcquisition> selected = new HashMap<>();
			for (SourceAcquisition acquisition : this.sources)
				selected.put(acquisition.source().document().sourceId(), acquisition);
			List<SourceDocument> result = new ArrayList<>();
			for (int index = 0; index < evidence.size(); index++) {
				LayeredEvidence source = evidence.get(index);
				SourceAcquisition acquisition = selected.get(source.sourceId());
				String selectionContext = acquisition.source().selectionProof() == null ? ""
						: "[SOURCE_KIND " + acquisition.source().selectionProof().pageKind() + "]\n"
								+ "[SELECTION_ALIAS " + acquisition.source().selectionProof().sourceName() + "]\n";
				String text = target == null ? selectionContext + source.flashText()
						: "[SOURCE_RELATION " + effectiveBranchRelation(target,
								acquisition).name() + "]\n" + selectionContext + source.flashText();
				if (bytes(source.layers().getFirst().title()) + bytes(text) > INPUT_BYTE_CAP) {
					return new FlashInput(FlashInputOutcome.INPUT_LIMIT, List.of());
				}
				result.add(source.toFlashDocument(index, text));
			}
			return new FlashInput(FlashInputOutcome.READY, result);
		}

		public List<SourceState> sourceStates() {
			return this.sources.stream().map(SourceAcquisition::toSourceState).toList();
		}
	}

	public static final class Coordinator {
		public AcquisitionBatch acquire(TargetProfile target, List<SearchSource> selected,
				Instant deadline, TimeSource time, ExtractTransport transport) {
			Objects.requireNonNull(target, "target");
			require(selected != null && !selected.isEmpty()
					&& selected.size() <= SELECTED_SOURCE_CAP,
					"Extract requires one to three selected sources");
			Objects.requireNonNull(deadline, "deadline");
			Objects.requireNonNull(time, "time");
			Objects.requireNonNull(transport, "transport");

			BasicBatch basic;
			try {
				basic = Objects.requireNonNull(transport.basic(selected.stream()
						.map(value -> value.document().url()).toList()), "Basic batch");
			}
			catch (RuntimeException failure) {
				basic = new BasicBatch(List.of(), selected.stream().map(source ->
						new ProviderFailure(source.document().url(),
								FailureKind.PROVIDER_ERROR, null)).toList());
			}

			List<SourceAcquisition> acquisitions = new ArrayList<>();
			int advancedCalls = 0;
			for (SearchSource source : selected) {
				List<ProviderResult> results = matchingResults(source, basic.results());
				List<ProviderFailure> failures = matchingFailures(source, basic.failedResults());
				ProviderFailure blocked = failures.stream().filter(value -> value.kind().accessBlocked())
						.findFirst().orElse(null);
				if (blocked != null) {
					acquisitions.add(transportFailure(source, blocked.kind(),
							failureReason("basic", blocked.kind()), List.of(new Attempt(
									ExtractDepth.BASIC, AttemptOutcome.FAILURE, blocked.kind(), Duration.ZERO))));
					continue;
				}
				if (results.size() + failures.size() != 1) {
					Attempt attempt = new Attempt(ExtractDepth.BASIC,
							AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO);
					acquisitions.add(contentFailure(source, "provider_result_ownership_invalid",
							List.of(attempt)));
					continue;
				}
				if (!results.isEmpty()) {
					acquisitions.add(completeSuccess(target, source, results.getFirst(),
							ExtractDepth.BASIC, List.of()));
					continue;
				}

				ProviderFailure basicFailure = failures.getFirst();
				Duration delay = basicFailure.retryEligible()
						? retryDelay(basicFailure) : Duration.ZERO;
				Attempt basicAttempt = new Attempt(ExtractDepth.BASIC,
						AttemptOutcome.FAILURE, basicFailure.kind(), delay);
				if (!basicFailure.retryEligible() || !fitsDeadline(time.now(), delay, deadline)) {
					String reason = failureReason("basic", basicFailure.kind())
							+ (basicFailure.retryEligible() ? "_retry_deadline" : "");
					acquisitions.add(transportFailure(source, basicFailure.kind(), reason,
							List.of(basicAttempt)));
					continue;
				}
				time.await(delay);
				if (!time.now().isBefore(deadline)) {
					acquisitions.add(transportFailure(source, basicFailure.kind(),
							failureReason("basic", basicFailure.kind()) + "_retry_deadline",
							List.of(basicAttempt)));
					continue;
				}
				advancedCalls++;
				AdvancedReply advanced;
				try {
					advanced = Objects.requireNonNull(transport.advanced(source.document().url()),
							"Advanced reply");
				}
				catch (RuntimeException failure) {
					advanced = AdvancedReply.failed(new ProviderFailure(source.document().url(),
							FailureKind.PROVIDER_ERROR, null));
				}
				if (advanced.result() != null) {
					if (!sameRequested(source.document().url(), advanced.result().requestedUrl())) {
						Attempt advancedAttempt = new Attempt(ExtractDepth.ADVANCED,
								AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO);
						acquisitions.add(contentFailure(source,
								"advanced_requested_url_mismatch",
								List.of(basicAttempt, advancedAttempt)));
					}
					else {
						acquisitions.add(completeSuccess(target, source, advanced.result(),
								ExtractDepth.ADVANCED, List.of(basicAttempt)));
					}
				}
				else {
					ProviderFailure failure = advanced.failure();
					if (!sameRequested(source.document().url(), failure.requestedUrl())) {
						Attempt advancedAttempt = new Attempt(ExtractDepth.ADVANCED,
								AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO);
						acquisitions.add(contentFailure(source,
								"advanced_requested_url_mismatch",
								List.of(basicAttempt, advancedAttempt)));
					}
					else {
						Attempt advancedAttempt = new Attempt(ExtractDepth.ADVANCED,
								AttemptOutcome.FAILURE, failure.kind(), Duration.ZERO);
						acquisitions.add(transportFailure(source, failure.kind(),
								failureReason("advanced", failure.kind()),
								List.of(basicAttempt, advancedAttempt)));
					}
				}
			}
			return new AcquisitionBatch(acquisitions, 1, advancedCalls);
		}
	}

	public static MechanicalValidation validateCandidate(Candidate candidate,
			List<LayeredEvidence> evidence) {
		return validateCandidate(candidate, evidence, evidence.stream()
				.map(LayeredEvidence::sourceId).collect(java.util.stream.Collectors.toSet()));
	}

	public static MechanicalValidation validateCandidate(Candidate candidate,
			List<LayeredEvidence> evidence, Set<String> targetEligibleSourceIds) {
		return validateCandidate(candidate, evidence, targetEligibleSourceIds, Map.of());
	}

	public static MechanicalValidation validateCandidate(Candidate candidate,
			List<LayeredEvidence> evidence, Set<String> targetEligibleSourceIds,
			Map<String, String> explicitSourceBranches) {
		require(candidate.arm() == Arm.B || candidate.arm() == Arm.C,
				"Search10 candidate must use a Flash candidate arm");
		Objects.requireNonNull(targetEligibleSourceIds, "targetEligibleSourceIds");
		Objects.requireNonNull(explicitSourceBranches, "explicitSourceBranches");
		Map<String, LayeredEvidence> byId = new HashMap<>();
		for (LayeredEvidence source : evidence) {
			require(byId.put(source.sourceId(), source) == null,
					"layered source IDs must be unique");
		}
		if (candidate.outcome() != CandidateOutcome.SUCCESS
				&& candidate.outcome() != CandidateOutcome.PARTIAL
				&& candidate.outcome() != CandidateOutcome.NO_FACTS) {
			return new MechanicalValidation(candidate, List.of());
		}
		List<CandidateFact> accepted = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>();
		Set<String> factIds = new HashSet<>();
		for (CandidateFact fact : candidate.facts()) {
			if (!factIds.add(fact.factId())) {
				rejected.add(new MechanicalRejection(fact.factId(), "DUPLICATE_FACT_ID"));
				continue;
			}
			boolean referenceOnly = fact.evidence().stream()
					.anyMatch(locator -> byId.containsKey(locator.sourceId())
							&& !targetEligibleSourceIds.contains(locator.sourceId()));
			boolean crossBranch = fact.evidence().stream()
					.map(locator -> explicitSourceBranches.get(locator.sourceId()))
					.filter(Objects::nonNull)
					.map(Search10EvaluationContract::normalizeBranch)
					.distinct().count() > 1;
			boolean valid = fact.evidence().stream().allMatch(locator -> {
				LayeredEvidence source = byId.get(locator.sourceId());
				return source != null && source.containsQuote(locator.quote());
			});
			if (referenceOnly) {
				rejected.add(new MechanicalRejection(fact.factId(), "REFERENCE_ONLY_SOURCE"));
			}
			else if (crossBranch) {
				rejected.add(new MechanicalRejection(fact.factId(), "CROSS_BRANCH_EVIDENCE"));
			}
			else if (valid) {
				accepted.add(fact);
			}
			else {
				rejected.add(new MechanicalRejection(fact.factId(), "QUOTE_NOT_IN_RAW_LAYER"));
			}
		}
		CandidateOutcome outcome;
		if (accepted.isEmpty() && !candidate.facts().isEmpty()) {
			outcome = CandidateOutcome.MECHANICAL_REJECTION;
		}
		else if (candidate.outcome() == CandidateOutcome.PARTIAL || !rejected.isEmpty()) {
			outcome = CandidateOutcome.PARTIAL;
		}
		else {
			outcome = accepted.isEmpty() ? CandidateOutcome.NO_FACTS : CandidateOutcome.SUCCESS;
		}
		return new MechanicalValidation(new Candidate(candidate.arm(), outcome, accepted,
				candidate.modelCalls()), rejected);
	}

	private static SourceAcquisition completeSuccess(TargetProfile target, SearchSource source,
			ProviderResult result, ExtractDepth depth, List<Attempt> priorAttempts) {
		List<Attempt> attempts = new ArrayList<>(priorAttempts);
		if (!sameRequested(source.document().url(), result.requestedUrl())) {
			attempts.add(new Attempt(depth, AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO));
			return contentFailure(source, depth.name().toLowerCase()
					+ "_requested_url_mismatch", attempts);
		}
		if (extractAddressMismatch(target, source, result)) {
			attempts.add(new Attempt(depth, AttemptOutcome.SOURCE_MISMATCH, null, Duration.ZERO));
			// An actual comparable wrong address cannot be undone by an older Search snippet.
			return new SourceAcquisition(source, SourceAcquisitionOutcome.CONTENT_INVALID,
					SourceCoverage.UNKNOWN, "extract_address_mismatch", attempts, null);
		}
		if (!UrlBindingPolicy.bound(target, source, result)) {
			attempts.add(new Attempt(depth, AttemptOutcome.SOURCE_MISMATCH, null, Duration.ZERO));
			return contentFailure(source, "source_mismatch", attempts);
		}
		Set<Field> fields = mechanicalFieldSignals(result.searchableText());
		if (fields.isEmpty() || isBoilerplateOnly(result.searchableText())) {
			attempts.add(new Attempt(depth, AttemptOutcome.CONTENT_INVALID, null, Duration.ZERO));
			return contentFailure(source, "extract_content_invalid", attempts);
		}
		attempts.add(new Attempt(depth, AttemptOutcome.SUCCESS, null, Duration.ZERO));
		List<EvidenceLayer> layers = new ArrayList<>();
		layers.add(new EvidenceLayer(EvidenceLayerKind.EXTRACT, result.title(), result.text(),
				source.document().publishedDate(), result.coverage()));
		if (source.searchCanSeedFacts()) {
			layers.add(searchLayer(source));
		}
		LayeredEvidence evidence = new LayeredEvidence(source.document().sourceId(),
				source.document().url(), layers, false);
		return new SourceAcquisition(source, SourceAcquisitionOutcome.EXTRACT_USABLE,
				result.coverage(), depth == ExtractDepth.BASIC
						? "basic_extract_usable" : "advanced_extract_usable",
				attempts, evidence);
	}

	private static boolean extractAddressMismatch(TargetProfile target, SearchSource source, ProviderResult result) {
		Set<String> branches = new LinkedHashSet<>();
		for (String branch : inferredBranchSuffixes(result.title(), target.baseName())) branches.add(normalizeBranch(branch));
		for (String branch : explicitBodyBranchSuffixes(result.text(), target.baseName())) branches.add(normalizeBranch(branch));
		boolean matched = target.branchName() != null && (branches.size() == 1
				&& branches.contains(normalizeBranch(target.branchName()))
				|| branches.isEmpty() && branchRelation(target, source) == BranchRelation.SAME_BRANCH);
		if (matched) return false;
		String alias = source.selectionProof() == null ? null : source.selectionProof().sourceName();
		String address = StoreAddressEvidence.observed(target, alias, result.title(), result.text(),
				source.selectionProof() != null && source.selectionProof().pageKind().equals("MULTI_STORE") ? PageKind.LIST : source.pageKind());
		return StoreAddressEvidence.compare(target, address) == StoreAddressEvidence.Comparison.DIFFERENT;
	}

	private static SourceAcquisition contentFailure(SearchSource source, String reason,
			List<Attempt> attempts) {
		if (source.searchCanSeedFacts()) {
			return new SourceAcquisition(source, SourceAcquisitionOutcome.SEARCH_ONLY_USABLE,
					source.searchCoverage(), reason + "_search_fallback", attempts,
					searchOnlyEvidence(source));
		}
		return new SourceAcquisition(source, SourceAcquisitionOutcome.CONTENT_INVALID,
				SourceCoverage.UNKNOWN, reason, attempts, null);
	}

	private static SourceAcquisition transportFailure(SearchSource source, FailureKind failure,
			String reason, List<Attempt> attempts) {
		if (!failure.accessBlocked() && source.searchCanSeedFacts()) {
			return new SourceAcquisition(source, SourceAcquisitionOutcome.SEARCH_ONLY_USABLE,
					source.searchCoverage(), reason + "_search_fallback", attempts,
					searchOnlyEvidence(source));
		}
		SourceCoverage coverage = failure.accessBlocked()
				? SourceCoverage.BLOCKED : SourceCoverage.UNKNOWN;
		return new SourceAcquisition(source, SourceAcquisitionOutcome.FETCH_FAILED,
				coverage, reason, attempts, null);
	}

	private static LayeredEvidence searchOnlyEvidence(SearchSource source) {
		return new LayeredEvidence(source.document().sourceId(), source.document().url(),
				List.of(searchLayer(source)), false);
	}

	private static EvidenceLayer searchLayer(SearchSource source) {
		return new EvidenceLayer(EvidenceLayerKind.SEARCH, source.document().title(),
				source.document().text(), source.document().publishedDate(),
				source.searchCoverage());
	}

	private static List<ProviderResult> matchingResults(SearchSource source,
			List<ProviderResult> results) {
		return results.stream().filter(value -> sameRequested(source.document().url(),
				value.requestedUrl())).toList();
	}

	private static List<ProviderFailure> matchingFailures(SearchSource source,
			List<ProviderFailure> failures) {
		return failures.stream().filter(value -> sameRequested(source.document().url(),
				value.requestedUrl())).toList();
	}

	private static boolean sameRequested(URI left, URI right) {
		return canonicalUrl(left).equals(canonicalUrl(right));
	}

	private static Duration retryDelay(ProviderFailure failure) {
		return failure.kind() == FailureKind.RATE_LIMIT && failure.retryAfter() != null
				? failure.retryAfter() : DEFAULT_RETRY_BACKOFF;
	}

	private static boolean fitsDeadline(Instant now, Duration delay, Instant deadline) {
		try {
			return now.plus(delay).isBefore(deadline);
		}
		catch (DateTimeException overflow) {
			return false;
		}
	}

	private static String failureReason(String depth, FailureKind failure) {
		return depth + "_" + failure.name().toLowerCase(java.util.Locale.ROOT);
	}

	private static URI safeUrl(URI value, String name) {
		Objects.requireNonNull(value, name);
		require(value.isAbsolute() && value.getHost() != null
				&& ("http".equalsIgnoreCase(value.getScheme())
						|| "https".equalsIgnoreCase(value.getScheme()))
				&& value.getRawUserInfo() == null,
				name + " must be an absolute HTTP(S) URL without userinfo");
		return value;
	}

	private static final class UrlBindingPolicy {
		private static boolean bound(TargetProfile target, SearchSource source,
				ProviderResult result) {
			if (source.selectionProof() == null
					&& titleNamesAnotherStore(result.title(), target.baseName())) return false;
			String expectedBranch = declaredBranch(target, source);
			if (expectedBranch == null && branchRelation(target, source) == BranchRelation.SAME_BRANCH)
				expectedBranch = target.branchName();
			Set<String> observedBranches = new HashSet<>();
			for (String value : inferredBranchSuffixes(result.title(), target.baseName()))
				observedBranches.add(normalizeBranch(value));
			for (String value : explicitBodyBranchSuffixes(result.text(), target.baseName()))
				observedBranches.add(normalizeBranch(value));
			boolean modelList = source.selectionProof() != null
					&& source.selectionProof().pageKind().equals("MULTI_STORE");
			String alias = source.selectionProof() == null ? null : source.selectionProof().sourceName();
			String address = StoreAddressEvidence.observed(target, alias, result.title(), result.text(),
					source.selectionProof() != null && source.selectionProof().pageKind().equals("MULTI_STORE") ? PageKind.LIST : source.pageKind());
			boolean addressMatch = StoreAddressEvidence.compare(target, address) == StoreAddressEvidence.Comparison.SAME;
			if (!modelList && !addressMatch && (observedBranches.size() > 1 || (expectedBranch != null
					&& !observedBranches.isEmpty()
					&& !observedBranches.contains(normalizeBranch(expectedBranch)))))
				return false;
			if (extractAddressMismatch(target, source, result)) return false;
			String requested = canonicalUrl(source.document().url());
			URI effective = result.finalUrl() == null ? result.returnedUrl() : result.finalUrl();
			if (requested.equals(canonicalUrl(effective))) {
				return true;
			}
			if (!normalizedHost(source.document().url()).equals(normalizedHost(effective))) {
				return false;
			}
			if (result.declaredCanonicalUrl() != null
					&& requested.equals(canonicalUrl(result.declaredCanonicalUrl()))) {
				return true;
			}
			String text = result.searchableText();
			if (!sourceMentionsTarget(target, source, text)) return false;
			String sourceBranch = source.explicitIdentity().branchName();
			String sourceName = source.explicitIdentity().fullName();
			return sourceBranch == null || containsExactPhrase(text, sourceBranch)
					|| (sourceName != null && containsExactPhrase(text, sourceName));
		}

		private static String normalizedHost(URI url) {
			String host = url.getHost().toLowerCase(java.util.Locale.ROOT);
			return host.startsWith("www.") ? host.substring(4) : host;
		}
	}
}
