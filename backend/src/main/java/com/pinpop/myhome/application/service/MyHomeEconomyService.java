package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.*;
import com.pinpop.myhome.domain.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Function;
import static com.pinpop.myhome.domain.HomeRuleViolation.Reason.*;

/** Receipt replay precedes both synchronization and admission. Business and receipt commit together. */
public final class MyHomeEconomyService implements MyHomeEconomyUseCase {
    private final MyHomeStore store;
    private final MyHomeUnitOfWork transactions;
    public MyHomeEconomyService(MyHomeStore store, MyHomeUnitOfWork transactions) { this.store = store; this.transactions = transactions; }
    @Override public MyHomeStorageUseCase.Reply attend(MyHomeCommands.Attendance command) {
        var contract = MyHomeMapping.contract(command.contract());
        var request = request(command.ownerId(), command.requestId(), AcornPolicy.Operation.ATTENDANCE, contract);
        return execute(request, contract, now -> {
            long balance = store.balance(command.ownerId());
            var pending = store.pending(command.ownerId(), balance);
            if (pending == AcornPolicy.Pending.BACKLOG) AcornPolicy.admit(pending, request.operation());
            boolean already = store.attended(command.ownerId(), ActivityPolicy.day(now));
            if (!already) {
                AcornPolicy.admit(pending, request.operation());
                store.attend(command.ownerId(), now, AcornPolicy.credit(balance, 5));
            }
            return terminal(request, contract, already ? "ALREADY_GRANTED" : "GRANTED", already ? 0 : 5, now);
        });
    }
    @Override public MyHomeStorageUseCase.Reply purchase(MyHomeCommands.Purchase command) {
        var contract = MyHomeMapping.contract(command.contract());
        var request = request(command.ownerId(), command.requestId(), AcornPolicy.Operation.PURCHASE, contract,
            command.itemId(), command.catalogVersion(), command.offerVersion(), Long.toString(command.expectedPrice()));
        return execute(request, contract, now -> {
            long balance = store.balance(command.ownerId());
            var decision = AcornPolicy.purchase(contract, store.pending(command.ownerId(), balance), balance, store.inventory(command.ownerId()),
                command.itemId(), command.catalogVersion(), command.offerVersion(), command.expectedPrice());
            if (decision.chargedAmount() > 0) store.purchase(command.ownerId(), command.itemId(), decision.chargedAmount(), decision.balance());
            return terminal(request, contract, decision.outcome().name(), decision.chargedAmount(), now);
        }, command.itemId(), command.catalogVersion());
    }
    @Override public MyHomeStorageUseCase.Reply claim(MyHomeCommands.QuestClaim command) {
        var contract = MyHomeMapping.contract(command.contract());
        var request = request(command.ownerId(), command.requestId(), AcornPolicy.Operation.QUEST_CLAIM, contract,
            command.questId(), command.periodKey(), command.economyVersion());
        return execute(request, contract, now -> {
            long balance = store.balance(command.ownerId());
            var pending = store.pending(command.ownerId(), balance);
            if (pending == AcornPolicy.Pending.BACKLOG) AcornPolicy.admit(pending, request.operation());
            if (!AcornPolicy.VERSION.equals(command.economyVersion())) throw new HomeRuleViolation(CATALOG_VERSION_UNSUPPORTED);
            var definition = QuestPolicy.require(command.questId());
            var quest = store.quest(command.ownerId(), definition, command.periodKey());
            var decision = QuestPolicy.claim(command.questId(), command.periodKey(), command.economyVersion(), quest.progress(),
                quest.claimedAt() != null, now, balance, pending);
            if (!decision.alreadyClaimed()) store.claim(command.ownerId(), quest, now, decision.balance());
            return terminal(request, contract, decision.alreadyClaimed() ? "ALREADY_CLAIMED" : "CLAIMED", decision.amount(), now);
        });
    }
    private MyHomeStorageUseCase.Reply execute(ReceiptPolicy.Request request, HomeCatalog.Contract contract,
            Function<Instant, HomeSnapshot.MonetaryTerminal> business) {
        return execute(request, contract, business, null, null);
    }
    private MyHomeStorageUseCase.Reply execute(ReceiptPolicy.Request request, HomeCatalog.Contract contract,
            Function<Instant, HomeSnapshot.MonetaryTerminal> business, String offerId, String bodyCatalogVersion) {
        byte[] previous = transactions.transaction(() -> {
            byte[] replay = lockedReplay(request);
            if (replay != null) return replay;
            // A new request whose body names the other supported catalog changes nothing.
            if (bodyCatalogVersion != null) MyHomeStorageService.rejectContractMismatch(contract, bodyCatalogVersion);
            store.requireRelease(contract);
            // Only a real journal prefix may commit independently. With no activity,
            // the initial gift belongs to the business/receipt transaction below.
            if (!store.activities(request.ownerId()).isEmpty()) {
                store.bootstrap(request.ownerId());
                MyHomeActivitySync.consume(store, request.ownerId());
            }
            return null;
        });
        if (previous != null) return new MyHomeStorageUseCase.Reply(previous);
        return transactions.transaction(() -> {
            byte[] replay = lockedReplay(request);
            if (replay != null) return new MyHomeStorageUseCase.Reply(replay);
            Instant now = store.requireRelease(contract); store.bootstrap(request.ownerId());
            HomeSnapshot.MonetaryTerminal terminal;
            try { terminal = business.apply(now); }
            catch (HomeRuleViolation rejected) {
                if (!rejected.reason().terminalReceipt()) throw failure(rejected.reason());
                terminal = new HomeSnapshot.MonetaryTerminal(request.requestId(), request.operation(), null, 0, null,
                    rejected.reason(), rejected.reason() == OFFER_CHANGED ? contract.require(offerId) : null, contract);
            }
            return new MyHomeStorageUseCase.Reply(store.recordMonetary(request, terminal));
        });
    }
    private byte[] lockedReplay(ReceiptPolicy.Request request) {
        store.lockActiveOwner(request.ownerId());
        var decision = ReceiptPolicy.afterOwnerLock(request, store.receipt(request.ownerId(), request.requestId()));
        if (decision.action() == ReceiptPolicy.Action.KEY_REUSED) throw failure(IDEMPOTENCY_KEY_REUSED);
        return decision.action() == ReceiptPolicy.Action.REPLAY ? decision.terminalSnapshot() : null;
    }
    private HomeSnapshot.MonetaryTerminal terminal(ReceiptPolicy.Request request, HomeCatalog.Contract contract, String outcome, int amount, Instant now) {
        return new HomeSnapshot.MonetaryTerminal(request.requestId(), request.operation(), outcome, amount, store.snapshot(request.ownerId(), now), null, null, contract);
    }
    private static MyHomeFailure failure(HomeRuleViolation.Reason reason) { return new MyHomeFailure(MyHomeFailure.Code.valueOf(reason.name()), null, null); }
    /** v3 receipts keep their pre-existing digest; a v4 request also binds its contract, so a key cannot cross contracts. */
    public static ReceiptPolicy.Request request(UUID owner, UUID id, AcornPolicy.Operation operation, HomeCatalog.Contract contract, String... values) {
        StringBuilder body = new StringBuilder();
        for (String value : values) body.append(value.length()).append(':').append(value);
        if (contract != HomeCatalog.Contract.V3) {
            String bound = "contract=" + contract.version();
            body.append(bound.length()).append(':').append(bound);
        }
        try { return new ReceiptPolicy.Request(owner, id, operation, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(body.toString().getBytes(StandardCharsets.UTF_8)))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
