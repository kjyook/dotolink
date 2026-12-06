package com.pinpop.savedplacecard.application.service.libraryux;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import com.pinpop.savedplacecard.application.port.out.libraryux.RecentVisitsRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;
import org.junit.jupiter.api.Test;

class ReadRecentVisitsServiceTest {
    private final UUID owner = UUID.randomUUID(), card = UUID.randomUUID();
    private final Instant time = Instant.parse("2026-10-03T09:00:00.123456Z");
    private final AtomicInteger reads = new AtomicInteger();
    private final SavedPlaceLibraryTransactions transactions = new SavedPlaceLibraryTransactions() {
        public <T> T read(Supplier<T> action) { reads.incrementAndGet(); return action.get(); }
        public <T> T write(Supplier<T> action) { throw new AssertionError("unexpected write"); }
    };
    private RecentVisitsRepository.Visit visit(UUID id, String name, Instant at) {
        return new RecentVisitsRepository.Visit(owner, id, card, name, at);
    }
    private ReadRecentVisitsUseCase.Result read(long count, RecentVisitsRepository.Visit... visits) {
        return new ReadRecentVisitsService(id -> {
            assertThat(id).isEqualTo(owner);
            return new RecentVisitsRepository.Snapshot(count, List.of(visits));
        }, transactions).read(owner);
    }
    @Test void preservesRetainedCountAndEmptyActiveListWithoutRetryOrWrite() {
        for (long count : new long[]{0, 10, 11, 20, 21, 9_007_199_254_740_991L}) {
            assertThat(read(count)).isEqualTo(new ReadRecentVisitsUseCase.Result.Success(count, List.of()));
        }
        assertThat(reads).hasValue(6);
    }
    @Test void rejectsUnsafeCountsAndCountSmallerThanTheList() {
        for (long count : new long[]{-1, Long.MIN_VALUE, 9_007_199_254_740_992L, Long.MAX_VALUE}) assertInternal(read(count));
        assertInternal(read(0, visit(UUID.randomUUID(), "Place", time)));
    }
    @Test void ordersUuidTiesUnsignedAndAllowsRevisits() {
        var a = visit(UUID.fromString("7fffffff-ffff-4fff-8fff-ffffffffffff"), "Place", time);
        var b = visit(UUID.fromString("80000000-0000-4000-8000-000000000000"), "Place", time);
        assertThat(read(21, a, b)).isInstanceOf(ReadRecentVisitsUseCase.Result.Success.class);
        assertInternal(read(2, b, a));
        assertInternal(read(2, a, a));
        assertInternal(read(2, b, visit(UUID.randomUUID(), "Place", time.minusSeconds(1))));
    }
    @Test void validatesNamesDatesAndOwnerBeforeReturningPrivateRows() {
        for (String name : new String[]{"", "a".repeat(1025), "가".repeat(342), "\ud800", "\udc00"})
            assertInternal(read(1, visit(UUID.randomUUID(), name, time)));
        assertThat(read(1, visit(UUID.randomUUID(), "𠮷".repeat(256), time))).isInstanceOf(ReadRecentVisitsUseCase.Result.Success.class);
        for (Instant at : new Instant[]{Instant.EPOCH.minusNanos(1000), Instant.parse("+10000-01-01T00:00:00Z"), time.plusNanos(1)})
            assertInternal(read(1, visit(UUID.randomUUID(), "Place", at)));
        assertInternal(read(1, new RecentVisitsRepository.Visit(UUID.randomUUID(), UUID.randomUUID(), card, "Other owner", time)));
        assertInternal(read(1, visit(null, "Place", time)));
    }
    @Test void closesOversizedProjectionAndUnavailableTransaction() {
        var values = java.util.stream.IntStream.range(0,11).mapToObj(i -> visit(UUID.randomUUID(), "Place", time.plusSeconds(i)))
                .toArray(RecentVisitsRepository.Visit[]::new);
        assertInternal(read(11, values));
        var service = new ReadRecentVisitsService(id -> { throw new SavedPlaceLibraryTransactions.Failure(
                SavedPlaceLibraryTransactions.FailureKind.TEMPORARILY_UNAVAILABLE, new RuntimeException("private data")); }, transactions);
        assertThat(service.read(owner)).isEqualTo(new ReadRecentVisitsUseCase.Result.Failure(ReadRecentVisitsUseCase.Reason.TEMPORARILY_UNAVAILABLE));
        assertThat(reads).hasValue(2);
    }
    private static void assertInternal(ReadRecentVisitsUseCase.Result result) {
        assertThat(result).isEqualTo(new ReadRecentVisitsUseCase.Result.Failure(ReadRecentVisitsUseCase.Reason.INTERNAL_ERROR));
    }
}
