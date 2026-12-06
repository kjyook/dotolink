package com.pinpop.savedplacecard.api.libraryux;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import com.pinpop.savedplacecard.application.port.out.libraryux.RecentVisitsRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;
import com.pinpop.savedplacecard.application.service.libraryux.ReadRecentVisitsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RecentVisitsFailureHttpTest {
    @Test void impossibleDatabaseCountFailsClosedAtHttpWithoutClampingOrLeaking() throws Exception {
        var tx = new SavedPlaceLibraryTransactions() {
            public <T> T read(Supplier<T> work) { return work.get(); }
            public <T> T write(Supplier<T> work) { throw new AssertionError("write"); }
        };
        var service = new ReadRecentVisitsService(owner -> new RecentVisitsRepository.Snapshot(Long.MAX_VALUE,List.of()),tx);
        var beans = new StaticListableBeanFactory(); beans.addBean("service", service);
        var availability = new SavedPlaceLibraryAvailability() {
            public boolean available() { return true; }
            public boolean recentVisitsAvailable() { return true; }
        };
        var controller = new RecentVisitsController(beans.getBeanProvider(ReadRecentVisitsUseCase.class),availability,
                (operation,outcome,reason,duration,count) -> { assertThat(count).isNull(); });
        var auth = UsernamePasswordAuthenticationToken.authenticated(
                new SavedPlaceLibraryRequestPrincipal(UUID.randomUUID()), null, List.of());
        var response = MockMvcBuilders.standaloneSetup(controller).build()
                .perform(get("/api/v2/saved-place-library/recent-visits").principal(auth)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(500);
        assertThat(response.getContentAsString()).isEqualTo("{\"type\":\"https://pinpop.example/problems/saved-place-library\",\"title\":\"Saved place library request failed\",\"status\":500,\"code\":\"SAVED_PLACE_LIBRARY_INTERNAL_ERROR\",\"retryable\":false}");
        assertThat(response.getHeader("ETag")).isNull();
    }
}
