package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.placeresolution.application.port.in.ManualPlaceSearchUseCase;
import com.pinpop.placeresolution.application.port.in.ValidatePlaceResolutionUrlUseCase;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ReadListener;
import org.junit.jupiter.api.*;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class ManualPlaceSearchControllerTest {
    private final SyncExtractionAdmission admission = mock(SyncExtractionAdmission.class);
    private final ManualPlaceSearchUseCase searches = mock(ManualPlaceSearchUseCase.class);
    private final ManualPlaceSearchController controller = new ManualPlaceSearchController(searches,
            url -> new ValidatePlaceResolutionUrlUseCase.Accepted(url), admission, new PlaceResolutionRequestBodyReader());
    private final AtomicInteger read = new AtomicInteger();
    @BeforeEach void principal() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                RequestPrincipal.user(UUID.randomUUID(),UUID.randomUUID()),null,List.of()));
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    private MockHttpServletRequest request(byte[] bytes, long declared) {
        var input = new ByteArrayInputStream(bytes);
        var request = new MockHttpServletRequest() {
            @Override public long getContentLengthLong() { return declared; }
            @Override public ServletInputStream getInputStream() {
                return new ServletInputStream() {
                    @Override public int read() { int next=input.read(); if(next>=0) read.incrementAndGet(); return next; }
                    @Override public boolean isFinished() { return input.available()==0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) { }
                };
            }
        };
        request.setContentType("application/json"); return request;
    }
    @SuppressWarnings("unchecked") private ResponseEntity<byte[]> send(MockHttpServletRequest request) throws Exception {
        return (ResponseEntity<byte[]>)controller.search(request).getCallable().call();
    }
    private void assertProblem(ResponseEntity<byte[]> response,int status,String code) {
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        var json=PlaceResolutionJson.mapper().readTree(response.getBody());
        assertThat(json.path("code").stringValue()).isEqualTo(code);
        assertThat(json.path("retryable").booleanValue()).isFalse();
    }
    @Test void declaredOversizeReadsNothingAndNeverReserves() throws Exception {
        assertProblem(send(request(new byte[10000],4097)),413,"REQUEST_TOO_LARGE");
        assertThat(read).hasValue(0); verify(admission,never()).admit(any(),any(),any()); verifyNoInteractions(searches);
    }
    @Test void chunkedOversizeReadsExactlyCapPlusOneAndNeverReserves() throws Exception {
        assertProblem(send(request(new byte[10000],-1)),413,"REQUEST_TOO_LARGE");
        assertThat(read).hasValue(4097); verify(admission,never()).admit(any(),any(),any()); verifyNoInteractions(searches);
    }
    @Test void understatedLengthStillStopsAtCapPlusOneAndDeclaredCapIsAccepted() throws Exception {
        assertProblem(send(request(new byte[10000],10)),413,"REQUEST_TOO_LARGE");
        assertThat(read).hasValue(4097);
        read.set(0);
        String raw="{\"url\":\"https://www.instagram.com/p/test/\",\"query\":\"카페\"}";
        byte[] bytes=(raw+" ".repeat(4096-raw.getBytes(StandardCharsets.UTF_8).length)).getBytes(StandardCharsets.UTF_8);
        assertProblem(send(request(bytes,4096)),503,"SEARCH_DISABLED");
        assertThat(read).hasValue(4096);
        verify(admission,never()).admit(any(),any(),any()); verify(searches).available(); verify(searches,never()).search(any());
    }
    @Test void capSizedBodyDecodesAndExactQueryUtf8BoundPrecedesReservation() throws Exception {
        String query="가".repeat(170)+"ab";
        String raw="{\"url\":\"https://www.instagram.com/p/test/\",\"query\":\""+query+"\"}";
        byte[] bytes=(raw+" ".repeat(4096-raw.getBytes(StandardCharsets.UTF_8).length)).getBytes(StandardCharsets.UTF_8);
        // A valid cap-sized query reaches the feature gate; it is not rejected by transport/decode.
        assertProblem(send(request(bytes,-1)),503,"SEARCH_DISABLED");
        assertThat(read).hasValue(4096);
        assertProblem(send(request(raw.replace(query,query+"c").getBytes(StandardCharsets.UTF_8),-1)),400,"INVALID_INPUT");
        verify(admission,never()).admit(any(),any(),any()); verify(searches,never()).search(any());
    }
}
