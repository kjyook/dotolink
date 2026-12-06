package com.pinpop.myhome.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.pinpop.myhome.domain.HomeRuleViolation.Reason.*;

/** Independent server authority, compared against the Shared launch fixtures in tests.
 * Two wire contracts share one account, wallet, inventory, revision and receipt store:
 * v3 is the existing app's 23-item view and v4 adds six outfits after them.
 */
public final class HomeCatalog {
    public enum Category { BODY, OUTFIT, THEME }
    public enum Slot { body, outfit, theme, resting, lighting, greenery, shelf, floor }
    public record Item(String id, Category category, Slot slot, int price, boolean purchasable) {
        public String offerVersion() { return AcornPolicy.VERSION + ":" + id; }
    }
    public static final Set<String> STARTER_IDS = Set.of("body.acorn", "theme.cozy");
    /** In display order, after the six existing outfits. */
    public static final List<String> V4_OUTFIT_IDS = List.of("outfit.peach-mochi", "outfit.baby-dinosaur", "outfit.honey-bee",
        "outfit.strawberry-mochi", "outfit.baby-penguin", "outfit.lavender-lamb");
    private HomeCatalog() {}

    /** The catalog a request reads and writes through. Absent header = v3; only an exact v4 header selects v4. */
    public enum Contract {
        V3("my-home-v3", false), V4("my-home-v4", true);
        private final String version;
        private final List<Item> items;
        private final Map<String, Item> byId;
        Contract(String version, boolean v4Outfits) {
            this.version = version;
            this.items = items(v4Outfits);
            this.byId = items.stream().collect(Collectors.toUnmodifiableMap(Item::id, item -> item));
        }
        public String version() { return version; }
        public List<Item> items() { return items; }
        /** Inventory/selection IDs this contract may expose; also the owned-list bound. */
        public int ownedLimit() { return items.size(); }
        public boolean contains(String id) { return id != null && byId.containsKey(id); }
        public Item require(String id) {
            Item item = byId.get(id);
            if (item == null) throw new HomeRuleViolation(ITEM_NOT_FOUND);
            return item;
        }
        public void requireVersion(String requested) {
            if (!version.equals(requested)) throw new HomeRuleViolation(CATALOG_VERSION_UNSUPPORTED);
        }
        /** On a new supported-version request, run before bootstrap. Unknown IDs remain terminal 404s. */
        public void rejectKnownWrongSlots(Map<Slot, String> selection) {
            if (selection == null || !selection.keySet().equals(Set.of(Slot.values()))
                    || selection.get(Slot.body) == null || selection.get(Slot.theme) == null)
                throw new HomeRuleViolation(INVALID_REQUEST);
            for (var slot : List.of(Slot.resting, Slot.lighting, Slot.greenery, Slot.shelf, Slot.floor))
                if (selection.get(slot) != null) throw new HomeRuleViolation(INVALID_REQUEST);
            selection.forEach((slot, id) -> {
                Item item = id == null ? null : byId.get(id);
                if (item != null && item.slot() != slot) throw new HomeRuleViolation(INVALID_REQUEST);
            });
        }
        public void requireSelection(Map<Slot, String> selection, Set<String> owned) {
            rejectKnownWrongSlots(selection);
            // Complete catalog validation precedes ownership, regardless of map iteration order.
            selection.values().stream().filter(java.util.Objects::nonNull).forEach(this::require);
            if (selection.values().stream().filter(java.util.Objects::nonNull).anyMatch(id -> !owned.contains(id)))
                throw new HomeRuleViolation(ITEM_NOT_OWNED);
        }
        public static Contract ofVersion(String version) {
            for (var contract : values()) if (contract.version.equals(version)) return contract;
            return null;
        }
        private static List<Item> items(boolean v4Outfits) {
            var result = new ArrayList<Item>();
            for (String suffix : List.of("acorn", "chestnut", "milk-cream", "black-sesame", "cookie-patches", "honey-butter",
                    "strawberry-milk", "mint-choco", "blueberry", "matcha-forest", "autumn-maple", "starry-night"))
                result.add(new Item("body." + suffix, Category.BODY, Slot.body, suffix.equals("acorn") ? 0 : 180, !suffix.equals("acorn")));
            for (String suffix : List.of("moonlight-pajamas", "honey-bear", "cloud-bunny", "clover-frog", "forest-mushroom", "butter-chick"))
                result.add(new Item("outfit." + suffix, Category.OUTFIT, Slot.outfit, 120, true));
            if (v4Outfits) for (String id : V4_OUTFIT_IDS) result.add(new Item(id, Category.OUTFIT, Slot.outfit, 120, true));
            result.add(new Item("theme.cozy", Category.THEME, Slot.theme, 0, false));
            result.add(new Item("theme.sunny-forest", Category.THEME, Slot.theme, 100, true));
            result.add(new Item("theme.starry-forest", Category.THEME, Slot.theme, 100, true));
            result.add(new Item("theme.cozy-attic", Category.THEME, Slot.theme, 100, true));
            result.add(new Item("theme.rainy-bookroom", Category.THEME, Slot.theme, 100, true));
            return List.copyOf(result);
        }
    }

    /** The v3 view of actual state: v4-only inventory is hidden and a v4-only outfit reads as none. */
    public static HomeSnapshot.Customization project(HomeSnapshot.Customization actual, Contract contract) {
        String outfit = actual.selection().get(Slot.outfit);
        if (outfit == null || contract.contains(outfit)) return actual;
        var selection = new java.util.EnumMap<Slot, String>(actual.selection());
        selection.put(Slot.outfit, null);
        return new HomeSnapshot.Customization(actual.revision(), selection);
    }
    public static Set<String> project(Set<String> owned, Contract contract) {
        return owned.stream().filter(contract::contains).collect(Collectors.toUnmodifiableSet());
    }
}
