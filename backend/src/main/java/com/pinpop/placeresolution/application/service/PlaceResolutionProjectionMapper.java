package com.pinpop.placeresolution.application.service;

import java.util.List;

import com.pinpop.extraction.application.port.in.AccessDescriptor;
import com.pinpop.extraction.application.port.in.CaptionAcquisitionHandoff;
import com.pinpop.extraction.application.port.in.InputDescriptor;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.SourceDocument;
import com.pinpop.extraction.application.port.in.SourcePreviewObservation;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionV3Contract;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CandidateRegionMatch;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.CanonicalProvenance;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.EffectiveRegionSource;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.FieldWarningCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.Input;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.PlaceCandidate;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RegionStatus;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.StageOutcome;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.ContextField;
import com.pinpop.placeresolution.application.port.out.context.Evidence;
import com.pinpop.placeresolution.application.port.out.context.PlaceContext;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceObservation;
import com.pinpop.placeresolution.domain.region.EffectiveRegionResolverV1;
import com.pinpop.placeresolution.domain.region.RegionMatchPolicyV1;

/** Lossless mapping from approved dependency ports into this feature's public application model. */
final class PlaceResolutionProjectionMapper {

	private PlaceResolutionProjectionMapper() {
	}

	static Input input(NormalizedInstagramUrl target) {
		return new Input(
				"INSTAGRAM",
				target.normalizedUrl(),
				PlaceCandidateResolutionResponse.InputRouteKind.valueOf(
						target.inputRouteKind().name()));
	}

	static Input input(InputDescriptor source) {
		return new Input(
				source.platform(),
				source.normalizedUrl(),
				PlaceCandidateResolutionResponse.InputRouteKind.valueOf(
						source.inputRouteKind().name()));
	}

	static PlaceCandidateResolutionResponse.Access access(AccessDescriptor source) {
		return new PlaceCandidateResolutionResponse.Access(
				PlaceCandidateResolutionResponse.AccessDecision.valueOf(source.decision().name()),
				source.policyVersion());
	}

	static PlaceCandidateResolutionResponse.SourceDocument document(
			SourceDocument source,
			SourcePreviewObservation sourcePreview) {
		if (source == null) {
			return null;
		}
		var caption = source.caption();
		var channels = source.coverage().channels();
		var provenance = source.provenance();
		String publicProfile = PlaceResolutionV3Contract.SOURCE_PROFILE_VERSION.equals(
				provenance.profileVersion())
						? PlaceResolutionContract.SOURCE_PREVIEW_PROFILE_VERSION
						: provenance.profileVersion();
		return new PlaceCandidateResolutionResponse.SourceDocument(
				source.sourceUrl(),
				source.shortcode(),
				PlaceCandidateResolutionResponse.ResolvedContentType.valueOf(
						source.resolvedContentType().name()),
				new PlaceCandidateResolutionResponse.Caption(
						caption.text(),
						PlaceCandidateResolutionResponse.CaptionStatus.valueOf(
								caption.status().name()),
						caption.omittedReason() == null ? null
								: PlaceCandidateResolutionResponse.ChannelOmittedReason.valueOf(
										caption.omittedReason().name()),
						caption.byteLength()),
				new PlaceCandidateResolutionResponse.Coverage(
						PlaceCandidateResolutionResponse.CoverageOverall.valueOf(
								source.coverage().overall().name()),
						new PlaceCandidateResolutionResponse.CoverageChannels(
								coverageChannel(channels.caption()),
								coverageChannel(channels.body()),
								coverageChannel(channels.visibleText()))),
				new PlaceCandidateResolutionResponse.Provenance(
						provenance.method(),
						provenance.actorId(),
						provenance.configuredBuild(),
						provenance.returnedBuild(),
						publicProfile,
						provenance.collectedAt()),
				publicPreviewUrl(sourcePreview));
	}

