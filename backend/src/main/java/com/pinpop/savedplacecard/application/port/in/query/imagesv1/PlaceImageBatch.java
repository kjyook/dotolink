package com.pinpop.savedplacecard.application.port.in.query.imagesv1;

import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Owner-private projection; never carries source addresses or object credentials. */
public final class PlaceImageBatch {
    public static final String SCHEMA = "pinpop-place-images.v1";
    public static final int MAX_CARDS = 50;
    private PlaceImageBatch() { }
    public record Principal(UUID userId) { public Principal { Objects.requireNonNull(userId); } }
    public record Query(UUID ownerId, List<UUID> cardIds) {
        public Query {
            Objects.requireNonNull(ownerId);
            cardIds = List.copyOf(cardIds);
            if (cardIds.isEmpty() || cardIds.size() > MAX_CARDS
                    || cardIds.stream().distinct().count() != cardIds.size()) throw new IllegalArgumentException("IMAGE_QUERY");
        }
    }
    public enum Status { NOT_COLLECTED, READY, EMPTY, FAILED, SKIPPED, PENDING }
    public record Image(UUID id, String url, int width, int height, int order, String label) { }
    public record Item(UUID cardId, Status status, List<Image> images) {
        public Item { images = List.copyOf(images); }
    }
    public sealed interface Result permits Found, Rejected { }
    public record Found(List<Item> items) implements Result { public Found { items = List.copyOf(items); } }
    public enum Rejected implements Result { NOT_FOUND, UNAVAILABLE }

    public static String origin(String value) {
        try {
            URI uri = URI.create(value);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                    || (!uri.getHost().matches("[a-z0-9.-]+") || !uri.getHost().matches(".*[a-z].*")
                    || uri.getHost().length() > 253 || java.util.Arrays.stream(uri.getHost().split("\\.", -1))
                            .anyMatch(label -> !label.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")))
                    || uri.getRawUserInfo() != null || !uri.getRawPath().isEmpty()
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() == 443 || uri.getPort() == 0 || uri.getPort() > 65535
                    || !("https://" + uri.getHost() + (uri.getPort() < 0 ? "" : ":" + uri.getPort())).equals(value)) throw new IllegalArgumentException();
            return value;
        } catch (RuntimeException failure) { throw new IllegalArgumentException("IMAGE_ORIGIN"); }
    }
}
