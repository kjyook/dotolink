package com.pinpop.community.application.service;

import static com.pinpop.community.application.service.CommunityAssembler.author;

import com.pinpop.community.application.port.in.CommunityFailure;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Reactions;
import com.pinpop.community.application.port.in.CommunityPostUseCase.Stored;
import com.pinpop.community.application.port.in.CommunitySocialUseCase;
import com.pinpop.community.application.port.out.CommunityDegradation;
import com.pinpop.community.application.port.out.CommunitySocialStore;
import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.application.port.out.CommunityTransactions;
import com.pinpop.community.domain.BestWeek;
import com.pinpop.community.domain.CommunityText;
import com.pinpop.community.domain.FeedCursor;
import com.pinpop.community.domain.RateLimit;
import com.pinpop.community.domain.ReportPolicy;
import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import com.pinpop.savedplacecard.application.port.in.sharing.SharedPlaceUseCase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Comments, reactions, BEST, reports and blocks. Counts come from rows at read time; three distinct open reporters hide a
 * post or comment once (conditional update under the target row lock); blocks are one-way and silent.
 */
public final class CommunitySocialService implements CommunitySocialUseCase {
    static final int COMMENT_PAGE = 30;
    static final int BLOCK_PAGE = 30;
    static final int BEST_SIZE = 3;
    static final int BEST_CANDIDATES = 10;
    static final long BEST_CACHE_NANOS = 60_000_000_000L;
    static final String COMMENT_CREATE = "COMMENT_CREATE";

    private final CommunityStore store;
    private final CommunitySocialStore social;
    private final CommunityTransactions transactions;
    private final CommunityAuthorUseCase authors;
    private final CommunityAssembler assembler;
    private final Function<CommentDetail, byte[]> createdComment;
    private final LongSupplier nanos;
    private volatile BestCache bestCache;

    public CommunitySocialService(CommunityStore store, CommunitySocialStore social, CommunityTransactions transactions, CommunityAuthorUseCase authors,
            SharedPlaceUseCase places, Function<CommentDetail, byte[]> createdComment, LongSupplier nanos) {
        this(store, social, transactions, authors, places, createdComment, nanos, CommunityDegradation.NONE);
    }

    public CommunitySocialService(CommunityStore store, CommunitySocialStore social, CommunityTransactions transactions, CommunityAuthorUseCase authors,
            SharedPlaceUseCase places, Function<CommentDetail, byte[]> createdComment, LongSupplier nanos, CommunityDegradation degradation) {
        this.store = store; this.social = social; this.transactions = transactions; this.authors = authors;
        this.assembler = new CommunityAssembler(store, transactions, authors, places, degradation);
        this.createdComment = createdComment; this.nanos = nanos;
    }

    private record BestCache(java.time.LocalDate weekKey, long loadedAt, List<CommunitySocialStore.Scored> top) { }

    @Override public Comments comments(UUID viewer, UUID postId, String cursor) {
        var after = cursor(cursor);
        record Page(Instant now, boolean visible, List<CommunitySocialStore.CommentRow> rows) { }
        var page = transactions.read(() -> {
            boolean visible = store.visiblePost(viewer, postId).isPresent();
            return new Page(store.now(), visible, visible ? social.comments(viewer, postId, after, COMMENT_PAGE + 1) : List.of());
        });
        if (!page.visible()) throw failure(CommunityFailure.Code.POST_NOT_FOUND);
        var rows = page.rows().subList(0, Math.min(page.rows().size(), COMMENT_PAGE));
        String next = page.rows().size() > COMMENT_PAGE ? new FeedCursor(rows.getLast().createdAt(), rows.getLast().id()).encode() : null;
        return new Comments(page.now(), comments(viewer, rows), next);
    }

