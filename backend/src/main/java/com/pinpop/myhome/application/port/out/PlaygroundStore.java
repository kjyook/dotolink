package com.pinpop.myhome.application.port.out;

import com.pinpop.myhome.domain.LeaguePolicy;
import com.pinpop.myhome.domain.ScratchPrizePolicy;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Playground persistence. Owner methods run inside the bootstrap-owned owner transaction after
 * {@link MyHomeStore#lockActiveOwner}. Time is always passed in from {@link #now()} (DB clock).
 */
public interface PlaygroundStore {
    /** DB {@code clock_timestamp()}; tests replace this port to move across KST boundaries. */
    Instant now();
    Instant policyStartedAt();

    record Profile(String displayName, boolean rankingVisible, LeaguePolicy.Tier tier, Instant createdAt) {}
    /** Creates the profile with a generated unique pseudonym when missing. */
    Profile profile(UUID owner, Supplier<String> names);

    record Day(int tenPlays, int tenReward, Integer tenBest, Instant tenBestAt, int net, int lossStreak, String closedReason) {
        public static final Day EMPTY = new Day(0, 0, null, null, 0, 0, null);
    }
    Day day(UUID owner, LocalDate date);
    void saveDay(UUID owner, LocalDate date, Day day);

    /** Lazily issues the day's DAILY ticket and SAVE/VISIT tickets backed by eligible journal events. */
    void issueTickets(UUID owner, LocalDate date);
    record Ticket(UUID id, ScratchPrizePolicy.Source source, Integer prize, Instant openedAt, Instant revealedAt) {}
    List<Ticket> tickets(UUID owner, LocalDate date);
    void openTicket(UUID owner, UUID ticket, int prize, Instant now);
    boolean revealTicket(UUID owner, UUID ticket, Instant now);

    record Play(UUID id, LocalDate kstDate, LocalDate weekStart, byte[] seed, Instant startedAt, Instant endsAt, Instant finishDeadline,
            String status, UUID finishRequestId, Integer score, Integer reward) {}
    Optional<Play> activePlay(UUID owner);
    Optional<Play> play(UUID owner, UUID id);
    /** Same as {@link #play} under a row lock held until commit; the Worker expiry sweep skips locked rows. */
    Optional<Play> lockPlay(UUID owner, UUID id);
    void startPlay(UUID owner, UUID id, LocalDate day, LocalDate week, byte[] seed, Instant startedAt);
    record Finish(UUID requestId, int score, int boards, int reward, String rewardBlocked, Integer truncatedAt, byte[] moveLog) {}
    void finishPlay(UUID owner, UUID id, Finish finish, Instant now);
    /** Expires the owner's overdue STARTED plays (0 points) and choice-expired open chains. */
    void expireOverdue(UUID owner, Instant now);
    /** Raises the weekly and all-time best when {@code score} beats them. */
    void recordBest(UUID owner, LocalDate week, int score, Instant at);

    record Chain(UUID id, LocalDate kstDate, int rounds, int stake, int amount, String status, Instant choiceExpiresAt) {}
    Optional<Chain> openChain(UUID owner);
    Optional<Chain> chain(UUID owner, UUID id);
    void insertChain(UUID owner, Chain chain, Instant now);
    void updateChain(UUID owner, Chain chain, Instant now);

    /**
     * Appends {@code business_key} to the playground ledger and sets the shared wallet. Returns the ledger row's
     * DB insertion time, or empty when the key already existed (nothing changed).
     */
    Optional<Instant> credit(UUID owner, String businessKey, String reason, int delta, long nextBalance);
    /** Upserts RICH earnings for a positive credit inserted at {@code insertedAt} when the owner is eligible. */
    void recordEarning(UUID owner, long amount, Instant insertedAt);

    record Receipt(String operation, String digest, byte[] envelope) {}
    Optional<Receipt> receipt(UUID owner, UUID requestId);
    void recordReceipt(UUID owner, UUID requestId, String operation, String digest, byte[] envelope);

    void rankingVisible(UUID owner, boolean visible);

    record Member(UUID groupId, LocalDate week, LeaguePolicy.Tier tier, Instant joinedAt, Integer finalPoints, Integer finalRank,
            String outcome, LeaguePolicy.Tier newTier, Integer reward, String creditStatus, Instant celebratedAt, boolean groupSettled) {}
    Optional<Member> member(UUID owner, LocalDate week);
    Optional<Member> latestPriorMember(UUID owner, LocalDate week);
    List<UUID> openGroups(LocalDate week, LeaguePolicy.Tier tier, int limit);
    boolean claimSeat(UUID group);
    UUID createGroup(LocalDate week, LeaguePolicy.Tier tier);
    void join(UUID owner, LocalDate week, UUID group, LeaguePolicy.Tier tier);
    int groupSize(UUID group);
    List<LeaguePolicy.Standing> standings(UUID group, LocalDate week);
    /** Group members whose ranking is public (R16 rank population). */
    java.util.Set<UUID> visibleMembers(UUID group);
    boolean acknowledge(UUID owner, LocalDate week, Instant now);

    /** Worker: oldest unsettled group whose week ended before {@code cutoff}, row-locked SKIP LOCKED. */
    record Group(UUID id, LocalDate week, LeaguePolicy.Tier tier) {}
    Optional<Group> lockSettleableGroup(LocalDate lastSettleableWeek);
    void recordSettlement(Group group, List<LeaguePolicy.Settled> result, Instant now);
    record Credit(UUID owner, LocalDate week, int reward) {}
    List<Credit> uncredited(int limit);
    /** Row-locks the member's settled reward; empty once another Worker recorded a terminal credit status. */
    Optional<Integer> lockUncreditedReward(UUID owner, LocalDate week);
    void markCredit(UUID owner, LocalDate week, String status, Instant now);
    int expireOverduePlays(Instant now, int limit);
    int purgeMoveLogs(Instant before, Instant now, int limit);
    Optional<LocalDate> oldestUnsettledWeek();
}
