package com.pinpop.clientreleasepolicy.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.pinpop.clientreleasepolicy.application.port.in.ClientReleasePolicy;
import com.pinpop.extractionjob.api.NativeShareIngestionController;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.domain.ExtractionJobView;
import java.time.*;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 065efe46f ShareClient.swift wire fixture; candidate only, not released 1.0.3 binary proof. */
class Legacy103CompatibilityTest {
    @ParameterizedTest @ValueSource(ints = {1, 2, 3})
    @SuppressWarnings("unchecked")
    void enabledNewPolicyDoesNotRequireVersionOrHybridHeaderOnExistingShare(int version) throws Exception {
        var jobs = mock(NaverExtractionJobUseCase.class);
        ObjectProvider<ExtractionJobUseCase> legacy = mock(ObjectProvider.class);
        ObjectProvider<NaverExtractionJobUseCase> naver = mock(ObjectProvider.class);
        when(legacy.getIfAvailable()).thenReturn(jobs); when(naver.getIfAvailable()).thenReturn(jobs);
        var job = mock(ExtractionJobView.class);
        when(job.createdAt()).thenReturn(Instant.parse("2026-11-06T06:00:00Z"));
        when(jobs.createFromExtension(any())).thenReturn(new ExtractionJobUseCase.Found(job, true));
        var clock = Clock.fixed(Instant.parse("2026-11-06T06:00:00Z"), ZoneOffset.UTC);
        var mvc = MockMvcBuilders.standaloneSetup(
            new NativeShareIngestionController(legacy, clock, ObserveExtractionJobAdmissionUseCase.noOp(), naver),
            new ClientReleasePolicyController(() -> new ClientReleasePolicy(true, 1, "1.0.5", "1.0.5"))).build();
        var requestId = "4dce31e5-1bca-4d93-a469-7d25213ff456";
        var request = post("/api/v" + version + "/native-share-ingestions")
            .contentType("application/json")
            .requestAttr(NativeShareIngestionController.GRANT_CONTEXT,
                new NativeExtractionAccessUseCase.GrantAuthenticated(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),1,null,null))
            .content("{\"url\":\"https://www.instagram.com/p/DemoPlace1X/\",\"clientRequestId\":\"" + requestId + "\"}");
        if (version == 3) request.header("X-PinPop-Place-Contract", "neutral-v2");
        mvc.perform(request).andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.schemaVersion").value("native-share-ingestion-receipt.v1"))
            .andExpect(jsonPath("$.clientRequestId").value(requestId))
            .andExpect(jsonPath("$.acceptedAt").value("2026-11-06T06:00:00Z"))
            .andExpect(jsonPath("$").isMap()).andExpect(jsonPath("$.revision").doesNotExist());
        var command=ArgumentCaptor.forClass(ExtractionJobUseCase.ExtensionCreateCommand.class);
        verify(jobs).createFromExtension(command.capture());
        assertThat(command.getValue().hybridCompletion()).isFalse();
        assertThat(command.getValue().clientRequestId().toString()).isEqualTo(requestId);
    }
}
