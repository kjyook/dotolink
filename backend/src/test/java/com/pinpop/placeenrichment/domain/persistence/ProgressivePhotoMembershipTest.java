package com.pinpop.placeenrichment.domain.persistence;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ProgressivePhotoMembershipTest {
    private final UUID naver = UUID.randomUUID();
    private final UUID web = UUID.randomUUID();

    @Test void uploadsPrecedeStillDisplayableOldPhotosWithoutReducingTheCount() {
        var first = photo("A", true, naver);
        var second = photo("B", true, naver);
        var third = photo("C", true, naver);
        var uploaded = photo("D", true, web);
        var duplicate = photo("A", true, web);
        assertThat(ProgressivePhotoMembership.choose(List.of(first, second, third), List.of(uploaded, duplicate),
            (a, b) -> true)).containsExactly(uploaded, first, second);
        assertThat(ProgressivePhotoMembership.choose(List.of(first, second, third), List.of(duplicate),
            (a, b) -> true)).containsExactly(first, second, third);
        assertThat(ProgressivePhotoMembership.choose(List.of(first, second), List.of(uploaded),
            (a, b) -> true)).containsExactly(uploaded, first, second);
    }

    @Test void waitsForEnoughNormalPhotosToReplaceOldFallbacks() {
        var old = List.of(photo("A", false, naver), photo("B", false, naver));
        var first = photo("C", true, naver);
        var second = photo("D", true, naver);
        assertThat(ProgressivePhotoMembership.choose(old, List.of(first), UUID::equals)).isEqualTo(old);
        assertThat(ProgressivePhotoMembership.choose(old, List.of(first, second), UUID::equals)).containsExactly(first, second);
    }

    @Test void retainsOldMembershipWhenSourcesCannotBeCombined() {
        var firstOld = photo("A", true, naver);
        var secondOld = photo("B", true, naver);
        var fresh = photo("C", true, web);
        assertThat(ProgressivePhotoMembership.choose(List.of(firstOld, secondOld), List.of(fresh),
            UUID::equals)).containsExactly(firstOld, secondOld);
        assertThat(ProgressivePhotoMembership.choose(List.of(firstOld), List.of(fresh),
            UUID::equals)).containsExactly(fresh);
    }

    @Test void doesNotUseLowResolutionUploadsToFillANormalSet() {
        var normal = photo("A", true, naver);
        var thumbnail = photo("B", false, naver);
        assertThat(ProgressivePhotoMembership.choose(List.of(normal), List.of(thumbnail), UUID::equals))
            .containsExactly(normal);
        assertThat(ProgressivePhotoMembership.choose(List.of(), List.of(thumbnail), UUID::equals))
            .containsExactly(thumbnail);
    }

    private static ProgressivePhotoMembership.Image photo(String hash, boolean normal, UUID use) {
        return new ProgressivePhotoMembership.Image(UUID.randomUUID(), hash, normal, use);
    }
}
