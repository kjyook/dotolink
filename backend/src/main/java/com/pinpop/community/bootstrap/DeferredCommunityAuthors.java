package com.pinpop.community.bootstrap;

import com.pinpop.myhome.application.port.in.author.CommunityAuthorUseCase;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;

/** Resolves the My Home author port per call; it is registered during the same startup phase as the community. */
final class DeferredCommunityAuthors implements CommunityAuthorUseCase {
    private final ObjectProvider<CommunityAuthorUseCase> authors;

    DeferredCommunityAuthors(ObjectProvider<CommunityAuthorUseCase> authors) { this.authors = authors; }

    @Override public boolean ready() { var current = authors.getIfAvailable(); return current != null && current.ready(); }
    @Override public Author ensure(UUID owner) { return current().ensure(owner); }
    @Override public Map<UUID, Author> lookup(Collection<UUID> owners) { return current().lookup(owners); }

    private CommunityAuthorUseCase current() {
        var current = authors.getIfAvailable();
        if (current == null) throw new Unavailable();
        return current;
    }
}
