package com.pinpop.extractionjob.api;

import static com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.extractionjob.application.port.in.RetentionNotificationUseCases;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RetentionNotificationControllerTest {
    private static final String RESOLVE = "/api/v1/native-retention-notifications/resolve";
    private static final String PREVIEWS = "/api/v1/ops/retention-notifications/previews";
    private static final String BATCHES = "/api/v1/ops/retention-notifications/batches";
    private final UUID owner = UUID.randomUUID();
    private final UUID installation = UUID.randomUUID();
    private final MockEnvironment env = new MockEnvironment().withProperty("pinpop.support.ops-writes-enabled", "true");
    private final RetentionNotificationUseCases service = mock(RetentionNotificationUseCases.class);
    private final UsernamePasswordAuthenticationToken auth = UsernamePasswordAuthenticationToken.authenticated(
        RequestPrincipal.user(this.owner, UUID.randomUUID()), null, List.of());
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("retention", this.service);
        this.mvc = MockMvcBuilders.standaloneSetup(new RetentionNotificationController(
            beans.getBeanProvider(RetentionNotificationUseCases.class), this.env)).build();
    }

    @Test
    void nativeResolveRejectsExtraAndDuplicateFieldsAndDoesNotExposeOtherProperties() throws Exception {
        String locator = "A".repeat(43);
        when(this.service.resolve(eq(this.owner), eq(this.installation), any(byte[].class)))
            .thenReturn(new Resolved(Destination.APP_HOME, null, true, false));
        this.mvc.perform(post(RESOLVE).contentType("application/json")
            .header("X-PinPop-Installation-Id", this.installation).content("{\"locator\":\"" + locator + "\"}"))
            .andExpect(status().isUnauthorized()).andExpect(header().string("Cache-Control", "no-store"));
        this.mvc.perform(post(RESOLVE).principal(this.auth).contentType("application/json")
            .header("X-PinPop-Installation-Id", this.installation).content("{\"locator\":\"" + locator + "\"}"))
            .andExpect(status().isOk()).andExpect(content().json("{\"destination\":\"APP_HOME\"}", true));
        this.mvc.perform(post(RESOLVE).principal(this.auth).contentType("application/json")
            .header("X-PinPop-Installation-Id", this.installation).content("{\"locator\":\"a\",\"locator\":\"b\"}"))
            .andExpect(status().isBadRequest());
        this.mvc.perform(post(RESOLVE).principal(this.auth).contentType("application/json")
            .header("X-PinPop-Installation-Id", this.installation)
            .content("{\"locator\":\"" + locator + "\",\"owner\":\"ignored\"}"))
            .andExpect(status().isBadRequest());
        verify(this.service, times(1)).resolve(eq(this.owner), eq(this.installation), any(byte[].class));
    }

    @Test
    void nativeResolveDoesNotReturnAPlaceOnMissingLocatorOrUnavailableDatabase() throws Exception {
        String body = "{\"locator\":\"" + "A".repeat(43) + "\"}";
        when(this.service.resolve(eq(this.owner), eq(this.installation), any(byte[].class)))
            .thenThrow(new Failure(Problem.NOT_FOUND))
            .thenThrow(new DataAccessResourceFailureException("fixture database is down"));
        this.mvc.perform(post(RESOLVE).principal(this.auth).contentType("application/json")
            .header("X-PinPop-Installation-Id", this.installation).content(body))
            .andExpect(status().isNotFound()).andExpect(content().json("{\"code\":\"NOT_FOUND\"}", true));
        this.mvc.perform(post(RESOLVE).principal(this.auth).contentType("application/json")
            .header("X-PinPop-Installation-Id", this.installation).content(body))
            .andExpect(status().isServiceUnavailable()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(content().json("{\"code\":\"UNAVAILABLE\"}", true));
    }

    @Test
    void operatorConfirmReturnsReceiptAndWriteFlagKeepsHistoryReadable() throws Exception {
        UUID preview = UUID.randomUUID();
        UUID batch = UUID.randomUUID();
        Instant opens = Instant.parse("2026-11-20T02:00:00Z");
        when(this.service.confirm(eq(this.owner), eq(preview), any(byte[].class)))
            .thenReturn(new Receipt(batch, opens, opens.plusSeconds(21_600)));
        this.mvc.perform(post(BATCHES).principal(this.auth).contentType("application/json").header("Idempotency-Key", "request-1")
            .content("{\"previewId\":\"" + preview + "\"}")).andExpect(status().isAccepted())
            .andExpect(jsonPath("$.batchId").value(batch.toString()))
            .andExpect(jsonPath("$.opensAt").value("2026-11-20T02:00:00Z"))
            .andExpect(jsonPath("$.expiresAt").value("2026-11-20T08:00:00Z"))
            .andExpect(header().string("Cache-Control", "no-store"));

        this.env.setProperty("pinpop.support.ops-writes-enabled", "false");
        this.mvc.perform(post(PREVIEWS).principal(this.auth).contentType("application/json")
            .content("{\"audience\":\"SELF_TEST\",\"title\":\"공지\",\"body\":\"본문\"}")).andExpect(status().isServiceUnavailable());
        when(this.service.batches(this.owner)).thenReturn(List.of());
        this.mvc.perform(get(BATCHES).principal(this.auth))
            .andExpect(status().isOk()).andExpect(content().json("{\"batches\":[]}", true));
        verify(this.service, never()).preview(any(), any(), any(), any());
    }
}
