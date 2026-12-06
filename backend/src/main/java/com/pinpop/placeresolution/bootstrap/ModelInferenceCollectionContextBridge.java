package com.pinpop.placeresolution.bootstrap;

import java.time.Duration;

import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import java.util.Objects;

import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptInput;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionCommand;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionFailure;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.service.ModelInferenceContext;
import com.pinpop.placeresolution.infrastructure.context.CollectionContextMapper;
import com.pinpop.placeresolution.infrastructure.context.CollectionContextProfile;
import com.pinpop.placeresolution.infrastructure.context.CollectionContextProtocol;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV2;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV2;

/** Binds the provider-neutral context port to the shared structured-inference capability. */
public final class ModelInferenceCollectionContextBridge
		implements CollectionContextExtraction, SourceContextExtraction {

	private final RunStructuredPromptUseCase runStructuredPrompt;

	private final CollectionContextProfile profileMaterials;

	private final StructuredPromptProfile promptProfile;

	private final CollectionContextMapper mapper;

	private final SourceContextProfileV2 sourceProfileMaterials;

	private final StructuredPromptProfile sourcePromptProfile;

	private final SourceContextMapperV2 sourceMapper;

	public ModelInferenceCollectionContextBridge(RunStructuredPromptUseCase runStructuredPrompt) {
		this.runStructuredPrompt = Objects.requireNonNull(
				runStructuredPrompt, "runStructuredPrompt");
		this.profileMaterials = new CollectionContextProfile();
		this.promptProfile = new StructuredPromptProfile(
				this.profileMaterials.profileVersion(),
				this.profileMaterials.profileVersion(),
				this.profileMaterials.modelId(),
				this.profileMaterials.systemInstruction(),
				this.profileMaterials.responseSchemaJson(),
				this.profileMaterials.maxOutputBytes());
		this.mapper = new CollectionContextMapper();
		this.sourceProfileMaterials = new SourceContextProfileV2();
		this.sourcePromptProfile = new StructuredPromptProfile(
				this.sourceProfileMaterials.profileVersion(),
				this.sourceProfileMaterials.profileVersion(),
				this.sourceProfileMaterials.modelId(),
				this.sourceProfileMaterials.systemInstruction(),
				this.sourceProfileMaterials.responseSchemaJson(),
				this.sourceProfileMaterials.maxOutputBytes());
		this.sourceMapper = new SourceContextMapperV2();
	}

	@Override
	public SourceContextExtractionResult extractSourceContext(
			CollectionContextExtractionCommand command) {
		Objects.requireNonNull(command, "command");
		if (!(command.context() instanceof ModelInferenceContext inferenceContext)) {
			throw new IllegalArgumentException(
					"source context extraction requires a model inference context");
		}
		RunStructuredPromptResult result = this.runStructuredPrompt.run(
				new RunStructuredPromptCommand(
						command.requestId(),
						inferenceContext.session(),
						this.sourcePromptProfile,
						new StructuredPromptInput(
								this.sourceProfileMaterials.frameCaption(command.boundedCaption())),
						effectiveBudget(
								command.remainingRequestBudget(), SourceContextProtocolV2.DEADLINE),
						command.cancellation()::isCancelled,
						command.admissionLease(), SourceContextInvocationEvidence.observer(command),
						command.diagnostics().diagnosticId()));
		SourceContextInvocationEvidence.returned(command, result);
        command.diagnostics().modelCompleted(result.observation().outcome().name());
		if (result instanceof RunStructuredPromptResult.Succeeded succeeded) {
			var decisions = new java.util.ArrayList<PlaceExtractionDiagnostics.Decision>();
			try {
				var mapped = this.sourceMapper.validate(succeeded.json(), command.boundedCaption(),
						this.sourceProfileMaterials.extraction(), command.diagnostics().enabled() ? decisions::add : decision -> { });
				command.diagnostics().mapping(mapped.outcome().status().name(), mapped.snapshot(), decisions, null);
				return mapped;
			}
			catch (RuntimeException failure) {
				command.diagnostics().mapping("INVALID_OUTPUT", null, decisions, PlaceExtractionDiagnostics.Omission.MAPPING_FAILED);
				throw failure;
			}
		}
		command.diagnostics().mapping("NOT_RUN", null, java.util.List.of(), PlaceExtractionDiagnostics.Omission.MODEL_STAGE_FAILED);
		return SourceContextExtractionResult.failed(
				failure((RunStructuredPromptResult.Failed) result));
	}

	@Override
	public CollectionContextExtractionResult extract(CollectionContextExtractionCommand command) {
		Objects.requireNonNull(command, "command");
		if (!(command.context() instanceof ModelInferenceContext inferenceContext)) {
			throw new IllegalArgumentException(
					"collection context extraction requires a model inference context");
		}
		RunStructuredPromptResult result = this.runStructuredPrompt.run(
				new RunStructuredPromptCommand(
						command.requestId(),
						inferenceContext.session(),
						this.promptProfile,
						new StructuredPromptInput(
								this.profileMaterials.frameCaption(command.boundedCaption())),
						effectiveBudget(command.remainingRequestBudget()),
						command.cancellation()::isCancelled,
						command.admissionLease()));
		if (result instanceof RunStructuredPromptResult.Succeeded succeeded) {
			return this.mapper.validate(succeeded.json(), command.boundedCaption());
		}
		return CollectionContextExtractionResult.failed(
				failure((RunStructuredPromptResult.Failed) result));
	}

	private static ContextExtractionFailure failure(RunStructuredPromptResult.Failed failed) {
		ModelInferenceFailureReason reason = failed.reason();
		return switch (reason) {
			case DISABLED -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.DISABLED);
			case MISCONFIGURED -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.MISCONFIGURED);
			case TIMED_OUT -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.TIMED_OUT);
			case RATE_LIMITED -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.RATE_LIMITED);
			case SAFETY_BLOCKED -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.SAFETY_BLOCKED);
			case INVALID_OUTPUT -> new ContextExtractionFailure(
					ContextExtractionFailure.Reason.INVALID_OUTPUT,
					failed.providerReasonCode());
			case RESPONSE_TOO_LARGE -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.RESPONSE_TOO_LARGE);
			case TRANSPORT_FAILED -> new ContextExtractionFailure(
					ContextExtractionFailure.Reason.TRANSPORT_FAILED,
                    failed.observation().callCount()==0 && failed.providerReasonCode()==null
                            ? com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes.UPSTREAM_UNAVAILABLE
                            : failed.providerReasonCode());
			case CANCELLED -> ContextExtractionFailure.of(
					ContextExtractionFailure.Reason.CANCELLED);
		};
	}

	private static Duration effectiveBudget(Duration remainingRequestBudget) {
		return effectiveBudget(remainingRequestBudget, CollectionContextProtocol.DEADLINE);
	}

	private static Duration effectiveBudget(Duration remainingRequestBudget, Duration deadline) {
		return remainingRequestBudget.compareTo(deadline) < 0
				? remainingRequestBudget
				: deadline;
	}
}
