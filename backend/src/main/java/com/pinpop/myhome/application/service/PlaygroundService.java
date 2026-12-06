package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.*;
import com.pinpop.myhome.domain.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Playground games on the shared My Home wallet. Every monetary request first commits the activity
 * journal prefix (like {@link MyHomeEconomyService}), then runs business and receipt in one owner
 * transaction. Receipt replay precedes synchronization, admission and lazy maintenance.
 */
public final class PlaygroundService implements PlaygroundUseCase {
    /** Double-up-only block reasons beside the round admission codes. */
    private static final String DOUBLE_UP_CHAIN_EXPIRED = "CHAIN_EXPIRED";
    private static final String DOUBLE_UP_LIMIT = "DOUBLE_UP_LIMIT";
    private final MyHomeStore home;
    private final PlaygroundStore store;
    private final PlaygroundRandom random;
    private final MyHomeUnitOfWork transactions;
    private final Function<PlaygroundModels.Terminal, byte[]> encode;
    private final PlaygroundLeague league;

    public PlaygroundService(MyHomeStore home, PlaygroundStore store, PlaygroundRandom random, MyHomeUnitOfWork transactions,
            Function<PlaygroundModels.Terminal, byte[]> encode) {
        this.home = home; this.store = store; this.random = random; this.transactions = transactions; this.encode = encode;
        this.league = new PlaygroundLeague(store, random::nextInt);
    }

    private enum Operation { SCRATCH_OPEN, TEN_START, TEN_FINISH, ODD_EVEN_ROUND, ODD_EVEN_COLLECT }
    private record Request(UUID owner, UUID id, Operation operation, String digest) {}
    private record Context(Instant now, LocalDate today, long balance, AcornPolicy.Pending pending) {}

    @Override public PlaygroundModels.State state(UUID owner) {
        synchronize(owner, null);
        return transactions.transaction(() -> {
            var context = prepare(owner);
            var profile = store.profile(owner, this::name);
            store.issueTickets(owner, context.today());
            var day = store.day(owner, context.today());
            var tickets = store.tickets(owner, context.today());
            var unrevealed = tickets.stream().filter(t -> t.openedAt() != null && t.revealedAt() == null)
                .map(t -> new PlaygroundModels.Ticket(t.id(), t.source().name(), t.prize(), t.openedAt())).toList();
            int available = (int) tickets.stream().filter(t -> t.openedAt() == null).count();
            var active = store.activePlay(owner).map(PlaygroundService::active).orElse(null);
            var chain = store.openChain(owner).map(c -> openChain(c, context, day)).orElse(null);
            var summary = league.summary(owner, profile.tier(), context.now());
            return new PlaygroundModels.State(context.now(), context.today(), context.balance(),
                PlaygroundRules.earnedToday(day.tenReward(), day.net()), available, unrevealed, day.tenPlays(), day.tenBest(), active,
                day.closedReason() == null ? "OPEN" : "CLOSED", day.closedReason(), day.net(), day.lossStreak(), chain, summary,
                profile.displayName(), profile.rankingVisible());
        });
    }

    @Override public PlaygroundModels.Reply openScratch(UUID owner, UUID requestId) {
        var request = request(owner, requestId, Operation.SCRATCH_OPEN);
        return execute(request, context -> {
            admitCredit(context);
            store.issueTickets(owner, context.today());
            var ticket = store.tickets(owner, context.today()).stream().filter(t -> t.openedAt() == null).findFirst()
                .orElseThrow(() -> new PlaygroundFailure(PlaygroundFailure.Code.NO_TICKET));
            int prize = ScratchPrizePolicy.prize(random.nextInt(ScratchPrizePolicy.DRAW_BOUND));
            long balance = context.balance();
            if (prize > 0) {
                balance = credit(context.balance(), prize);
                store.credit(owner, "scratch:" + ticket.id(), "SCRATCH_PRIZE", prize, balance)
                    .ifPresent(insertedAt -> store.recordEarning(owner, prize, insertedAt));
            }
            store.openTicket(owner, ticket.id(), prize, context.now());
            return new PlaygroundModels.ScratchResult(ticket.id(), ticket.source().name(), prize, balance);
        });
    }

