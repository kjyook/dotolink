package com.pinpop.petcompanion.domain;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Allowed slots per intent; Java mirror of {@code PET_INTENT_SLOT_COMPATIBILITY} and {@code sanitizeSlots}. */
public final class PetSlotCompatibility {
    public record Rule(boolean time, boolean category, Set<PetRegion.Kind> region, boolean period, boolean visit) {
        public Rule { region = Set.copyOf(region); }
    }

    private static final Map<PetIntent, Rule> RULES = rules();

    private PetSlotCompatibility() { }

    public static Rule rule(PetIntent intent) {
        return RULES.get(Objects.requireNonNull(intent, "intent"));
    }

    /** A new slot value with everything the intent does not allow set to null. Never a refund reason. */
    public static PetSlots sanitize(PetIntent intent, PetSlots slots) {
        Objects.requireNonNull(slots, "slots");
        Rule allowed = rule(intent);
        PetRegion region = slots.region() != null && allowed.region().contains(slots.region().kind()) ? slots.region() : null;
        return new PetSlots(allowed.time() ? slots.time() : null, allowed.category() ? slots.category() : null, region,
            allowed.period() ? slots.period() : null, allowed.visit() ? slots.visit() : null);
    }

    private static Map<PetIntent, Rule> rules() {
        var rules = new EnumMap<PetIntent, Rule>(PetIntent.class);
        rules.put(PetIntent.NEARBY_SAVED, new Rule(false, true, Set.of(PetRegion.Kind.NEARBY), false, false));
        rules.put(PetIntent.PLAN_DAY, new Rule(true, true, Set.of(PetRegion.Kind.SPAN), false, false));
        rules.put(PetIntent.RECOMMEND_UNVISITED, new Rule(false, true, Set.of(), false, false));
        rules.put(PetIntent.SEARCH_LIBRARY, new Rule(false, true, Set.of(PetRegion.Kind.SPAN), true, true));
        rules.put(PetIntent.RECALL_VISITS, new Rule(false, false, Set.of(), true, false));
        rules.put(PetIntent.SHOW_JOBS, new Rule(false, false, Set.of(), false, false));
        rules.put(PetIntent.HELP, new Rule(false, false, Set.of(), false, false));
        if (rules.size() != PetIntent.values().length) throw new IllegalStateException("incomplete pet slot table");
        return Map.copyOf(rules);
    }
}
