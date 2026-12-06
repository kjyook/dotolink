package com.pinpop.myhome.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Framework-independent boundary models. Selection is not part of purchase effects. */
public final class MyHomeModels {
    private MyHomeModels() {}
    public enum Category { BODY, OUTFIT, THEME }
    public enum Slot { body, outfit, theme, resting, lighting, greenery, shelf, floor }
    public enum PendingReason { NONE, BACKLOG, BALANCE_LIMIT }
    public enum QuestStatus { IN_PROGRESS, CLAIMABLE, CLAIMED, EXPIRED }
    /** Request-selected wire catalog. The existing app sends no header and keeps v3. */
    public enum CatalogContract {
        MY_HOME_V3("my-home-v3", 23), MY_HOME_V4("my-home-v4", 29);
        private final String version;
        private final int ownedLimit;
        CatalogContract(String version, int ownedLimit) { this.version = version; this.ownedLimit = ownedLimit; }
        public String version() { return version; }
        public int ownedLimit() { return ownedLimit; }
    }
    public record Slots(String resting, String lighting, String greenery, String shelf, String floor) {
        public Slots { optional(resting); optional(lighting); optional(greenery); optional(shelf); optional(floor); }
    }
    public record Home(String themeId, Slots slots) {
        public Home { MyHomeCommands.id(themeId); Objects.requireNonNull(slots); }
    }
    public record Selection(String bodyId, String outfitId, Home home) {
        public Selection { MyHomeCommands.id(bodyId); optional(outfitId); Objects.requireNonNull(home); }
    }
    public record Customization(long revision, Selection selection) {
        public Customization { MyHomeCommands.integer(revision, 9_007_199_254_740_991L); Objects.requireNonNull(selection); }
    }
    public record Wallet(long balance) {
        public Wallet { MyHomeCommands.integer(balance, 2_147_483_647L); }
    }
    public record Offer(String itemId, Category category, Slot slot, int price, String offerVersion, boolean purchasable) {}
    public record Catalog(String catalogVersion, String economyVersion, List<Offer> offers) {
        public Catalog { offers = List.copyOf(offers); }
    }
    public record Quest(String questId, String periodKey, int progress, int goal, int rewardAmount,
                        QuestStatus status, Instant claimUntil) {}
    public record State(Instant serverTime, String catalogVersion, String economyVersion, Customization customization,
                        Wallet wallet, List<String> ownedItemIds, List<Quest> quests, PendingReason syncPendingReason) {
        public State {
            Objects.requireNonNull(serverTime); Objects.requireNonNull(customization); Objects.requireNonNull(wallet);
            Objects.requireNonNull(syncPendingReason);
            ownedItemIds = List.copyOf(ownedItemIds); quests = List.copyOf(quests);
            int ownedLimit = java.util.Arrays.stream(CatalogContract.values()).filter(c -> c.version().equals(catalogVersion))
                .mapToInt(CatalogContract::ownedLimit).findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported home catalog"));
            if (ownedItemIds.size() > ownedLimit || ownedItemIds.stream().distinct().count() != ownedItemIds.size() || quests.size() > 12)
                throw new IllegalArgumentException("Unbounded home state");
        }
        public boolean syncPending() { return syncPendingReason != PendingReason.NONE; }
    }
    public enum AttendanceOutcome { GRANTED, ALREADY_GRANTED }
    public enum PurchaseOutcome { PURCHASED, ALREADY_OWNED }
    public enum ClaimOutcome { CLAIMED, ALREADY_CLAIMED }
    public record Saved(UUID requestId, Customization customization) {}
    public record Attendance(UUID requestId, AttendanceOutcome outcome, int amount, State home) {}
    public record Purchase(UUID requestId, PurchaseOutcome outcome, int chargedAmount, State home) {}
    public record Claim(UUID requestId, ClaimOutcome outcome, int amount, State home) {}
    private static void optional(String id) { if (id != null) MyHomeCommands.id(id); }
}