    @Override public void revealScratch(UUID owner, UUID ticketId) {
        transactions.transaction(() -> {
            home.lockActiveOwner(owner);
            if (!store.revealTicket(owner, ticketId, store.now())) throw new PlaygroundFailure(PlaygroundFailure.Code.TICKET_NOT_FOUND);
            return null;
        });
    }

    @Override public PlaygroundModels.Reply startTen(UUID owner, UUID requestId) {
        var request = request(owner, requestId, Operation.TEN_START);
        return execute(request, context -> {
            admitSync(context);
            var active = store.activePlay(owner);
            if (active.isPresent()) throw PlaygroundFailure.playInProgress(active(active.get()));
            var day = store.day(owner, context.today());
            if (day.tenPlays() >= PlaygroundRules.TEN_DAILY_PLAYS) throw new PlaygroundFailure(PlaygroundFailure.Code.DAILY_PLAY_LIMIT);
            UUID play = UUID.randomUUID();
            byte[] seed = random.seed();
            store.startPlay(owner, play, context.today(), PlaygroundRules.week(context.today()), seed, context.now());
            store.saveDay(owner, context.today(), new PlaygroundStore.Day(day.tenPlays() + 1, day.tenReward(), day.tenBest(), day.tenBestAt(),
                day.net(), day.lossStreak(), day.closedReason()));
            Instant ends = context.now().plus(PlaygroundRules.TEN_ROUND);
            return new PlaygroundModels.TenStart(play, HexFormat.of().formatHex(seed), context.now(), ends, ends.plus(PlaygroundRules.TEN_FINISH_GRACE));
        });
    }

    @Override public PlaygroundModels.Reply finishTen(UUID owner, UUID requestId, UUID playId, List<PlaygroundUseCase.Move> moves) {
        var request = request(owner, requestId, Operation.TEN_FINISH, playId.toString(), moveDigest(moves));
        return execute(request, context -> {
            admitSync(context);
            var play = store.lockPlay(owner, playId).orElseThrow(() -> new PlaygroundFailure(PlaygroundFailure.Code.PLAY_NOT_FOUND));
            if ("EXPIRED".equals(play.status())) throw new PlaygroundFailure(PlaygroundFailure.Code.PLAY_EXPIRED);
            if ("FINISHED".equals(play.status())) {
                var day = store.day(owner, play.kstDate());
                throw PlaygroundFailure.alreadyFinalized(new PlaygroundModels.FinalizedPlay(play.id(), play.status(), play.score(), play.reward(),
                    day.tenBest() == null ? 0 : day.tenBest()));
            }
            long elapsed = Math.max(0, context.now().toEpochMilli() - play.startedAt().toEpochMilli());
            int maxT = (int) Math.min(AcornTenReplay.ROUND_MS, elapsed + AcornTenReplay.CLOCK_SKEW_MS);
            var replay = AcornTenReplay.replay(play.seed(), moves.stream()
                .map(m -> new AcornTenReplay.Move(m.board(), m.c0(), m.r0(), m.c1(), m.r1(), m.t())).toList(), maxT);
            var day = store.day(owner, play.kstDate());
            int paid = PlaygroundRules.tenReward(replay.score());
            String blocked = null;
            long balance = context.balance();
            if (paid > 0 && (context.pending() == AcornPolicy.Pending.BALANCE_LIMIT || paid > AcornPolicy.MAX_BALANCE - balance)) {
                paid = 0; blocked = "BALANCE_LIMIT";
            }
            if (paid > 0) {
                balance += paid;
                int earned = paid;
                store.credit(owner, "ten:" + play.id(), "TEN_REWARD", paid, balance)
                    .ifPresent(insertedAt -> store.recordEarning(owner, earned, insertedAt));
            }
            boolean best = day.tenBest() == null || replay.score() > day.tenBest();
            var next = new PlaygroundStore.Day(day.tenPlays(), day.tenReward() + paid, best ? replay.score() : day.tenBest(),
                best ? context.now() : day.tenBestAt(), day.net(), day.lossStreak(), day.closedReason());
            store.saveDay(owner, play.kstDate(), next);
            if (replay.score() > 0) store.recordBest(owner, play.weekStart(), replay.score(), context.now());
            store.finishPlay(owner, play.id(), new PlaygroundStore.Finish(requestId, replay.score(), replay.boardsCleared(), paid,
                blocked, replay.truncatedAt(), moveLog(moves)), context.now());
            return new PlaygroundModels.TenFinish(play.id(), replay.score(), replay.boardsCleared(), replay.truncatedAt(), paid,
                blocked, next.tenBest(), balance, PlaygroundRules.earnedToday(next.tenReward(), next.net()));
        });
    }

