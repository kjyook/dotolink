package com.pinpop.community.application.service;

import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.community.application.port.in.CommunityOperatorUseCase;
import com.pinpop.community.application.port.out.CommunityOperatorStore;
import com.pinpop.community.application.port.out.CommunityStore;
import com.pinpop.community.application.port.out.CommunityTransactions;
import com.pinpop.community.domain.FeedCursor;
import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Operator review queue and decisions. Every call re-checks an ACTIVE operator account holding {@code SUPPORT_MANAGE} inside
 * the same transaction; decisions close the target's OPEN reports, write one audit row and replay by Idempotency-Key.
 */
public final class CommunityOperatorService implements CommunityOperatorUseCase {
    static final int PAGE = 30;
    static final String MODERATE = "MODERATE";
    private final CommunityStore store;
    private final CommunityOperatorStore operators;
    private final CommunityTransactions transactions;
    private final OperatorAuthority authority;
    private final CommunityAuthorUseCase authors;

    public CommunityOperatorService(CommunityStore store, CommunityOperatorStore operators, CommunityTransactions transactions,
            OperatorAuthority authority, CommunityAuthorUseCase authors) {
        this.store = store; this.operators = operators; this.transactions = transactions; this.authority = authority; this.authors = authors;
    }

    private record Row(CommunityOperatorStore.Group group, String state, String snapshot, UUID author) { }
    private record Page(Instant now, List<Row> rows, String next) { }

    @Override public Queue reports(UUID actor, String cursor) {
        FeedCursor after;
        try { after = FeedCursor.decode(cursor); } catch (IllegalArgumentException invalid) { throw failure(Failure.Code.INVALID_REQUEST); }
        // Write template: the operator account check takes a row lock.
        var page = transactions.write(() -> {
            authorize(actor);
            var groups = operators.openGroups(after == null ? null : after.createdAt(), after == null ? null : after.id(), PAGE + 1);
            var visible = groups.subList(0, Math.min(groups.size(), PAGE));
            var rows = new ArrayList<Row>(visible.size());
            for (var group : visible) rows.add(row(group));
            String next = groups.size() > PAGE ? new FeedCursor(visible.getLast().lastAt(), visible.getLast().key()).encode() : null;
            return new Page(store.now(), rows, next);
        });
        var owners = page.rows().stream().map(Row::author).filter(java.util.Objects::nonNull).distinct().toList();
        var names = owners.isEmpty() ? java.util.Map.<UUID, CommunityAuthorUseCase.Author>of() : authorsOrEmpty(owners);
        return new Queue(page.now(), page.rows().stream().map(row -> {
            var group = row.group();
            var name = row.author() == null ? null : names.get(row.author());
            return new Item(group.kind(), group.key(), row.state(), group.reports(), group.reasons(), group.lastAt(), row.snapshot(),
                name == null ? CommunityAuthorUseCase.ANONYMOUS : name.displayName());
        }).toList(), page.next());
    }

    @Override public void moderate(UUID actor, UUID requestId, String targetKind, UUID targetId, Action action) {
        if (requestId == null || targetId == null || action == null || targetKind == null) throw failure(Failure.Code.INVALID_REQUEST);
        if (!List.of("POST", "COMMENT", "USER").contains(targetKind)) throw failure(Failure.Code.INVALID_REQUEST);
        if ("USER".equals(targetKind) && action != Action.DISMISS) throw failure(Failure.Code.INVALID_REQUEST);
        String digest = digest(targetKind, targetId.toString(), action.name());
        transactions.write(() -> {
            authorize(actor);
            store.lockOwner(actor);
            var previous = store.receipt(actor, requestId);
            if (previous.isPresent()) {
                if (!MODERATE.equals(previous.get().operation()) || !previous.get().digest().equals(digest)) throw failure(Failure.Code.IDEMPOTENCY_KEY_REUSED);
                return null;
            }
            UUID audited = targetId;
            switch (targetKind) {
                case "POST", "COMMENT" -> {
                    var found = "POST".equals(targetKind) ? operators.post(targetId, true) : operators.comment(targetId, true);
                    if (found.isEmpty()) {
                        // Deleted content can keep open reports in the queue; only DISMISS clears them.
                        if (action != Action.DISMISS || operators.closeReports(targetKind, targetId, "DISMISSED") == 0) throw failure(Failure.Code.NOT_FOUND);
                    } else {
                        UUID id = found.get().id();
                        switch (action) {
                            case RESTORE -> { operators.setState(targetKind, id, "VISIBLE"); operators.closeReports(targetKind, id, "DISMISSED"); }
                            case REMOVE -> { operators.setState(targetKind, id, "REMOVED"); operators.closeReports(targetKind, id, "UPHELD"); }
                            case DISMISS -> operators.closeReports(targetKind, id, "DISMISSED");
                        }
                    }
                }
                default -> {
                    UUID user = operators.reportedUser(targetId).orElseThrow(() -> failure(Failure.Code.NOT_FOUND));
                    operators.closeReports("USER", user, "DISMISSED");
                    audited = user;
                }
            }
            operators.audit(UUID.randomUUID(), actor, targetKind, audited, action.name());
            store.saveReceipt(actor, requestId, MODERATE, digest, 204, new byte[0]);
            return null;
        });
    }

    private Row row(CommunityOperatorStore.Group group) {
        return switch (group.kind()) {
            case "POST" -> operators.post(group.target(), false).map(c -> new Row(group, c.state(), c.body(), c.authorId()))
                .orElse(new Row(group, "DELETED", null, null));
            case "COMMENT" -> operators.comment(group.target(), false).map(c -> new Row(group, c.state(), c.body(), c.authorId()))
                .orElse(new Row(group, "DELETED", null, null));
            default -> {
                var context = group.contextPostId() != null ? operators.post(group.contextPostId(), false)
                    : group.contextCommentId() != null ? operators.comment(group.contextCommentId(), false) : java.util.Optional.<CommunityOperatorStore.Content>empty();
                yield new Row(group, "USER", context.map(CommunityOperatorStore.Content::body).orElse(null), group.target());
            }
        };
    }

    private void authorize(UUID actor) {
        if (actor == null) throw failure(Failure.Code.OPERATOR_FORBIDDEN);
        var state = authority.lockAccounts(List.of(actor)).get(actor);
        if (state != OperatorAuthority.AccountState.ACTIVE || !authority.capabilities(actor).contains(OperatorAuthority.Capability.SUPPORT_MANAGE))
            throw failure(Failure.Code.OPERATOR_FORBIDDEN);
    }

    private java.util.Map<UUID, CommunityAuthorUseCase.Author> authorsOrEmpty(List<UUID> owners) {
        try { return authors.lookup(owners); } catch (CommunityAuthorUseCase.Unavailable unavailable) { return java.util.Map.of(); }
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

    private static Failure failure(Failure.Code code) { return new Failure(code); }
}