    @Override public Stored createComment(UUID owner, UUID postId, UUID requestId, String body) {
        String text = CommunityText.comment(body);
        if (text == null) throw failure(CommunityFailure.Code.INVALID_REQUEST);
        String digest = digest(postId.toString(), text);
        var replayed = transactions.read(() -> store.receipt(owner, requestId)).map(receipt -> replay(receipt, digest));
        if (replayed.isPresent()) return replayed.get();
        requireCommentable(transactions.read(() -> store.visiblePost(owner, postId)));
        var me = author(() -> authors.ensure(owner));
        return transactions.write(() -> {
            store.lockOwner(owner);
            var raced = store.receipt(owner, requestId);
            if (raced.isPresent()) return replay(raced.get(), digest);
            var post = social.visiblePostForUpdate(owner, postId).orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
            if (!"VISIBLE".equals(post.moderationState())) throw failure(CommunityFailure.Code.POST_UNDER_REVIEW);
            Instant now = store.now();
            var window = social.commentWindow(owner, now, RateLimit.COMMENT.burstWindow());
            long wait = RateLimit.COMMENT.retryAfterSeconds(now, window.burstCount(), window.burstOldest(), window.dayCount(), window.dayOldest());
            if (wait > 0) throw new CommunityFailure(CommunityFailure.Code.RATE_LIMITED, wait);
            UUID id = UUID.randomUUID();
            social.insertComment(id, postId, owner, text);
            var comment = new Comment(id, text, new com.pinpop.community.application.port.in.CommunityPostUseCase.Author(me.displayName(),
                CommunityAssembler.avatar(me), true), now, null, 1, false);
            byte[] response = createdComment.apply(new CommentDetail(now, comment));
            store.saveReceipt(owner, requestId, COMMENT_CREATE, digest, 201, response);
            return new Stored(201, response);
        });
    }

    @Override public CommentDetail updateComment(UUID owner, UUID commentId, long expectedRevision, String body) {
        String text = CommunityText.comment(body);
        if (text == null) throw failure(CommunityFailure.Code.INVALID_REQUEST);
        transactions.write(() -> {
            store.lockOwner(owner);
            var row = social.ownCommentForUpdate(owner, commentId).orElseThrow(() -> failure(CommunityFailure.Code.COMMENT_NOT_FOUND));
            if (!"VISIBLE".equals(row.moderationState())) throw failure(CommunityFailure.Code.POST_UNDER_REVIEW);
            requireCommentable(store.visiblePost(owner, row.postId()));
            if (row.revision() != expectedRevision) throw failure(CommunityFailure.Code.REVISION_CONFLICT);
            social.updateComment(commentId, text);
            return null;
        });
        record Read(Instant now, java.util.Optional<CommunitySocialStore.CommentRow> row) { }
        var read = transactions.read(() -> new Read(store.now(), social.visibleComment(owner, commentId)));
        var row = read.row().orElseThrow(() -> failure(CommunityFailure.Code.COMMENT_NOT_FOUND));
        return new CommentDetail(read.now(), comments(owner, List.of(row)).getFirst());
    }

    @Override public void deleteComment(UUID owner, UUID commentId) {
        transactions.write(() -> {
            store.lockOwner(owner);
            social.ownCommentForUpdate(owner, commentId).orElseThrow(() -> failure(CommunityFailure.Code.COMMENT_NOT_FOUND));
            social.softDeleteComment(commentId);
            return null;
        });
    }

    @Override public Reactions react(UUID viewer, UUID postId, Kind kind, boolean on) {
        return transactions.write(() -> {
            var post = store.visiblePost(viewer, postId).orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
            if (!"VISIBLE".equals(post.moderationState())) throw failure(CommunityFailure.Code.POST_UNDER_REVIEW);
            social.react(postId, viewer, kind.name(), on);
            return CommunityAssembler.reactions(social.reactions(viewer, postId));
        });
    }