    @Override public PlaygroundModels.Reply oddEvenRound(UUID owner, UUID requestId, UUID chainId, Integer stake, String guess) {
        var request = chainId == null ? request(owner, requestId, Operation.ODD_EVEN_ROUND, "new", Integer.toString(stake), guess)
            : request(owner, requestId, Operation.ODD_EVEN_ROUND, chainId.toString(), guess);
        var choice = OddEvenPolicy.Guess.valueOf(guess);
        return execute(request, context -> {
            admitSync(context);
            var day = store.day(owner, context.today());
            PlaygroundStore.Chain chain;
            int bet;
            if (chainId == null) {
                if (!OddEvenPolicy.STAKES.contains(stake)) throw new PlaygroundFailure(PlaygroundFailure.Code.INVALID_REQUEST);
                var blocked = admission(day, context, stake);
                if (blocked != null) throw new PlaygroundFailure(PlaygroundFailure.Code.valueOf(blocked.name()));
                // Starting a new chain closes a previous open one: its winnings were already credited.
                store.openChain(owner).ifPresent(open -> store.updateChain(owner, withStatus(open, "COLLECTED"), context.now()));
                chain = new PlaygroundStore.Chain(UUID.randomUUID(), context.today(), 0, stake, stake, "OPEN", context.now());
                bet = stake;
            } else {
                chain = store.chain(owner, chainId).orElseThrow(() -> new PlaygroundFailure(PlaygroundFailure.Code.CHAIN_NOT_FOUND));
                if (!"OPEN".equals(chain.status())) throw PlaygroundFailure.doubleUpUnavailable(DOUBLE_UP_CHAIN_EXPIRED);
                var blocked = doubleUpBlocked(chain, day, context);
                if (blocked != null) throw PlaygroundFailure.doubleUpUnavailable(blocked);
                bet = chain.amount();
            }
            boolean win = OddEvenPolicy.wins(random.nextInt(100));
            int round = chain.rounds() + 1;
            int delta = win ? bet : -bet;
            long balance = context.balance() + delta;
            store.credit(owner, "oddeven:" + chain.id() + ":" + round, "ODD_EVEN_ROUND", delta, balance);
            int net = day.net() + delta;
            int streak = win ? 0 : day.lossStreak() + 1;
            var closed = OddEvenPolicy.closeAfter(net, streak);
            var nextDay = new PlaygroundStore.Day(day.tenPlays(), day.tenReward(), day.tenBest(), day.tenBestAt(), net, streak,
                closed == null ? day.closedReason() : closed.name());
            store.saveDay(owner, context.today(), nextDay);
            Instant expires = win ? context.now().plus(OddEvenPolicy.CHOICE_WINDOW) : null;
            var next = new PlaygroundStore.Chain(chain.id(), chain.kstDate(), round, chain.stake(), win ? bet * 2 : 0, win ? "OPEN" : "LOST", expires);
            if (chainId == null) store.insertChain(owner, next, context.now()); else store.updateChain(owner, next, context.now());
            var after = new Context(context.now(), context.today(), balance, context.pending());
            var blocked = win ? doubleUpBlocked(next, nextDay, after) : null;
            return new PlaygroundModels.OddEvenRound(chain.id(), round, win ? "WIN" : "LOSE",
                OddEvenPolicy.revealedCount(choice, win, random.nextInt(5)), win ? bet * 2 : 0, next.amount(), expires,
                win && blocked == null, blocked, balance, net, nextDay.closedReason());
        });
    }

