package com.pinpop.petcompanion.application.service;

import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.petcompanion.domain.PetIntent;
import com.pinpop.petcompanion.domain.PetRegion;
import com.pinpop.petcompanion.domain.PetSlots;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Exact {@code pet-quota.v1} and {@code pet-interpretation.v1} bodies. Every value is an enum, number, date or id, so
 * the bodies never carry user text; field order follows the Shared readers.
 */
public final class PetWire {
    public static final String QUOTA_SCHEMA = "pet-quota.v1";
    public static final String INTERPRETATION_SCHEMA = "pet-interpretation.v1";
    public static final String POLICY_VERSION = PetIntentInterpreter.PROFILE_VERSION;
    public static final int MAX_BODY_BYTES = 2048;

    private PetWire() { }

    /** The KST midnight that ends {@code kstDate}. */
    public static Instant resetsAt(LocalDate kstDate) {
        return kstDate.atTime(15, 0).toInstant(ZoneOffset.UTC);
    }

    public static byte[] quota(PetAcornUseCase.Quota quota) {
        if (!quota.resetsAt().equals(resetsAt(quota.kstDate()))) throw new IllegalStateException("quota reset must end the KST day");
        return bounded("{\"schemaVersion\":\"" + QUOTA_SCHEMA + "\",\"kstDate\":\"" + quota.kstDate()
            + "\",\"price\":" + PetAcornUseCase.PRICE + ",\"dailyLimit\":" + PetAcornUseCase.DAILY_LIMIT
            + ",\"used\":" + quota.used() + ",\"inFlight\":" + quota.inFlight() + ",\"balance\":" + quota.balance()
            + ",\"resetsAt\":\"" + resetsAt(quota.kstDate()) + "\"}");
    }

    /** UNDERSTOOD (charged) when {@code intent} is present, otherwise the refund outcome of {@code settled}. */
    public static byte[] interpretation(PetAcornUseCase.Settled settled, PetIntent intent, PetSlots slots) {
        boolean charged = settled.outcome() == PetAcornUseCase.Outcome.ANSWERED;
        if (charged != (intent != null) || (intent == null) != (slots == null) || intent == PetIntent.HELP)
            throw new IllegalStateException("only a charged answer carries an intent");
        String outcome = charged ? "UNDERSTOOD" : settled.refundReason() == PetAcornUseCase.RefundReason.NOT_UNDERSTOOD ? "NOT_UNDERSTOOD" : "FAILED";
        String charge = charged ? "{\"status\":\"CHARGED\",\"amount\":" + PetAcornUseCase.PRICE + "}"
            : "{\"status\":\"REFUNDED\",\"amount\":0,\"reason\":\"" + settled.refundReason() + "\",\"refundBlocked\":"
                + (settled.refundBlocked() ? "\"BALANCE_LIMIT\"" : "null") + "}";
        return bounded("{\"schemaVersion\":\"" + INTERPRETATION_SCHEMA + "\",\"policyVersion\":\"" + POLICY_VERSION
            + "\",\"requestId\":\"" + uuid(settled.requestId()) + "\",\"kstDate\":\"" + settled.kstDate()
            + "\",\"outcome\":\"" + outcome + "\",\"intent\":" + (intent == null ? "null" : "\"" + intent + "\"")
            + ",\"slots\":" + (slots == null ? "null" : slots(slots)) + ",\"charge\":" + charge
            + ",\"balance\":" + settled.balance() + ",\"used\":" + settled.used() + ",\"dailyLimit\":" + PetAcornUseCase.DAILY_LIMIT + "}");
    }

    static String slots(PetSlots slots) {
        return "{\"time\":" + name(slots.time()) + ",\"category\":" + name(slots.category()) + ",\"region\":" + region(slots.region())
            + ",\"period\":" + name(slots.period()) + ",\"visit\":" + name(slots.visit()) + "}";
    }

    private static String region(PetRegion region) {
        return switch (region) {
            case null -> "null";
            case PetRegion.Nearby nearby -> "{\"kind\":\"NEARBY\"}";
            case PetRegion.Span span -> "{\"kind\":\"SPAN\",\"start\":" + span.start() + ",\"end\":" + span.end() + "}";
        };
    }

    private static String name(Enum<?> value) {
        return value == null ? "null" : "\"" + value.name() + "\"";
    }

    private static String uuid(UUID id) {
        if (id.version() != 4) throw new IllegalStateException("request ids are UUIDv4");
        return id.toString();
    }

    /** A JSON string literal; used only for the model input frame, never for a response. */
    static String string(String value) {
        var out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    private static byte[] bounded(String json) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BODY_BYTES) throw new IllegalStateException("pet body exceeds 2 KiB");
        return bytes;
    }
}
