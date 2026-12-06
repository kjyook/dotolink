package com.pinpop.recommendation.bootstrap;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;
class PaidRecommendationCallsTest {
    @Test void missingRecommendationPolicyCannotReachAdmissionOrAnyProvider(){
        var admission=mock(SyncExtractionAdmission.class);var coordinator=mock(ProviderConcurrencyCoordinator.class);var readiness=mock(CheckModelInferenceReadinessUseCase.class);
        var generation=mock(RunStructuredPromptUseCase.class);var embedding=mock(EmbeddingPort.class);
        var calls=new PaidRecommendationCalls(admission,coordinator,()->false,readiness,generation,embedding,null);
        assertThatThrownBy(()->calls.open(UUID.randomUUID(),Long.MAX_VALUE)).isInstanceOf(RecommendationUseCase.Unavailable.class);
        verifyNoInteractions(admission,coordinator,readiness,generation,embedding);
    }
    @Test void quotaRejectionHasNoProviderRequestOrDispatch(){
        var admission=mock(SyncExtractionAdmission.class);var coordinator=mock(ProviderConcurrencyCoordinator.class);var readiness=mock(CheckModelInferenceReadinessUseCase.class);
        var generation=mock(RunStructuredPromptUseCase.class);var embedding=mock(EmbeddingPort.class);
        when(readiness.check()).thenReturn(new ModelInferenceReadiness.Ready(new ModelInferenceSession(){}));
        when(admission.admit(any(),eq(PaidExtractionOperation.RECOMMENDATION),any())).thenThrow(new SyncExtractionAdmissionException(SyncExtractionAdmissionException.Code.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED,30));
        var calls=new PaidRecommendationCalls(admission,coordinator,()->true,readiness,generation,embedding,null);
        assertThatThrownBy(()->calls.open(UUID.randomUUID(),Long.MAX_VALUE)).isInstanceOfSatisfying(RecommendationUseCase.Rejected.class,e->{assertThat(e.code()).isEqualTo(RecommendationUseCase.Rejection.SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED);assertThat(e.retryAfter()).isEqualTo(30);});
        verifyNoInteractions(coordinator,generation,embedding);
    }
}
