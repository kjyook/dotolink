package com.pinpop.recommendation.api;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class RecommendationControllerTest {
    final RecommendationUseCase useCase=mock(RecommendationUseCase.class);
    final ObjectProvider<RecommendationUseCase> provider=mock(ObjectProvider.class);
    final UUID owner=UUID.randomUUID();MockMvc mvc;
    @BeforeEach void setup(){when(provider.getIfAvailable()).thenReturn(useCase);mvc=MockMvcBuilders.standaloneSetup(new RecommendationController(provider,p->(UUID)p)).build();}
    @Test void allBodyRoutesRejectBeforeUseCaseLookup() throws Exception {
        for(String route:List.of("/api/v1/recommendation-preferences","/api/v1/recommendations/my-places","/api/v1/recommendations/places")){
            var request=route.endsWith("preferences")?put(route):post(route);
            mvc.perform(request.contentType("application/json").content("not json").principal(UsernamePasswordAuthenticationToken.authenticated(owner,null,List.of())))
                .andExpect(status().isBadRequest()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.code").value("RECOMMENDATION_INVALID_REQUEST"));
        }
        verifyNoInteractions(useCase);verify(provider,never()).getIfAvailable();
    }
    @Test void bodyOverflowIs413AndTypedQuotaPreserves429RetryAfter()throws Exception {
        mvc.perform(post("/api/v1/recommendations/places").contentType("application/json").content(" ".repeat(8193)).principal(UsernamePasswordAuthenticationToken.authenticated(owner,null,List.of())))
            .andExpect(status().is(413)).andExpect(jsonPath("$.code").value("RECOMMENDATION_REQUEST_TOO_LARGE"));
        verifyNoInteractions(useCase);
        when(useCase.recommend(any())).thenThrow(new RecommendationUseCase.Rejected(RecommendationUseCase.Rejection.SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,60));
        mvc.perform(post("/api/v1/recommendations/places").contentType("application/json").content("{\"query\":\"카페\"}").principal(UsernamePasswordAuthenticationToken.authenticated(owner,null,List.of())))
            .andExpect(status().is(429)).andExpect(header().string("Retry-After","60")).andExpect(jsonPath("$.code").value("SYNC_EXTRACTION_USER_QUOTA_EXCEEDED"));
    }
}
