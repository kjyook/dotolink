package com.pinpop.savedplacecard.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace.Query;
import com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace.Outcome;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import com.pinpop.placeresolution.application.service.BookmarkLocalLookupService;
import com.pinpop.placeresolution.application.service.NaverDiscoveryDispatcher;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BookmarkLocalLookupTest {
    @Test void sendsOneFullAddressAndRequiresOneExactObservedTuple() {
        var exact = new PlaceDiscovery.Place("합성 카페", "서울 종로구 합성로 1 2층 201호", null, "카페", null, null, null, null);
        var otherUnit = new PlaceDiscovery.Place(exact.name(), "서울 종로구 합성로 1 2층 202호", null, "카페", null, null, null, null);
        var wrongAddressKind = new PlaceDiscovery.Place(exact.name(), null, exact.roadAddress(), "카페", null, null, null, null);
        var wrongSid = new PlaceDiscovery.Place(exact.name(), exact.roadAddress(), null, "카페", null, null,
                "https://map.naver.com/p/entry/place/5323", "5323");
        var query = new Query(exact.name(), exact.roadAddress(), null, "5322");
        var observed = new AtomicReference<PlaceDiscovery.Result>();
        var sent = new AtomicInteger();
        var fenced = new AtomicInteger();
        var transport = new PlaceDiscovery() {
            @Override public Result discover(Request request, Runnable beforeDispatch) {
                assertThat(request.kind()).isEqualTo(Kind.NAMED_SEARCH);
                assertThat(request.query()).isEqualTo(exact.name() + " " + exact.roadAddress());
                beforeDispatch.run();
                sent.incrementAndGet();
                return observed.get();
            }
            @Override public boolean configured(Kind kind) { return kind == Kind.NAMED_SEARCH; }
        };
        try (var capacity = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {})) {
            var lookup = new BookmarkLocalLookupService(capacity, new NaverDiscoveryDispatcher(transport, capacity), Clock.systemUTC());
            observed.set(delivery(List.of(otherUnit, wrongAddressKind, exact), 3));
            var result = lookup.lookup(query, () -> { fenced.incrementAndGet(); return true; });
            assertThat(result.outcome()).isEqualTo(Outcome.MATCH);
            assertThat(result.observation().content().roadAddress()).endsWith("2층 201호");
            assertThat(sent).hasValue(1);
            assertThat(fenced).hasValue(1);

            observed.set(delivery(List.of(otherUnit, wrongAddressKind), 2));
            assertThat(lookup.lookup(query, () -> true).outcome()).isEqualTo(Outcome.NO_MATCH);
            observed.set(delivery(List.of(exact, exact), 2));
            assertThat(lookup.lookup(query, () -> true).outcome()).isEqualTo(Outcome.AMBIGUOUS);
            observed.set(delivery(List.of(exact), 6));
            assertThat(lookup.lookup(query, () -> true).outcome()).isEqualTo(Outcome.AMBIGUOUS);
            observed.set(delivery(List.of(wrongSid), 1));
            assertThat(lookup.lookup(query, () -> true).outcome()).isEqualTo(Outcome.AMBIGUOUS);
            observed.set(new PlaceDiscovery.Failed(new Diagnostic(Diagnostic.Stage.NAVER_LOCAL, Diagnostic.Code.TRANSPORT_TIMEOUT, true)));
            assertThat(lookup.lookup(query, () -> true).outcome()).isEqualTo(Outcome.UNKNOWN);
            int prior = sent.get();
            assertThat(lookup.lookup(query, () -> false).outcome()).isEqualTo(Outcome.DEFER);
            assertThat(sent).hasValue(prior);
        }
    }

    @Test void aDeadlineAfterTheDurableMarkStillCertifiesThatNoRequestWasSent() {
        var time = new AtomicLong(System.nanoTime());
        var sends = new AtomicInteger();
        var transport = new PlaceDiscovery() {
            @Override public Result discover(Request request, Runnable beforeDispatch) {
                beforeDispatch.run();
                sends.incrementAndGet();
                return delivery(List.of(), 0);
            }
            @Override public boolean configured(Kind kind) { return true; }
        };
        try (var capacity = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {})) {
            var lookup = new BookmarkLocalLookupService(capacity, new NaverDiscoveryDispatcher(transport, capacity, time::get), Clock.systemUTC());
            var query = new Query("합성 카페", "서울 종로구 합성로 1", null, "5322");
            var result = lookup.lookup(query, () -> {
                time.addAndGet(Duration.ofSeconds(20).toNanos());
                return true;
            });
            assertThat(result.outcome()).isEqualTo(Outcome.NOT_SENT);
            assertThat(sends).hasValue(0);
        }
    }

    private static PlaceDiscovery.Delivered delivery(List<PlaceDiscovery.Place> places, int total) {
        return new PlaceDiscovery.Delivered(places, List.of(), places.size(), 0, null, total);
    }
}
