package com.pinpop.placeimage.application.service;

import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.placeimage.application.port.out.ImageRepository;
import java.util.*;

/** Read-only composition needs no image processor, object credentials or collection service. */
public final class PlaceImageQueryService implements PlaceImageQueryUseCase {
    private final ImageRepository repository;
    public PlaceImageQueryService(ImageRepository repository) { this.repository = Objects.requireNonNull(repository); }
    @Override public Map<UUID, PlaceImages.Current> current(Collection<UUID> placeIds) {
        if (placeIds == null || placeIds.size() > 50 || placeIds.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("PLACE_IDS");
        if (placeIds.isEmpty()) return Map.of();
        var results = new LinkedHashMap<UUID, PlaceImages.Current>();
        repository.current(Set.copyOf(placeIds)).forEach((id, current) -> results.put(id,
                new PlaceImages.Current(PlaceImages.Status.valueOf(current.status().name()),
                        current.images().stream().map(asset -> new PlaceImages.Asset(asset.id(), asset.objectKey(),
                                asset.order(), asset.width(), asset.height(), asset.bytes(), asset.collectedAt())).toList())));
        return Map.copyOf(results);
    }
}
