package com.pinpop.placeenrichment.domain.persistence;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;

/** Chooses membership after the store has locked the root and checked each image's current authority. */
public final class ProgressivePhotoMembership {
    private static final int LIMIT = 3;

    private ProgressivePhotoMembership() {}

    public record Image(UUID id, String hash, boolean normalResolution, UUID sourceUseId) {
        @Override public String toString() { return "ProgressivePhotoMembership.Image[redacted]"; }
    }

    /** Previous contains the still-displayable images from before this refresh, in their original order. */
    public static List<Image> choose(List<Image> previous, List<Image> uploaded,
            BiPredicate<UUID, UUID> mayCombine) {
        var oldHashes = new HashSet<String>();
        previous.forEach(image -> oldHashes.add(image.hash()));
        boolean normalAvailable = previous.stream().anyMatch(Image::normalResolution)
            || uploaded.stream().anyMatch(Image::normalResolution);
        var chosen = new ArrayList<Image>(LIMIT);
        var hashes = new HashSet<String>();

        for (Image image : uploaded) {
            if (!oldHashes.contains(image.hash())) add(image, normalAvailable, mayCombine, chosen, hashes);
        }
        if (chosen.isEmpty()) return List.copyOf(previous);
        for (Image image : previous) add(image, normalAvailable, mayCombine, chosen, hashes);
        return chosen.size() < previous.size() ? List.copyOf(previous) : List.copyOf(chosen);
    }

    private static void add(Image image, boolean normalAvailable, BiPredicate<UUID, UUID> mayCombine,
            List<Image> chosen, HashSet<String> hashes) {
        if (chosen.size() == LIMIT || normalAvailable && !image.normalResolution() || hashes.contains(image.hash())) return;
        if (chosen.stream().anyMatch(retained -> !mayCombine.test(retained.sourceUseId(), image.sourceUseId()))) return;
        chosen.add(image);
        hashes.add(image.hash());
    }
}
