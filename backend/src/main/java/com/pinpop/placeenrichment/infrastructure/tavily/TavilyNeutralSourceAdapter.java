package com.pinpop.placeenrichment.infrastructure.tavily;

import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceAuthority;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;

/** Explicit neutral profile. Reuses the bounded transport and Search10/Select3 evidence contracts. */
public final class TavilyNeutralSourceAdapter implements NeutralWebSourcePort {
    private final TavilyEndpoint endpoint; private final TavilyHttpTransport transport; private final NeutralEnrichmentCallAccess access;
    private final Map<String, SearchSource> searched = new LinkedHashMap<>();
    private final Map<String, Stamp> searchStamps = new LinkedHashMap<>();
    private final Set<URI> advanced = new HashSet<>();
    private boolean searchUsed, basicUsed, closed;
    private final boolean joint, minimal;
    public TavilyNeutralSourceAdapter(TavilyEndpoint endpoint, TavilyHttpTransport transport, NeutralEnrichmentCallAccess access) {
        this(endpoint,transport,access,NaverParserVersion.V1);
    }
    public TavilyNeutralSourceAdapter(TavilyEndpoint endpoint, TavilyHttpTransport transport, NeutralEnrichmentCallAccess access,NaverParserVersion version) {
        this.endpoint = Objects.requireNonNull(endpoint); this.transport = Objects.requireNonNull(transport); this.access = Objects.requireNonNull(access);
        this.joint=Objects.requireNonNull(version).joint(); this.minimal=version.minimal();
    }
    @Override public Bundle search(TargetProfile target, Set<Field> missing, NeutralEnrichmentDispatch authorization) {
        if (closed || searchUsed || authorization.operation() != Operation.TAVILY_SEARCH || missing.isEmpty() || !NaverPlaceObservation.FIELDS.containsAll(missing))
            throw new IllegalArgumentException("invalid neutral search operation");
        List<NaverDirectImageCandidates.Page> pages = new ArrayList<>();
        try {
            Map<String, Object> request = new LinkedHashMap<>(TavilyMapFirstSourceAdapter.searchRequest(target, missing));
            List<String> terms = missing.stream().sorted().map(field -> switch (field) {
                case MENU -> "메뉴"; case PRICE -> "가격"; case PARKING -> "주차"; case BUSINESS_HOURS -> "운영시간";
                default -> throw new IllegalArgumentException("invalid missing field");
            }).toList();
            request.put("query", target.target().name() + " " + NaverDirectIdentity.queryAddress(target.target()) + " " + String.join(" ", terms));
            return exchange(endpoint.searchUri(), request, authorization, target, Duration.ofSeconds(8), () -> searchUsed = true, root -> {
            Instant observedAt = access.now();
            JsonNode rows = root.get("results"); if (rows == null || !rows.isArray() || rows.size() > 10) throw invalid();
            List<SearchSource> sources = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                JsonNode row = rows.get(i);
                if(!minimal)validateSearchRow(row);
                try {
                    if(minimal)validateSearchRow(row);
                    URI url = url(row); if (!safePage(url)) continue;
                    String title = Objects.toString(text(row, "title"), ""), body = text(row, "raw_content");
                    if (body == null || body.isBlank()) body = text(row, "content");
                    if (body == null || body.isBlank() || MapFirstTypes.bytes(body) + MapFirstTypes.bytes(title) > MapFirstTypes.INPUT_BYTE_CAP) continue;
                    var redactions = imageRedactions(row); var images = imageInputs(row);
                    title = clean(url, MapFirstImageCandidates.Layer.SEARCH, title, redactions);
                    String candidateText = clean(url, MapFirstImageCandidates.Layer.SEARCH, body, redactions);
                    var inspected = NaverNeutralSourceSelection.inspect(target, url, title, candidateText, PageKind.DETAIL);
                    if (minimal ? !NaverMinimalSourceSelection.candidate(title,candidateText) : joint ? !NaverJointSourceSelection.candidate(title,candidateText) : !inspected.candidate()) continue;
                    var page = page(url, MapFirstImageCandidates.Layer.SEARCH, body, images, redactions, target, title, inspected);
                    if (!minimal&&!inspected.verified()) page.discardImages();
                    String date = text(row, "published_date");
                    var document = new SourceDocument("web-" + i, url, title, candidateText, date != null && MapFirstTypes.bytes(date) <= 64 ? date : null, i, score(row.get("score")));
                    String host = url.getHost().toLowerCase(Locale.ROOT);
                    var source = new SearchSource(document, PageKind.DETAIL,
                        host.equals("blog.naver.com") || host.equals("m.blog.naver.com") || host.endsWith(".tistory.com") ? SourceTier.EDITORIAL : SourceTier.OTHER,
                        SourceCoverage.PARTIAL, ExplicitIdentity.none(), Map.of());
                    sources.add(source); searched.put(document.sourceId(), source); pages.add(page);
                    searchStamps.put(document.sourceId(), stamp(url, RetrievalMethod.TAVILY_SEARCH, observedAt, date));
                } catch (ProviderFailed rejectedRow) { if(!minimal)throw rejectedRow;minimalInvalidRow(); }
                catch (IllegalArgumentException rejectedRow) { if(minimal)minimalInvalidRow(); }
            }
            var acquisition = new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED, sources, null, rows.size());
            return new Bundle(acquisition, List.of(), pages, searchStamps);
            });
        } catch (ProviderFailed failed) {
            pages.forEach(NaverDirectImageCandidates.Page::close);
            return new Bundle(new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_FAILED, List.of(), failed.kind == FailureKind.TIMEOUT
                ? SearchFailureReason.TIMEOUT : SearchFailureReason.PROVIDER_ERROR, 0), List.of(), List.of(), Map.of());
        } catch (RuntimeException failed) { pages.forEach(NaverDirectImageCandidates.Page::close); throw failed; }
    }
    @Override public Bundle acquire(TargetProfile target, List<SearchSource> selected, NeutralEnrichmentDispatch authorization) {
        if (closed || basicUsed || authorization.operation() != Operation.TAVILY_EXTRACT_BASIC || selected.isEmpty() || selected.size() > 3)
            throw new IllegalArgumentException("invalid neutral extract operation");
        Set<String> unique = new HashSet<>();
        for (SearchSource source : selected) {
            SearchSource original = searched.get(source.document().sourceId());
            if (original == null || !original.document().equals(source.document()) || !unique.add(source.document().sourceId())) throw new IllegalArgumentException("extract input not from this search");
        }
        List<URI> urls = selected.stream().map(s -> s.document().url()).toList();
        List<NaverDirectImageCandidates.Page> pages = new ArrayList<>(); Map<String, Stamp> stamps = new LinkedHashMap<>(); List<SourceAcquisition> sources = new ArrayList<>();
        List<NaverDirectImageCandidates.Page> owned = new ArrayList<>();
        try {
            ExtractReply basic = extract(target, selected, urls, authorization, ExtractDepth.BASIC, () -> basicUsed = true);
            basic.members.values().forEach(member -> { if (member.page != null) owned.add(member.page); });
            for (SearchSource source : selected) {
                URI url = source.document().url(); ExtractMember member = basic.members.get(url);
                if (member != null && member.failure != null && member.failure.retryEligible() && !advanced.contains(url)
                    && advanced.size() < 3 && access.available(Operation.TAVILY_EXTRACT_ADVANCED)) {
                    Duration wait = member.failure.retryAfter() == null ? DEFAULT_RETRY_BACKOFF : member.failure.retryAfter();
                    if (wait.compareTo(Duration.ofSeconds(60)) <= 0 && access.remaining(Duration.ofSeconds(60)).compareTo(wait.plusMillis(100)) > 0) {
                        access.check();
                        if (!wait.isZero()) try { Thread.sleep(wait.toMillis()); }
                        catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); throw new NeutralEnrichmentCallAccess.Stopped(Reason.DEADLINE, true); }
                        var retry = new NeutralEnrichmentDispatch(Operation.TAVILY_EXTRACT_ADVANCED, authorization.materialFields(), authorization.queryFields(), Set.of(), Set.of());
                        try { member = extract(target, List.of(source), List.of(url), retry, ExtractDepth.ADVANCED, () -> advanced.add(url)).members.get(url); if (member != null && member.page != null) owned.add(member.page); }
                        catch (NeutralEnrichmentCallAccess.Stopped stopped) { if (stopped.hardStop()) throw stopped; }
                    }
                }
                if (member != null && member.acquisition != null && member.acquisition.outcome().usable()) {
                    sources.add(member.acquisition); if (member.page != null) pages.add(member.page); stamps.put(source.document().sourceId(), member.stamp);
                } else {
                    if (member != null && member.page != null) member.page.close();
                    boolean blocked = member != null && (member.failure != null && member.failure.kind().accessBlocked()
                        || member.acquisition != null && (minimal ? member.acquisition.coverage()==SourceCoverage.BLOCKED : member.acquisition.outcome() == SourceAcquisitionOutcome.CONTENT_INVALID));
                    if (blocked) {
                        sources.add(member.acquisition != null ? member.acquisition : transportFailure(source, member.failure.kind(), "extract_failed",
                            List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.FAILURE, member.failure.kind(), Duration.ZERO))));
                    } else {
                        var snippet = MapFirstEvidenceSet.snippet(source);
                        var fallback = minimal ? NaverMinimalSourceSelection.usable(snippet) : joint ? NaverJointSourceSelection.usable(snippet) : NaverNeutralSourceSelection.usable(target, snippet);
                        if (fallback.isPresent()) {
                            sources.add(fallback.get()); stamps.put(source.document().sourceId(), searchStamps.get(source.document().sourceId()));
                        } else {
                            FailureKind kind = member != null && member.failure != null ? member.failure.kind() : FailureKind.PROVIDER_ERROR;
                            ExtractDepth depth = member == null ? ExtractDepth.BASIC : member.depth;
                            sources.add(new SourceAcquisition(source, SourceAcquisitionOutcome.FETCH_FAILED, SourceCoverage.UNKNOWN,
                                "neutral_search_identity_unverified", List.of(new Attempt(depth, AttemptOutcome.FAILURE, kind, Duration.ZERO)), null));
                        }
                    }
                }
            }
            owned.stream().filter(page -> !pages.contains(page)).forEach(NaverDirectImageCandidates.Page::close);
            return new Bundle(null, sources, pages, stamps);
        } catch (RuntimeException failed) { owned.forEach(NaverDirectImageCandidates.Page::close); throw failed; }
    }
    private record ExtractReply(Map<URI, ExtractMember> members) { }
    private record ExtractMember(SourceAcquisition acquisition, ProviderFailure failure, NaverDirectImageCandidates.Page page, Stamp stamp, ExtractDepth depth) { }
    private ExtractReply extract(TargetProfile target, List<SearchSource> selected, List<URI> urls, NeutralEnrichmentDispatch authorization, ExtractDepth depth, Runnable consumed) {
        Map<String, Object> body = new LinkedHashMap<>(extractRequest(urls, depth));
        Map<URI, ExtractMember> members = new LinkedHashMap<>(); List<NaverDirectImageCandidates.Page> owned = new ArrayList<>();
        try {
            return exchange(endpoint.extractUri(), body, authorization, target, Duration.ofSeconds(10), consumed, root -> {
            Instant observedAt = access.now(); JsonNode results = root.get("results"), failures = root.get("failed_results");
            if (results == null || failures == null || !results.isArray() || !failures.isArray() || (minimal ? results.size()+failures.size()>2048 : results.size()+failures.size()>urls.size())) throw invalid();
            Set<URI> seen = new HashSet<>();
            for (JsonNode row : results) {
              try {
                URI returned = url(row); if (!urls.contains(returned) || (minimal?seen.contains(returned):!seen.add(returned))) throw invalid();
                SearchSource source = selected.stream().filter(s -> s.document().url().equals(returned)).findFirst().orElseThrow();
                String raw = text(row, "raw_content"), title = Objects.toString(text(row, "title"), "");
                if (raw == null || raw.isBlank() || MapFirstTypes.bytes(raw) + MapFirstTypes.bytes(title) > MapFirstTypes.INPUT_BYTE_CAP) throw invalid();
                var redactions = imageRedactions(row); var images = imageInputs(row);
                title = clean(returned, MapFirstImageCandidates.Layer.EXTRACT, title, redactions);
                String candidateText = clean(returned, MapFirstImageCandidates.Layer.EXTRACT, raw, redactions);
                var inspected = NaverNeutralSourceSelection.inspect(target, returned, title, candidateText, PageKind.DETAIL);
                var provider = new ProviderResult(returned, returned, uri(row, "final_url"), uri(row, "canonical_url"), title, candidateText, SourceCoverage.PARTIAL);
                String date = text(row, "published_date"); if (date != null && MapFirstTypes.bytes(date) > 64) date = null;
                if (date == null || date.isBlank()) date = source.document().publishedDate();
                var acquired = minimal ? NaverMinimalSourceSelection.completeExtract(source,provider,depth,date) : joint ? NaverJointSourceSelection.completeExtract(source,provider,depth,date)
                    : NaverNeutralSourceSelection.completeExtract(target, source, provider, depth, date);
                if (acquired.outcome().usable()) {
                    var page = page(returned, MapFirstImageCandidates.Layer.EXTRACT, raw, images, redactions, target, title, inspected); owned.add(page);
                    Stamp factStamp = acquired.outcome() == SourceAcquisitionOutcome.EXTRACT_USABLE
                        ? stamp(returned, RetrievalMethod.TAVILY_EXTRACT, observedAt, date) : searchStamps.get(source.document().sourceId());
                    if(minimal)seen.add(returned);
                    members.put(returned, new ExtractMember(acquired, null, page, factStamp, depth));
                } else if(minimal)members.putIfAbsent(returned,new ExtractMember(acquired,null,null,null,depth));
                else members.put(returned, new ExtractMember(acquired, null, null, null, depth));
              } catch (ProviderFailed|IllegalArgumentException invalidRow) {if(!minimal)throw invalidRow;minimalInvalidRow();}
            }
            for (JsonNode row : failures) {
              try {
                if (!row.isObject() || text(row, "error") == null) throw invalid();
                URI url = url(row); if (!urls.contains(url) || !seen.add(url)) throw invalid();
                members.put(url, new ExtractMember(null, new ProviderFailure(url, classify(text(row, "error")), null), null, null, depth));
              } catch (ProviderFailed|IllegalArgumentException invalidRow) {if(!minimal)throw invalidRow;minimalInvalidRow();}
            }
            if (!minimal&&seen.size() != urls.size()) throw invalid();
            return new ExtractReply(members);
            });
        } catch (ProviderFailed failed) {
            owned.forEach(NaverDirectImageCandidates.Page::close);
            for (URI url : urls) members.put(url, new ExtractMember(null, new ProviderFailure(url, failed.kind, failed.delay), null, null, depth));
            return new ExtractReply(members);
        } catch (IllegalArgumentException malformed) {
            owned.forEach(NaverDirectImageCandidates.Page::close); members.clear();
            for (URI url : urls) members.put(url, new ExtractMember(null, new ProviderFailure(url, FailureKind.PROVIDER_ERROR, null), null, null, depth));
            return new ExtractReply(members);
        } catch (RuntimeException failure) { owned.forEach(NaverDirectImageCandidates.Page::close); throw failure; }
    }
    private <T> T exchange(URI uri, Map<String, Object> body, NeutralEnrichmentDispatch authorization, TargetProfile target, Duration maximum, Runnable consumed, Function<JsonNode, T> decode) {
        check(authorization, target);
        if (!access.available(authorization.operation())) throw new NeutralEnrichmentCallAccess.Stopped(Reason.ATTEMPT_EXHAUSTED, false);
        long start = System.nanoTime();
        try (var reservation = access.reserve(authorization)) {
            consumed.run(); check(authorization, target); reservation.preparePermit();
            // Re-read image grants at dispatch, including changes since call reservation.
            body.put("include_images", imageRights());
            var builder = HttpRequest.newBuilder(uri).timeout(access.remaining(maximum)).header("Content-Type", "application/json").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JsonSupport.JSON.writeValueAsBytes(body)));
            if (endpoint.production()) builder.header("Authorization", "Bearer " + endpoint.credential());
            try {
                if(reservation.splitPermitBudget()) {
                    reservation.beforeDispatch();
                    // The authority transaction can consume time too. Clamp at the actual send.
                    builder.timeout(access.remaining(maximum));
                }
                var response = transport.send(builder.build(), MapFirstSourceSelection.SEARCH_RESPONSE_BODY_CAP);
                String result = "invalid_response";
                try {
                    if (response.statusCode() != 200) {
                        boolean rate = response.statusCode() == 429, server = response.statusCode() >= 500;
                        observed(reservation, rate ? Outcome.RATE_LIMITED : server ? Outcome.SERVER_ERROR : Outcome.CLIENT_ERROR, start, 1, null);
                        var retry = TavilyPlaceResearchAdapter.retryAfter(response.headers());
                        result = "http_error";
                        throw new ProviderFailed(retry.outOfPolicy() ? FailureKind.PROVIDER_ERROR : rate ? FailureKind.RATE_LIMIT : server ? FailureKind.SERVER_ERROR : FailureKind.POLICY_BLOCKED,
                            retry.seconds() <= 0 ? null : Duration.ofSeconds(retry.seconds()));
                    }
                    JsonNode root;
                    try { root = JsonSupport.JSON.readTree(response.body()); if (root == null || !root.isObject()) throw invalid(); }
                    catch (RuntimeException malformed) { observed(reservation, Outcome.INVALID_OUTPUT, start, 1, null); throw invalid(); }
                    BigDecimal credits = root.path("usage").path("credits").isNumber() ? root.path("usage").path("credits").decimalValue() : null;
                    if (credits != null && (credits.signum() < 0 || credits.compareTo(BigDecimal.valueOf(100)) > 0)) credits = null;
                    T decoded;
                    try { decoded = decode.apply(root); }
                    catch (ProviderFailed | IllegalArgumentException malformed) {
                        observed(reservation, Outcome.INVALID_OUTPUT, start, 1, credits); throw invalid();
                    }
                    observed(reservation, Outcome.SUCCEEDED, start, 1, credits); result = "success"; access.check(); return decoded;
                } finally { response.complete(result); }
            } catch (HttpTimeoutException timeout) { observed(reservation, Outcome.TIMED_OUT, start, null, null); throw new ProviderFailed(FailureKind.TIMEOUT, null); }
            catch (InterruptedException cancelled) { Thread.currentThread().interrupt(); observed(reservation, Outcome.CANCELLED, start, null, null);
                if(reservation.splitPermitBudget())throw new NeutralEnrichmentExecutionPort.Interrupted();
                throw new NeutralEnrichmentCallAccess.Stopped(Reason.DEADLINE, true); }
            catch (TavilyResponseTooLargeException oversized) { observed(reservation, Outcome.RESPONSE_TOO_LARGE, start, null, null); throw new ProviderFailed(FailureKind.RESPONSE_TOO_LARGE, null); }
            catch (IOException | TavilyTransportProtocolException transportFailure) { observed(reservation, Outcome.TRANSPORT_FAILED, start, null, null); throw new ProviderFailed(FailureKind.PROVIDER_ERROR, null); }
        }
    }
    private void check(NeutralEnrichmentDispatch authorization, TargetProfile target) {
        access.check(); var profiles = new EnumMap<Source, EnrichmentSourceAuthority>(Source.class);
        for (Source source : authorization.materialFields().keySet()) access.profile(source).ifPresent(profile -> profiles.put(source, profile));
        if (!authorization.permits(profiles, access.now()) || !access.inputPermitsQuery(Set.of("name", NaverDirectIdentity.queryAddressField(target.target()))))
            throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED, false);
    }
    private static void observed(NeutralEnrichmentCallAccess.Reservation reservation, Outcome outcome, long start, Integer count, BigDecimal credits) {
        if(reservation.splitPermitBudget()&&Set.of(Outcome.TIMED_OUT,Outcome.CANCELLED,Outcome.TRANSPORT_FAILED).contains(outcome))outcome=Outcome.UNKNOWN;
        reservation.complete(new NeutralEnrichmentCallAccess.Observation(outcome, Math.min(240000, Duration.ofNanos(System.nanoTime() - start).toMillis()), count,
            credits, null, null, null, null, 0, 0, 0));
    }
    private static List<NaverDirectImageCandidates.ImageInput> imageInputs(JsonNode row) {
        List<NaverDirectImageCandidates.ImageInput> images = new ArrayList<>(); JsonNode values = row.get("images");
        if (values != null && values.isArray() && values.size() > 20000) throw invalid();
        if (values != null && values.isArray()) for (JsonNode item : values) {
            try {
                List<NaverPlaceObservation.Variant> variants = new ArrayList<>(); String description = null;
                if (item.isString()) variants.add(new NaverPlaceObservation.Variant(URI.create(item.stringValue()), false, null, null));
                else if (item.isObject()) {
                    description = text(item, "description");
                    String original = text(item, "original_url"), url = text(item, "url");
                    boolean oneUrl = original == null || url == null || original.equals(url);
                    for (String key : List.of("original_url", "url")) if (text(item, key) != null) {
                        Integer width = dimension(item.get("width")), height = dimension(item.get("height"));
                        if (width == null || height == null) { width = null; height = null; }
                        try { variants.add(new NaverPlaceObservation.Variant(URI.create(text(item, key)), key.equals("original_url"),
                            width, height, oneUrl && width != null)); }
                        catch (IllegalArgumentException unsafeVariant) { /* Redaction is independent; other safe variants remain. */ }
                    }
                }
                if (!variants.isEmpty()) images.add(new NaverDirectImageCandidates.ImageInput(variants, description, false));
            } catch (RuntimeException invalid) { }
        }
        return images;
    }
    private NaverDirectImageCandidates.Page page(URI url, MapFirstImageCandidates.Layer layer, String body,
            List<NaverDirectImageCandidates.ImageInput> images, List<MapFirstImageCandidates.ImageInput> redactions,
            TargetProfile target, String title, NaverNeutralSourceSelection.Inspection inspected) {
        if (!imageRights()) return NaverDirectImageCandidates.capture(url, layer, "", List.of(), target, false);
        return minimal ? NaverDirectImageCandidates.capture(url,layer,body,images,target,true)
            : NaverNeutralSourceSelection.imagePage(url, layer, body, images, redactions, target, title, inspected);
    }
    private static List<MapFirstImageCandidates.ImageInput> imageRedactions(JsonNode row) {
        var result = new ArrayList<MapFirstImageCandidates.ImageInput>(); var images = row.get("images");
        if (images == null || !images.isArray()) return result;
        if (images.size() > 20000) throw invalid();
        for (var image : images) {
            if (image.isString()) result.add(new MapFirstImageCandidates.ImageInput(image.stringValue(), null));
            else if (image.isObject()) for (String key : List.of("original_url", "url")) {
                String url = text(image, key); if (url != null) result.add(new MapFirstImageCandidates.ImageInput(url, null));
            }
        }
        return result;
    }
    private static String clean(URI url, MapFirstImageCandidates.Layer layer, String text, List<MapFirstImageCandidates.ImageInput> redactions) {
        return MapFirstImageCandidates.capture(url, layer, text, redactions).text();
    }
    private boolean imageRights() {
        var profile = access.profile(Source.TAVILY_WEB).orElse(null);
        return profile != null && profile.permits(EnrichmentSourceProfile.Capability.FETCH_IMAGE, List.of("photoCandidates"), access.now())
            && profile.permits(EnrichmentSourceProfile.Capability.PERSIST_IMAGE, List.of("photoCandidates"), access.now())
            && profile.capabilities().contains(EnrichmentSourceProfile.Capability.DISPLAY_PROJECTION);
    }
    private void minimalInvalidRow(){access.observer().minimalEvent(new NaverMinimalModelOutput.Event(
        NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.INVALID_METADATA,null),1);}
    private static void validateSearchRow(JsonNode row) {
        if (!row.isObject() || text(row, "url") == null || text(row, "content") == null && text(row, "raw_content") == null) throw invalid();
        for (String field : List.of("title", "content", "raw_content", "published_date")) {
            var value = row.get(field); if (value != null && !value.isNull() && !value.isString()) throw invalid();
        }
    }
    private static boolean safePage(URI url) {
        String host = url.getHost(); return "https".equalsIgnoreCase(url.getScheme()) && host != null && url.getRawUserInfo() == null && !host.equalsIgnoreCase("search.naver.com");
    }
    private static Stamp stamp(URI url, RetrievalMethod method, Instant observed, String date) {
        Instant published = null;
        try { published = date == null ? null : date.length() == 10 ? LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant() : Instant.parse(date).truncatedTo(java.time.temporal.ChronoUnit.SECONDS); }
        catch (RuntimeException invalid) { }
        if (published != null && (published.isAfter(observed) || published.isBefore(Instant.EPOCH))) published = null;
        try { return new Stamp(method, "https://" + url.getHost().toLowerCase(Locale.ROOT), HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(url.toString().getBytes(StandardCharsets.UTF_8))), observed, published); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static URI url(JsonNode row) { String value = text(row, "url"); if (value == null) throw invalid(); return URI.create(value); }
    private static URI uri(JsonNode row, String key) { String value = text(row, key); return value == null ? null : URI.create(value); }
    private static String text(JsonNode node, String key) { var value = node.get(key); return value != null && value.isString() ? value.stringValue() : null; }
    private static Integer dimension(JsonNode node) { return node != null && node.isIntegralNumber() && node.canConvertToInt() && node.intValue() > 0 ? node.intValue() : null; }
    private static BigDecimal score(JsonNode node) { return node != null && node.isNumber() && node.decimalValue().signum() >= 0 && node.decimalValue().compareTo(BigDecimal.ONE) <= 0 ? node.decimalValue() : null; }
    private static FailureKind classify(String error) {
        String value = Objects.toString(error, "").toLowerCase(Locale.ROOT);
        return value.contains("timeout") ? FailureKind.TIMEOUT : value.contains("server") ? FailureKind.SERVER_ERROR : value.contains("rate") ? FailureKind.RATE_LIMIT
            : value.contains("challenge") || value.contains("captcha") ? FailureKind.CHALLENGE_REQUIRED : value.contains("login") ? FailureKind.LOGIN_REQUIRED : FailureKind.PROVIDER_ERROR;
    }
    private static ProviderFailed invalid() { return new ProviderFailed(FailureKind.PROVIDER_ERROR, null); }
    private static final class ProviderFailed extends RuntimeException {
        final FailureKind kind; final Duration delay;
        ProviderFailed(FailureKind kind, Duration delay) { super(kind.name(), null, false, false); this.kind = kind; this.delay = delay; }
    }
    @Override public void close() { closed = true; searched.clear(); searchStamps.clear(); advanced.clear(); }
}
