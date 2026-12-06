package com.pinpop.myhome.application.port.in;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** Typed inputs after strict transport decoding. Owner always comes from the authenticated principal.
 * Syntax checks precede bootstrap. Catalog/ownership/revision decisions follow locked receipt replay.
 */
public final class MyHomeCommands {
    private MyHomeCommands() {}
    public record Attendance(UUID ownerId, UUID requestId, MyHomeModels.CatalogContract contract) {
        public Attendance { owner(ownerId); request(requestId); Objects.requireNonNull(contract); }
    }
    public record Purchase(UUID ownerId, UUID requestId, String itemId, String catalogVersion,
                           String offerVersion, long expectedPrice, MyHomeModels.CatalogContract contract) {
        public Purchase { owner(ownerId); request(requestId); id(itemId); id(catalogVersion); id(offerVersion); integer(expectedPrice, 2_147_483_647L); Objects.requireNonNull(contract); }
    }
    public record QuestClaim(UUID ownerId, UUID requestId, String questId, String periodKey, String economyVersion,
                             MyHomeModels.CatalogContract contract) {
        public QuestClaim {
            owner(ownerId); request(requestId); id(questId); id(economyVersion); Objects.requireNonNull(contract);
            if (!"once".equals(periodKey)) {
                if (periodKey == null || !periodKey.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException("Invalid period");
                LocalDate date = LocalDate.parse(periodKey);
                if (!date.toString().equals(periodKey) || (!questId.startsWith("daily.") && date.getDayOfWeek() != DayOfWeek.MONDAY)) throw new IllegalArgumentException("Invalid period");
            }
            // Known quest period kinds are syntax, so reject before any bootstrap or sync.
            // Unknown identifiers still reach the terminal QUEST_NOT_FOUND decision.
            switch (questId) {
                case "onboarding.check-in", "onboarding.save", "onboarding.visit" -> {
                    if (!"once".equals(periodKey)) throw new IllegalArgumentException("Invalid period");
                }
                case "weekly.check-in", "weekly.save", "weekly.visit",
                    "weekly-v2.check-in", "weekly-v2.save", "weekly-v2.visit",
                    "daily.check-in", "daily.save", "daily.visit" -> {
                    if ("once".equals(periodKey)) throw new IllegalArgumentException("Invalid period");
                }
                default -> { }
            }
        }
    }
    public record Customize(UUID ownerId, UUID requestId, String catalogVersion, long expectedRevision, MyHomeModels.Selection selection,
                            MyHomeModels.CatalogContract contract) {
        public Customize { owner(ownerId); request(requestId); id(catalogVersion); integer(expectedRevision, 9_007_199_254_740_991L); Objects.requireNonNull(selection); Objects.requireNonNull(contract); }
    }
    static void owner(UUID ownerId) { Objects.requireNonNull(ownerId, "Authenticated owner required"); }
    static void request(UUID requestId) {
        if (requestId == null || requestId.version() != 4 || requestId.variant() != 2) throw new IllegalArgumentException("UUID v4 required");
    }
    static void id(String value) {
        if (value == null || !value.matches("[\\x21-\\x7e]{1,64}")) throw new IllegalArgumentException("Bounded ASCII ID required");
    }
    static void integer(long value, long max) { if (value < 0 || value > max) throw new IllegalArgumentException("Integer outside bounds"); }
}