    @Override public PlaygroundModels.Reply collect(UUID owner, UUID requestId, UUID chainId) {
        var request = request(owner, requestId, Operation.ODD_EVEN_COLLECT, chainId.toString());
        return execute(request, context -> {
            var chain = store.chain(owner, chainId).orElseThrow(() -> new PlaygroundFailure(PlaygroundFailure.Code.CHAIN_NOT_FOUND));
            if ("LOST".equals(chain.status())) throw new PlaygroundFailure(PlaygroundFailure.Code.CHAIN_EXPIRED);
            String status = chain.status();
            if ("OPEN".equals(status)) {
                status = "COLLECTED";
                store.updateChain(owner, withStatus(chain, status), context.now());
            }
            return new PlaygroundModels.Collect(chain.id(), status, context.balance());
        });
    }

    @Override public boolean rankingVisible(UUID owner, boolean visible) {
        return transactions.transaction(() -> {
            prepare(owner);
            store.profile(owner, this::name);
            store.rankingVisible(owner, visible);
            return visible;
        });
    }

    @Override public void joinLeague(UUID owner) {
        synchronize(owner, null);
        transactions.transaction(() -> {
            var context = prepare(owner);
            league.join(owner, store.profile(owner, this::name).tier(), context.now());
            return null;
        });
    }

    @Override public void acknowledgeCelebration(UUID owner, LocalDate weekKey) {
        transactions.transaction(() -> {
            home.lockActiveOwner(owner);
            if (!store.acknowledge(owner, weekKey, store.now())) throw new PlaygroundFailure(PlaygroundFailure.Code.CELEBRATION_NOT_FOUND);
            return null;
        });
    }

    private PlaygroundModels.Reply execute(Request request, Function<Context, Object> business) {
        byte[] replay = synchronize(request.owner(), request);
        if (replay != null) return new PlaygroundModels.Reply(replay);
        return transactions.transaction(() -> {
            home.lockActiveOwner(request.owner());
            byte[] previous = replayed(request);
            if (previous != null) return new PlaygroundModels.Reply(previous);
            var context = prepare(request.owner());
            league.join(request.owner(), store.profile(request.owner(), this::name).tier(), context.now());
            PlaygroundModels.Terminal terminal;
            try { terminal = new PlaygroundModels.Terminal(business.apply(context), null); }
            catch (PlaygroundFailure rejected) {
                if (!rejected.code().terminalReceipt()) throw rejected;
                terminal = new PlaygroundModels.Terminal(null, rejected);
            }
            byte[] envelope = encode.apply(terminal);
            store.recordReceipt(request.owner(), request.id(), request.operation().name(), request.digest(), envelope);
            return new PlaygroundModels.Reply(envelope);
        });
    }

    /** Commits the journal prefix independently, like My Home; returns a replay when already receipted. */
    private byte[] synchronize(UUID owner, Request request) {
        return transactions.transaction(() -> {
            home.lockActiveOwner(owner);
            if (request != null) {
                byte[] previous = replayed(request);
                if (previous != null) return previous;
            }
            home.requireRelease();
            if (!home.activities(owner).isEmpty()) {
                home.bootstrap(owner);
                MyHomeActivitySync.consume(home, owner);
            }
            return null;
        });
    }

    private byte[] replayed(Request request) {
        var receipt = store.receipt(request.owner(), request.id()).orElse(null);
        if (receipt == null) return null;
        if (!receipt.operation().equals(request.operation().name()) || !receipt.digest().equals(request.digest()))
            throw new PlaygroundFailure(PlaygroundFailure.Code.IDEMPOTENCY_KEY_REUSED);
        return receipt.envelope();
    }

    /** Caller holds the owner lock. Bootstraps My Home and applies lazy expiry for this owner. */
    private Context prepare(UUID owner) {
        home.lockActiveOwner(owner);
        home.requireRelease();
        home.bootstrap(owner);
        Instant now = store.now();
        store.expireOverdue(owner, now);
        long balance = home.balance(owner);
        return new Context(now, PlaygroundRules.day(now), balance, home.pending(owner, balance));
    }

