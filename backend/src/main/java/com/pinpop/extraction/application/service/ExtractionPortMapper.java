package com.pinpop.extraction.application.service;

import java.util.List;

/** Maps outbound provider observations into the public inbound use-case result contract. */
final class ExtractionPortMapper {

	private ExtractionPortMapper() {
	}

	static com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target(
			com.pinpop.extraction.application.port.in.NormalizedInstagramUrl source) {
		return new com.pinpop.extraction.application.port.out.NormalizedInstagramUrl(
				source.normalizedUrl(),
				source.host(),
				com.pinpop.extraction.application.port.out.InputRouteKind.valueOf(
						source.inputRouteKind().name()),
				source.shortcode());
	}

	static com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile profile(
			com.pinpop.extraction.application.port.in.CaptionAcquisitionProfile source) {
		return com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile.valueOf(
				source.name());
	}

	static com.pinpop.extraction.application.port.in.AccessDescriptor access(
			com.pinpop.extraction.application.port.out.AccessDescriptor source) {
		return new com.pinpop.extraction.application.port.in.AccessDescriptor(
				com.pinpop.extraction.application.port.in.AccessDecision.valueOf(
						source.decision().name()),
				source.policyVersion());
	}

	static com.pinpop.extraction.application.port.in.AcquisitionOutcome acquisition(
			com.pinpop.extraction.application.port.out.AcquisitionOutcome source) {
		return new com.pinpop.extraction.application.port.in.AcquisitionOutcome(
				com.pinpop.extraction.application.port.in.AcquisitionStatus.valueOf(
						source.status().name()),
				source.reasonCode(),
				source.retryable(),
				source.warningCodes());
	}

	static com.pinpop.extraction.application.port.in.CleanupOutcome cleanup(
			com.pinpop.extraction.application.port.out.CleanupOutcome source) {
		return new com.pinpop.extraction.application.port.in.CleanupOutcome(
				com.pinpop.extraction.application.port.in.CleanupStatus.valueOf(
						source.status().name()),
				source.reasonCode(),
				source.retryable(),
				source.warningCodes());
	}

	static com.pinpop.extraction.application.port.in.ExtractionOutcome extraction(
			com.pinpop.extraction.application.port.out.ExtractionOutcome source) {
		return new com.pinpop.extraction.application.port.in.ExtractionOutcome(
				com.pinpop.extraction.application.port.in.ExtractionStatus.valueOf(
						source.status().name()),
				source.reasonCode(),
				source.retryable(),
				source.warningCodes());
	}

	static com.pinpop.extraction.application.port.in.SourceDocument document(
			com.pinpop.extraction.application.port.out.SourceDocument source) {
		if (source == null) {
			return null;
		}
		return new com.pinpop.extraction.application.port.in.SourceDocument(
				source.sourceUrl(),
				source.shortcode(),
				com.pinpop.extraction.application.port.in.ResolvedContentType.valueOf(
						source.resolvedContentType().name()),
				caption(source.caption()),
				coverage(source.coverage()),
				provenance(source.provenance()));
	}

	static com.pinpop.extraction.application.port.in.SourcePreviewObservation sourcePreview(
			com.pinpop.extraction.application.port.out.SourcePreviewObservation source) {
		if (source == null) {
			return null;
		}
		return new com.pinpop.extraction.application.port.in.SourcePreviewObservation(
				source.url(), source.collectedAt());
	}

	static List<com.pinpop.extraction.application.port.in.PlaceCandidate> places(
			List<com.pinpop.extraction.application.port.out.PlaceCandidate> sources) {
		return sources.stream().map(ExtractionPortMapper::place).toList();
	}

	private static com.pinpop.extraction.application.port.in.Caption caption(
			com.pinpop.extraction.application.port.out.Caption source) {
		return new com.pinpop.extraction.application.port.in.Caption(
				source.text(),
				com.pinpop.extraction.application.port.in.CaptionStatus.valueOf(
						source.status().name()),
				source.omittedReason() == null
						? null
						: com.pinpop.extraction.application.port.in.ChannelOmittedReason.valueOf(
								source.omittedReason().name()),
				source.byteLength());
	}

	private static com.pinpop.extraction.application.port.in.Coverage coverage(
			com.pinpop.extraction.application.port.out.Coverage source) {
		return new com.pinpop.extraction.application.port.in.Coverage(
				com.pinpop.extraction.application.port.in.CoverageOverall.valueOf(
						source.overall().name()),
				new com.pinpop.extraction.application.port.in.CoverageChannels(
						coverageChannel(source.channels().caption()),
						coverageChannel(source.channels().body()),
						coverageChannel(source.channels().visibleText())));
	}

	private static com.pinpop.extraction.application.port.in.CoverageChannel coverageChannel(
			com.pinpop.extraction.application.port.out.CoverageChannel source) {
		return new com.pinpop.extraction.application.port.in.CoverageChannel(
				com.pinpop.extraction.application.port.in.CaptionStatus.valueOf(
						source.status().name()),
				source.omittedReason() == null
						? null
						: com.pinpop.extraction.application.port.in.ChannelOmittedReason.valueOf(
								source.omittedReason().name()));
	}

	private static com.pinpop.extraction.application.port.in.Provenance provenance(
			com.pinpop.extraction.application.port.out.Provenance source) {
		return new com.pinpop.extraction.application.port.in.Provenance(
				source.method(),
				source.actorId(),
				source.configuredBuild(),
				source.returnedBuild(),
				source.profileVersion(),
				source.collectedAt());
	}

	private static com.pinpop.extraction.application.port.in.PlaceCandidate place(
			com.pinpop.extraction.application.port.out.PlaceCandidate source) {
		return new com.pinpop.extraction.application.port.in.PlaceCandidate(
				source.candidateId(),
				field(source.placeName()),
				field(source.address()),
				field(source.businessHours()),
				field(source.description()));
	}

	private static com.pinpop.extraction.application.port.in.CandidateField field(
			com.pinpop.extraction.application.port.out.CandidateField source) {
		return new com.pinpop.extraction.application.port.in.CandidateField(
				source.value(), evidence(source.evidence()), source.warningCodes());
	}

	private static com.pinpop.extraction.application.port.in.Evidence evidence(
			com.pinpop.extraction.application.port.out.Evidence source) {
		if (source == null) {
			return null;
		}
		return new com.pinpop.extraction.application.port.in.Evidence(
				com.pinpop.extraction.application.port.in.EvidenceChannel.valueOf(
						source.channel().name()),
				source.quote(),
				source.startCodePoint(),
				source.endCodePoint());
	}
}
