package com.pinpop.placeresolution.infrastructure.discovery;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic.Code;
import com.pinpop.placeresolution.application.port.out.observability.DiscoveryObservation;
import com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic;
import com.pinpop.placeresolution.application.port.out.observability.DiscoveryObservation.Envelope;
import com.pinpop.placeresolution.application.port.out.observability.DiscoveryObservation.Outcome;
import com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver;
import com.pinpop.placeresolution.domain.NaverCategoryPolicy;
import com.pinpop.placeresolution.domain.NaverCoordinatePolicy;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoResponseTooLargeException;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoTransportProtocolException;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** One bounded exchange, with three separate endpoint/credential capabilities and zero automatic retry. */
public final class NaverDiscoveryAdapter implements PlaceDiscovery {
    public record Endpoints(URI local, URI geocode, URI extract) {
        public Endpoints {
            check(local, "naverapihub.apigw.ntruss.com", "/search/v1/local");
            check(geocode, "maps.apigw.ntruss.com", "/map-geocode/v2/geocode");
            check(extract, "api.tavily.com", "/extract");
        }
        public static Endpoints production() {
            return new Endpoints(URI.create("https://naverapihub.apigw.ntruss.com/search/v1/local"),
                    URI.create("https://maps.apigw.ntruss.com/map-geocode/v2/geocode"), URI.create("https://api.tavily.com/extract"));
        }
        private static void check(URI uri, String host, String path) {
            Objects.requireNonNull(uri);
            boolean loopback = "http".equals(uri.getScheme()) && List.of("127.0.0.1", "[::1]").contains(uri.getHost());
            boolean production = "https".equals(uri.getScheme()) && host.equals(uri.getHost()) && uri.getPort() == -1;
            if ((!production && !loopback) || !path.equals(uri.getRawPath()) || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.getRawUserInfo() != null)
                throw new IllegalArgumentException("invalid discovery endpoint");
        }
    }
    /** Deliberately redacted, and independently configured for API HUB, Maps and Extract. */
    public record Credentials(String localId, String localKey, String mapsId, String mapsKey, String extractKey) {
        public Credentials {
            localId = credential(localId); localKey = credential(localKey); mapsId = credential(mapsId);
            mapsKey = credential(mapsKey); extractKey = credential(extractKey);
        }
        private static String credential(String raw) {
            if (raw == null || raw.isBlank()) return null;
            if (raw.length() > 4096 || !raw.matches("[\\x21-\\x7e]+")) throw new IllegalArgumentException("invalid discovery credential");
            return raw;
        }
        @Override public String toString() { return "DiscoveryCredentials[redacted]"; }
    }
    private final KakaoHttpTransport transport;
    private final Endpoints endpoints;
    private final Credentials credentials;
    private final Map<Kind, ProviderUsageObserver> observers;
    public NaverDiscoveryAdapter(KakaoHttpTransport transport, Endpoints endpoints, Credentials credentials,
            Map<Kind, ProviderUsageObserver> observers) {
        this.transport = Objects.requireNonNull(transport); this.endpoints = Objects.requireNonNull(endpoints);
        this.credentials = Objects.requireNonNull(credentials);
        var safe = new java.util.EnumMap<Kind, ProviderUsageObserver>(Kind.class);
        for (Kind kind : Kind.values()) {
            var observer = ProviderUsageObserver.safe(observers.getOrDefault(kind, ProviderUsageObserver.noop()));
            safe.put(kind, observer); observer.activate(operation(kind), "none");
        }
        this.observers = Map.copyOf(safe);
    }
    @Override public boolean configured(Kind kind) {
        return switch (kind) {
            case NAMED_SEARCH -> credentials.localId() != null && credentials.localKey() != null;
            case ADDRESS_LOCATION -> credentials.mapsId() != null && credentials.mapsKey() != null;
            case ADDRESS_CANDIDATES -> credentials.extractKey() != null;
        };
    }
    @Override public Result discover(Request command, Runnable beforeDispatch) {
        Objects.requireNonNull(command); Objects.requireNonNull(beforeDispatch);
        Kind kind = command.kind();
        if (cancelled(command)) return new Cancelled();
        if (!configured(kind)) return new Unavailable();
        long start = command.nanoTime().getAsLong();
        long remaining = command.deadlineNanos() - start;
        if (remaining <= 0) return failure(kind, Code.TRANSPORT_TIMEOUT, true);
        // The admitted deadline may be shorter; it is never extended here.
        remaining = Math.min(remaining, kind.budget().toNanos());
        long deadline = start + remaining;
        HttpRequest request = request(command, Duration.ofNanos(remaining));
        if (cancelled(command)) return new Cancelled();
        if (deadline - command.nanoTime().getAsLong() <= 0) return failure(kind, Code.TRANSPORT_TIMEOUT, true);
        var observation = new ProviderUsageObserver.Call[1];
        TavilyExtractDiagnostic extractDetail = null; BigDecimal reportedCredits = null;
        Result result = null; Integer http = null; Envelope envelope = Envelope.UNRECOGNIZED; String code = "OTHER";
        try {
            KakaoBoundedResponse response = transport.send(request, kind.bodyCap(), deadline, command.nanoTime(),()->{
                if(cancelled(command))throw new BeforeDispatchCancelled();
                beforeDispatch.run(); // Admission denial precedes both telemetry and the exchange.
                observation[0]=observers.get(kind).open(operation(kind),"none");observation[0].dispatched();
            });
            http = response.statusCode();
            if (cancelled(command)) return result = new Cancelled();
            if (deadline - command.nanoTime().getAsLong() <= 0) return result = failure(kind, Code.TRANSPORT_TIMEOUT, true);
            if (response.body().length > kind.bodyCap()) return result = failure(kind, Code.RESPONSE_TOO_LARGE, false);
            JsonNode root;
            try { root = DiscoveryJson.JSON.readTree(response.body()); }
            catch (JacksonException malformed) { root = null; }
            if(kind==Kind.ADDRESS_CANDIDATES){extractDetail=TavilyExtractDiagnostics.project(root,command,credentials);reportedCredits=credits(root);}
            var classified = DiscoveryErrorProtocol.classify(kind, http, root);
            envelope = classified.envelope(); code = classified.allowlistedCode();
            if (classified.diagnostic() != null) return result = new Failed(classified.diagnostic());
            result = switch (kind) {
                case NAMED_SEARCH -> local(root);
                case ADDRESS_LOCATION -> geocode(root);
                case ADDRESS_CANDIDATES -> extract(root, command,extractDetail);
            };
            if (cancelled(command)) return result = new Cancelled();
            if (deadline - command.nanoTime().getAsLong() <= 0) return result = failure(kind, Code.TRANSPORT_TIMEOUT, true);
            return result;
        } catch (BeforeDispatchCancelled cancelled) { return result = new Cancelled();
        } catch (HttpTimeoutException timeout) { return result = failure(kind, Code.TRANSPORT_TIMEOUT, true);
        } catch (KakaoResponseTooLargeException overflow) { return result = failure(kind, Code.RESPONSE_TOO_LARGE, false);
        } catch (KakaoTransportProtocolException protocol) { return result = failure(kind, Code.PROTOCOL_ERROR, false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); return result = new Cancelled();
        } catch (IOException network) { return result = cancelled(command) ? new Cancelled() : failure(kind, Code.TRANSPORT_ERROR, true);
        } catch (RuntimeException malformed) { if(observation[0]==null)throw malformed;return result = failure(kind, Code.PROTOCOL_ERROR, false);
        } finally {
            if(observation[0]!=null){
            Outcome outcome = result instanceof Cancelled ? Outcome.CANCELLED : result instanceof Failed ? Outcome.FAILED
                    : result instanceof Delivered delivery ? delivery.observedCount() == 0 ? Outcome.EMPTY
                    : delivery.places().isEmpty() && delivery.addresses().isEmpty() ? Outcome.REJECTED : Outcome.DELIVERED : Outcome.FAILED;
            Diagnostic diagnostic = result instanceof Failed failed ? failed.diagnostic() : null;
            observation[0].discovery(new DiscoveryObservation(kind, envelope, http, code, outcome, diagnostic,
                    Math.max(0, (command.nanoTime().getAsLong() - start) / 1_000_000)));
            if(extractDetail!=null)observation[0].extractDetail(extractDetail);
            observation[0].result(switch (outcome) { case DELIVERED, EMPTY -> "success"; case CANCELLED -> "cancelled";
                case REJECTED -> "invalid_response"; case FAILED -> diagnostic != null && diagnostic.code() == Code.TRANSPORT_TIMEOUT ? "timeout" : "http_error"; });
            BigDecimal credits = result instanceof Delivered delivered ? delivered.reportedCredits() : reportedCredits;
            if(kind==Kind.ADDRESS_CANDIDATES) observation[0].usage(credits == null ? Map.of() : Map.of("credit", credits), credits != null,
                    credits == null ? "UNKNOWN" : "REPORTED", null);
            else observation[0].usage(Map.of("request",BigDecimal.ONE),true,null,null);
        }
        }
    }
    private static final class BeforeDispatchCancelled extends RuntimeException { }

