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
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV3;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV3;

/** Binds the provider-neutral context port to the shared structured-inference capability. */
public final class ModelInferenceSourceEntryBridge
		implements SourceContextExtraction {

	private final RunStructuredPromptUseCase runStructuredPrompt;

	private final SourceContextProfileV3 sourceProfileMaterials;

	private final StructuredPromptProfile sourcePromptProfile;

	private final SourceContextMapperV3 sourceMapper;
    private final RunStructuredPromptCommand.RecoveryPolicy recoveryPolicy;

	public ModelInferenceSourceEntryBridge(RunStructuredPromptUseCase runStructuredPrompt) {
        this(runStructuredPrompt, RunStructuredPromptCommand.RecoveryPolicy.NONE);
    }

    public ModelInferenceSourceEntryBridge(RunStructuredPromptUseCase runStructuredPrompt,
            RunStructuredPromptCommand.RecoveryPolicy recoveryPolicy) {
        this.recoveryPolicy = Objects.requireNonNull(recoveryPolicy);
		this.runStructuredPrompt = Objects.requireNonNull(
				runStructuredPrompt, "runStructuredPrompt");
		this.sourceProfileMaterials = new SourceContextProfileV3();
		this.sourcePromptProfile = new StructuredPromptProfile(
				this.sourceProfileMaterials.profileVersion(),
				this.sourceProfileMaterials.profileVersion(),
				this.sourceProfileMaterials.modelId(),
				this.sourceProfileMaterials.systemInstruction(),
				this.sourceProfileMaterials.responseSchemaJson(),
				this.sourceProfileMaterials.maxOutputBytes());
		this.sourceMapper = new SourceContextMapperV3();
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
								command.remainingRequestBudget(), SourceContextProtocolV3.DEADLINE),
						command.cancellation()::isCancelled,
						command.admissionLease(), SourceContextInvocationEvidence.observer(command, this.recoveryPolicy != RunStructuredPromptCommand.RecoveryPolicy.NONE),
						command.diagnostics().diagnosticId(), this.recoveryPolicy,
                        this.recoveryPolicy == RunStructuredPromptCommand.RecoveryPolicy.NONE ? null
                                : new RunStructuredPromptCommand.OutputArrayLimit("places", 10),
                        ordinal -> observeDispatch(command,java.util.OptionalInt.of(ordinal))));
        if(result.observation().callCount()==0)observeDispatch(command,java.util.OptionalInt.empty());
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

    private static void observeDispatch(CollectionContextExtractionCommand command,java.util.OptionalInt ordinal) {
        try {command.modelDispatchObserver().accept(ordinal);}catch(RuntimeException ignored) { /* Observation has no provider authority. */ }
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