    @Override public Best best(UUID viewer) {
        Instant now = transactions.read(store::now);
        var week = BestWeek.of(now);
        var cache = bestCache;
        long at = nanos.getAsLong();
        if (cache == null || !cache.weekKey().equals(week.weekKey()) || at - cache.loadedAt() >= BEST_CACHE_NANOS) {
            var top = transactions.read(() -> social.ranked(week.start(), week.end(), 0, BEST_CANDIDATES));
            cache = new BestCache(week.weekKey(), at, List.copyOf(top));
            bestCache = cache;
        }
        // Keyed by post: the cached top 10 and later live batches can overlap when ranks moved within the cache window.
        var chosen = new LinkedHashMap<UUID, CommunityStore.PostRow>();
        var candidates = cache.top();
        int offset = BEST_CANDIDATES;
        while (true) {
            var batch = candidates;
            var visible = new LinkedHashMap<UUID, CommunityStore.PostRow>();
            transactions.read(() -> social.visiblePosts(viewer, batch.stream().map(CommunitySocialStore.Scored::postId).toList()))
                .forEach(row -> visible.put(row.id(), row));
            for (var scored : batch) {
                var row = visible.get(scored.postId());
                if (row != null && "VISIBLE".equals(row.moderationState()) && chosen.size() < BEST_SIZE) chosen.putIfAbsent(row.id(), row);
            }
            if (chosen.size() >= BEST_SIZE || batch.size() < BEST_CANDIDATES) break;
            int from = offset;
            candidates = transactions.read(() -> social.ranked(week.start(), week.end(), from, BEST_CANDIDATES));
            offset += BEST_CANDIDATES;
            if (candidates.isEmpty()) break;
        }
        var posts = assembler.posts(viewer, List.copyOf(chosen.values()), true);
        var ranked = new ArrayList<Ranked>(posts.size());
        for (int i = 0; i < posts.size(); i++) ranked.add(new Ranked(i + 1, posts.get(i)));
        return new Best(now, week.weekKey(), ranked);
    }

    @Override public void report(UUID reporter, TargetKind kind, UUID postId, UUID commentId, Reason reason) {
        if (kind == null || reason == null || (postId == null) == (commentId == null)
                || kind == TargetKind.POST && postId == null || kind == TargetKind.COMMENT && commentId == null)
            throw failure(CommunityFailure.Code.INVALID_REQUEST);
        transactions.write(() -> {
            store.lockOwner(reporter); // serializes the daily cap per reporter, in the same order as comment writes
            UUID author;
            UUID target;
            if (postId != null) {
                var post = social.visiblePostForUpdate(reporter, postId).orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
                author = post.authorId();
                target = postId;
            } else {
                var comment = social.visibleComment(reporter, commentId).orElseThrow(() -> failure(CommunityFailure.Code.COMMENT_NOT_FOUND));
                social.lockComment(commentId).orElseThrow(() -> failure(CommunityFailure.Code.COMMENT_NOT_FOUND));
                author = comment.authorId();
                target = commentId;
            }
            if (author.equals(reporter)) throw failure(CommunityFailure.Code.SELF_ACTION_NOT_ALLOWED);
            if (social.reported(reporter, kind.name(), kind == TargetKind.USER ? author : target)) return null;
            Instant now = store.now();
            var window = social.reportWindow(reporter, now.minus(ReportPolicy.DAY));
            if (window.dayCount() >= ReportPolicy.DAILY_MAX)
                throw new CommunityFailure(CommunityFailure.Code.RATE_LIMITED, retryAfter(window.dayOldest(), now));
            boolean inserted = switch (kind) {
                case POST -> social.insertReport(UUID.randomUUID(), reporter, "POST", target, null, null, null, null, reason.name());
                case COMMENT -> social.insertReport(UUID.randomUUID(), reporter, "COMMENT", null, target, null, null, null, reason.name());
                case USER -> social.insertReport(UUID.randomUUID(), reporter, "USER", null, null, author, postId, commentId, reason.name());
            };
            if (inserted && kind != TargetKind.USER && social.openReporters(kind.name(), target) >= ReportPolicy.HIDE_THRESHOLD)
                social.hideIfVisible(kind.name(), target);
            return null;
        });
    }

