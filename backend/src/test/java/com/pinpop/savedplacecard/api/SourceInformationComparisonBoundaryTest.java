package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.CompareSourceInformationUseCase;
import com.pinpop.savedplacecard.domain.SourceInformationComparison.Action;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SourceInformationComparisonBoundaryTest {
    private static final String BODY = """
        {"url":"https://www.instagram.com/p/DemoPlace2X/",
         "saveProof":"ppsp1.fixture.AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA",
         "selectedCandidateIds":["pc-1:kakao:123"]}
        """;
    @SuppressWarnings("unchecked") private final ObjectProvider<CompareSourceInformationUseCase> provider = mock(ObjectProvider.class);
    private final CompareSourceInformationUseCase service = mock(CompareSourceInformationUseCase.class);
    private final SourceInformationComparisonController controller = new SourceInformationComparisonController(provider);
    private static UsernamePasswordAuthenticationToken auth() {
        return UsernamePasswordAuthenticationToken.authenticated(RequestPrincipal.user(UUID.randomUUID(), UUID.randomUUID()), null, List.of());
    }
    @Test void authFirstAndDeclaredOrChunkedCapReadsOnlyCapPlusOne() throws Exception {
        var noAuth = new EndlessRequest();
        assertThat(response(noAuth, null).getStatusCode().value()).isEqualTo(503);
        assertThat(noAuth.reads).isZero();
        var declared = new EndlessRequest(); declared.declared = 196609;
        assertThat(response(declared, auth()).getStatusCode().value()).isEqualTo(413);
        assertThat(declared.reads).isZero();
        var chunked = new EndlessRequest();
        var result = response(chunked, auth());
        assertThat(result.getStatusCode().value()).isEqualTo(413);
        assertThat(chunked.reads).isEqualTo(196609);
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("private, no-store");
        verifyNoInteractions(provider, service);
    }
    @Test void exactTransportBoundaryAndInvalidShapesDoNotReachService() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        when(service.compare(any())).thenReturn(new CompareSourceInformationUseCase.Compared(List.of(
            new CompareSourceInformationUseCase.Item("pc-1:kakao:123", null, null, Action.NEW, null, null))));
        var result = response(request(BODY + " ".repeat(196608 - BODY.getBytes(StandardCharsets.UTF_8).length)), auth());
        assertThat(result.getStatusCode().value()).isEqualTo(200);
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("private, no-store");
        verify(service).compare(argThat(c -> c.selectedCandidateIds().equals(List.of("pc-1:kakao:123"))));
        clearInvocations(provider, service);
        for (var input : List.of(BODY + "{}", BODY.replace("\"url\":", "\"url\":\"duplicate\",\"url\":"),
                BODY.replace("\"selectedCandidateIds\":", "\"ownerId\":\"forged\",\"selectedCandidateIds\":")))
            assertThat(response(request(input), auth()).getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(provider, service);
    }
    @Test void unrepresentableResponseIsClosedWithoutTruncation() throws Exception {
        when(provider.getIfAvailable()).thenReturn(service);
        when(service.compare(any())).thenReturn(new CompareSourceInformationUseCase.Compared(List.of(
            new CompareSourceInformationUseCase.Item("x".repeat(262144), null, null, Action.NEW, null, null))));
        var result = response(request(BODY), auth());
        assertThat(result.getStatusCode().value()).isEqualTo(503);
        assertThat(new String(result.getBody(), StandardCharsets.UTF_8)).contains("SAVED_PLACE_CARD_UNAVAILABLE").doesNotContain("xxx");
    }
    @SuppressWarnings("unchecked") private ResponseEntity<byte[]> response(MockHttpServletRequest request, UsernamePasswordAuthenticationToken auth) throws Exception {
        return (ResponseEntity<byte[]>) controller.compare(request, auth).getCallable().call();
    }
    private static MockHttpServletRequest request(String body) {
        var request = new MockHttpServletRequest(); request.setContentType("application/json"); request.setContent(body.getBytes(StandardCharsets.UTF_8)); return request;
    }
    private static final class EndlessRequest extends MockHttpServletRequest {
        int reads; long declared = -1;
        EndlessRequest() { setContentType("application/json"); }
        @Override public long getContentLengthLong() { return declared; }
        @Override public ServletInputStream getInputStream() { return new ServletInputStream() {
            @Override public int read() { reads++; return ' '; }
            @Override public boolean isFinished() { return false; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener listener) { }
        }; }
    }
}
