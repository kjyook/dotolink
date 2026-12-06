package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Up to two map blocks plus three web sources; never a provider-call batch. */
public record MapFirstEvidenceSet(TargetProfile target, KakaoMapEvidence.Capture map,
		List<SourceAcquisition> sources) {
	public MapFirstEvidenceSet {
		sources = List.copyOf(sources);
        require(map != null || sources.stream().noneMatch(source -> isMap(source.source().document().sourceId())), "missing map evidence");
		require(sources.size() <= 2 + SELECTED_SOURCE_CAP, "evidence set cap exceeded");
		require(sources.stream().map(source -> source.source().document().sourceId()).distinct().count()
				== sources.size(), "duplicate map/web source ID");
	}
	public static MapFirstEvidenceSet of(TargetProfile target, KakaoMapEvidence.Capture map,
			List<SourceAcquisition> web) {
		require(web.size() <= SELECTED_SOURCE_CAP, "web evidence exceeds Select3");
		List<SourceAcquisition> views = new ArrayList<>();
		var binding = new MapFirstSelectionRecovery.Proof(target.target().name(), target.branchName(),
				target.branchName() == null ? BranchRelation.TARGET_BRANCH_UNSPECIFIED : BranchRelation.SAME_BRANCH,
				"SINGLE_STORE", List.of(), "exact_requested_kakao_place_id");
		for (SourceDocument document : map.sources()) views.add(view(new SearchSource(document, PageKind.DETAIL,
				SourceTier.OTHER, map.coverage(), ExplicitIdentity.none(), Map.of(), binding), EvidenceLayerKind.EXTRACT));
		views.addAll(web);
		return new MapFirstEvidenceSet(target, map, views);
	}
    public static MapFirstEvidenceSet webOnly(TargetProfile target, List<SourceAcquisition> sources) {
        require(sources.size() <= SELECTED_SOURCE_CAP && sources.stream().noneMatch(source -> isMap(source.source().document().sourceId())),
            "invalid neutral web evidence");
        return new MapFirstEvidenceSet(target, null, sources);
    }
	public static SourceAcquisition snippet(SearchSource source) { return view(source, EvidenceLayerKind.SEARCH); }
	private static SourceAcquisition view(SearchSource source, EvidenceLayerKind kind) {
		SourceDocument document = source.document();
		LayeredEvidence evidence = new LayeredEvidence(document.sourceId(), document.url(), List.of(
				new EvidenceLayer(kind, document.title(), document.text(), document.publishedDate(),
						source.searchCoverage())), false);
		return new SourceAcquisition(source, kind == EvidenceLayerKind.EXTRACT
				? SourceAcquisitionOutcome.EXTRACT_USABLE : SourceAcquisitionOutcome.SEARCH_ONLY_USABLE,
				source.searchCoverage(), "policy_evidence_view", List.of(), evidence);
	}
	public boolean targetEligible(SourceAcquisition source) {
		return source.coverage() != SourceCoverage.BLOCKED && source.evidence() != null
				&& (isMap(source.source().document().sourceId()) || effectiveBranchRelation(target, source).targetFactEligible());
	}
	public boolean permits(Field field, EvidenceLocator locator) {
		SourceAcquisition source = sources.stream().filter(value -> value.source().document().sourceId()
				.equals(locator.sourceId())).findFirst().orElse(null);
		return source != null && targetEligible(source) && source.evidence().containsQuote(locator.quote())
				&& (!isMap(locator.sourceId()) || map.supports(field, locator));
	}
	public String observedBranch(SourceAcquisition source) {
		return isMap(source.source().document().sourceId()) ? target.branchName()
				: effectiveBranchRelation(target, source) == BranchRelation.SAME_ADDRESS ? target.branchName()
				: MapFirstEvidence.observedBranch(target, source);
	}
	public List<LayeredEvidence> usableEvidence() {
		return sources.stream().map(diagnosticInput -> diagnosticInput.evidence()).filter(diagnosticInput -> java.util.Objects.nonNull(diagnosticInput)).toList();
	}
	public static boolean isMap(String sourceId) {
		return Set.of(KakaoMapEvidence.BASIC_SOURCE, KakaoMapEvidence.REVIEW_SOURCE).contains(sourceId);
	}
	@Override public String toString() { return "EvidenceSet[sourceCount=" + sources.size() + ", <redacted>]"; }
}