	static PlaceCandidateResolutionResponseV3.SourceDocument documentV3(
			SourceDocument source,
			SourcePreviewObservation sourcePreview) {
		if (source == null) {
			return null;
		}
		var caption = source.caption();
		var channels = source.coverage().channels();
		var provenance = source.provenance();
		return new PlaceCandidateResolutionResponseV3.SourceDocument(
				source.sourceUrl(), source.shortcode(),
				PlaceCandidateResolutionResponse.ResolvedContentType.valueOf(
						source.resolvedContentType().name()),
				new PlaceCandidateResolutionResponse.Caption(
						caption.text(),
						PlaceCandidateResolutionResponse.CaptionStatus.valueOf(
								caption.status().name()),
						caption.omittedReason() == null ? null
								: PlaceCandidateResolutionResponse.ChannelOmittedReason.valueOf(
										caption.omittedReason().name()),
						caption.byteLength()),
				new PlaceCandidateResolutionResponse.Coverage(
						PlaceCandidateResolutionResponse.CoverageOverall.valueOf(
								source.coverage().overall().name()),
						new PlaceCandidateResolutionResponse.CoverageChannels(
								coverageChannel(channels.caption()),
								coverageChannel(channels.body()),
								coverageChannel(channels.visibleText()))),
				new PlaceCandidateResolutionResponseV3.Provenance(
						provenance.method(), provenance.actorId(), provenance.configuredBuild(),
						provenance.returnedBuild(), provenance.profileVersion(),
						provenance.collectedAt()),
				publicPreviewUrl(sourcePreview));
	}

	private static String publicPreviewUrl(SourcePreviewObservation sourcePreview) {
		if (sourcePreview == null) {
			return null;
		}
		try {
			return PlaceResolutionContract.requireSourcePreviewUrl(sourcePreview.url());
		}
		catch (IllegalArgumentException providerValueInvalidForPublicContract) {
			return null;
		}
	}

	static StageOutcome<PlaceCandidateResolutionResponse.AcquisitionStatus> acquisition(
			com.pinpop.extraction.application.port.in.AcquisitionOutcome source) {
		return new StageOutcome<>(
				PlaceCandidateResolutionResponse.AcquisitionStatus.valueOf(source.status().name()),
				source.reasonCode(),
				source.retryable(),
				source.warningCodes());
	}

	static StageOutcome<PlaceCandidateResolutionResponse.CleanupStatus> cleanup(
			com.pinpop.extraction.application.port.in.CleanupOutcome source) {
		return new StageOutcome<>(
				PlaceCandidateResolutionResponse.CleanupStatus.valueOf(source.status().name()),
				source.reasonCode(),
				source.retryable(),
				source.warningCodes());
	}

	static PlaceCandidateResolutionResponseV3.Acquisition acquisitionV3(
			com.pinpop.extraction.application.port.in.AcquisitionOutcome source) {
		return new PlaceCandidateResolutionResponseV3.Acquisition(
				PlaceCandidateResolutionResponse.AcquisitionStatus.valueOf(source.status().name()),
				source.reasonCode(), source.retryable(), source.warningCodes());
	}

	static PlaceCandidateResolutionResponseV3.Cleanup cleanupV3(
			com.pinpop.extraction.application.port.in.CleanupOutcome source) {
		return new PlaceCandidateResolutionResponseV3.Cleanup(
				PlaceCandidateResolutionResponse.CleanupStatus.valueOf(source.status().name()),
				source.reasonCode(), source.retryable(), source.warningCodes());
	}

	static Acquired acquired(OpenCaptionAcquisitionResult.Rejected source) {
		return new Acquired(
				input(source.input()),
				access(source.access()),
				document(source.document(), null),
				acquisition(source.acquisition()),
				cleanup(source.cleanup()));
	}

	static Acquired acquired(CaptionAcquisitionHandoff source) {
		return new Acquired(
				input(source.input()),
				access(source.access()),
				document(source.document(), source.sourcePreview()),
				acquisition(source.acquisition()),
				cleanup(source.cleanup()));
	}

	static AcquiredV3 acquiredV3(OpenCaptionAcquisitionResult.Rejected source) {
		return new AcquiredV3(
				input(source.input()), access(source.access()), documentV3(source.document(), null),
				acquisitionV3(source.acquisition()), cleanupV3(source.cleanup()));
	}

	static AcquiredV3 acquiredV3(CaptionAcquisitionHandoff source) {
		return new AcquiredV3(
				input(source.input()), access(source.access()),
				documentV3(source.document(), source.sourcePreview()),
				acquisitionV3(source.acquisition()), cleanupV3(source.cleanup()));
	}

