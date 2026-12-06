package com.pinpop.myhome.application.port.in;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Inbound playground values; wire mapping stays in the API adapter. */
public final class PlaygroundModels {
    private PlaygroundModels() {}

    public record Ticket(UUID ticketId, String source, int prize, Instant openedAt) {}
    public record ActivePlay(UUID playId, Instant startedAt, Instant endsAt, Instant finishDeadline) {}
    public record OpenChain(UUID chainId, int round, int chainAmount, Instant choiceExpiresAt, boolean doubleUpAllowed, String blockedReason) {}
    public record Celebration(LocalDate weekKey, String previousTier, String newTier, String outcome, int rank, int reward, String creditStatus) {}
    public record League(String tier, LocalDate weekKey, int points, Integer rank, int groupSize, String state, Celebration celebration) {}
    public record State(Instant serverTime, LocalDate kstDate, long balance, int earnedToday, int ticketsAvailable, List<Ticket> unrevealed,
            int tenPlaysUsed, Integer tenBestToday, ActivePlay activePlay, String oddEvenStatus, String closedReason, int netToday,
            int lossStreak, OpenChain openChain, League league, String displayName, boolean rankingVisible) {
        public State { unrevealed = List.copyOf(unrevealed); }
    }
    public record ScratchResult(UUID ticketId, String source, int prize, long balance) {}
    public record TenStart(UUID playId, String seed, Instant startedAt, Instant endsAt, Instant finishDeadline) {}
    public record TenFinish(UUID playId, int score, int boardsCleared, Integer truncatedAt, int reward,
            String rewardBlocked, int dailyBest, long balance, int earnedToday) {}
    public record OddEvenRound(UUID chainId, int round, String outcome, int revealedCount, int credited, int chainAmount,
            Instant choiceExpiresAt, boolean doubleUpAllowed, String blockedReason, long balance, int netToday, String closedReason) {}
    public record Collect(UUID chainId, String status, long balance) {}
    public record FinalizedPlay(UUID playId, String status, int score, int reward, int dailyBest) {}
    public record RankingRow(int rank, String displayName, String bodyId, String outfitId, long value, boolean anonymous, boolean isMe) {}
    public record Ranking(String board, LocalDate periodKey, List<RankingRow> rows, Integer meRank, Long meValue, boolean meHidden) {
        public Ranking { rows = List.copyOf(rows); }
    }
    /** Exactly one of value and failure; the API codec frames it into the stored receipt. */
    public record Terminal(Object value, PlaygroundFailure failure) {
        public Terminal {
            if ((value == null) == (failure == null)) throw new IllegalArgumentException("terminal needs a value or a failure");
        }
    }
    /** Opaque framed receipt bytes: 4-byte status followed by the JSON body. */
    public record Reply(byte[] representation) {
        public Reply { representation = Objects.requireNonNull(representation).clone(); }
        @Override public byte[] representation() { return representation.clone(); }
    }
}
