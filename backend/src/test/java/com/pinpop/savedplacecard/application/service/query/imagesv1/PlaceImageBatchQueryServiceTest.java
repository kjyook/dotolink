package com.pinpop.savedplacecard.application.service.query.imagesv1;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import com.pinpop.placeimage.application.port.in.PlaceImageQueryUseCase;
import com.pinpop.placeimage.application.port.in.PlaceImages;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.savedplacecard.application.port.out.query.imagesv1.PlaceImageOwnerReader;
import com.pinpop.savedplacecard.application.port.out.query.imagesv1.PlaceImageReadTransaction;
import org.junit.jupiter.api.Test;

class PlaceImageBatchQueryServiceTest {
    static final UUID OWNER = UUID.randomUUID(), PLACE = UUID.randomUUID();
    static final String ORIGIN = "https://images.example.test";
    static final PlaceImageReadTransaction DIRECT = new PlaceImageReadTransaction() {
        public <T> T read(Supplier<T> action) { return action.get(); }
    };
    @Test void fiftyCardsAuthorizeOnceAndReadDistinctPlacesOnceInRequestOrder() {
        var ids = java.util.stream.IntStream.range(0, 50).mapToObj(n -> UUID.randomUUID()).toList();
        var ownerCalls = new AtomicInteger(); var imageCalls = new AtomicInteger(); var txCalls = new AtomicInteger();
        var asset = asset(1);
        var service = new PlaceImageBatchQueryService((owner, cards) -> {
            ownerCalls.incrementAndGet(); assertThat(owner).isEqualTo(OWNER); assertThat(cards).isEqualTo(ids);
            var rows = new ArrayList<>(cards.stream().map(id -> new PlaceImageOwnerReader.Card(id, PLACE)).toList());
            Collections.reverse(rows); return rows;
        }, places -> {
            imageCalls.incrementAndGet(); assertThat(places).containsExactly(PLACE);
            return Map.of(PLACE, new PlaceImages.Current(PlaceImages.Status.READY, List.of(asset)));
        }, new PlaceImageReadTransaction() {
            public <T> T read(Supplier<T> action) { txCalls.incrementAndGet(); return action.get(); }
        }, () -> true, ORIGIN);
        var result = (PlaceImageBatch.Found) service.query(new PlaceImageBatch.Query(OWNER, ids));
        assertThat(result.items()).extracting(PlaceImageBatch.Item::cardId).containsExactlyElementsOf(ids);
        assertThat(result.items()).allSatisfy(item -> assertThat(item.images().getFirst().url())
                .isEqualTo(ORIGIN + "/place-images/v1/" + asset.id() + ".webp"));
        assertThat(ownerCalls).hasValue(1); assertThat(imageCalls).hasValue(1); assertThat(txCalls).hasValue(1);
    }
    @Test void missingOtherOwnerOrMixedBatchReturnsOneNotFoundBeforeReadinessOrImageRead() {
        UUID own = UUID.randomUUID(), missing = UUID.randomUUID();
        var service = new PlaceImageBatchQueryService((owner, cards) -> cards.contains(own)
                ? List.of(new PlaceImageOwnerReader.Card(own, PLACE)) : List.of(),
                places -> { throw new AssertionError("unauthorized image read"); }, DIRECT,
                () -> { throw new AssertionError("unauthorized readiness read"); }, ORIGIN);
        for (var ids : List.of(List.of(missing), List.of(own, missing)))
            assertThat(service.query(new PlaceImageBatch.Query(OWNER, ids))).isEqualTo(PlaceImageBatch.Rejected.NOT_FOUND);
    }
    @Test void personalCardsNeedNoSharedImageOrReadinessCall() {
        UUID id = UUID.randomUUID();
        var service = new PlaceImageBatchQueryService((owner, cards) -> List.of(new PlaceImageOwnerReader.Card(id, null)),
                places -> { throw new AssertionError("personal image read"); }, DIRECT,
                () -> { throw new AssertionError("personal readiness read"); }, ORIGIN);
        assertThat(((PlaceImageBatch.Found) service.query(new PlaceImageBatch.Query(OWNER, List.of(id)))).items())
                .containsExactly(new PlaceImageBatch.Item(id, PlaceImageBatch.Status.NOT_COLLECTED, List.of()));
    }
    @Test void zeroThroughThreeAndPendingEmptyFailurePreserveExistingPhotos() {
        for (var status : PlaceImages.Status.values()) for (int count = 0; count <= 3; count++) {
            if (status == PlaceImages.Status.READY && count == 0 || status == PlaceImages.Status.NOT_COLLECTED && count > 0) continue;
            var assets = java.util.stream.IntStream.rangeClosed(1, count).mapToObj(PlaceImageBatchQueryServiceTest::asset).toList();
            UUID card = UUID.randomUUID();
            var result = (PlaceImageBatch.Found) service(card, new PlaceImages.Current(status, assets))
                    .query(new PlaceImageBatch.Query(OWNER, List.of(card)));
            assertThat(result.items().getFirst().images()).hasSize(count);
            assertThat(result.items().getFirst().status().name()).isEqualTo(status.name());
        }
    }
    @Test void corruptProjectionCannotExposeStoredExternalUrlsOrBrokenOrder() {
        var a = asset(1); UUID card = UUID.randomUUID();
        List<PlaceImages.Asset> invalid = List.of(
                new PlaceImages.Asset(a.id(), "https://source.invalid/secret", 1, 100, 100, 1, Instant.EPOCH),
                new PlaceImages.Asset(a.id(), "place-images/v1/" + UUID.randomUUID() + ".webp", 1, 100, 100, 1, Instant.EPOCH),
                new PlaceImages.Asset(a.id(), a.objectKey(), 2, 100, 100, 1, Instant.EPOCH),
                new PlaceImages.Asset(a.id(), a.objectKey(), 1, 1281, 100, 1, Instant.EPOCH));
        for (var corrupt : invalid) assertThat(service(card, new PlaceImages.Current(PlaceImages.Status.READY, List.of(corrupt)))
                .query(new PlaceImageBatch.Query(OWNER, List.of(card)))).isEqualTo(PlaceImageBatch.Rejected.UNAVAILABLE);
        assertThat(service(card, new PlaceImages.Current(PlaceImages.Status.READY, List.of()))
                .query(new PlaceImageBatch.Query(OWNER, List.of(card)))).isEqualTo(PlaceImageBatch.Rejected.UNAVAILABLE);
    }
    @Test void publicInputAndConfiguredOriginAreBounded() {
        UUID card = UUID.randomUUID();
        assertThatThrownBy(() -> new PlaceImageBatch.Query(OWNER, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlaceImageBatch.Query(OWNER, List.of(card, card))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlaceImageBatch.Query(OWNER, java.util.stream.IntStream.range(0, 51).mapToObj(n -> UUID.randomUUID()).toList()))
                .isInstanceOf(IllegalArgumentException.class);
        for (String origin : List.of("http://images.example.test", ORIGIN + "/", ORIGIN + "/a", ORIGIN + "?secret=1", "https://user@images.example.test", "https://IMAGES.example.test", ORIGIN + ":443"))
            assertThatThrownBy(() -> PlaceImageBatch.origin(origin)).isInstanceOf(IllegalArgumentException.class);
    }
    private static PlaceImageBatchQueryService service(UUID card, PlaceImages.Current current) {
        PlaceImageQueryUseCase images = ids -> Map.of(PLACE, current);
        return new PlaceImageBatchQueryService((owner, ids) -> List.of(new PlaceImageOwnerReader.Card(card, PLACE)), images, DIRECT, () -> true, ORIGIN);
    }
    static PlaceImages.Asset asset(int order) {
        UUID id = UUID.randomUUID(); return new PlaceImages.Asset(id, "place-images/v1/" + id + ".webp", order, 100, 80, 200, Instant.EPOCH);
    }
}
