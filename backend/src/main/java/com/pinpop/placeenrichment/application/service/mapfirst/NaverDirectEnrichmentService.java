package com.pinpop.placeenrichment.application.service.mapfirst;

import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** Request-local W2 orchestration; W3 owns admission, delivery, durable fencing and final commit. */
public final class NaverDirectEnrichmentService {
    private static final Set<String> WEB_FIELDS = Set.of("name", "address", "category", "menus", "prices", "parking", "businessHours", "keywords");
    private final DirectPlaceObservationPort direct;
    private final NeutralWebSourcePort web;
    private final NeutralEnrichmentModelPort model;
    private final NeutralEnrichmentCallAccess access;
    public NaverDirectEnrichmentService(DirectPlaceObservationPort direct, NeutralWebSourcePort web, NeutralEnrichmentModelPort model, NeutralEnrichmentCallAccess access) {
        this.direct = Objects.requireNonNull(direct); this.web = Objects.requireNonNull(web); this.model = Objects.requireNonNull(model); this.access = Objects.requireNonNull(access);
    }
    public record Result(NeutralEnrichmentResult information, NaverDirectImageCandidates.Selection images) implements AutoCloseable {
        public Result { Objects.requireNonNull(information); Objects.requireNonNull(images); }
        @Override public void close() { images.close(); }
        @Override public String toString() { return "DirectEnrichmentResult[" + information.status() + "]"; }
    }
    public Result enrich(TargetProfile target) { return enrich(target, NaverParserVersion.V1); }
    public Result enrich(TargetProfile target, NaverParserVersion version) {
        Objects.requireNonNull(version);
        NaverPlaceObservation observed = NaverPlaceObservation.empty(NaverPlaceObservation.Failure.UNAVAILABLE, access.now());
        NeutralPracticalCompletion state = null; Reason failure = null;
        NeutralWebSourcePort.Bundle search = null, acquired = null;int selectedSourceCount=0;
        List<NaverDirectImageCandidates.Page> pages = new ArrayList<>(); List<NaverDirectImageCandidates.AcceptedPage> accepted = new ArrayList<>();
        try {
            access.check();
            var naver = access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            var directRequest = new NeutralEnrichmentDispatch(NAVER_DIRECT_HTTP, Map.of(Source.NAVER_PUBLIC_HTML, Set.of("name", "address")), Set.of("name", "address"), Set.of(), Set.of());
            if (!authorized(directRequest) || !access.inputPermitsQuery(Set.of("name", NaverDirectIdentity.queryAddressField(target.target()))))
                return new Result(NeutralEnrichmentResult.empty(Status.SKIPPED, Reason.CAPABILITY_EXPIRED, null), NaverDirectImageCandidates.empty());
            if (access.available(NAVER_DIRECT_HTTP)) {
                try (var reservation = access.reserve(directRequest)) {
                    if (!authorized(directRequest)) throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED, true);
                    reservation.preparePermit();
                    observed = direct.observe(target, Set.copyOf(naver.fieldAllowlist()), access.remaining(reservation.splitPermitBudget()?Duration.ofSeconds(240):Duration.ofSeconds(15)), reservation, version);
                }
            } else failure = access.unavailableReason(NAVER_DIRECT_HTTP);
            access.check();
            naver = access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            state = new NeutralPracticalCompletion(target, observed, naver, access.now());
            access.observer().acquisition(observed.layout(),observed.parseStatus(),observed.failure(),state.missing());
            if (!imageRights(naver)) observed.close();
            if (!observed.usable()) failure = switch (observed.failure()) {
                case IDENTITY_UNVERIFIED -> Reason.IDENTITY_UNVERIFIED;
                case ACCESS_BLOCKED -> Reason.ACCESS_BLOCKED;
                case NOT_FOUND, INVALID_RESPONSE -> Reason.SOURCE_INCOMPLETE;
                default -> failure == null ? Reason.PROVIDER_UNAVAILABLE : failure;
            };
            optionalKeywords(state);
            if (!state.missing().isEmpty()) {
                Map<Source, Set<String>> materials = combinedMaterials(state, !observed.photos().isEmpty());
                var searchRequest = new NeutralEnrichmentDispatch(TAVILY_SEARCH, materials, Set.of("name", "address", "missingFields"), Set.of(), Set.of());
                if (authorized(searchRequest) && access.available(TAVILY_SEARCH)) {
                    try {
                        search = web.search(target, state.missing(), searchRequest); pages.addAll(search.pages());
                        if (search.search().downstreamAllowed()) {
                            List<SearchSource> selected = select(target, search.search().sources(), state);selectedSourceCount=selected.size();
                            if (!selected.isEmpty()) {
                                var basicRequest = new NeutralEnrichmentDispatch(TAVILY_EXTRACT_BASIC, materials, Set.of("selectedUrls"), Set.of(), Set.of());
                                List<SourceAcquisition> sources = selected.stream().map(MapFirstEvidenceSet::snippet).toList();
                                Map<String, NeutralWebSourcePort.Stamp> stamps = search.stamps();
                                if (authorized(basicRequest) && access.available(TAVILY_EXTRACT_BASIC)) {
                                    try {
                                        acquired = web.acquire(target, selected, basicRequest); sources = acquired.sources(); stamps = acquired.stamps(); pages.addAll(acquired.pages());
                                    } catch (NeutralEnrichmentCallAccess.Stopped stopped) {
                                        if (stopped.hardStop()) throw stopped; warn(state, stopped);
                                    }
                                } else state.warning(WarningCode.SUPPLEMENT_SKIPPED, null);
                                sources = sources.stream().filter(source -> selected.stream().anyMatch(chosen ->
                                    chosen.document().sourceId().equals(source.source().document().sourceId())
                                    && MapFirstSourceSelection.canonicalUrl(chosen.document().url()).equals(MapFirstSourceSelection.canonicalUrl(source.source().document().url()))))
                                    .flatMap(source -> NaverNeutralSourceSelection.usable(target, source).stream()).toList();
                                var evidence = MapFirstEvidenceSet.webOnly(target, sources);
                                var tavily = access.profile(Source.TAVILY_WEB).orElse(null);
                                if (imageRights(tavily)) for (SourceAcquisition source : sources) if (evidence.targetEligible(source))
                                    accepted.add(new NaverDirectImageCandidates.AcceptedPage(source.source().document().url(), source.source().document().providerOrder()));
                                supplement(target, state, evidence, stamps);
                            }
                        } else { state.warning(WarningCode.STAGE_FAILURE, null); failure = Reason.PROVIDER_UNAVAILABLE; }
                    } catch (NeutralEnrichmentCallAccess.Stopped stopped) {
                        if (stopped.hardStop()) throw stopped; warn(state, stopped); failure = stopped.reason();
                    }
                } else {
                    state.warning(WarningCode.SUPPLEMENT_SKIPPED, null);
                    if (authorized(searchRequest) && !access.available(TAVILY_SEARCH))
                        warn(state, new NeutralEnrichmentCallAccess.Stopped(access.unavailableReason(TAVILY_SEARCH), false));
                }
            }
            optionalDescription(state);
            access.check();
            var result = state.finish(access.now(), failure);
            var images = NaverDirectImageCandidates.select(observed, accepted, pages);
            int returned=search==null?0:search.search().sources().size();
            int naverCount=(int)images.candidates().stream().filter(c->c.source()==NaverDirectImageCandidates.Source.NAVER).count();
            access.observer().selection(returned,selectedSourceCount,naverCount,images.candidates().size()-naverCount,images.metadataExcludedCount());
            access.observer().imageExclusions(images.exclusionCounts());
            return new Result(result, images);
        } catch (NeutralEnrichmentCallAccess.Stopped stopped) {
            if (state == null) state = new NeutralPracticalCompletion(target, observed, null, access.now());
            warn(state, stopped);
            return new Result(state.finish(access.now(), stopped.reason()), NaverDirectImageCandidates.empty());
        } finally {
            observed.close(); if (acquired != null) acquired.close(); if (search != null) search.close();
            pages.forEach(NaverDirectImageCandidates.Page::close); pages.clear(); accepted.clear(); web.close();
        }
    }
    private List<SearchSource> select(TargetProfile target, List<SearchSource> sources, NeutralPracticalCompletion state) {
        // Recovery proofs cannot change this neutral gate's observed identity or field signals.
        // An empty deterministic selection must not spend a model call that cannot make a source eligible.
        return NaverNeutralSourceSelection.select(target, sources, state.missing(), access.now());
    }

    private void supplement(TargetProfile target, NeutralPracticalCompletion state, MapFirstEvidenceSet evidence, Map<String, NeutralWebSourcePort.Stamp> stamps) {
        List<SourceDocument> documents = evidence.sources().stream().filter(evidence::targetEligible)
            .map(s -> MapFirstEvidence.modelDocument(target, s, s.source().document().providerOrder())).toList();
        if (documents.isEmpty()) return;
        var tavily = access.profile(Source.TAVILY_WEB).orElse(null);
        boolean keywords = tavily != null && tavily.permitsDerived("keywords", access.now());
        // Original target remains a local validator; the model sees only authorized source documents.
        var request = new NeutralEnrichmentDispatch(MODEL_WEB, Map.of(Source.TAVILY_WEB, WEB_FIELDS), Set.of(), Set.of(), keywords ? Set.of("keywords") : Set.of());
        if (!authorized(request)) { state.warning(WarningCode.SUPPLEMENT_SKIPPED, null); return; }
        var requested = EnumSet.copyOf(state.missing());
        if (state.fields().get(Field.MENU).applicability() == Applicability.UNKNOWN) requested.addAll(Set.of(Field.MENU, Field.PRICE));
        Set<Field> practical = Set.copyOf(requested); if (keywords) requested.add(Field.FEATURE_REVIEW);
        var input = new NeutralEnrichmentModelPort.Generation(MODEL_WEB, target, practical, requested, documents.stream().map(NaverDirectEnrichmentService::document).toList(), keywords, "PRIMARY");
        try {
            ModelOutput output = generate(input, request);
            var assessment = MapFirstCompletionPolicy.assess(evidence, output, practical);
            Map<String, NeutralWebProjection.SourceStamp> converted = new LinkedHashMap<>();
            stamps.forEach((id, stamp) -> converted.put(id, new NeutralWebProjection.SourceStamp(stamp.method(), stamp.origin(), stamp.pageDigest(), stamp.observedAt(), stamp.publishedAt())));
            NeutralWebProjection.apply(state, assessment, converted, tavily, access.now(), keywords);
        } catch (NeutralEnrichmentCallAccess.Stopped stopped) { if (stopped.hardStop()) throw stopped; warn(state, stopped); }
        catch (MapFirstProviderFailure failed) {
            state.warning(WarningCode.STAGE_FAILURE, null);
            state.failure(switch (failed.reason()) {
                case TIMEOUT, TRANSPORT_FAILED, RATE_LIMITED, TAVILY_SERVER_ERROR -> Reason.PROVIDER_UNAVAILABLE;
                default -> Reason.SOURCE_INCOMPLETE;
            });
        } catch (IllegalArgumentException failed) { state.warning(WarningCode.STAGE_FAILURE, null); state.failure(Reason.SOURCE_INCOMPLETE); }
    }
    private void optionalKeywords(NeutralPracticalCompletion state) {
        if (!state.hasPracticalFacts() || !state.keywords().isEmpty()) return;
        var material = NeutralOptionalMaterials.select(state, profiles(), "keywords", access.now());
        if (material.items().isEmpty()) return;
        var request = new NeutralEnrichmentDispatch(MODEL_MAP, material.fields(), Set.of(), Set.of(), Set.of("keywords"));
        String content = String.join("\n", material.items().values().stream().map(MapFirstDescription.Material::value).toList());
        var input = new NeutralEnrichmentModelPort.Generation(MODEL_MAP, null, Set.of(), Set.of(Field.FEATURE_REVIEW),
            List.of(new NeutralEnrichmentModelPort.Document("naver-structured", "", stripUrls(content))), true, "PRIMARY");
        try {
            ModelOutput output = generate(input, request); List<MapFirstSnapshot.Keyword> keywords = new ArrayList<>();
            for (CandidateFact fact : output.candidate().facts()) if (fact.field() == Field.FEATURE_REVIEW && MapFirstCompletionPolicy.validKeyword(fact.value())) {
                Set<UUID> refs = new LinkedHashSet<>(); boolean valid = true;
                for (EvidenceLocator locator : fact.evidence()) {
                    var items = material.items().values().stream().filter(item -> "naver-structured".equals(locator.sourceId()) && EvidenceQuoteMatcher.contains(item.value(), locator.quote())).toList();
                    if (items.isEmpty()) { valid = false; break; } items.forEach(item -> refs.addAll(item.citationIds()));
                }
                if (valid && !refs.isEmpty() && refs.size() <= 3) keywords.add(new MapFirstSnapshot.Keyword(UUID.randomUUID(), fact.value(), List.copyOf(refs)));
            }
            state.keywords(keywords);
        } catch (NeutralEnrichmentCallAccess.Stopped stopped) { if (stopped.hardStop()) throw stopped; warn(state, stopped); }
        catch (MapFirstProviderFailure | IllegalArgumentException failed) { state.warning(WarningCode.OPTIONAL_MODEL_FAILED, null); }
    }
    private void optionalDescription(NeutralPracticalCompletion state) {
        if (!state.hasPracticalFacts()) return;
        var material = NeutralOptionalMaterials.select(state, profiles(), "description", access.now());
        if (material.items().isEmpty()) return;
        var request = new NeutralEnrichmentDispatch(MODEL_DESCRIPTION, material.fields(), Set.of(), Set.of(), Set.of("description"));
        try {
            var sentences = invoke(request, () -> model.prepare(new NeutralEnrichmentModelPort.Description(material.items())));
            var description = NeutralOptionalMaterials.description(sentences.stream().map(s -> new NeutralOptionalMaterials.Sentence(s.text(), s.itemRefs())).toList(), material.items());
            state.description(description); if (!sentences.isEmpty() && description == null) state.warning(WarningCode.OPTIONAL_MODEL_FAILED, null);
        } catch (NeutralEnrichmentCallAccess.Stopped stopped) { if (stopped.hardStop()) throw stopped; warn(state, stopped); }
        catch (MapFirstProviderFailure | NeutralEnrichmentModelPort.OutputLimit | IllegalArgumentException failed) { state.warning(WarningCode.OPTIONAL_MODEL_FAILED, null); }
    }
    private ModelOutput generate(NeutralEnrichmentModelPort.Generation input, NeutralEnrichmentDispatch request) {
        try { return invoke(request, () -> model.prepare(input)); }
        catch (NeutralEnrichmentModelPort.OutputLimit outputLimit) {
            List<CandidateFact> facts = new ArrayList<>(); List<ConflictClaim> conflicts = new ArrayList<>(); List<OfficialClaim> official = new ArrayList<>(); List<KeywordMerge> merges = new ArrayList<>();
            var groups = List.of(Set.of(Field.FEATURE_REVIEW), Set.of(Field.MENU, Field.PRICE), Set.of(Field.PARKING, Field.BUSINESS_HOURS));
            var names = List.of("FEATURES_REVIEWS", "MENU_PRICES", "PARKING_HOURS"); boolean failed = false;
            for (int i = 0; i < groups.size(); i++) {
                var fields = EnumSet.copyOf(groups.get(i)); fields.retainAll(input.requestedFields()); if (fields.isEmpty()) continue;
                var group = new NeutralEnrichmentModelPort.Generation(input.operation(), input.target(), input.missing(), fields, input.documents(), fields.contains(Field.FEATURE_REVIEW), names.get(i));
                try {
                    var output = invoke(request, () -> model.prepare(group));
                    var nextFacts = new ArrayList<>(facts); nextFacts.addAll(output.candidate().facts());
                    var nextConflicts = new ArrayList<>(conflicts); nextConflicts.addAll(output.conflicts());
                    var nextOfficial = new ArrayList<>(official); for (var item : output.officialClaims()) if (nextOfficial.stream().noneMatch(old -> old.sourceId().equals(item.sourceId()))) nextOfficial.add(item);
                    var nextMerges = new ArrayList<>(merges); nextMerges.addAll(output.keywordMerges());
                    new ModelOutput(new Candidate(CandidateOutcome.SUCCESS, nextFacts), nextConflicts, nextOfficial, nextMerges);
                    facts = nextFacts; conflicts = nextConflicts; official = nextOfficial; merges = nextMerges;
                } catch (NeutralEnrichmentCallAccess.Stopped stopped) { if (stopped.hardStop() || facts.isEmpty()) throw stopped; failed = true; break; }
                catch (NeutralEnrichmentModelPort.OutputLimit | MapFirstProviderFailure | IllegalArgumentException rejectedGroup) { failed = true; }
            }
            return new ModelOutput(new Candidate(facts.isEmpty() ? CandidateOutcome.NO_FACTS : failed ? CandidateOutcome.PARTIAL : CandidateOutcome.SUCCESS, facts), conflicts, official, merges);
        }
    }
    private <T> T invoke(NeutralEnrichmentDispatch request, Supplier<NeutralEnrichmentModelPort.Prepared<T>> preparation) {
        access.check();
        if (!authorized(request)) throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED, false);
        if (!access.available(request.operation())) throw new NeutralEnrichmentCallAccess.Stopped(access.unavailableReason(request.operation()), false);
        var prepared = preparation.get();
        if (prepared.requestBytes() <= 0 || prepared.requestBytes() > MapFirstTypes.REQUEST_BYTE_CAP) throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT, false, false);
        try (var reservation = access.reserve(request)) {
            if (!authorized(request)) throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED, false);
            reservation.preparePermit(); T result = prepared.invoke(reservation); access.check(); return result;
        }
    }
    private boolean authorized(NeutralEnrichmentDispatch request) { return request.permits(profiles(), access.now()); }
    private Map<Source, ? extends EnrichmentSourceAuthority> profiles() {
        var profiles = new EnumMap<Source, EnrichmentSourceAuthority>(Source.class);
        for (Source source : Source.values()) access.profile(source).ifPresent(profile -> profiles.put(source, profile)); return profiles;
    }
    private Map<Source, Set<String>> combinedMaterials(NeutralPracticalCompletion state, boolean photos) {
        var fields = new HashSet<String>(); state.facts().forEach(f -> fields.add(NeutralPracticalCompletion.fieldName(f.field())));
        fields.addAll(state.applicabilityFields());
        if (!state.keywords().isEmpty()) fields.add("keywords"); if (photos) fields.add("photoCandidates");
        var material = new EnumMap<Source, Set<String>>(Source.class);
        material.put(Source.TAVILY_WEB, state.missing().stream().map(NeutralPracticalCompletion::fieldName).collect(java.util.stream.Collectors.toUnmodifiableSet()));
        if (!fields.isEmpty()) material.put(Source.NAVER_PUBLIC_HTML, Set.copyOf(fields)); return material;
    }
    private boolean imageRights(EnrichmentSourceAuthority profile) {
        return profile != null && profile.permits(Capability.FETCH_IMAGE, List.of("photoCandidates"), access.now())
            && profile.permits(Capability.PERSIST_IMAGE, List.of("photoCandidates"), access.now()) && profile.capabilities().contains(Capability.DISPLAY_PROJECTION);
    }
    private static NeutralEnrichmentModelPort.Document document(SourceDocument source) {
        return new NeutralEnrichmentModelPort.Document(source.sourceId(), stripUrls(source.title()), stripUrls(source.text()));
    }
    private static String stripUrls(String value) { return value.replaceAll("(?i)https?://[^\\s<>]+", ""); }
    private static void warn(NeutralPracticalCompletion state, NeutralEnrichmentCallAccess.Stopped stopped) {
        if (!Set.of(Reason.CAPABILITY_EXPIRED, Reason.STALE_TARGET, Reason.OWNER_INACTIVE).contains(stopped.reason())) state.failure(stopped.reason());
        state.warning(stopped.reason() == Reason.BUDGET_EXHAUSTED ? WarningCode.BUDGET_EXHAUSTED : WarningCode.SUPPLEMENT_SKIPPED, null);
    }
}
