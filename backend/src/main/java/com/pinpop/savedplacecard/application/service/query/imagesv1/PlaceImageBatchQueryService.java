package com.pinpop.savedplacecard.application.service.query.imagesv1;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import com.pinpop.placeimage.application.port.in.PlaceImageQueryUseCase;
import com.pinpop.placeimage.application.port.in.PlaceImages;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.QueryPlaceImagesUseCase;
import com.pinpop.savedplacecard.application.port.out.query.imagesv1.PlaceImageOwnerReader;
import com.pinpop.savedplacecard.application.port.out.query.imagesv1.PlaceImageReadTransaction;

/** One owner read, then one shared image read inside the same read-only snapshot. */
public final class PlaceImageBatchQueryService implements QueryPlaceImagesUseCase {
    private final PlaceImageOwnerReader owners;
    private final PlaceImageQueryUseCase images;
    private final PlaceImageReadTransaction transactions;
    private final BooleanSupplier readiness;
    private final String origin;
    public PlaceImageBatchQueryService(PlaceImageOwnerReader owners, PlaceImageQueryUseCase images,
            PlaceImageReadTransaction transactions, BooleanSupplier readiness, String origin) {
        this.owners = owners; this.images = images; this.transactions = transactions;
        this.readiness = readiness; this.origin = PlaceImageBatch.origin(origin);
    }
    @Override public PlaceImageBatch.Result query(PlaceImageBatch.Query query) {
        try { return transactions.read(() -> read(query)); }
        catch (RuntimeException failure) { return PlaceImageBatch.Rejected.UNAVAILABLE; }
    }
    private PlaceImageBatch.Result read(PlaceImageBatch.Query query) {
        List<PlaceImageOwnerReader.Card> rows = owners.ownedActive(query.ownerId(), query.cardIds());
        Map<UUID, PlaceImageOwnerReader.Card> cards = new HashMap<>();
        for (var row : rows) {
            if (!query.cardIds().contains(row.id()) || cards.put(row.id(), row) != null)
                return PlaceImageBatch.Rejected.UNAVAILABLE;
        }
        if (cards.size() != query.cardIds().size()) return PlaceImageBatch.Rejected.NOT_FOUND;
        var providerIds = rows.stream().map(PlaceImageOwnerReader.Card::providerPlaceId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        Map<UUID, PlaceImages.Current> current = Map.of();
        if (!providerIds.isEmpty()) {
            if (!readiness.getAsBoolean()) return PlaceImageBatch.Rejected.UNAVAILABLE;
            current = images.current(providerIds);
            if (!new HashSet<>(providerIds).equals(current.keySet())) return PlaceImageBatch.Rejected.UNAVAILABLE;
        }
        List<PlaceImageBatch.Item> items = new ArrayList<>();
        for (UUID cardId : query.cardIds()) {
            UUID placeId = cards.get(cardId).providerPlaceId();
            if (placeId == null) {
                items.add(new PlaceImageBatch.Item(cardId, PlaceImageBatch.Status.NOT_COLLECTED, List.of()));
                continue;
            }
            PlaceImages.Current set = current.get(placeId);
            if (set == null || set.status() == null || set.images().size() > 3
                    || set.status() == PlaceImages.Status.READY && set.images().isEmpty()
                    || set.status() == PlaceImages.Status.NOT_COLLECTED && !set.images().isEmpty())
                return PlaceImageBatch.Rejected.UNAVAILABLE;
            List<PlaceImageBatch.Image> projection = new ArrayList<>();
            var ids = new HashSet<UUID>();
            for (int index = 0; index < set.images().size(); index++) {
                var asset = set.images().get(index);
                if (asset.id() == null || !ids.add(asset.id()) || asset.order() != index + 1
                        || asset.width() < 1 || asset.height() < 1 || asset.width() > 1280 || asset.height() > 1280
                        || !("place-images/v1/" + asset.id() + ".webp").equals(asset.objectKey()))
                    return PlaceImageBatch.Rejected.UNAVAILABLE;
                projection.add(new PlaceImageBatch.Image(asset.id(), origin + "/" + asset.objectKey(),
                        asset.width(), asset.height(), asset.order(), "장소 사진 " + asset.order()));
            }
            items.add(new PlaceImageBatch.Item(cardId, PlaceImageBatch.Status.valueOf(set.status().name()), projection));
        }
        return new PlaceImageBatch.Found(items);
    }
}
