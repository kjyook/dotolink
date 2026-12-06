package com.pinpop.petcompanion.bootstrap;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.in.StructuredPromptProfile;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.petcompanion.api.PetCompanionController;
import com.pinpop.petcompanion.application.port.in.PetInterpretationUseCase;
import com.pinpop.petcompanion.application.service.PetIntentInterpreter;
import com.pinpop.petcompanion.application.service.PetInterpretationService;
import com.pinpop.petcompanion.infrastructure.JacksonPetModelOutputReader;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Pet AI interpretation composition. The use case is always present so both routes answer; its gate needs
 * {@code pinpop.myhome.enabled}, {@code pinpop.pet.interpretation.enabled}, {@code pinpop.paid-extraction.enabled},
 * model readiness and a ready {@link PetAcornUseCase} bean, which only the pet ledger work registers. The ledger is
 * looked up lazily per request, so this configuration never fails startup and never touches the database itself.
 */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class PetCompanionConfiguration {
    static final String MODEL_ID = "gemini-3.5-flash-lite";

    @Bean
    @ConditionalOnProperty(name = {"pinpop.auth.enabled", "pinpop.auth.serving-enabled", "PINPOP_NATIVE_AUTH_ENABLED"}, havingValue = "true")
    PetCompanionController petCompanionController(ObjectProvider<PetInterpretationUseCase> useCases) {
        return new PetCompanionController(useCases, principal -> principal instanceof RequestPrincipal user ? user.userId() : null,
            Clock.systemUTC());
    }

    @Bean
    PetInterpretationUseCase petInterpretationUseCase(Environment environment, ObjectProvider<PetAcornUseCase> acorns,
            ObjectProvider<CheckModelInferenceReadinessUseCase> readiness, ObjectProvider<RunStructuredPromptUseCase> prompts,
            ObjectProvider<ProviderConcurrencyCoordinator> coordinators, ObjectProvider<PaidProviderBudgetReservation> budgets,
            ObjectProvider<MeterRegistry> registries) {
        var settings = new PetInterpretationService.Settings(on(environment, "pinpop.myhome.enabled"),
            on(environment, "pinpop.pet.interpretation.enabled"), on(environment, "pinpop.paid-extraction.enabled"));
        var prompt = prompts.getIfUnique();
        var interpreter = prompt == null ? null : new PetIntentInterpreter(prompt, profile(), new JacksonPetModelOutputReader());
        var registry = registries.getIfUnique();
        return new PetInterpretationService(settings, acorns::getIfUnique, readiness::getIfUnique, coordinators::getIfUnique,
            budgets::getIfUnique, interpreter, registry == null ? com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics.NONE
                : new MicrometerPetInterpretationMetrics(registry), System::nanoTime);
    }

    public static StructuredPromptProfile profile() {
        return new StructuredPromptProfile(PetIntentInterpreter.PROFILE_ID, PetIntentInterpreter.PROFILE_VERSION, MODEL_ID,
            resource("pet-intent-system-v1.txt"), resource("pet-intent-schema-v1.json"), PetIntentInterpreter.MAX_OUTPUT_BYTES);
    }

    /** Only the exact lowercase {@code true} opens a flag; anything else keeps the gate closed without failing startup. */
    private static boolean on(Environment environment, String key) {
        return "true".equals(environment.getProperty(key, "false"));
    }

    private static String resource(String name) {
        try (InputStream input = PetCompanionConfiguration.class.getResourceAsStream("/petcompanion/" + name)) {
            if (input == null) throw new IllegalStateException("missing pet companion resource");
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            throw new UncheckedIOException(unreadable);
        }
    }
}
