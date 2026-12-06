package com.pinpop.placeresolution.bootstrap;

import com.pinpop.modelinference.application.port.in.ModelInferenceSession;
import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.modelinference.application.port.in.ModelInvocationOutcome;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction;
import com.pinpop.placeresolution.application.service.ModelInferenceContext;
import com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ModelInferenceInstagramOcrBridgeTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void onlyInstagramUsesTheProfileWithCollectionLookupArea() {
        var profiles = new ArrayList<String>();
        var observation = mock(ModelInvocationObservation.class);
        when(observation.outcome()).thenReturn(ModelInvocationOutcome.SUCCEEDED);
        var bridge = new ModelInferenceInstagramOcrBridge(command -> {
            String profile = command.profile().profileId();
            profiles.add(profile);
            var schema = JSON.readTree(command.profile().responseSchemaJson());
            if (profile.endsWith("-v1")) {
                assertThat(schema.path("properties").has("collectionLookupArea")).isFalse();
                return new RunStructuredPromptResult.Succeeded("""
                        {"places":[]}
                        """, observation);
            }
            assertThat(schema.path("properties").has("collectionLookupArea")).isTrue();
            assertThat(command.profile().systemInstruction()).contains("#합정카페");
            return new RunStructuredPromptResult.Succeeded("""
                    {"places":[],"collectionLookupArea":{"value":"합정","quote":"#합정카페"}}
                    """, observation);
        });
        var photos = List.of(new InstagramOcrContextExtraction.Image(3, "#두모망"));
        assertThat(bridge.extract(command(true), photos).collectionLookupArea())
                .isEqualTo(new InstagramOcrContextExtraction.CollectionLookupArea("합정", "#합정카페"));
        assertThat(bridge.extract(command(false), photos).collectionLookupArea()).isNull();
        assertThat(profiles).containsExactly("gemini-instagram-ocr-context-v2", "gemini-instagram-ocr-context-v1");
    }

    private static InstagramOcrContextExtraction.Command command(boolean instagramNamedSearch) {
        return new InstagramOcrContextExtraction.Command("ocr-test", "#합정카페",
                new ModelInferenceContext(new ModelInferenceSession() { }), Duration.ofSeconds(2),
                () -> false, () -> true, ProviderConcurrencyTestFixtures.admission(), instagramNamedSearch);
    }
}
