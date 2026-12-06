package com.pinpop.paidadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.pinpop.paidadmission.application.port.in.PaidExtractionOperation.*;
import static com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException.Code.*;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.paidadmission.application.service.SyncExtractionAdmissionService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import org.junit.jupiter.api.Test;

class ManualSearchAdmissionTest {
    private final AtomicLong now = new AtomicLong();
    private final AtomicInteger reservations = new AtomicInteger();
    private final UUID owner = UUID.randomUUID();
    private final SyncExtractionAdmissionService admission = new SyncExtractionAdmissionService(
            new PaidAdmissionPolicy(true, 10, 1, 10_000, 1000, 1000, 1000),
            operation -> { reservations.incrementAndGet(); return new PaidProviderBudgetReservation.Reservation(true, 1); },
            now::get, 0);

    @Test void searchHasThirtyPerMinuteAndOneHundredTwentyPerHour() {
        for (int minute = 0; minute < 4; minute++) {
            now.set(Duration.ofMinutes(minute).toNanos());
            for (int n = 0; n < 30; n++) admission.admit(owner, MANUAL_PLACE_SEARCH).close();
            assertRejected(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, 60);
        }
        assertThat(reservations.get()).isEqualTo(120);
        now.set(Duration.ofMinutes(4).toNanos());
        assertRejected(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, 3360);
        now.set(Duration.ofHours(1).toNanos());
        admission.admit(owner, MANUAL_PLACE_SEARCH).close();
        assertThat(reservations.get()).isEqualTo(121);
    }

    @Test void extractionQuotaAndActiveSlotAreIndependentFromSearch() {
        for (int n = 0; n < 10; n++) admission.admit(owner, PREVIEW).close();
        try (var search = admission.admit(owner, MANUAL_PLACE_SEARCH)) {
            assertRejected(SYNC_EXTRACTION_CONCURRENCY_LIMITED, 1);
            assertThatThrownBy(() -> admission.admit(owner, RESOLUTION))
                    .isInstanceOfSatisfying(SyncExtractionAdmissionException.class,
                            e -> assertThat(e.code()).isEqualTo(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED));
        }
        for (int n = 1; n < 30; n++) admission.admit(owner, MANUAL_PLACE_SEARCH).close();
        assertThat(reservations.get()).isEqualTo(40);
    }

    @Test void sharedBudgetFailureDoesNotConsumeTheSearchWindow() {
        var calls = new AtomicInteger();
        var service = new SyncExtractionAdmissionService(
                new PaidAdmissionPolicy(true, 10, 1, 10_000, 1000, 1000, 1000),
                operation -> new PaidProviderBudgetReservation.Reservation(calls.incrementAndGet() > 1, 7), now::get, 0);
        assertThatThrownBy(() -> service.admit(owner, MANUAL_PLACE_SEARCH))
                .isInstanceOfSatisfying(SyncExtractionAdmissionException.class,
                        e -> assertThat(e.code()).isEqualTo(SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED));
        for (int n = 0; n < 30; n++) service.admit(owner, MANUAL_PLACE_SEARCH).close();
        assertThat(calls.get()).isEqualTo(31);
        service.beginShutdown();
        assertThatThrownBy(() -> service.admit(owner, MANUAL_PLACE_SEARCH))
                .isInstanceOfSatisfying(SyncExtractionAdmissionException.class,
                        e -> assertThat(e.code()).isEqualTo(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE));
    }

    @Test void mapSearchSharesManualSearchWindowsAndActiveSlot() {
        try(var map=admission.admit(owner,MAP_PLACE_SEARCH)) {
            assertRejected(SYNC_EXTRACTION_CONCURRENCY_LIMITED,1);
        }
        for(int minute=0;minute<4;minute++) {
            now.set(Duration.ofMinutes(minute).toNanos());
            int start=minute==0?1:0;
            for(int n=start;n<30;n++) admission.admit(owner,n%2==0?MAP_PLACE_SEARCH:MANUAL_PLACE_SEARCH).close();
            assertRejected(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,60);
        }
        now.set(Duration.ofMinutes(4).toNanos());
        assertThatThrownBy(()->admission.admit(owner,MAP_PLACE_SEARCH)).isInstanceOfSatisfying(SyncExtractionAdmissionException.class,
            e->assertThat(e.code()).isEqualTo(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED));
        assertThat(reservations).hasValue(120);
    }

    private void assertRejected(SyncExtractionAdmissionException.Code code, int retryAfter) {
        assertThatThrownBy(() -> admission.admit(owner, MANUAL_PLACE_SEARCH))
                .isInstanceOfSatisfying(SyncExtractionAdmissionException.class, e -> {
                    assertThat(e.code()).isEqualTo(code);
                    assertThat(e.retryAfterSeconds()).isEqualTo(retryAfter);
                });
    }
}
