package com.pinpop.myhome.application.service.author;

import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.application.port.out.MyHomeUnitOfWork;
import com.pinpop.myhome.application.port.out.PlaygroundRandom;
import com.pinpop.myhome.application.port.out.author.CommunityAuthorStore;
import com.pinpop.myhome.domain.PlaygroundDisplayNames;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Reuses the playground generator; a profile created here stays out of the rankings ({@code ranking_visible=false}). */
public final class CommunityAuthorService implements CommunityAuthorUseCase {
    static final int NAME_ATTEMPTS = 8;
    static final int LOOKUP_LIMIT = 200;
    private final BooleanSupplier ready;
    private final MyHomeStore home;
    private final CommunityAuthorStore store;
    private final MyHomeUnitOfWork transactions;
    private final PlaygroundRandom random;

    public CommunityAuthorService(BooleanSupplier ready, MyHomeStore home, CommunityAuthorStore store, MyHomeUnitOfWork transactions,
            PlaygroundRandom random) {
        this.ready = ready; this.home = home; this.store = store; this.transactions = transactions; this.random = random;
    }

    @Override public boolean ready() {
        try { return ready.getAsBoolean(); } catch (RuntimeException unavailable) { return false; }
    }

    @Override public Author ensure(UUID owner) {
        if (owner == null || !ready()) throw new Unavailable();
        try {
            return transactions.transaction(() -> {
                home.lockActiveOwner(owner);
                home.requireRelease();
                home.bootstrap(owner);
                for (int attempt = 0; attempt < NAME_ATTEMPTS; attempt++) {
                    var existing = store.author(owner);
                    if (existing.isPresent()) return author(existing.get());
                    store.insertHidden(owner, PlaygroundDisplayNames.name(random.nextInt(16), random.nextInt(12), random.nextInt(10_000)));
                }
                return store.author(owner).map(CommunityAuthorService::author).orElseThrow(Unavailable::new);
            });
        } catch (Unavailable unavailable) { throw unavailable; }
        catch (RuntimeException unavailable) { throw new Unavailable(); }
    }

    @Override public Map<UUID, Author> lookup(Collection<UUID> owners) {
        if (owners.isEmpty()) return Map.of();
        if (owners.size() > LOOKUP_LIMIT || owners.stream().anyMatch(java.util.Objects::isNull) || !ready()) throw new Unavailable();
        try {
            var result = new LinkedHashMap<UUID, Author>();
            store.authors(owners).forEach((owner, row) -> result.put(owner, author(row)));
            return Map.copyOf(result);
        } catch (RuntimeException unavailable) { throw new Unavailable(); }
    }

    private static Author author(CommunityAuthorStore.Row row) {
        return new Author(row.displayName(), row.bodyId(), row.bodyId() == null ? null : row.outfitId());
    }
}
