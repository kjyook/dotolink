package com.pinpop.modelinference.bootstrap;

import java.util.Map;
import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.beans.factory.ObjectProvider;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.modelinference.application.port.out.ProviderUsageObserver;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;

import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.modelinference.application.port.out.ModelOutputSchemaValidator;
import com.pinpop.modelinference.application.port.out.ModelProviderConfigurationSource;
import com.pinpop.modelinference.application.port.out.ModelTransport;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.JdkGeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition;
import tools.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * Owns model inference composition and is the single production binding point for the
 * capability's ports. Constructing these beans performs no outbound call, and the default-off
 * flag keeps every readiness check fail-closed. A context that supplies its own use-case
 * binding must pre-register it or mark it {@code @Primary}; ordering against a competing
 * plain {@code @Configuration} is not guaranteed.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(ProviderPipelineRuntimeCondition.class)
public class ModelInferenceBootstrapConfiguration {

	@Bean
    @ConditionalOnMissingBean(ProviderUsageObserver.class)
    public static ProviderUsageObserver modelinferenceProviderUsageObserver(ObjectProvider<ProviderTelemetry> telemetry) {
        ProviderTelemetry target=telemetry.getIfAvailable();
        if(target==null) return ProviderUsageObserver.noop();
        return ProviderUsageObserver.safe(new ProviderUsageObserver() {
            @Override public void activate(String operation,String model) { target.activate("gemini",operation,model); }
            @Override public Call open(String operation,String model) {
                ProviderTelemetry.Call call=target.open("gemini",operation,model);
                return new Call() {
                    @Override public void dispatched() { call.dispatched(); }
                    @Override public void result(String outcome) { call.result(outcome); }
                    @Override public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd) {
                        call.usage(units,complete,state,usd);
                    }
                };
            }
        });
    }



    @Bean
    com.pinpop.modelinference.application.port.in.RecommendationModelPolicy recommendationModelPolicy(ModelInferenceProperties properties) {
        return () -> properties.isEnabled() && com.pinpop.modelinference.application.port.in.RecommendationModelPolicy.VERSION
                .equals(properties.getGemini().getRecommendationInputPolicy());
    }
    @Bean
    @ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
    com.pinpop.modelinference.application.port.in.EmbedTextUseCase embedTextUseCase(ModelProviderConfigurationSource configuration,
            com.pinpop.modelinference.application.port.in.RecommendationModelPolicy policy,
            ObjectProvider<GeminiHttpTransport> http,ProviderUsageObserver observer) {
        var transport=http.getIfAvailable();
        return new com.pinpop.modelinference.application.service.EmbedTextService(configuration,policy,
                transport==null?Optional.empty():Optional.of(new com.pinpop.modelinference.infrastructure.gemini.GeminiEmbeddingTransport(transport,observer)));
    }

	@Bean
	@ConfigurationProperties("pinpop.modelinference")
	ModelInferenceProperties modelInferenceProperties() {
		return new ModelInferenceProperties();
	}

	@Bean
	@ConditionalOnMissingBean(ModelProviderConfigurationSource.class)
	ModelProviderConfigurationSource modelProviderConfigurationSource(
			ModelInferenceProperties properties) {
		return new ConfiguredModelProvider(properties);
	}

	@Bean(destroyMethod = "close")
	@ConditionalOnProperty(prefix = "pinpop.modelinference", name = "enabled", havingValue = "true")
	@ConditionalOnMissingBean(GeminiHttpTransport.class)
	JdkGeminiHttpTransport geminiHttpTransport() {
		HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return new JdkGeminiHttpTransport(httpClient);
	}

	/** The disabled capability composes no exchange, so a default-off runtime owns no client. */
	@Bean
	@ConditionalOnProperty(prefix = "pinpop.modelinference", name = "enabled", havingValue = "true")
	@ConditionalOnMissingBean(GeminiExchange.class)
	GeminiExchange geminiExchange(GeminiHttpTransport transport) {
		return new GeminiExchange(transport);
	}

	/**
	 * The schema gate performs no outbound call and holds no credential, so it is composed even
	 * for a default-off runtime: the capability can then reject an unenforceable schema without
	 * a provider binding, and the gate stays independently exercisable.
	 */
	@Bean
	@ConditionalOnMissingBean(ModelOutputSchemaValidator.class)
	ModelOutputSchemaValidator modelOutputSchemaValidator() {
		return new NetworkntModelOutputSchemaValidator();
	}

	/**
	 * The single production binding of the outbound port. It exists only alongside the exchange,
	 * so a default-off runtime composes no transport at all.
	 */
	@Bean
	@ConditionalOnProperty(prefix = "pinpop.modelinference", name = "enabled", havingValue = "true")
	@ConditionalOnMissingBean(ModelTransport.class)
	ModelTransport modelTransport(
			GeminiExchange exchange,
			ModelOutputSchemaValidator schemaValidator,
			ObjectMapper objectMapper,
			ProviderUsageObserver observer) {
		return new GeminiModelTransport(exchange, schemaValidator, objectMapper, observer);
	}

	@Bean
	@ConditionalOnMissingBean(CheckModelInferenceReadinessUseCase.class)
	CheckModelInferenceReadinessUseCase checkModelInferenceReadinessUseCase(
			ModelProviderConfigurationSource configurationSource) {
		return new ModelInferenceReadinessService(configurationSource);
	}

	/**
	 * A runtime without a composed transport still answers every invocation, failing closed with
	 * zero provider calls. Resolution is deliberately ambiguity-intolerant: a second candidate
	 * fails startup rather than silently degrading every call, because this port takes exactly
	 * one adapter.
	 */
	@Bean
	@ConditionalOnMissingBean(RunStructuredPromptUseCase.class)
	RunStructuredPromptUseCase runStructuredPromptUseCase(
			ObjectProvider<ModelTransport> transport,
			ProviderConcurrencyCoordinator concurrency) {
		return new StructuredPromptService(
				Optional.ofNullable(transport.getIfAvailable()), concurrency, System::nanoTime);
	}
}
