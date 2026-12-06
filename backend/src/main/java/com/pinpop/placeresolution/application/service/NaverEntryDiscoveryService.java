package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.*;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidateResolutionResponse.RejectionReasonCounts;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.domain.region.*;
import com.pinpop.placeresolution.domain.NaverCategoryPolicy;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Manual names use one Local query; source names allow one bounded recovery query.
 * Address entries discover names, then verify each through Local. */
public final class NaverEntryDiscoveryService {
    public enum Outcome { NOT_STARTED, QUERY_TOO_LONG, CANDIDATES, ZERO_RESULTS, FILTERED_OUT, ALL_DOCUMENTS_INVALID, FAILED, CANCELLED, UNAVAILABLE }
    public record Candidate(PlaceDiscovery.Place place,NaverRegionComparison.Match region,NaverRegionComparison.Match floor,NaverRegionComparison.Match unit,boolean serpMapLink, RejectionReasonCounts confirmationRejections) {
        public Candidate(PlaceDiscovery.Place p,NaverRegionComparison.Match r,NaverRegionComparison.Match f,NaverRegionComparison.Match u,boolean link){this(p,r,f,u,link,null);}
        public boolean requiresConfirmation() { return confirmationRejections != null; }
        public Candidate(PlaceDiscovery.Place p,NaverRegionComparison.Match r,NaverRegionComparison.Match f,NaverRegionComparison.Match u){this(p,r,f,u,false);}
    }
    public record Lookup(Outcome outcome,List<Candidate> candidates,Diagnostic diagnostic,int observed,int rejected,int filtered,
            RejectionReasonCounts counts,boolean limitReached,boolean deadlineReached,boolean uniqueSourceAddress) {
        public Lookup(Outcome o,List<Candidate> c,Diagnostic d,int observed,int rejected,int filtered){this(o,c,d,observed,rejected,filtered,new RejectionReasonCounts(0,filtered,0,rejected,0,0,0),observed==5,false,false);}
        public Lookup{candidates=List.copyOf(candidates);}
        @Override public String toString(){return "NaverEntryLookup[redacted]";}
    }
    private final NaverDiscoveryDispatcher dispatcher;
    private final PlaceExtractionDiagnostics diagnostics;
    public NaverEntryDiscoveryService(NaverDiscoveryDispatcher dispatcher) {
        this(dispatcher, PlaceExtractionDiagnostics.NONE);
    }
    public NaverEntryDiscoveryService(NaverDiscoveryDispatcher dispatcher, PlaceExtractionDiagnostics diagnostics) {
        this.dispatcher = Objects.requireNonNull(dispatcher);
        this.diagnostics = Objects.requireNonNull(diagnostics);
    }

    boolean configuredForSource() {
        return dispatcher.configured(PlaceDiscovery.Kind.NAMED_SEARCH);
    }

    /** NAVER_SOURCE uses its own named search recovery and address-only category eligibility. */
    public Lookup discoverSource(AdmissionLease request, String name, String branch, String address,
            String region, String hint, long deadline, BooleanSupplier cancelled, BooleanSupplier authorizeLocal) {
        return discoverSource(request,name,branch,address,region,hint,deadline,cancelled,authorizeLocal,Capture.NONE,0);
    }
    public Lookup discoverSource(AdmissionLease request, String name, String branch, String address,
            String region, String hint, long deadline, BooleanSupplier cancelled, BooleanSupplier authorizeLocal,
            Capture diagnostic, int entryOrdinal) {
        return discoverSource(request, name, branch, address, region, hint, deadline, cancelled, authorizeLocal,
                diagnostic, entryOrdinal, 2);
    }

    Lookup discoverYoutube(AdmissionLease request, String name, String branch, String address, String region,
            long deadline, BooleanSupplier cancelled, BooleanSupplier authorizeLocal, int entryOrdinal) {
        return discoverSource(request, name, branch, address, region, null, deadline, cancelled, authorizeLocal,
                Capture.NONE, entryOrdinal, 1);
    }

