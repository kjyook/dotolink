package com.pinpop.extraction.bootstrap;

import java.util.List;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.ProviderPreflight;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.application.service.CaptionAcquisitionPreflight;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;

/**
 * Evaluates every local prerequisite in the approved order before either provider can be called.
 * The Gemini stage is the model inference readiness check; its Ready session is pinned into the
 * request-local context so the later invocation runs on the configuration this preflight saw.
 */
public final class ConfiguredProviderPreflight implements ProviderPreflight {

	private final CaptionAcquisitionPreflight captionPreflight;
	private final CheckModelInferenceReadinessUseCase modelInferenceReadiness;

	public ConfiguredProviderPreflight(
			ExtractionProviderProperties properties,
			CheckModelInferenceReadinessUseCase modelInferenceReadiness) {
		this(new ConfiguredCaptionAcquisitionPreflight(properties), modelInferenceReadiness);
	}

	public ConfiguredProviderPreflight(
			CaptionAcquisitionPreflight captionPreflight,
			CheckModelInferenceReadinessUseCase modelInferenceReadiness) {
		if (captionPreflight == null || modelInferenceReadiness == null) {
			throw new IllegalArgumentException("combined provider preflight dependencies must be present");
		}
		this.captionPreflight = captionPreflight;
		this.modelInferenceReadiness = modelInferenceReadiness;
	}

	@Override
	public ProviderPreflightResult evaluate() {
		Resolution resolution = resolve();
		return resolution.rejected() == null
				? new ProviderPreflightResult.Ready(
						resolution.captionContext(),
						new ModelInferenceExecutionContext(resolution.session()))
				: resolution.rejected();
	}

	private Resolution resolve() {
		CaptionAcquisitionPreflight.Result captionReadiness = this.captionPreflight.evaluate();
		if (captionReadiness instanceof CaptionAcquisitionPreflight.Rejected rejected) {
			return Resolution.rejected(new ProviderPreflightResult.Rejected(
					rejected.acquisition(),
					rejected.cleanup(),
					new ExtractionOutcome(
							ExtractionStatus.NOT_STARTED, null, false, List.of())));
		}

		/*
		 * The capability distinguishes a deliberate off switch from an unusable setting, and the
		 * legacy rejection codes made the same distinction, so each maps 1:1 and the rejection
		 * order stays exactly where the deleted Gemini property checks sat.
		 */
		return switch (this.modelInferenceReadiness.check()) {
			case ModelInferenceReadiness.Ready ready -> Resolution.ready(
					((CaptionAcquisitionPreflight.Ready) captionReadiness).context(),
					ready.session());
			case ModelInferenceReadiness.NotReady notReady -> Resolution.rejected(
					switch (notReady.reason()) {
						case DISABLED -> extractionDisabled("PROVIDER_DISABLED");
						case MISCONFIGURED -> extractionDisabled("MISSING_CONFIGURATION");
					});
		};
	}

	private record Resolution(
			com.pinpop.extraction.application.port.out.CaptionAcquisition.Context captionContext,
			ModelInferenceSession session,
			ProviderPreflightResult.Rejected rejected) {

		private static Resolution ready(
				com.pinpop.extraction.application.port.out.CaptionAcquisition.Context captionContext,
				ModelInferenceSession session) {
			return new Resolution(captionContext, session, null);
		}

		private static Resolution rejected(ProviderPreflightResult.Rejected rejected) {
			return new Resolution(null, null, rejected);
		}
	}

	private static ProviderPreflightResult.Rejected extractionDisabled(String reasonCode) {
		return new ProviderPreflightResult.Rejected(
				new AcquisitionOutcome(AcquisitionStatus.NOT_STARTED, null, false, List.of()),
				new CleanupOutcome(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				new ExtractionOutcome(ExtractionStatus.DISABLED, reasonCode, false, List.of()));
	}
}