    private HttpRequest request(Request command, Duration timeout) {
        String encoded = encode(command.query());
        URI uri = switch (command.kind()) {
            case NAMED_SEARCH -> URI.create(endpoints.local() + "?query=" + encoded + "&display=5&start=1&sort=random&format=json");
            case ADDRESS_LOCATION -> URI.create(endpoints.geocode() + "?query=" + encoded + "&count=5&page=1&language=kor");
            case ADDRESS_CANDIDATES -> endpoints.extract();
        };
        var builder = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json");
        return switch (command.kind()) {
            case NAMED_SEARCH -> builder.header("X-NCP-APIGW-API-KEY-ID", credentials.localId())
                    .header("X-NCP-APIGW-API-KEY", credentials.localKey()).GET().build();
            case ADDRESS_LOCATION -> builder.header("X-NCP-APIGW-API-KEY-ID", credentials.mapsId())
                    .header("X-NCP-APIGW-API-KEY", credentials.mapsKey()).GET().build();
            case ADDRESS_CANDIDATES -> builder.header("Authorization", "Bearer " + credentials.extractKey())
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(
                            DiscoveryJson.JSON.writeValueAsBytes(Map.of("urls", List.of(searchUrl(command.query())),
                                    "extract_depth", "basic", "format", "markdown", "timeout", Math.max(1,Math.min(20,timeout.toSeconds()-2)), "include_usage", true, "include_images", false, "include_favicon", false)))).build();
        };
    }
    private static Result local(JsonNode root) {
        JsonNode items = root.get("items");
        if (items == null || !items.isArray() || items.size() > 5) return failure(Kind.NAMED_SEARCH, Code.PROTOCOL_ERROR, false);
        List<Place> places = new ArrayList<>(); int rejected = 0; Place originalFirstPlace = null;
        for (JsonNode item : items) {
            String rawName = DiscoveryJson.text(item, "title", 2048);
            String name = rawName == null ? null : DiscoveryJson.text(NaverCategoryPolicy.decodeOnce(rawName.replaceAll("</?b>", "")), 1024);
            if (name != null && (name.contains("<") || name.contains(">"))) name = null;
            String road = DiscoveryJson.text(item, "roadAddress", 1024), lot = DiscoveryJson.text(item, "address", 1024);
            if (!item.isObject() || name == null || road == null && lot == null) { rejected++; continue; }
            String category = NaverCategoryPolicy.project(DiscoveryJson.text(item, "category", 1024)).providerCategoryRaw();
            var pair = NaverCoordinatePolicy.local(rawText(item.get("mapx")), rawText(item.get("mapy"))).pair();
            Coordinate coordinate = pair == null ? null : new Coordinate(pair.longitude(), pair.latitude(), CoordinateKind.NAVER_POI);
            // API HUB's link may be an ordinary company website, never an inferred Place identity.
            var place = new Place(name, road, lot, category, coordinate, website(DiscoveryJson.text(item, "link", 2048)), null, null);
            if (places.isEmpty() && rejected == 0) originalFirstPlace = place;
            places.add(place);
        }
        var total = root.get("total");
        int totalCount = total != null && total.isIntegralNumber() && total.canConvertToInt()
                ? total.intValue() : Integer.MAX_VALUE;
        if (totalCount < items.size()) totalCount = Integer.MAX_VALUE;
        return new Delivered(places, List.of(), items.size(), rejected, null, totalCount, originalFirstPlace);
    }
    private static Result geocode(JsonNode root) {
        JsonNode addresses = root.get("addresses");
        if (!"OK".equals(rawText(root.get("status"))) || addresses == null || !addresses.isArray() || addresses.size() > 5
                || root.hasNonNull("errorMessage") && (!root.get("errorMessage").isString() || !root.get("errorMessage").stringValue().isEmpty()))
            return failure(Kind.ADDRESS_LOCATION, Code.PROTOCOL_ERROR, false);
        List<Address> values = new ArrayList<>(); int rejected = 0;
        for (JsonNode item : addresses) {
            String road = DiscoveryJson.text(item, "roadAddress", 1024), lot = DiscoveryJson.text(item, "jibunAddress", 1024);
            if (!item.isObject() || road == null && lot == null) { rejected++; continue; }
            var pair = NaverCoordinatePolicy.decimalDegrees(rawText(item.get("x")), rawText(item.get("y"))).pair();
            values.add(new Address(road, lot, pair == null ? null : new Coordinate(pair.longitude(), pair.latitude(), CoordinateKind.ADDRESS_GEOCODE)));
        }
        return new Delivered(List.of(), values, addresses.size(), rejected, null);
    }
    private static Result extract(JsonNode root, Request request,TavilyExtractDiagnostic detail) {
        JsonNode results = root.get("results"), failed = root.get("failed_results");
        if (results == null || !results.isArray() || results.size() > 1 || failed == null || !failed.isArray())
            return failure(Kind.ADDRESS_CANDIDATES, Code.PROTOCOL_ERROR, false);
        if (results.size() != 1 || !failed.isEmpty()) return failure(Kind.ADDRESS_CANDIDATES, Code.SERP_EXTRACT_FAILED, detail!=null&&detail.retryable());
        JsonNode page = results.get(0);
        if (!searchUrl(request.query()).equals(rawText(page.get("url"))) || !page.path("raw_content").isString())
            return failure(Kind.ADDRESS_CANDIDATES, Code.PROTOCOL_ERROR, false);
        var parsed = new AddressPlaceModuleParser().parse(page.get("raw_content").stringValue(), request.addressEvidence());
        if (!parsed.verified()) return failure(Kind.ADDRESS_CANDIDATES, Code.SERP_ADDRESS_BLOCK_UNVERIFIABLE, false);
        return new Delivered(parsed.places(), List.of(), parsed.observed(), parsed.rejected(), credits(root));
    }
    private static BigDecimal credits(JsonNode root) {
        if(root==null||!root.isObject())return null;
        JsonNode usage=root.path("usage").get("credits");
        return usage!=null&&usage.isNumber()&&usage.decimalValue().signum()>=0&&usage.decimalValue().compareTo(BigDecimal.valueOf(100))<=0?usage.decimalValue():null;
    }
    private static String website(String text) {
        if (text == null) return null;
        try {
            URI uri = URI.create(text);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && !text.matches(".*[\\s\\p{Z}].*") ? text : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }
    private static String rawText(JsonNode node) { return node != null && node.isString() ? node.stringValue() : null; }
    private static Failed failure(Kind kind, Code code, boolean retryable) { return new Failed(DiscoveryErrorProtocol.diagnostic(kind, code, retryable)); }
    private static boolean cancelled(Request command) { return command.cancelled().getAsBoolean() || Thread.currentThread().isInterrupted(); }
    private static String searchUrl(String query) { return "https://search.naver.com/search.naver?query=" + encode(query); }
    private static String encode(String query) { return URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20"); }
    private static String operation(Kind kind) { return switch (kind) { case NAMED_SEARCH -> "local_search";
        case ADDRESS_LOCATION -> "geocode"; case ADDRESS_CANDIDATES -> "serp_extract"; }; }
}
