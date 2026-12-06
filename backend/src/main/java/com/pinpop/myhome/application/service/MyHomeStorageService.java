package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.application.port.out.MyHomeStore;
import com.pinpop.myhome.domain.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.UUID;
import static com.pinpop.myhome.domain.HomeRuleViolation.Reason.*;

/** Business order only; bootstrap supplies the transaction and transport encoding bridge. */
public final class MyHomeStorageService implements MyHomeStorageUseCase {
    private final MyHomeStore store;
    public MyHomeStorageService(MyHomeStore store) { this.store = store; }
    @Override public MyHomeModels.State getHome(UUID ownerId, MyHomeModels.CatalogContract contract) {
        return getHome(ownerId, false, false, contract);
    }
    @Override public MyHomeModels.State getDailyWeeklyHome(UUID ownerId, MyHomeModels.CatalogContract contract) { return getHome(ownerId, true, false, contract); }
    @Override public MyHomeModels.State getCurrentPeriodHome(UUID ownerId, MyHomeModels.CatalogContract contract) { return getHome(ownerId, true, true, contract); }
    private MyHomeModels.State getHome(UUID ownerId, boolean dailyWeekly, boolean currentPeriod, MyHomeModels.CatalogContract requested) {
        var contract = MyHomeMapping.contract(requested);
        store.lockActiveOwner(ownerId);
        var now = store.requireRelease(contract);
        store.bootstrap(ownerId);
        MyHomeActivitySync.consume(store, ownerId);
        return MyHomeMapping.state(store.snapshot(ownerId, now, dailyWeekly), currentPeriod, contract);
    }
    @Override public MyHomeModels.Catalog getCatalog(UUID ownerId, MyHomeModels.CatalogContract requested) {
        var contract = MyHomeMapping.contract(requested);
        store.lockActiveOwner(ownerId); store.requireRelease(contract);
        return new MyHomeModels.Catalog(contract.version(), AcornPolicy.VERSION, contract.items().stream().map(MyHomeMapping::offer).toList());
    }
    @Override public Reply customize(MyHomeCommands.Customize command) {
        var contract = MyHomeMapping.contract(command.contract());
        store.lockActiveOwner(command.ownerId());
        var request = new ReceiptPolicy.Request(command.ownerId(), command.requestId(), AcornPolicy.Operation.CUSTOMIZATION, digest(command));
        var decision = ReceiptPolicy.afterOwnerLock(request, store.receipt(command.ownerId(), command.requestId()));
        if (decision.action() == ReceiptPolicy.Action.REPLAY) return new Reply(decision.terminalSnapshot());
        if (decision.action() == ReceiptPolicy.Action.KEY_REUSED) throw failure(IDEMPOTENCY_KEY_REUSED);
        rejectContractMismatch(contract, command.catalogVersion());
        store.requireRelease(contract);
        var selection = MyHomeMapping.selection(command.selection());
        if (contract.version().equals(command.catalogVersion())) {
            try { contract.rejectKnownWrongSlots(selection); }
            catch (HomeRuleViolation invalid) { throw failure(invalid.reason()); }
        }
        store.bootstrap(command.ownerId());
        HomeSnapshot.Terminal terminal;
        try {
            contract.requireVersion(command.catalogVersion());
            contract.requireSelection(selection, store.inventory(command.ownerId()));
            var current = store.customization(command.ownerId());
            if (current.revision() != command.expectedRevision()) {
                terminal = new HomeSnapshot.Terminal(command.requestId(), current, REVISION_CONFLICT, contract);
            } else {
                if (current.revision() == AcornPolicy.MAX_REVISION) throw failure(HOME_UNAVAILABLE);
                var next = new HomeSnapshot.Customization(current.revision() + 1, preserveHiddenOutfit(contract, selection, current));
                store.save(command.ownerId(), next);
                terminal = new HomeSnapshot.Terminal(command.requestId(), next, null, contract);
            }
        } catch (HomeRuleViolation rejected) {
            if (!rejected.reason().terminalReceipt()) throw failure(rejected.reason());
            terminal = new HomeSnapshot.Terminal(command.requestId(), null, rejected.reason(), contract);
        }
        // A value (not an escaping exception) commits a terminal rejection with its receipt.
        return new Reply(store.record(request, terminal));
    }
    /** A v3 client reads a v4-only outfit as none; its unchanged none keeps the actual outfit. */
    private static java.util.Map<HomeCatalog.Slot, String> preserveHiddenOutfit(HomeCatalog.Contract contract,
            java.util.Map<HomeCatalog.Slot, String> requested, HomeSnapshot.Customization current) {
        String actual = current.selection().get(HomeCatalog.Slot.outfit);
        if (requested.get(HomeCatalog.Slot.outfit) != null || actual == null || contract.contains(actual)) return requested;
        var preserved = new EnumMap<HomeCatalog.Slot, String>(requested);
        preserved.put(HomeCatalog.Slot.outfit, actual);
        return preserved;
    }
    /** Body/header disagreement between the two supported catalogs is rejected without any write. */
    static void rejectContractMismatch(HomeCatalog.Contract contract, String bodyVersion) {
        var named = HomeCatalog.Contract.ofVersion(bodyVersion);
        if (named != null && named != contract) throw failure(CATALOG_VERSION_UNSUPPORTED);
    }
    private static MyHomeFailure failure(HomeRuleViolation.Reason reason) {
        return new MyHomeFailure(MyHomeFailure.Code.valueOf(reason.name()), null, null);
    }
    /** v3 keeps the pre-existing digest bytes; v4 additionally binds the selected contract. */
    public static String digest(MyHomeCommands.Customize command) {
        // Length framing distinguishes null/strings and excludes UUID spelling and authenticated owner.
        var canonical = new StringBuilder();
        append(canonical, command.catalogVersion()); append(canonical, Long.toString(command.expectedRevision()));
        var values = MyHomeMapping.selection(command.selection());
        for (var slot : HomeCatalog.Slot.values()) append(canonical, values.get(slot));
        if (command.contract() != MyHomeModels.CatalogContract.MY_HOME_V3) append(canonical, "contract=" + command.contract().version());
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static void append(StringBuilder target, String value) {
        if (value == null) target.append("-1:"); else target.append(value.length()).append(':').append(value);
    }
}