	static StageOutcome<PlaceCandidateResolutionResponse.ContextExtractionStatus> contextStage(
			CollectionContextExtractionResult source) {
		return new StageOutcome<>(
				PlaceCandidateResolutionResponse.ContextExtractionStatus.valueOf(
						source.outcome().status().name()),
				source.outcome().reasonCode(),
				source.outcome().retryable(),
				source.outcome().warningCodes());
	}

	static PlaceCandidateResolutionResponse.CollectionContext collectionContext(
			com.pinpop.placeresolution.application.port.out.context.CollectionContext source) {
		if (source == null) {
			return null;
		}
		return new PlaceCandidateResolutionResponse.CollectionContext(
				field(source.regionText()),
				new PlaceCandidateResolutionResponse.NullableCountField(
						source.declaredPlaceCount().value(),
						evidence(source.declaredPlaceCount().evidence()),
						fieldWarnings(source.declaredPlaceCount().warningCodes())),
				new PlaceCandidateResolutionResponse.NullableBooleanField(
						source.multiPlaceIntent().value(),
						evidence(source.multiPlaceIntent().evidence()),
						List.of()));
	}

	static PlaceCandidateResolutionResponse.NullableStringField field(ContextField source) {
		return new PlaceCandidateResolutionResponse.NullableStringField(
				source.value(), evidence(source.evidence()), fieldWarnings(source.warningCodes()));
	}

	static PlaceCandidateResolutionResponse.EffectiveRegion effectiveRegion(
			EffectiveRegionResolverV1.Resolution source) {
		if (source.effectiveRegion() == null) {
			return null;
		}
		var region = source.effectiveRegion();
		return new PlaceCandidateResolutionResponse.EffectiveRegion(
				EffectiveRegionSource.valueOf(region.source().name()),
				region.displayText(),
				region.canonicalFirstLevel(),
				region.lowerLevelTokens(),
				region.canonicalProvenance() == null ? null
						: CanonicalProvenance.valueOf(region.canonicalProvenance().name()),
				region.policyVersion());
	}

	static RegionStatus regionStatus(EffectiveRegionResolverV1.Resolution source) {
		return RegionStatus.valueOf(source.status().name());
	}

	static PlaceCandidate candidate(
			int placeOrdinal,
			PlaceObservation observation,
			RegionMatchPolicyV1.CandidateRegionMatch regionMatch) {
		return new PlaceCandidate(
				"kc-" + placeOrdinal + "-" + observation.providerRank(),
				observation.providerCode(),
				observation.providerPlaceId(),
				observation.placeName(),
				observation.categoryName(),
				observation.categoryGroupCode(),
				observation.categoryGroupName(),
				observation.phone(),
				observation.addressName(),
				observation.roadAddressName(),
				observation.longitude(),
				observation.latitude(),
				observation.placeUrl().toASCIIString(),
				observation.providerRank(),
				CandidateRegionMatch.valueOf(regionMatch.name()));
	}

	static PlaceFields placeFields(PlaceContext source) {
		return new PlaceFields(
				source.placeContextId(),
				field(source.placeName()),
				field(source.branchHint()),
				field(source.regionHint()),
				field(source.addressHint()),
				field(source.contextHint()));
	}

	static PlaceCandidateResolutionResponseV3.ContextExtraction contextStage(
			SourceContextSnapshot source,
			PlaceCandidateResolutionResponseV3.ContextOrigin origin) {
		var context = source.contextExtraction();
		return new PlaceCandidateResolutionResponseV3.ContextExtraction(
				PlaceCandidateResolutionResponseV3.ContextExtractionStatus.valueOf(
						context.status().name()),
				context.reasonCode(), context.retryable(), context.warningCodes(), origin);
	}

	static PlaceCandidateResolutionResponseV3.SourcePresentation sourcePresentation(
			SourceContextSnapshot source) {
		var presentation = source.sourcePresentation();
		return new PlaceCandidateResolutionResponseV3.SourcePresentation(
				PlaceCandidateResolutionResponseV3.SourcePresentationStatus.valueOf(
						presentation.status().name()),
				presentation.title().value(),
				presentation.tags().stream().map(tag ->
						new PlaceCandidateResolutionResponseV3.SourceTag(
								PlaceCandidateResolutionResponseV3.SourceTagType.valueOf(
										tag.type().name()),
								tag.text())).toList());
	}

