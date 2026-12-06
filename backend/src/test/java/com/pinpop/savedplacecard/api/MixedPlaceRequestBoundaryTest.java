package com.pinpop.savedplacecard.api;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.SaveMixedPlaceCardBatchUseCase;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class MixedPlaceRequestBoundaryTest {
    private static final String PRIVATE = """
        {"url":"https://www.instagram.com/p/DemoPlace2X/","saveProof":null,
         "idempotencyKey":"00000000-0000-4000-8000-000000000210","selections":[
         {"origin":"USER_CONFIRMED","draftId":"00000000-0000-4000-8000-000000000211",
          "name":"느린꿈","address":"대구 남구","longitude":"128.000000000000000",
          "latitude":"35.000000000000000","note":"창가 자리"}]}
        """;
    @Test void privatePayloadCannotSupplyProviderOrSourceEvidence() {
        var request = decode(PRIVATE);
        assertThat(request.proof()).isNull();
        assertThat(request.selections().getFirst()).isInstanceOf(SaveMixedPlaceCardBatchUseCase.PrivatePlace.class);
        for (String field : List.of("providerPlaceId", "ownerId", "sourceContext", "confirmedAt"))
            assertThatIllegalArgumentException().isThrownBy(() -> decode(PRIVATE.replace("\"note\":", "\"" + field + "\":\"forged\",\"note\":")));
        assertThatIllegalArgumentException().isThrownBy(() -> decode(PRIVATE.replace("\"name\":", "\"name\":\"duplicate\",\"name\":")));
        assertThatIllegalArgumentException().isThrownBy(() -> decode(PRIVATE + "{}"));
    }
    @Test void readerStopsExactlyAtCapPlusOneAndDeclaredOverflowReadsNothing() {
        var reader = new MixedPlaceRequestBodyReader();
        var endless = new CountingBody(-1);
        assertThat(reader.read(endless, -1, 262144)).isInstanceOf(MixedPlaceRequestBodyReader.TooLarge.class);
        assertThat(endless.reads).isEqualTo(262145);
        var declared = new CountingBody(-1);
        assertThat(reader.read(declared, 262145, 262144)).isInstanceOf(MixedPlaceRequestBodyReader.TooLarge.class);
        assertThat(declared.reads).isZero();
        assertThat(reader.read(new CountingBody(262144), -1, 262144)).isInstanceOf(MixedPlaceRequestBodyReader.Accepted.class);
    }
    @Test void unauthenticatedRequestReadsNothingAndAuthenticatedOverflowReturnsExactProblem() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<SaveMixedPlaceCardBatchUseCase> provider = mock(ObjectProvider.class);
        var controller = new MixedPlaceCardBatchController(provider);
        var noAuth = new CountingRequest();
        var unauthorized = (org.springframework.http.ResponseEntity<?>) controller.save(noAuth, null).getCallable().call();
        assertThat(unauthorized.getStatusCode().value()).isEqualTo(503);
        assertThat(noAuth.body.reads).isZero();
        var auth = UsernamePasswordAuthenticationToken.authenticated(
            RequestPrincipal.user(UUID.fromString("00000000-0000-4000-8000-000000000210"), UUID.fromString("00000000-0000-4000-8000-000000000212")), null, List.of());
        var request = new CountingRequest();
        var response = (org.springframework.http.ResponseEntity<?>) controller.save(request, auth).getCallable().call();
        assertThat(response.getStatusCode().value()).isEqualTo(413);
        assertThat(request.body.reads).isEqualTo(262145);
        assertThat(new String((byte[]) response.getBody(), StandardCharsets.UTF_8))
            .contains("\"code\":\"SAVED_PLACE_CARD_REQUEST_TOO_LARGE\"", "\"retryable\":false");
        verifyNoInteractions(provider);
    }
    private static MixedPlaceCardRequestDecoder.Request decode(String value) {
        return MixedPlaceCardRequestDecoder.parse(value.getBytes(StandardCharsets.UTF_8));
    }
    private static final class CountingBody extends InputStream {
        private final int maximum; int reads;
        CountingBody(int maximum) { this.maximum = maximum; }
        @Override public int read() { if (maximum >= 0 && reads >= maximum) return -1; reads++; return ' '; }
    }
    private static final class CountingRequest extends MockHttpServletRequest {
        final CountingBody body = new CountingBody(-1);
        CountingRequest() { setContentType("application/json"); }
        @Override public long getContentLengthLong() { return -1; }
        @Override public ServletInputStream getInputStream() {
            return new ServletInputStream() {
                @Override public int read() { return body.read(); }
                @Override public boolean isFinished() { return false; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { }
            };
        }
    }
}