    private static void admitSync(Context context) {
        if (context.pending() == AcornPolicy.Pending.BACKLOG) throw new PlaygroundFailure(PlaygroundFailure.Code.ACTIVITY_SYNC_PENDING);
    }

    private static void admitCredit(Context context) {
        admitSync(context);
        if (context.pending() == AcornPolicy.Pending.BALANCE_LIMIT) throw new PlaygroundFailure(PlaygroundFailure.Code.BALANCE_LIMIT);
    }

    private static long credit(long balance, int amount) {
        if (amount > AcornPolicy.MAX_BALANCE - balance) throw new PlaygroundFailure(PlaygroundFailure.Code.BALANCE_LIMIT);
        return balance + amount;
    }

    private static OddEvenPolicy.Blocked admission(PlaygroundStore.Day day, Context context, int stake) {
        // A pending journal reward at the wallet limit blocks any payout at the BALANCE_LIMIT step.
        long limit = context.pending() == AcornPolicy.Pending.BALANCE_LIMIT ? context.balance() : AcornPolicy.MAX_BALANCE;
        return OddEvenPolicy.admission(day.closedReason() != null, context.balance(), stake, day.net(), limit);
    }

    /** Double-up block reason (wire {@code blockedReason}): expiry, then round admission, then the max-round limit; null when allowed. */
    private static String doubleUpBlocked(PlaygroundStore.Chain chain, PlaygroundStore.Day day, Context context) {
        if (chain.choiceExpiresAt() == null || !chain.choiceExpiresAt().isAfter(context.now())) return DOUBLE_UP_CHAIN_EXPIRED;
        var blocked = admission(day, context, chain.amount());
        if (blocked != null) return blocked.name();
        return chain.rounds() >= OddEvenPolicy.MAX_ROUNDS ? DOUBLE_UP_LIMIT : null;
    }

    private PlaygroundModels.OpenChain openChain(PlaygroundStore.Chain chain, Context context, PlaygroundStore.Day day) {
        var blocked = doubleUpBlocked(chain, day, context);
        return new PlaygroundModels.OpenChain(chain.id(), chain.rounds(), chain.amount(), chain.choiceExpiresAt(), blocked == null, blocked);
    }

    private static PlaygroundStore.Chain withStatus(PlaygroundStore.Chain chain, String status) {
        return new PlaygroundStore.Chain(chain.id(), chain.kstDate(), chain.rounds(), chain.stake(), chain.amount(), status, chain.choiceExpiresAt());
    }

    private static PlaygroundModels.ActivePlay active(PlaygroundStore.Play play) {
        return new PlaygroundModels.ActivePlay(play.id(), play.startedAt(), play.endsAt(), play.finishDeadline());
    }

    private String name() {
        return PlaygroundDisplayNames.name(random.nextInt(16), random.nextInt(12), random.nextInt(10_000));
    }

    /** Board as long plus five ints per move (28 bytes); the decoder bounds the count to 800. */
    private static byte[] moveLog(List<PlaygroundUseCase.Move> moves) {
        var log = ByteBuffer.allocate(moves.size() * 28);
        for (var m : moves) log.putLong(m.board()).putInt(m.c0()).putInt(m.r0()).putInt(m.c1()).putInt(m.r1()).putInt(m.t());
        return log.array();
    }

    private static String moveDigest(List<PlaygroundUseCase.Move> moves) {
        var parts = new ArrayList<String>();
        for (var m : moves) parts.add(m.board() + "," + m.c0() + "," + m.r0() + "," + m.c1() + "," + m.r1() + "," + m.t());
        return String.join(";", parts);
    }

    private static Request request(UUID owner, UUID id, Operation operation, String... values) {
        if (id.version() != 4 || id.variant() != 2) throw new PlaygroundFailure(PlaygroundFailure.Code.INVALID_REQUEST);
        StringBuilder body = new StringBuilder();
        for (String value : values) body.append(value.length()).append(':').append(value);
        try {
            return new Request(owner, id, operation, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(body.toString().getBytes(StandardCharsets.UTF_8))));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
