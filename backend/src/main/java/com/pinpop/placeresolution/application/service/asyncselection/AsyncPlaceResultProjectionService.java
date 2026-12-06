package com.pinpop.placeresolution.application.service.asyncselection;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionResolution;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionResolver;

/** Application boundary that verifies and projects an immutable source-context reference. */
public final class AsyncPlaceResultProjectionService implements ProjectAsyncPlaceResultUseCase {

	private static final long RESOLUTION_BUDGET_MILLIS = 750;
	private final AsyncSourceContextProjectionResolver resolver;

	public AsyncPlaceResultProjectionService(AsyncSourceContextProjectionResolver resolver) {
		this.resolver = Objects.requireNonNull(resolver, "resolver");
	}

	@Override
	public Result project(Command command) {
		Objects.requireNonNull(command, "command");
		var identity = command.snapshotIdentity();
		List<String> placeIds = command.selection().places().stream()
				.map(PreparedAsyncPlaceCandidateResolution.Place::placeContextId).toList();
		AsyncSourceContextProjectionResolution resolution = this.resolver.resolve(
				new AsyncSourceContextProjectionQuery(identity.snapshotId(),
						identity.sourceContentSha256(), identity.extractionContractSha256(),
						identity.extractionOutputSha256(), placeIds),
				RESOLUTION_BUDGET_MILLIS);
		if (resolution instanceof AsyncSourceContextProjectionResolution.TemporarilyUnavailable) {
			return new TemporarilyUnavailable();
		}
		if (!(resolution instanceof AsyncSourceContextProjectionResolution.Resolved resolved)
				|| !identity.snapshotId().equals(resolved.snapshotId())
				|| !matchingNames(command.selection(), resolved.captionPlaceNames())) {
			return new Invalid();
		}
		var source = command.selection().source();
		var projectedSelection = new PreparedAsyncPlaceCandidateResolution.Selection(
				new PreparedAsyncPlaceCandidateResolution.Source(source.platform(),
						source.normalizedUrl(), source.resolvedContentType(),
						source.previewImageUrl(), resolved.title(), resolved.tags()),
				command.selection().places());
		var reference = new PreparedAsyncPlaceCandidateResolution.SnapshotReference(
				identity.snapshotId(), identity.sourceContentSha256(),
				identity.extractionContractSha256(), identity.extractionOutputSha256(),
				resolved.canonicalOutputJson(), identity.providerSnapshotObservedAt());
		return new Projected(projectedSelection, reference);
	}

	private static boolean matchingNames(
			PreparedAsyncPlaceCandidateResolution.Selection selection,
			Map<String, String> expected) {
		if (expected.size() != selection.places().size()) return false;
		for (var place : selection.places()) {
			if (!place.captionPlaceName().equals(expected.get(place.placeContextId()))) return false;
		}
		return true;
	}
}
