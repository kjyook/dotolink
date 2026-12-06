package com.pinpop.myhome.application.service;

import com.pinpop.myhome.application.port.in.*;
import com.pinpop.myhome.domain.*;
import java.util.EnumMap;
import java.util.Map;

public final class MyHomeMapping {
    private MyHomeMapping() {}
    public static HomeCatalog.Contract contract(MyHomeModels.CatalogContract value) {
        return switch (value) {
            case MY_HOME_V3 -> HomeCatalog.Contract.V3;
            case MY_HOME_V4 -> HomeCatalog.Contract.V4;
        };
    }
    public static Map<HomeCatalog.Slot, String> selection(MyHomeModels.Selection value) {
        var result = new EnumMap<HomeCatalog.Slot, String>(HomeCatalog.Slot.class);
        var s = value.home().slots();
        result.put(HomeCatalog.Slot.body, value.bodyId()); result.put(HomeCatalog.Slot.outfit, value.outfitId());
        result.put(HomeCatalog.Slot.theme, value.home().themeId());
        result.put(HomeCatalog.Slot.resting, s.resting()); result.put(HomeCatalog.Slot.lighting, s.lighting());
        result.put(HomeCatalog.Slot.greenery, s.greenery()); result.put(HomeCatalog.Slot.shelf, s.shelf()); result.put(HomeCatalog.Slot.floor, s.floor());
        return result;
    }
    /** Actual persisted selection rendered in the request contract's view. */
    public static MyHomeModels.Customization customization(HomeSnapshot.Customization actual, HomeCatalog.Contract contract) {
        var s = HomeCatalog.project(actual, contract).selection();
        return new MyHomeModels.Customization(actual.revision(), new MyHomeModels.Selection(s.get(HomeCatalog.Slot.body), s.get(HomeCatalog.Slot.outfit),
            new MyHomeModels.Home(s.get(HomeCatalog.Slot.theme), new MyHomeModels.Slots(s.get(HomeCatalog.Slot.resting), s.get(HomeCatalog.Slot.lighting),
                s.get(HomeCatalog.Slot.greenery), s.get(HomeCatalog.Slot.shelf), s.get(HomeCatalog.Slot.floor)))));
    }
    public static MyHomeStorageUseCase.Decision decision(HomeSnapshot.Terminal value) {
        return new MyHomeStorageUseCase.Decision(value.requestId(), value.customization() == null ? null : customization(value.customization(), value.contract()),
            value.rejection() == null ? null : MyHomeFailure.Code.valueOf(value.rejection().name()));
    }
    public static MyHomeModels.Offer offer(HomeCatalog.Item item) {
        return new MyHomeModels.Offer(item.id(), MyHomeModels.Category.valueOf(item.category().name()),
            MyHomeModels.Slot.valueOf(item.slot().name()), item.price(), item.offerVersion(), item.purchasable());
    }
    public static MyHomeModels.State state(HomeSnapshot.State value, HomeCatalog.Contract contract) { return state(value, false, contract); }
    public static MyHomeModels.State state(HomeSnapshot.State value, boolean currentPeriod, HomeCatalog.Contract contract) {
        // The stored truth is a v4-catalog state; each contract then validates only its own projection.
        HomeCatalog.Contract.V4.requireSelection(value.customization().selection(), value.owned());
        var owned = HomeCatalog.project(value.owned(), contract);
        contract.requireSelection(HomeCatalog.project(value.customization(), contract).selection(), owned);
        long balance = AcornPolicy.balance(value.balance());
        var quests = value.quests().stream().map(q -> {
            var definition = QuestPolicy.require(q.id());
            if (!AcornPolicy.VERSION.equals(q.version()) || q.goal() != definition.goal() || q.reward() != definition.reward()
                    || !java.util.Objects.equals(q.claimUntil(), QuestPolicy.claimUntil(definition, q.period())))
                throw new com.pinpop.myhome.application.port.out.MyHomeStore.Unavailable();
            var status = QuestPolicy.status(definition, q.period(), q.progress(), q.claimedAt() != null, value.now());
            return new MyHomeModels.Quest(q.id(), q.period(), q.progress(), q.goal(), q.reward(),
                MyHomeModels.QuestStatus.valueOf(status.name()), currentPeriod ? QuestPolicy.effectiveClaimUntil(definition, q.period()) : q.claimUntil());
        }).toList();
        return new MyHomeModels.State(value.now(), contract.version(), AcornPolicy.VERSION, customization(value.customization(), contract),
            new MyHomeModels.Wallet(balance), owned.stream().sorted().toList(), quests, MyHomeModels.PendingReason.valueOf(value.pending().name()));
    }
    public static MyHomeEconomyUseCase.Decision monetary(HomeSnapshot.MonetaryTerminal value) {
        return new MyHomeEconomyUseCase.Decision(value.requestId(), value.outcome(), value.amount(), value.operation() == AcornPolicy.Operation.PURCHASE,
            value.home() == null ? null : state(value.home(), value.contract()), value.rejection() == null ? null : MyHomeFailure.Code.valueOf(value.rejection().name()),
            value.currentOffer() == null ? null : offer(value.currentOffer()));
    }
}
