package com.pinpop.community.bootstrap;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPlaceImageUseCase;
import com.pinpop.community.application.port.in.CommunityPostUseCase;
import com.pinpop.community.application.port.in.CommunitySocialUseCase;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * R1/R3 gate in front of every user operation and the R24 operation metric {@code pinpop.community.operation{operation,outcome}};
 * tags are closed vocabularies, never content or identifiers. Only a closed gate answers 503 {@code COMMUNITY_UNAVAILABLE}
 * (before any community DB access); an unknown gate and every unexpected failure behind an open gate answer 503
 * {@code TEMPORARILY_UNAVAILABLE}.
 */
final class GatedCommunityUseCase implements CommunityPostUseCase, CommunityPlaceImageUseCase, CommunitySocialUseCase {
    static final String METRIC = "pinpop.community.operation";
    private final CommunityPostUseCase posts;
    private final CommunityPlaceImageUseCase images;
    private final CommunitySocialUseCase social;
    private final Supplier<CommunityGate.State> gate;
    private final MeterRegistry registry;

    GatedCommunityUseCase(CommunityPostUseCase posts, CommunityPlaceImageUseCase images, CommunitySocialUseCase social, Supplier<CommunityGate.State> gate,
            MeterRegistry registry) {
        this.posts = posts; this.images = images; this.social = social; this.gate = gate; this.registry = registry;
    }

    @Override public void requireAvailable() {
        switch (gate.get()) {
            case OPEN -> { }
            case CLOSED -> throw new CommunityFailure(CommunityFailure.Code.COMMUNITY_UNAVAILABLE);
            case UNKNOWN -> throw new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE);
        }
    }

    @Override public Stored create(UUID owner, UUID requestId, String topic, String body, List<UUID> cardIds) {
        return observe("post_create", () -> posts.create(owner, requestId, topic, body, cardIds));
    }
    @Override public Detail update(UUID owner, UUID postId, long expectedRevision, String topic, String body) {
        return observe("post_update", () -> posts.update(owner, postId, expectedRevision, topic, body));
    }
    @Override public void delete(UUID owner, UUID postId) { observe("post_delete", () -> { posts.delete(owner, postId); return null; }); }
    @Override public Feed feed(UUID viewer, String topic, String cursor) { return observe("feed", () -> posts.feed(viewer, topic, cursor)); }
    @Override public Detail detail(UUID viewer, UUID postId) { return observe("post_detail", () -> posts.detail(viewer, postId)); }
    @Override public Attachable attachable(UUID owner, String cursor) { return observe("attachable", () -> posts.attachable(owner, cursor)); }
    @Override public Attachable attachableCard(UUID owner, UUID cardId) { return observe("attachable", () -> posts.attachableCard(owner, cardId)); }
    @Override public SavedPlace savePlace(UUID viewer, UUID postId, int position, UUID requestId) {
        return observe("place_save", () -> posts.savePlace(viewer, postId, position, requestId));
    }
    @Override public Optional<Image> image(UUID viewer, UUID postId, int position, long deadlineNanos) {
        return observe("place_image", () -> images.image(viewer, postId, position, deadlineNanos));
    }

    @Override public Comments comments(UUID viewer, UUID postId, String cursor) { return observe("comments", () -> social.comments(viewer, postId, cursor)); }
    @Override public Stored createComment(UUID owner, UUID postId, UUID requestId, String body) {
        return observe("comment_create", () -> social.createComment(owner, postId, requestId, body));
    }
    @Override public CommentDetail updateComment(UUID owner, UUID commentId, long expectedRevision, String body) {
        return observe("comment_update", () -> social.updateComment(owner, commentId, expectedRevision, body));
    }
    @Override public void deleteComment(UUID owner, UUID commentId) { observe("comment_delete", () -> { social.deleteComment(owner, commentId); return null; }); }
    @Override public Reactions react(UUID viewer, UUID postId, Kind kind, boolean on) { return observe("reaction", () -> social.react(viewer, postId, kind, on)); }
    @Override public Best best(UUID viewer) { return observe("best", () -> social.best(viewer)); }
    @Override public void report(UUID reporter, TargetKind kind, UUID postId, UUID commentId, Reason reason) {
        observe("report", () -> { social.report(reporter, kind, postId, commentId, reason); return null; });
    }
    @Override public Blocked block(UUID owner, UUID postId, UUID commentId) { return observe("block", () -> social.block(owner, postId, commentId)); }
    @Override public Blocks blocks(UUID owner, String cursor) { return observe("blocks", () -> social.blocks(owner, cursor)); }
    @Override public void unblock(UUID owner, UUID blockId) { observe("unblock", () -> { social.unblock(owner, blockId); return null; }); }

    private <T> T observe(String operation, Supplier<T> action) {
        long started = System.nanoTime();
        String outcome = "ok";
        try {
            requireAvailable();
            return action.get();
        } catch (CommunityFailure failure) {
            outcome = failure.code().name().toLowerCase(java.util.Locale.ROOT);
            throw failure;
        } catch (RuntimeException unavailable) {
            outcome = "temporarily_unavailable";
            throw new CommunityFailure(CommunityFailure.Code.TEMPORARILY_UNAVAILABLE);
        } finally {
            Timer.builder(METRIC).tag("operation", operation).tag("outcome", outcome).register(registry)
                .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }
}
