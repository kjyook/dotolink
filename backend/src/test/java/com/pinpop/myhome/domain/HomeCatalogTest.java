package com.pinpop.myhome.domain;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class HomeCatalogTest {
    private static JsonNode fixture(String path) throws Exception {
        return new JsonMapper().readTree(Files.readString(Path.of("../frontend/packages/shared/src/" + path)));
    }
    private static Map<HomeCatalog.Slot,String> selection(String body, String outfit) {
        var slots = new EnumMap<HomeCatalog.Slot,String>(HomeCatalog.Slot.class);
        for (var slot : HomeCatalog.Slot.values()) slots.put(slot, null);
        slots.put(HomeCatalog.Slot.body, body); slots.put(HomeCatalog.Slot.outfit, outfit);
        slots.put(HomeCatalog.Slot.theme, "theme.cozy");
        return slots;
    }
    @Test void matchesIndependentLaunchCatalogsAndAllSelections() throws Exception {
        for (var row : new Object[][]{{HomeCatalog.Contract.V3, "launch-v3.json", 23, 84}, {HomeCatalog.Contract.V4, "launch-v4.json", 29, 156}}) {
            var contract = (HomeCatalog.Contract) row[0];
            var launch = fixture("my-home-customization/fixtures/" + row[1]);
            Set<String> expected = new HashSet<>();
            Set<String> all = contract.items().stream().map(HomeCatalog.Item::id).collect(Collectors.toSet());
            int pairs = 0;
            for (var body : launch.get("bodies")) {
                expected.add(body.asString());
                for (var outfit : launch.get("outfits")) {
                    String outfitId = outfit.isNull() ? null : outfit.asString();
                    if (outfitId != null) expected.add(outfitId);
                    contract.requireSelection(selection(body.asString(), outfitId), all); pairs++;
                }
            }
            for (var furniture : launch.get("furniture")) {
                String id = furniture.get("id").asString(); expected.add(id);
                assertEquals(furniture.get("slot").asString(), contract.require(id).slot().name());
            }
            for (var theme : launch.get("themes")) expected.add(theme.asString());
            assertEquals(expected, all); assertEquals(row[2], all.size()); assertEquals(row[3], pairs);
            assertEquals(row[2], contract.ownedLimit());
            assertEquals(launch.get("catalogVersion").asString(), contract.version());
            assertSame(contract, HomeCatalog.Contract.ofVersion(contract.version()));
            for (var retired : launch.get("retiredItemIds")) {
                assertEquals(HomeRuleViolation.Reason.ITEM_NOT_FOUND,
                    assertThrows(HomeRuleViolation.class, () -> contract.require(retired.asString())).reason());
            }
            assertEquals(HomeRuleViolation.Reason.ITEM_NOT_FOUND,
                assertThrows(HomeRuleViolation.class, () -> contract.requireSelection(selection("body.unknown", null), all)).reason());
        }
        assertNull(HomeCatalog.Contract.ofVersion("my-home-v2"));
    }
    @Test void v4AppendsSixOutfitsAndV3NeverReadsOrWritesThem() throws Exception {
        var v3 = HomeCatalog.Contract.V3.items(); var v4 = HomeCatalog.Contract.V4.items();
        assertEquals(v3, v4.stream().filter(item -> !HomeCatalog.V4_OUTFIT_IDS.contains(item.id())).toList());
        assertEquals(HomeCatalog.V4_OUTFIT_IDS, v4.subList(18, 24).stream().map(HomeCatalog.Item::id).toList());
        assertEquals(java.util.List.of("outfit.moonlight-pajamas", "outfit.honey-bear", "outfit.cloud-bunny", "outfit.clover-frog",
            "outfit.forest-mushroom", "outfit.butter-chick"), v4.subList(12, 18).stream().map(HomeCatalog.Item::id).toList());
        assertEquals(java.util.List.copyOf(fixture("my-home-customization/fixtures/launch-v4.json").get("outfitNames").propertyNames()),
            HomeCatalog.V4_OUTFIT_IDS);
        for (String id : HomeCatalog.V4_OUTFIT_IDS) {
            var item = HomeCatalog.Contract.V4.require(id);
            assertEquals(HomeCatalog.Category.OUTFIT, item.category()); assertEquals(120, item.price()); assertTrue(item.purchasable());
            assertEquals("acorn-v1:" + id, item.offerVersion());
            assertFalse(HomeCatalog.Contract.V3.contains(id));
            assertEquals(HomeRuleViolation.Reason.ITEM_NOT_FOUND,
                assertThrows(HomeRuleViolation.class, () -> HomeCatalog.Contract.V3.requireSelection(selection("body.acorn", id), Set.of(id, "body.acorn", "theme.cozy"))).reason());
            var actual = new HomeSnapshot.Customization(7, selection("body.chestnut", id));
            var projected = HomeCatalog.project(actual, HomeCatalog.Contract.V3);
            assertNull(projected.selection().get(HomeCatalog.Slot.outfit)); assertEquals(7, projected.revision());
            assertEquals("body.chestnut", projected.selection().get(HomeCatalog.Slot.body));
            assertSame(actual, HomeCatalog.project(actual, HomeCatalog.Contract.V4));
            assertEquals(Set.of("body.acorn"), HomeCatalog.project(Set.of("body.acorn", id), HomeCatalog.Contract.V3));
        }
        var existing = new HomeSnapshot.Customization(1, selection("body.acorn", "outfit.honey-bear"));
        assertSame(existing, HomeCatalog.project(existing, HomeCatalog.Contract.V3));
        assertEquals(29, HomeCatalog.Contract.V4.items().stream().map(HomeCatalog.Item::offerVersion).distinct().count());
        assertEquals(27, HomeCatalog.Contract.V4.items().stream().filter(HomeCatalog.Item::purchasable).count());
        assertEquals(21, HomeCatalog.Contract.V3.items().stream().filter(HomeCatalog.Item::purchasable).count());
    }
    @Test void validatesEveryItemSlotAndSeparatesOwnershipFromAppearance() {
        for (var contract : HomeCatalog.Contract.values()) {
            Set<String> all = contract.items().stream().map(HomeCatalog.Item::id).collect(Collectors.toSet());
            for (var item : contract.items()) {
                for (var slot : HomeCatalog.Slot.values()) {
                    var selection = selection("body.acorn", null); selection.put(slot, item.id());
                    if (slot == item.slot()) contract.requireSelection(selection, all);
                    else assertEquals(HomeRuleViolation.Reason.INVALID_REQUEST,
                        assertThrows(HomeRuleViolation.class, () -> contract.requireSelection(selection, all)).reason());
                }
            }
            assertEquals(HomeRuleViolation.Reason.ITEM_NOT_OWNED,
                assertThrows(HomeRuleViolation.class, () -> contract.requireSelection(selection("body.chestnut", null), HomeCatalog.STARTER_IDS)).reason());
            assertThrows(HomeRuleViolation.class, () -> contract.requireSelection(selection(null, null), all));
            var incomplete = selection("body.acorn", null); incomplete.remove(HomeCatalog.Slot.floor);
            assertThrows(HomeRuleViolation.class, () -> contract.requireSelection(incomplete, all));
            var mixedInvalid = selection("body.unknown", "body.acorn");
            assertEquals(HomeRuleViolation.Reason.INVALID_REQUEST,
                assertThrows(HomeRuleViolation.class, () -> contract.rejectKnownWrongSlots(mixedInvalid)).reason());
        }
        // A v4-only ID in the wrong slot is just unknown to v3, preserving the old server's terminal 404.
        var wrong = selection("outfit.honey-bee", null);
        assertDoesNotThrow(() -> HomeCatalog.Contract.V3.rejectKnownWrongSlots(wrong));
        assertEquals(HomeRuleViolation.Reason.INVALID_REQUEST,
            assertThrows(HomeRuleViolation.class, () -> HomeCatalog.Contract.V4.rejectKnownWrongSlots(wrong)).reason());
    }
    @Test void pricesQuestsPendingAdmissionAndFailureClassificationMatchSharedIndependentFixture() throws Exception {
        for (var row : new Object[][]{{HomeCatalog.Contract.V3, "acorn-v3.json"}, {HomeCatalog.Contract.V4, "acorn-v4.json"}})
            prices((HomeCatalog.Contract) row[0], fixture("my-home-economy/fixtures/" + row[1]));
    }
    private static void prices(HomeCatalog.Contract contract, JsonNode fixture) {
        assertEquals(fixture.get("economyVersion").asString(), AcornPolicy.VERSION);
        assertEquals(fixture.get("starterBalance").asInt(), AcornPolicy.STARTER_BALANCE);
        assertEquals(fixture.get("maxBalance").asLong(), AcornPolicy.MAX_BALANCE);
        assertEquals(fixture.get("journalBatchMax").asInt(), AcornPolicy.JOURNAL_BATCH_MAX);
        assertEquals(contract.items().size(), fixture.get("prices").size());
        for (var item : contract.items()) {
            assertEquals(fixture.get("prices").get(item.id()).asInt(), item.price());
            assertEquals(item.price() > 0, item.purchasable());
            assertEquals("acorn-v1:" + item.id(), item.offerVersion());
            assertEquals(item.price() == 0, HomeCatalog.STARTER_IDS.contains(item.id()));
        }
        for (var quest : fixture.get("quests")) {
            var actual = QuestPolicy.require(quest.get("questId").asString());
            assertEquals(quest.get("kind").asString(), actual.kind().name());
            assertEquals(quest.get("goal").asInt(), actual.goal());
            assertEquals(quest.get("rewardAmount").asInt(), actual.reward());
        }
        for (var row : fixture.get("admission")) {
            var reason = AcornPolicy.Pending.valueOf(row.get(0).asString());
            var operation = AcornPolicy.Operation.valueOf(row.get(1).asString());
            if (row.get(2).isNull()) assertDoesNotThrow(() -> AcornPolicy.admit(reason, operation));
            else assertEquals(row.get(2).asString(), assertThrows(HomeRuleViolation.class, () -> AcornPolicy.admit(reason, operation)).reason().name());
        }
        assertEquals(HomeRuleViolation.Reason.values().length, fixture.get("errors").size());
        for (var row : fixture.get("errors")) {
            var reason = HomeRuleViolation.Reason.valueOf(row.get(0).asString());
            assertEquals(row.get(2).asBoolean(), reason.retryable());
            assertEquals(row.get(3).asBoolean(), reason.terminalReceipt());
        }
    }
}
