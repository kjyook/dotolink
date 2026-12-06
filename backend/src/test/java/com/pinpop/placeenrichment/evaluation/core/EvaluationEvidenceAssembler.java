package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Builds the common corpus while keeping A citation acquisition outside candidate-A cost. */
public final class EvaluationEvidenceAssembler {
	public static final String VERSION = "common-evidence-assembler.v2";

	public EvidenceCorpus assemble(List<SourceDocument> common,
			List<SourceDocument> armB, List<SourceDocument> armC,
			List<CitationExtraction> citationExtractions) {
		Objects.requireNonNull(common, "common");
		Objects.requireNonNull(armB, "armB");
		Objects.requireNonNull(armC, "armC");
		Objects.requireNonNull(citationExtractions, "citationExtractions");
		if (citationExtractions.stream().anyMatch(value -> !value.succeeded())) {
			return new EvidenceCorpus(false, List.of(), "A_CITATION_EXTRACT_FAILED");
		}
		List<SourceDocument> all = new ArrayList<>();
		all.addAll(common);
		all.addAll(armB);
		all.addAll(armC);
		citationExtractions.forEach(value -> all.add(value.document()));
		if (all.isEmpty()) {
			return new EvidenceCorpus(false, List.of(), "NO_COMMON_EVIDENCE");
		}

		List<SourceDocument> ordered = all.stream()
				.sorted(Comparator.comparingInt(SourceDocument::providerOrder)
						.thenComparing(SourceDocument::sourceId)).toList();
		int[] parents = new int[ordered.size()];
		Map<String, Integer> byUrl = new LinkedHashMap<>();
		Map<String, Integer> byBody = new LinkedHashMap<>();
		for (int index = 0; index < ordered.size(); index++) {
			parents[index] = index;
			SourceDocument source = ordered.get(index);
			String url = EvaluationSourceSelector.canonicalUrl(source.url());
			String body = EvaluationSourceSelector.bodyDigest(source);
			Integer sameUrl = byUrl.putIfAbsent(url, index);
			Integer sameBody = body == null ? null : byBody.putIfAbsent(body, index);
			if (sameUrl != null) {
				union(parents, index, sameUrl);
			}
			if (body != null && sameBody != null) {
				union(parents, index, sameBody);
			}
		}

		Map<Integer, Group> groups = new LinkedHashMap<>();
		for (int index = 0; index < ordered.size(); index++) {
			groups.computeIfAbsent(find(parents, index), ignored -> new Group())
					.accept(ordered.get(index));
		}

		List<EvidenceDocument> documents = new ArrayList<>();
		int ordinal = 1;
		for (Group group : groups.values()) {
			String mergedText = group.mergedText();
			if (bytes(mergedText) > INPUT_BYTE_CAP) {
				return new EvidenceCorpus(false, List.of(), "EVIDENCE_INPUT_LIMIT");
			}
			documents.add(new EvidenceDocument("evidence-" + ordinal++,
					group.representative.title(), mergedText,
					group.representative.publishedDate(), group.aliases));
		}
		return new EvidenceCorpus(true, documents, null);
	}

	private static int find(int[] parents, int value) {
		if (parents[value] != value) {
			parents[value] = find(parents, parents[value]);
		}
		return parents[value];
	}

	private static void union(int[] parents, int left, int right) {
		int leftRoot = find(parents, left);
		int rightRoot = find(parents, right);
		if (leftRoot != rightRoot) {
			int first = Math.min(leftRoot, rightRoot);
			int second = Math.max(leftRoot, rightRoot);
			parents[second] = first;
		}
	}

	public record CitationExtraction(String citationSourceId, boolean succeeded,
			SourceDocument document) {
		public CitationExtraction {
			citationSourceId = token(citationSourceId, "citationSourceId", 96);
			require(succeeded == (document != null),
					"citation extraction state and document disagree");
			if (succeeded) {
				require(document.sourceId().equals(citationSourceId),
						"citation extraction must preserve its source ID");
			}
		}
	}

	private static final class Group {
		private SourceDocument representative;
		private final LinkedHashSet<String> aliases = new LinkedHashSet<>();
		private final List<String> contentBlocks = new ArrayList<>();

		private void accept(SourceDocument source) {
			this.aliases.add(source.sourceId());
			this.preserve(source.searchableText());
			if (this.representative == null
					|| bytes(source.text()) > bytes(this.representative.text())
					|| bytes(source.text()) == bytes(this.representative.text())
							&& bytes(source.title()) > bytes(this.representative.title())) {
				this.representative = source;
			}
		}

		private void preserve(String sourceContent) {
			String block = sourceContent.strip();
			if (this.contentBlocks.stream().anyMatch(existing -> existing.contains(block))) {
				return;
			}
			this.contentBlocks.removeIf(block::contains);
			this.contentBlocks.add(block);
		}

		private String mergedText() {
			return String.join("\n\n", this.contentBlocks);
		}
	}
}
