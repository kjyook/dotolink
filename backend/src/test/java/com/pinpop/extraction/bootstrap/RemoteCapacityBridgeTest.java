package com.pinpop.extraction.bootstrap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.time.Duration;
import java.util.UUID;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class RemoteCapacityBridgeTest {
    @Test void workerRoleIsFixedAndMissingOrOldTicketsNeverFallBackToApi() throws Exception {
        var shared=mock(SharedRunCapacity.class); when(shared.mode()).thenReturn(SharedRunCapacity.Mode.SHARED);
        var denied=mock(SharedRunCapacity.Permit.class); when(shared.workerPermit(any())).thenReturn(denied);
        var env=new MockEnvironment(); env.setActiveProfiles("worker");
        var bridge=new ExtractionBootstrapConfiguration().remoteRunCapacity(shared,env);
        env.setActiveProfiles("api"); // Role cannot drift after bootstrap.
        for(String id:new String[]{null,"bad",UUID.randomUUID().toString()}) {
            try(var permit=bridge.open(id,Duration.ofSeconds(1))) { assertThat(permit.start()).isFalse(); }
        }
        verify(shared,never()).awaitApi(any()); verify(shared,never()).legacyPermit();
        verify(shared,times(3)).workerPermit(any());
    }
    @Test void verifiedInitialOffKeepsLegacyCorrelationAndMapsAllProofMethods() throws Exception {
        var shared=mock(SharedRunCapacity.class); when(shared.mode()).thenReturn(SharedRunCapacity.Mode.LEGACY);
        var granted=mock(SharedRunCapacity.Permit.class); when(granted.start()).thenReturn(true); when(granted.dispatchResponseUnknown()).thenReturn(true); when(shared.legacyPermit()).thenReturn(granted);
        var env=new MockEnvironment(); env.setActiveProfiles("worker");
        var bridge=new ExtractionBootstrapConfiguration().remoteRunCapacity(shared,env);
        try(var permit=bridge.open(UUID.randomUUID().toString(),Duration.ofSeconds(1))) {
            assertThat(permit.start()).isTrue(); assertThat(permit.dispatchResponseUnknown()).isTrue(); permit.notCreated(); permit.finish(true);
        }
        verify(granted).notCreated(); verify(granted).finish(true); verify(granted).close(); verify(shared,never()).awaitApi(any());
    }
}