    private Lookup discoverSource(AdmissionLease request, String name, String branch, String address,
            String region, String hint, long deadline, BooleanSupplier cancelled, BooleanSupplier authorizeLocal,
            Capture diagnostic, int entryOrdinal, int maxPasses) {
        if (name == null || name.isBlank())
            return discover(request, name, branch, address, region, hint, deadline, cancelled, authorizeLocal, true);
        String query;
        try { query = NaverNamedQueryPlan.sourceEntry(name, address, region).query(); }
        catch (IllegalArgumentException invalid) { return empty(Outcome.QUERY_TOO_LONG); }
        NamedQueryBasis queryBasis = NamedQueryBasis.valueOf(NaverNamedQueryPlan.sourceQueryBasis(name,address,region));
        int attempts = 0, totalObserved = 0;
        PlaceDiscovery.Delivered firstDelivery = null;
        Lookup firstResult = null;
        try {
            for (int pass = 0; pass < maxPasses; pass++) {
                if (cancelled.getAsBoolean()) return empty(Outcome.CANCELLED);
                if (deadline - System.nanoTime() <= 0) return empty(Outcome.NOT_STARTED);
                if (!authorizeLocal.getAsBoolean()) return empty(Outcome.UNAVAILABLE);
                attempts++;
                var response = dispatcher.dispatch(request, PlaceDiscovery.Kind.NAMED_SEARCH,
                        query, address, deadline, cancelled);
                if (response instanceof PlaceDiscovery.Failed failed)
                    return new Lookup(Outcome.FAILED, List.of(), failed.diagnostic(), 0, 0, 0);
                if (response instanceof PlaceDiscovery.Cancelled) return empty(Outcome.CANCELLED);
                if (!(response instanceof PlaceDiscovery.Delivered delivered)) return empty(Outcome.UNAVAILABLE);
                totalObserved += delivered.observedCount();
                var state = new Accumulator(address, region, false, false);
                state.accept(delivered, name, branch, null, List.of(), true);
                state.preferNamed(name, true);
                Lookup result = state.result();
                if (pass == 0) { firstDelivery = delivered; firstResult = result; }
                try { diagnostic.namedLookupPass(state.namedPass(entryOrdinal,pass+1,queryBasis)); }
                catch (RuntimeException ignored) { /* Diagnostics cannot change candidate eligibility or retries. */ }
                if (!result.candidates().isEmpty()) return result;
                if (pass + 1 == maxPasses) return confirmationFallback(result, firstDelivery, firstResult, name, branch, address, region, deadline, cancelled);
                String next = result.outcome() == Outcome.ZERO_RESULTS
                        ? NaverEmptySearchRecovery.zeroResultsQuery(name, query)
                        : result.outcome() == Outcome.FILTERED_OUT
                            ? NaverEmptySearchRecovery.filteredResultsQuery(name, address, query) : null;
                if (next == null) return confirmationFallback(result, firstDelivery, firstResult, name, branch, address, region, deadline, cancelled);
                queryBasis = next.equals(NaverEmptySearchRecovery.zeroResultsQuery(name,query))
                        ? NamedQueryBasis.NAME_ONLY : NamedQueryBasis.ADDRESS_ADMIN;
                query = next;
            }
            throw new IllegalStateException("bounded source lookup exhausted");
        } finally {
            // Internal totals are deliberately not the public v6 final-pass denominator.
            try {
                this.diagnostics.namedSearchAttempts(attempts, totalObserved);
            } catch (RuntimeException ignored) { /* Diagnostics cannot change the lookup outcome. */ }
        }
    }
    private static Lookup confirmationFallback(Lookup result, PlaceDiscovery.Delivered first, Lookup original,
            String name, String branch, String address, String region, long deadline, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || deadline - System.nanoTime() <= 0) return empty(Outcome.CANCELLED);
        if (first == null || first.originalFirstPlace() == null || original == null
                || !result.candidates().isEmpty() || result.diagnostic() != null || result.deadlineReached()
                || !Set.of(Outcome.ZERO_RESULTS, Outcome.FILTERED_OUT, Outcome.ALL_DOCUMENTS_INVALID).contains(result.outcome()))
            return result;
        var place = first.originalFirstPlace();
        try { NaverPublicPlaceIdentity.fromProjection(place.name(), place.roadAddress(), place.lotAddress()); }
        catch (IllegalArgumentException invalid) { return result; }
        var floor = NaverAddressEvidence.floor(address, place.roadAddress(), place.lotAddress(), false);
        var unit = NaverAddressEvidence.floor(address, place.roadAddress(), place.lotAddress(), true);
        if (floor == NaverRegionComparison.Match.CONFLICTED || floor == NaverRegionComparison.Match.UNVERIFIABLE
                || unit == NaverRegionComparison.Match.CONFLICTED || unit == NaverRegionComparison.Match.UNVERIFIABLE) return result;
        var top = new Accumulator(address, region, false, false);
        top.accept(new PlaceDiscovery.Delivered(List.of(place), List.of(), 1, 0, null), name, branch, null, List.of(), true);
        top.preferNamed(name, true);
        var removed = top.result().counts();
        if (removed.total() != 1) return result;
        var counts = subtract(original.counts(), removed);
        var candidate = new Candidate(place, NaverAddressEvidence.compare(address, region, place.roadAddress(), place.lotAddress()),
                floor, unit, false, original.counts());
        return new Lookup(Outcome.CANDIDATES, List.of(candidate), null, original.observed(), original.rejected(),
                counts.total() - original.rejected(), counts, original.limitReached(), false, false);
    }

    private static RejectionReasonCounts subtract(RejectionReasonCounts all, RejectionReasonCounts one) {
        return new RejectionReasonCounts(all.regionAddressConflict() - one.regionAddressConflict(),
                all.regionMismatch() - one.regionMismatch(), all.regionUnverifiable() - one.regionUnverifiable(),
                all.malformedDocument() - one.malformedDocument(), all.duplicateIdentity() - one.duplicateIdentity(),
                all.invalidPlaceUrl() - one.invalidPlaceUrl(), all.candidateLimit() - one.candidateLimit());
    }

    /** Locality influences retrieval. Only verified administrative evidence can qualify or contradict a result. */
    Lookup discoverOcr(AdmissionLease request, String name, String branch, String region, String rankingAddress,
            String lookupArea, boolean requireRegionMatch, long deadline, BooleanSupplier cancelled,
            BooleanSupplier authorizeLocal, java.util.function.Predicate<NaverPublicPlaceIdentity.Tuple> knownPlace) {
        return discoverOcr(request, new InstagramOcrEvidence.Place(0, 0, name, branch, region, rankingAddress,
                lookupArea, requireRegionMatch, null, true), deadline, cancelled, authorizeLocal, knownPlace);
    }

    Lookup discoverOcr(AdmissionLease request, InstagramOcrEvidence.Place evidence, long deadline,
            BooleanSupplier cancelled, BooleanSupplier authorizeLocal,
            java.util.function.Predicate<NaverPublicPlaceIdentity.Tuple> knownPlace) {
        var card = evidence.card();
        String name = evidence.name();
        String region = card == null ? evidence.region() : card.region();
        boolean requireRegionMatch = card != null || evidence.requireRegionMatch();
        String lookupArea = evidence.lookupArea();
        String query;
        try {
            if (requireRegionMatch) {
                query = NaverNamedQueryPlan.entry(name, null, region).query();
            } else {
                String searchText = lookupArea == null ? name : lookupArea + " " + name;
                query = NaverNamedQueryPlan.entry(searchText, null, null).query();
            }
        }
        catch (IllegalArgumentException invalid) { return empty(Outcome.QUERY_TOO_LONG); }
        if (cancelled.getAsBoolean() || deadline - System.nanoTime() <= 0) return empty(Outcome.CANCELLED);
        if (!authorizeLocal.getAsBoolean()) return empty(Outcome.UNAVAILABLE);
        var response = dispatcher.dispatch(request, PlaceDiscovery.Kind.NAMED_SEARCH, query, null, deadline,
                cancelled, authorizeLocal);
        if (response instanceof PlaceDiscovery.Failed failed)
            return new Lookup(Outcome.FAILED, List.of(), failed.diagnostic(), 0, 0, 0);
        if (!(response instanceof PlaceDiscovery.Delivered delivered)) return empty(Outcome.NOT_STARTED);
        Lookup selected = null;
        if (evidence.ordinaryEligible()) {
            selected = selectOcr(delivered, evidence.rankingAddress(), evidence.requireRegionMatch(), knownPlace,
                    place -> ocrNameMatches(name, evidence.branch(), place.name())
                            && ocrRegionEligible(evidence.region(), evidence.requireRegionMatch(), place), false);
        }
        if (card == null || admittedOcr(selected)) return selected;
        selected = selectOcr(delivered, card.address(), true, knownPlace,
                place -> ocrNameMatches(name, card.branch(), place.name()) && ocrRegionEligible(card.region(), true, place), false);
        if (admittedOcr(selected)) return selected;
        return selectOcr(delivered, card.address(), true, knownPlace, place -> cardException(name, card, place), true);
    }

    private static boolean admittedOcr(Lookup found) {
        return found != null && (!found.candidates().isEmpty() || found.counts().duplicateIdentity() > 0);
    }

    private static boolean cardException(String name, InstagramOcrEvidence.Card card, PlaceDiscovery.Place place) {
        String source = card.address();
        boolean renamedDistrict = source.startsWith("인천 서구 ") || source.startsWith("인천광역시 서구 ");
        if (renamedDistrict && place.roadAddress() != null
                && (place.roadAddress().startsWith("인천 검단구 ") || place.roadAddress().startsWith("인천광역시 검단구 "))) {
            if (!ocrNameMatches(name, card.branch(), place.name())
                    || !ocrRegionEligible("인천 검단구", true, place)) return false;
            source = source.replaceFirst(" 서구 ", " 검단구 ");
        } else {
            String branch = card.branch();
            var area = NaverAddressEvidence.source(null, card.region());
            if (branch == null || area == null || area.cityDistrict().isEmpty()) return false;
            String suffix = " " + ocrNameKey(branch);
            String baseName = ocrNameKey(name);
            if (baseName.endsWith(suffix)) baseName = baseName.substring(0, baseName.length() - suffix.length());
            if (!branch.endsWith("점") || branch.length() < 2 || !ocrRegionEligible(card.region(), true, place)
                    || !ocrNameKey(place.name()).equals(ocrNameKey(branch.substring(0, branch.length() - 1) + " " + baseName))) return false;
        }
        var original = NaverBuildingAddress.parseAnnotated(source);
        var returned = NaverBuildingAddress.parseAnnotated(place.roadAddress());
        return original.isPresent() && returned.isPresent() && original.get().road() && returned.get().road()
                && original.get().sameBuilding(returned.get())
                && NaverBuildingAddress.compatibleExplicitUnits(source, place.roadAddress(), place.lotAddress())
                && InstagramOcrEvidence.compatibleAddressBranches(card.branch(), source)
                && InstagramOcrEvidence.compatibleAddressBranches(card.branch(), place.roadAddress())
                && InstagramOcrEvidence.compatibleAddressBranches(card.branch(), place.lotAddress());
    }

    private static Lookup selectOcr(PlaceDiscovery.Delivered delivered, String rankingAddress, boolean requireRegionMatch,
            java.util.function.Predicate<NaverPublicPlaceIdentity.Tuple> knownPlace,
            java.util.function.Predicate<PlaceDiscovery.Place> matches, boolean exception) {
        var unique = new LinkedHashMap<NaverPublicPlaceIdentity.Tuple, Candidate>();
        var known = new HashSet<NaverPublicPlaceIdentity.Tuple>();
        int filtered = 0, duplicates = 0, malformed = delivered.rejectedCount();
        for (var place : delivered.places()) {
            try {
                if (!matches.test(place)) {
                    filtered++;
                    continue;
                }
                var tuple = NaverPublicPlaceIdentity.fromProjection(place.name(), place.roadAddress(), place.lotAddress());
                if (knownPlace.test(tuple)) known.add(tuple);
                if (known.contains(tuple) || unique.containsKey(tuple)) {
                    duplicates++;
                    continue;
                }
                unique.put(tuple, new Candidate(place,
                        requireRegionMatch ? NaverRegionComparison.Match.MATCHED : NaverRegionComparison.Match.NOT_CONSTRAINED,
                        NaverRegionComparison.Match.NOT_CONSTRAINED, NaverRegionComparison.Match.NOT_CONSTRAINED));
            } catch (IllegalArgumentException invalid) {
                malformed++;
            }
        }
        if (exception && unique.size() + known.size() > 1) {
            filtered += unique.size();
            unique.clear();
        }
        var candidates = unique.values().stream().sorted(Comparator.comparing(c ->
                !NaverAddressEvidence.exactAddressMatch(rankingAddress, c.place().roadAddress(), c.place().lotAddress()))).toList();
        var outcome = !candidates.isEmpty() ? Outcome.CANDIDATES
                : delivered.observedCount() == 0 ? Outcome.ZERO_RESULTS : Outcome.FILTERED_OUT;
        return new Lookup(outcome, candidates, null, delivered.observedCount(), malformed, filtered + duplicates,
                new RejectionReasonCounts(0, filtered, 0, malformed, duplicates, 0, 0),
                delivered.observedCount() == 5, false, false);
    }

    private static boolean ocrRegionEligible(String region, boolean requireRegionMatch, PlaceDiscovery.Place place) {
        var withLot = NaverAddressEvidence.compare(null, region, place.roadAddress(), place.lotAddress());
        var withRoad = NaverAddressEvidence.compare(null, region, place.roadAddress(), null);
        if (requireRegionMatch) {
            return withLot == NaverRegionComparison.Match.MATCHED && withRoad != NaverRegionComparison.Match.CONFLICTED;
        }
        return withLot != NaverRegionComparison.Match.CONFLICTED && withRoad != NaverRegionComparison.Match.CONFLICTED
                && !NaverNamedQueryPlan.sourceAdministrativeConflict(null, region, place.roadAddress(), place.lotAddress());
    }

    static boolean ocrNameMatches(String name, String branch, String candidate) {
        return ocrNameKey(candidate).equals(ocrFullNameKey(name, branch));
    }

    static String ocrFullNameKey(String name, String branch) {
        String expected = ocrNameKey(name);
        if (branch == null) return expected;
        String suffix = " " + ocrNameKey(branch);
        return expected.endsWith(suffix) ? expected : expected + suffix;
    }

    static String ocrNameKey(String text) {
        String normalized = NaverPublicPlaceIdentity.normalize(text);
        return normalized.codePoints()
                .collect(StringBuilder::new,
                    (out, c) -> out.appendCodePoint(Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN
                            ? Character.toLowerCase(c) : c),
                    StringBuilder::append).toString();
    }

    public Lookup discover(AdmissionLease r,String name,String address,String region,String hint,long deadline,BooleanSupplier cancelled){return discover(r,name,null,address,region,hint,deadline,cancelled);}
    public Lookup discover(AdmissionLease r,String name,String branch,String address,String region,String hint,long deadline,BooleanSupplier cancelled){return discover(r,name,branch,address,region,hint,deadline,cancelled,()->true);}
    public Lookup discover(AdmissionLease request,String name,String branch,String address,String region,String hint,long deadline,BooleanSupplier cancelled,BooleanSupplier authorizeLocal) {
        return discover(request, name, branch, address, region, hint, deadline, cancelled, authorizeLocal, false);
    }
    private Lookup discover(AdmissionLease request, String name, String branch, String address, String region,
            String hint, long deadline, BooleanSupplier cancelled, BooleanSupplier authorizeLocal, boolean sourceAddress) {
        var plan=NaverEntryQueryPlan.plan(name,address,region,hint);
        if(plan.kind()==NaverEntryQueryPlan.Kind.UNRESOLVED)return empty(Outcome.NOT_STARTED);
        if(plan.kind()==NaverEntryQueryPlan.Kind.QUERY_TOO_LONG)return empty(Outcome.QUERY_TOO_LONG);
        boolean addressOnly=plan.kind()!=NaverEntryQueryPlan.Kind.NAMED;
        var first=dispatcher.dispatch(request,addressOnly?PlaceDiscovery.Kind.ADDRESS_CANDIDATES:PlaceDiscovery.Kind.NAMED_SEARCH,plan.query(),plan.addressEvidence(),deadline,cancelled);
        if(first instanceof PlaceDiscovery.Failed f)return new Lookup(Outcome.FAILED,List.of(),f.diagnostic(),0,0,0);
        if(first instanceof PlaceDiscovery.Cancelled)return empty(Outcome.CANCELLED);
        if(!(first instanceof PlaceDiscovery.Delivered delivered))return empty(Outcome.UNAVAILABLE);
        var state=new Accumulator(address,region,addressOnly,sourceAddress);
        if(!addressOnly){state.accept(delivered,name,branch,null,List.of());state.preferNamed(name);return state.result();}
        boolean singleAddressListing = sourceAddress && delivered.totalCount() == 1 && delivered.places().size() == 1;
        var names=new LinkedHashMap<String,List<PlaceDiscovery.Place>>();
        for(var evidence:delivered.places()){
            String normalized;
            try{normalized=NaverPublicPlaceIdentity.normalize(evidence.name());}catch(IllegalArgumentException invalid){continue;}
            if(names.containsKey(normalized)||names.size()<3)names.computeIfAbsent(normalized,k->new ArrayList<>()).add(evidence);
        }
        if(names.isEmpty())return empty(Outcome.ZERO_RESULTS);
        for(var entry:names.entrySet()){
            if(cancelled.getAsBoolean())return empty(Outcome.CANCELLED);
            if(deadline-System.nanoTime()<=0){state.deadline=true;break;}
            if(!authorizeLocal.getAsBoolean())return empty(Outcome.UNAVAILABLE);
            String query;
            try{query=NaverNamedQueryPlan.entry(entry.getValue().getFirst().name(),address,region).query();}catch(IllegalArgumentException tooLong){state.unqueryable=true;continue;}
            state.children++;
            PlaceDiscovery.Result result;
            try{result=dispatcher.dispatch(request,PlaceDiscovery.Kind.NAMED_SEARCH,query,null,deadline,cancelled);}
            catch(NaverDiscoveryDispatcher.Rejected rejected){if(deadline-System.nanoTime()<=0){state.deadline=true;break;}throw rejected;}
            if(result instanceof PlaceDiscovery.Delivered local) {
                var listing = entry.getValue().getFirst();
                state.accept(local, listing.name(), null, entry.getKey(), entry.getValue());
                if (singleAddressListing) state.uniqueSourceAddress = uniqueLocalAddress(address, listing, local);
            }
            else if(result instanceof PlaceDiscovery.Failed failed){if(state.failure==null)state.failure=failed.diagnostic();}
            else if(result instanceof PlaceDiscovery.Cancelled){if(cancelled.getAsBoolean())return empty(Outcome.CANCELLED);state.deadline=true;break;}
            else return empty(Outcome.UNAVAILABLE);
        }
        if(cancelled.getAsBoolean())return empty(Outcome.CANCELLED);
        if(state.unqueryable&&state.children==0&&!state.deadline)return empty(Outcome.QUERY_TOO_LONG);
        return state.result();
    }
    private static boolean uniqueLocalAddress(String address, PlaceDiscovery.Place listing, PlaceDiscovery.Delivered local) {
        if (local.observedCount() >= 5 || local.totalCount() != local.observedCount()
                || local.rejectedCount() != 0 || !local.addresses().isEmpty()) return false;
        PlaceDiscovery.Place exact = null;
        for (var place : local.places()) {
            int match = building(address, place);
            if (match < 0) continue;
            if (match == 0 || exact != null) return false;
            exact = place;
        }
        if (exact == null || !NaverSourceCandidateMatch.exactlyMatches(listing.name(), exact.name())
                || !NaverAddressEvidence.exactAddressMatch(address, exact.roadAddress(), exact.lotAddress())
                || conflictingAddressUnits(address, listing, exact)) return false;
        for (var place : local.places()) {
            // Conflicting road/lot evidence prevents us from ruling out another listing.
            if (place != exact && (sharesBuilding(listing, place) || sharesBuilding(exact, place))) return false;
        }
        return true;
    }
    private static boolean conflictingAddressUnits(String sourceAddress, PlaceDiscovery.Place listing, PlaceDiscovery.Place local) {
        var addresses = java.util.stream.Stream.of(sourceAddress, listing.roadAddress(), listing.lotAddress(),
                        local.roadAddress(), local.lotAddress())
                .map(NaverBuildingAddress::parse).flatMap(Optional::stream).toList();
        return addresses.stream().anyMatch(address -> addresses.stream().anyMatch(address::contradictsUnit));
    }

    private static boolean sharesBuilding(PlaceDiscovery.Place reference, PlaceDiscovery.Place place) {
        return building(reference.roadAddress(), place) == 1 || building(reference.lotAddress(), place) == 1;
    }
    private record Matched(Candidate candidate,NaverPublicPlaceIdentity.Tuple tuple,String discoveryName,PlaceDiscovery.Place evidence) { }
    private static final class Accumulator {
        final String address,region;final boolean addressOnly,sourceAddress;final List<Matched> retained=new ArrayList<>();
        final Set<NaverPublicPlaceIdentity.Tuple> seen=new HashSet<>();
        final Map<String,Set<NaverPublicPlaceIdentity.Tuple>> nameMatches=new HashMap<>();final Map<NaverPublicPlaceIdentity.Tuple,Set<String>> urls=new HashMap<>();
        int observed,malformed,conflict,mismatch,unverifiable,duplicate,limited,children,nameMismatch,addressTierMismatch;boolean limitReached,deadline,unqueryable,uniqueSourceAddress;Diagnostic failure;
        Accumulator(String address,String region,boolean addressOnly,boolean sourceAddress){
            this.address=address;this.region=region;this.addressOnly=addressOnly;this.sourceAddress=sourceAddress;
        }
        void accept(PlaceDiscovery.Delivered local,String name,String branch,String discoveryName,List<PlaceDiscovery.Place> evidence){
            accept(local,name,branch,discoveryName,evidence,false);
        }
        void accept(PlaceDiscovery.Delivered local,String name,String branch,String discoveryName,List<PlaceDiscovery.Place> evidence,boolean sourceNamed){
            observed+=local.observedCount();malformed+=local.rejectedCount();limitReached|=local.observedCount()==5;
            for(var p:local.places()){
                NaverPublicPlaceIdentity.Tuple tuple;
                try{tuple=NaverPublicPlaceIdentity.fromProjection(p.name(),p.roadAddress(),p.lotAddress());}catch(IllegalArgumentException invalid){malformed++;continue;}
                // AUTO evaluates the complete base name only. Branch metadata is never an eligibility gate,
                // including the bounded exact-building alias exception. Other callers keep their old policy.
                if(sourceNamed && !NaverSourceCandidateMatch.sourceNameMatches(name,p.name())
                        && !(NaverAddressEvidence.exactAddressMatch(address,p.roadAddress(),p.lotAddress())
                            && NaverEmptySearchRecovery.sourceExactBuildingAliasMatches(name,p.name()))) {
                    mismatch++;nameMismatch++;continue;
                }
                var comparison=NaverAddressEvidence.compare(address,region,p.roadAddress(),p.lotAddress());
                if(comparison==NaverRegionComparison.Match.CONFLICTED || sourceNamed
                        && NaverNamedQueryPlan.sourceAdministrativeConflict(address,region,p.roadAddress(),p.lotAddress())){conflict++;continue;}
                if(!sourceNamed&&!NaverSourceCandidateMatch.matches(name,branch,p.name())){mismatch++;continue;}
                PlaceDiscovery.Place matchedEvidence=null;
                if(addressOnly){
                    int source=building(address,p);
                    var matching=evidence.stream().filter(block->building(block,p)==1).toList();
                    if(source<0||matching.isEmpty()&&evidence.stream().anyMatch(block->building(block,p)<0)){conflict++;continue;}
                    if(source==0||matching.isEmpty()){unverifiable++;continue;}
                    // The v6 legacy mismatch bucket already covers name/branch eligibility, not only geography.
                    var category = p.providerCategoryRaw();
                    boolean eligible = sourceAddress ? NaverCategoryPolicy.isSourceAddressCategory(category) : foodOrCafe(category);
                    if (!eligible) { mismatch++; continue; }
                    nameMatches.computeIfAbsent(discoveryName,k->new HashSet<>()).add(tuple);
                    for(var block:matching)if(block.observedPlaceUrl()!=null){
                        urls.computeIfAbsent(tuple,k->new HashSet<>()).add(block.observedPlaceUrl());
                        matchedEvidence=block;
                    }
                }
                if(!seen.add(tuple)){duplicate++;continue;}
                if(retained.size()==5){limited++;limitReached=true;continue;}
                retained.add(new Matched(new Candidate(p,comparison,NaverAddressEvidence.floor(address,p.roadAddress(),p.lotAddress(),false),NaverAddressEvidence.floor(address,p.roadAddress(),p.lotAddress(),true)),tuple,discoveryName,matchedEvidence));
            }
        }
        void preferNamed(String name) {
            preferNamed(name,false);
        }
        void preferNamed(String name,boolean preserveContainedNames) {
            if(NaverAddressEvidence.hasLocalAddressConstraint(address,region)) {
                int before=retained.size();
                boolean exact=retained.stream().anyMatch(m->NaverAddressEvidence.exactAddressMatch(address,m.candidate().place().roadAddress(),m.candidate().place().lotAddress()));
                keep(m->exact?NaverAddressEvidence.exactAddressMatch(address,m.candidate().place().roadAddress(),m.candidate().place().lotAddress())
                        :NaverAddressEvidence.looseAddressMatch(address,region,m.candidate().place().roadAddress(),m.candidate().place().lotAddress()));
                if(preserveContainedNames)addressTierMismatch+=before-retained.size();
            }
            // Within the best address tier, broaden names only when no exact name remains.
            if(!preserveContainedNames&&retained.stream().anyMatch(m->NaverSourceCandidateMatch.exactlyMatches(name,m.candidate().place().name())))
                keep(m->NaverSourceCandidateMatch.exactlyMatches(name,m.candidate().place().name()));
        }
        private void keep(java.util.function.Predicate<Matched> eligible) {
            int before=retained.size();retained.removeIf(eligible.negate());
            mismatch+=before-retained.size(); // Existing eligibility bucket; keep the observed partition intact.
        }
        NamedLookupPass namedPass(int entry,int pass,NamedQueryBasis basis) {
            return new NamedLookupPass(entry,pass,basis,observed,retained.size(),Map.of(
                    NamedRejectionReason.NAME_MISMATCH,nameMismatch,
                    NamedRejectionReason.ADDRESS_CONFLICT,conflict,
                    NamedRejectionReason.ADDRESS_TIER_MISMATCH,addressTierMismatch,
                    NamedRejectionReason.ADDRESS_UNVERIFIABLE,unverifiable,
                    NamedRejectionReason.MALFORMED_DOCUMENT,malformed,
                    NamedRejectionReason.DUPLICATE_IDENTITY,duplicate,
                    NamedRejectionReason.INVALID_PLACE_URL,0,
                    NamedRejectionReason.CANDIDATE_LIMIT,limited));
        }
        Lookup result(){
            var candidates=new ArrayList<Candidate>();
            for(var m:retained){var c=m.candidate();var p=c.place();
                if(addressOnly&&m.evidence()!=null&&p.observedPlaceUrl()==null&&nameMatches.get(m.discoveryName()).size()==1&&urls.getOrDefault(m.tuple(),Set.of()).size()==1){
                    var e=m.evidence();p=new PlaceDiscovery.Place(p.name(),p.roadAddress(),p.lotAddress(),p.providerCategoryRaw(),p.coordinate(),p.websiteUrl(),e.observedPlaceUrl(),e.listingId());
                    c=new Candidate(p,c.region(),c.floor(),c.unit(),true);
                }candidates.add(c);
            }
            var counts=new RejectionReasonCounts(conflict,mismatch,unverifiable,malformed,duplicate,0,limited);
            Outcome outcome=!candidates.isEmpty()?Outcome.CANDIDATES:failure!=null?Outcome.FAILED:deadline&&observed==0?Outcome.NOT_STARTED:
                conflict+mismatch+unverifiable+duplicate+limited>0?Outcome.FILTERED_OUT:observed==0?Outcome.ZERO_RESULTS:Outcome.ALL_DOCUMENTS_INVALID;
            return new Lookup(outcome,candidates,failure,observed,malformed,counts.total()-malformed,counts,limitReached,deadline,
                    uniqueSourceAddress && candidates.size() == 1 && failure == null && !deadline && !unqueryable);
        }
    }
    private static boolean foodOrCafe(String observedCategory) {
        // Local adapter values have already been entity-decoded. Never decode them twice.
        var category=NaverCategoryPolicy.project(observedCategory==null?null:observedCategory.replace("&","&amp;")).libraryCategory();
        return category==NaverCategoryPolicy.Category.CAFE||category==NaverCategoryPolicy.Category.FOOD;
    }
    // Match only a common address system. Local's own road/lot pair is the sole bridge.
    private static int building(String raw,PlaceDiscovery.Place local){
        var expected=NaverBuildingAddress.parse(raw);if(expected.isEmpty())return 0;boolean comparable=false;
        for(String actual:new String[]{local.roadAddress(),local.lotAddress()}){var parsed=NaverBuildingAddress.parse(actual);if(parsed.isEmpty()||parsed.get().road()!=expected.get().road())continue;comparable=true;if(expected.get().sameBuilding(parsed.get()))return 1;}
        return comparable?-1:0;
    }
    private static int building(PlaceDiscovery.Place evidence,PlaceDiscovery.Place local){
        int road=building(evidence.roadAddress(),local),lot=building(evidence.lotAddress(),local);return road<0||lot<0?-1:road==1||lot==1?1:0;
    }
    private static Lookup empty(Outcome outcome){return new Lookup(outcome,List.of(),null,0,0,0);}
}