    @Override public Blocked block(UUID owner, UUID postId, UUID commentId) {
        if ((postId == null) == (commentId == null)) throw failure(CommunityFailure.Code.INVALID_REQUEST);
        UUID[] created = new UUID[2];
        transactions.write(() -> {
            store.lockOwner(owner);
            UUID author = postId != null
                ? store.visiblePost(owner, postId).orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND)).authorId()
                : social.visibleComment(owner, commentId).orElseThrow(() -> failure(CommunityFailure.Code.COMMENT_NOT_FOUND)).authorId();
            if (author.equals(owner)) throw failure(CommunityFailure.Code.SELF_ACTION_NOT_ALLOWED);
            if (social.blockCount(owner) >= ReportPolicy.BLOCK_LIMIT) throw failure(CommunityFailure.Code.BLOCK_LIMIT);
            created[0] = social.block(UUID.randomUUID(), owner, author);
            created[1] = author;
            return null;
        });
        return new Blocked(created[0], assembler.authors(owner, List.of(created[1])).get(created[1]).displayName());
    }

    @Override public Blocks blocks(UUID owner, String cursor) {
        var after = cursor(cursor);
        record Page(Instant now, List<CommunitySocialStore.BlockRow> rows) { }
        var page = transactions.read(() -> new Page(store.now(), social.blocks(owner, after, BLOCK_PAGE + 1)));
        var rows = page.rows().subList(0, Math.min(page.rows().size(), BLOCK_PAGE));
        String next = page.rows().size() > BLOCK_PAGE ? new FeedCursor(rows.getLast().createdAt(), rows.getLast().id()).encode() : null;
        var names = rows.isEmpty() ? Map.<UUID, com.pinpop.community.application.port.in.CommunityPostUseCase.Author>of()
            : assembler.authors(owner, rows.stream().map(CommunitySocialStore.BlockRow::blockedId).toList());
        return new Blocks(page.now(), rows.stream().map(row -> {
            var name = names.get(row.blockedId());
            return new Block(row.id(), name.displayName(), name.avatar(), row.createdAt());
        }).toList(), next);
    }

    @Override public void unblock(UUID owner, UUID blockId) {
        boolean removed = transactions.write(() -> social.unblock(owner, blockId));
        if (!removed) throw failure(CommunityFailure.Code.BLOCK_NOT_FOUND);
    }

    private List<Comment> comments(UUID viewer, List<CommunitySocialStore.CommentRow> rows) {
        if (rows.isEmpty()) return List.of();
        var names = assembler.authors(viewer, rows.stream().map(CommunitySocialStore.CommentRow::authorId).toList());
        return rows.stream().map(row -> new Comment(row.id(), row.body(), names.get(row.authorId()), row.createdAt(), row.editedAt(), row.revision(),
            "HIDDEN".equals(row.moderationState()))).toList();
    }

    private static Stored replay(CommunityStore.Receipt receipt, String digest) {
        if (!COMMENT_CREATE.equals(receipt.operation()) || !receipt.digest().equals(digest)) throw failure(CommunityFailure.Code.IDEMPOTENCY_KEY_REUSED);
        return new Stored(receipt.status(), receipt.body());
    }

    private static FeedCursor cursor(String value) {
        try { return FeedCursor.decode(value); } catch (IllegalArgumentException invalid) { throw failure(CommunityFailure.Code.INVALID_REQUEST); }
    }

    private static long retryAfter(Instant oldest, Instant now) {
        if (oldest == null) return 1;
        long millis = java.time.Duration.between(now, oldest.plus(ReportPolicy.DAY)).toMillis();
        return millis <= 0 ? 1 : (millis + 999) / 1000;
    }

    private static String digest(String... values) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                sha.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                sha.update(bytes);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Comments are written only under a post the writer can see and that is not under review. */
    private static void requireCommentable(java.util.Optional<CommunityStore.PostRow> post) {
        var row = post.orElseThrow(() -> failure(CommunityFailure.Code.POST_NOT_FOUND));
        if (!"VISIBLE".equals(row.moderationState())) throw failure(CommunityFailure.Code.POST_UNDER_REVIEW);
    }

    private static CommunityFailure failure(CommunityFailure.Code code) { return new CommunityFailure(code); }
}
