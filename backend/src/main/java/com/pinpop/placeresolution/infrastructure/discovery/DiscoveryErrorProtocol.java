package com.pinpop.placeresolution.infrastructure.discovery;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic.Code;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic.Stage;
import com.pinpop.placeresolution.application.port.out.observability.DiscoveryObservation.Envelope;
import java.util.HashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** D8 tuple table. A code never borrows the meaning of another source or envelope. */
final class DiscoveryErrorProtocol {
    record Key(Kind kind, Envelope envelope, int http, String code) { }
    record Rule(Code code, boolean retryable) { }
    record Classification(Envelope envelope, String allowlistedCode, Diagnostic diagnostic) { }
    private static final Map<Key, Rule> RULES = rules();
    private DiscoveryErrorProtocol() { }

    static Stage stage(Kind kind) {
        return switch (kind) {
            case NAMED_SEARCH -> Stage.NAVER_LOCAL;
            case ADDRESS_LOCATION -> Stage.NAVER_GEOCODE;
            case ADDRESS_CANDIDATES -> Stage.NAVER_SERP_DISCOVERY;
        };
    }
    static Diagnostic diagnostic(Kind kind, Code code, boolean retryable) {
        return new Diagnostic(stage(kind), code, retryable);
    }
    static Classification classify(Kind kind, int http, JsonNode root) {
        if (http == 301 || http == 302 || http == 303 || http == 307 || http == 308)
            return new Classification(Envelope.UNRECOGNIZED, "OTHER", diagnostic(kind, Code.REDIRECT_BLOCKED, false));
        if (kind == Kind.ADDRESS_CANDIDATES && http != 200)
            return new Classification(Envelope.TAVILY, "OTHER", diagnostic(kind, Code.SERP_EXTRACT_FAILED,
                    http == 429 || http >= 500));
        if (root == null || !root.isObject()) return protocol(kind, Envelope.UNRECOGNIZED, "OTHER");
        boolean gateway = root.has("error");
        boolean local = root.has("errorCode");
        boolean geocodeError = root.has("status")
                && !"OK".equals(text(root.get("status")));
        if ((gateway ? 1 : 0) + (local ? 1 : 0) + (geocodeError ? 1 : 0) > 1)
            return protocol(kind, Envelope.UNRECOGNIZED, "OTHER");
        Envelope envelope = gateway ? Envelope.GATEWAY : local ? Envelope.LOCAL_SERVICE
                : geocodeError ? Envelope.GEOCODE_SERVICE : kind == Kind.ADDRESS_CANDIDATES ? Envelope.TAVILY : Envelope.UNRECOGNIZED;
        String code = gateway && root.path("error").isObject() ? text(root.path("error").get("errorCode"))
                : local ? text(root.get("errorCode")) : geocodeError ? text(root.get("status")) : null;
        if (http == 200) {
            if (root.has("errorMessage") && kind != Kind.ADDRESS_LOCATION) return protocol(kind, envelope, "OTHER");
            if (gateway || local || geocodeError) return protocol(kind, envelope, known(kind, envelope, code) ? code : "OTHER");
            return new Classification(envelope, "OTHER", null);
        }
        if ((gateway || local || geocodeError) && code == null) return protocol(kind, envelope, "OTHER");
        Rule rule = RULES.get(new Key(kind, envelope, http, code));
        if (rule != null) return new Classification(envelope, code, diagnostic(kind, rule.code(), rule.retryable()));
        if (known(kind, envelope, code)) return protocol(kind, envelope, code);
        return new Classification(envelope, "OTHER", diagnostic(kind, Code.UNKNOWN_UPSTREAM_ERROR, http >= 500));
    }
    private static Classification protocol(Kind kind, Envelope envelope, String code) {
        return new Classification(envelope, code, diagnostic(kind, Code.PROTOCOL_ERROR, false));
    }
    private static boolean known(Kind kind, Envelope envelope, String code) {
        return code != null && RULES.keySet().stream().anyMatch(key -> key.kind() == kind && key.envelope() == envelope && key.code().equals(code));
    }
    private static String text(JsonNode value) { return value != null && value.isString() ? value.stringValue() : null; }
    private static Map<Key, Rule> rules() {
        Map<Key, Rule> rules = new HashMap<>();
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 400, "SE01", Code.QUERY_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 400, "SE02", Code.DISPLAY_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 400, "SE03", Code.START_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 400, "SE04", Code.SORT_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 404, "SE05", Code.ENDPOINT_INVALID, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 400, "SE06", Code.ENCODING_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.LOCAL_SERVICE, 500, "SE99", Code.UPSTREAM_SYSTEM_ERROR, true);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 300, "300", Code.ENDPOINT_INVALID, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 400, "400", Code.REQUEST_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 401, "401", Code.AUTHENTICATION_FAILED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 401, "200", Code.AUTHENTICATION_FAILED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 403, "403", Code.CALL_FORBIDDEN, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 429, "429", Code.QUOTA_REJECTED, false);
        add(rules, Kind.NAMED_SEARCH, Envelope.GATEWAY, 500, "500", Code.UPSTREAM_SYSTEM_ERROR, true);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 400, "100", Code.REQUEST_REJECTED, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 413, "430", Code.REQUEST_TOO_LARGE, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 401, "200", Code.AUTHENTICATION_FAILED, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 401, "210", Code.PERMISSION_DENIED, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 404, "300", Code.ENDPOINT_INVALID, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 429, "400", Code.QUOTA_REJECTED, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 429, "410", Code.THROTTLED, true);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 429, "420", Code.RATE_LIMITED, true);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 503, "500", Code.ENDPOINT_UNAVAILABLE, true);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 504, "510", Code.UPSTREAM_TIMEOUT, true);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GATEWAY, 500, "900", Code.UPSTREAM_SYSTEM_ERROR, true);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GEOCODE_SERVICE, 400, "INVALID_REQUEST", Code.GEOCODE_REQUEST_REJECTED, false);
        add(rules, Kind.ADDRESS_LOCATION, Envelope.GEOCODE_SERVICE, 500, "SYSTEM_ERROR", Code.GEOCODE_SYSTEM_ERROR, true);
        return Map.copyOf(rules);
    }
    private static void add(Map<Key, Rule> rules, Kind kind, Envelope envelope, int http, String upstreamCode, Code code, boolean retryable) {
        if (rules.put(new Key(kind, envelope, http, upstreamCode), new Rule(code, retryable)) != null)
            throw new IllegalStateException("duplicate discovery error tuple");
    }
}
