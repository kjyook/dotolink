package com.pinpop.myhome.application.port.in;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Monetary commands return the stored terminal receipt; reads and settings are not receipted. */
public interface PlaygroundUseCase {
    PlaygroundModels.State state(UUID owner);
    PlaygroundModels.Reply openScratch(UUID owner, UUID requestId);
    void revealScratch(UUID owner, UUID ticketId);
    PlaygroundModels.Reply startTen(UUID owner, UUID requestId);
    PlaygroundModels.Reply finishTen(UUID owner, UUID requestId, UUID playId, List<Move> moves);
    PlaygroundModels.Reply oddEvenRound(UUID owner, UUID requestId, UUID chainId, Integer stake, String guess);
    PlaygroundModels.Reply collect(UUID owner, UUID requestId, UUID chainId);
    boolean rankingVisible(UUID owner, boolean visible);
    void acknowledgeCelebration(UUID owner, LocalDate weekKey);
    /** First-request league membership for entries that read the league before any other playground call. */
    void joinLeague(UUID owner);

    /** {@code [board, c0, r0, c1, r1, t]} exactly as submitted; replay decides validity. */
    record Move(long board, int c0, int r0, int c1, int r1, int t) {}
}