	static com.pinpop.placeresolution.application.port.out.context.CollectionContext
			collectionContext(SourceContextSnapshot.Collection source, String caption) {
		ContextField region = contextField(source.regionText(), caption);
		var count = source.declaredPlaceCount();
		com.pinpop.placeresolution.application.port.out.context.CollectionContext.DeclaredCount
				declared = count.value() == null
						? (count.warningCodes().isEmpty()
								? com.pinpop.placeresolution.application.port.out.context.CollectionContext
										.DeclaredCount.absent()
								: com.pinpop.placeresolution.application.port.out.context.CollectionContext
										.DeclaredCount.mismatched())
						: new com.pinpop.placeresolution.application.port.out.context.CollectionContext
								.DeclaredCount(count.value(), evidence(count.evidenceRef(), caption),
										count.warningCodes());
		return com.pinpop.placeresolution.application.port.out.context.CollectionContext.of(
				region, declared);
	}

	static List<PlaceContext> placeContexts(SourceContextSnapshot source, String caption) {
		return source.placeContexts().stream().map(place -> {
			var identity = place.identityContext();
			return new PlaceContext(
					place.placeContextId(),
					contextField(identity.placeName(), caption),
					contextField(identity.branchHint(), caption),
					contextField(identity.regionHint(), caption),
					contextField(identity.addressHint(), caption),
					contextField(identity.contextHint(), caption));
		}).toList();
	}

	private static ContextField contextField(SourceContextField source, String caption) {
		if (source.value() != null) {
			return new ContextField(
					source.value(), evidence(source.evidenceRef(), caption), source.warningCodes());
		}
		return source.hasMismatch() ? ContextField.mismatched() : ContextField.absent();
	}

	private static Evidence evidence(CaptionEvidenceRef source, String caption) {
		if (source == null) {
			return null;
		}
		int start = caption.offsetByCodePoints(0, source.startCodePoint());
		int end = caption.offsetByCodePoints(0, source.endCodePoint());
		return new Evidence(
				com.pinpop.placeresolution.application.port.out.context.EvidenceChannel.CAPTION,
				caption.substring(start, end), source.startCodePoint(), source.endCodePoint());
	}

	private static PlaceCandidateResolutionResponse.CoverageChannel coverageChannel(
			com.pinpop.extraction.application.port.in.CoverageChannel source) {
		return new PlaceCandidateResolutionResponse.CoverageChannel(
				PlaceCandidateResolutionResponse.CaptionStatus.valueOf(source.status().name()),
				source.omittedReason() == null ? null
						: PlaceCandidateResolutionResponse.ChannelOmittedReason.valueOf(
								source.omittedReason().name()));
	}

	private static PlaceCandidateResolutionResponse.Evidence evidence(Evidence source) {
		if (source == null) {
			return null;
		}
		return new PlaceCandidateResolutionResponse.Evidence(
				PlaceCandidateResolutionResponse.EvidenceChannel.CAPTION,
				source.quote(), source.startCodePoint(), source.endCodePoint());
	}

	private static List<FieldWarningCode> fieldWarnings(List<String> warnings) {
		return warnings.stream().map(FieldWarningCode::valueOf).toList();
	}

	record Acquired(
			Input input,
			PlaceCandidateResolutionResponse.Access access,
			PlaceCandidateResolutionResponse.SourceDocument document,
			StageOutcome<PlaceCandidateResolutionResponse.AcquisitionStatus> acquisition,
			StageOutcome<PlaceCandidateResolutionResponse.CleanupStatus> cleanup) {
	}

	record AcquiredV3(
			Input input,
			PlaceCandidateResolutionResponse.Access access,
			PlaceCandidateResolutionResponseV3.SourceDocument document,
			PlaceCandidateResolutionResponseV3.Acquisition acquisition,
			PlaceCandidateResolutionResponseV3.Cleanup cleanup) {
	}

	record PlaceFields(
			String placeContextId,
			PlaceCandidateResolutionResponse.NullableStringField placeName,
			PlaceCandidateResolutionResponse.NullableStringField branchHint,
			PlaceCandidateResolutionResponse.NullableStringField regionHint,
			PlaceCandidateResolutionResponse.NullableStringField addressHint,
			PlaceCandidateResolutionResponse.NullableStringField contextHint) {
	}
}
