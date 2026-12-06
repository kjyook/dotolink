package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.ResolveQualityPlaceCandidatesUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class PlaceCandidateQualityControllerTest {
    @Test
    void productionQualityReceivesRemainingBudgetAndCancellation() throws Exception {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var decoder = mock(PlaceResolutionRequestDecoder.class);
        when(decoder.decode(any(), any())).thenAnswer(invocation -> {
            assertThat((java.time.Duration) invocation.getArgument(1)).isEqualTo(java.time.Duration.ofSeconds(110));
            clock.addAndGet(java.util.concurrent.TimeUnit.SECONDS.toNanos(6));
            return new PlaceResolutionRequestDecoder.Accepted("https://www.instagram.com/p/abcde/");
        });
        var useCase = mock(ResolveQualityPlaceCandidatesUseCase.class);
        when(useCase.preflightUnavailable(any(), any())).thenAnswer(invocation -> {
            var command = (com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand) invocation.getArgument(1);
            assertThat(command.requestBudget()).isEqualTo(java.time.Duration.ofSeconds(104));
            clock.addAndGet(java.util.concurrent.TimeUnit.SECONDS.toNanos(104));
            assertThat(command.cancellation().isCancelled()).isTrue();
            return Optional.of(new ResolveQualityPlaceCandidatesUseCase.Rejected(ResolvePlaceCandidatesResult.InputFailure.INVALID_URL));
        });
        var controller = new PlaceCandidateQualityController(useCase, decoder,
                new PlaceResolutionHttpRequestContextFactory(java.time.Duration.ofSeconds(110), clock::get),
                mock(SyncExtractionAdmission.class));
        var principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            var task = controller.resolve(new MockHttpServletRequest());
            assertThat(task.getTimeout()).isEqualTo(115_000);
            assertThat(((ResponseEntity<?>) task.getCallable().call()).getStatusCode().value()).isEqualTo(400);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void unavailableQualityReturnsBeforePaidAdmissionForAValidRequest() throws Exception {
        var useCase = mock(ResolveQualityPlaceCandidatesUseCase.class);
        var admission = mock(SyncExtractionAdmission.class);
        when(useCase.preflightUnavailable(any(), any())).thenReturn(Optional.of(
                new ResolveQualityPlaceCandidatesUseCase.Rejected(ResolvePlaceCandidatesResult.InputFailure.INVALID_URL)));
        var controller = new PlaceCandidateQualityController(useCase,
                PlaceResolutionRequestDecoderFixture.decoder(), new PlaceResolutionHttpRequestContextFactory(), admission);
        var principal = RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            var request = new MockHttpServletRequest("POST", "/api/v2/place-candidate-resolutions/quality");
            request.setContentType("application/json");
            request.setContent("{\"url\":\"https://www.instagram.com/p/abcde/\"}".getBytes(StandardCharsets.UTF_8));
            @SuppressWarnings("unchecked")
            var response = (ResponseEntity<byte[]>) controller.resolve(request).getCallable().call();
            assertThat(response.getStatusCode().value()).isEqualTo(400);
            verify(admission).earlyCheck();
            verify(useCase).preflightUnavailable(any(), any());
            verify(admission, never()).admit(any(), any(), any());
            verify(useCase, never()).resolveQuality(any(), any());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
