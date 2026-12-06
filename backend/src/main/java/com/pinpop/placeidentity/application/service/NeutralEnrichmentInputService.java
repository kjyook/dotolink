package com.pinpop.placeidentity.application.service;

import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore;
import java.text.Normalizer;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;
import static com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.*;

/** The original input and current binding must both retain their own exact rights revisions. */
public final class NeutralEnrichmentInputService implements ReadNeutralEnrichmentInputUseCase {
    public record Configuration(PlaceRightsProfile profile, String account, String app) {
        public Configuration { Objects.requireNonNull(profile); Objects.requireNonNull(account); Objects.requireNonNull(app); }
        @Override public String toString() { return "InputRightsConfiguration[redacted]"; }
    }
    private final NeutralEnrichmentInputStore store;
    private final Supplier<Map<Source,Configuration>> configurations;
    private final Clock clock;
    private final boolean fixedPolicy;
    public NeutralEnrichmentInputService(NeutralEnrichmentInputStore store,
            Supplier<Map<Source,Configuration>> configurations, Clock clock) {
        this.store=Objects.requireNonNull(store); this.configurations=Objects.requireNonNull(configurations); this.clock=Objects.requireNonNull(clock);this.fixedPolicy=false;
    }
    public NeutralEnrichmentInputService(NeutralEnrichmentInputStore store,Clock clock) {
        this.store=Objects.requireNonNull(store);this.configurations=Map::of;this.clock=Objects.requireNonNull(clock);this.fixedPolicy=true;
    }
    @Override public Result read(Request request) {
        NeutralEnrichmentInputStore.Inspection read;
        try { read=store.inspect(request.ownerId(),request.dataEpoch(),request.ownerBindingId(),request.inputObservationId(),request.lock()); }
        catch(NeutralEnrichmentInputStore.RightsUnavailable invalid) { return denied(State.CAPABILITY_EXPIRED,clock.instant()); }
        return evaluate(read);
    }
    @Override public Map<UUID,Result> readBatch(UUID owner,UUID epoch,Map<UUID,UUID> observations) {
        observations=Map.copyOf(observations);if(observations.size()>50)throw new IllegalArgumentException("input batch cap");
        observations.keySet().forEach(NaverPublicPlaceIdentity.OwnerBindingId::new);
        if(observations.isEmpty())return Map.of();var inspected=store.inspectBatch(owner,epoch,observations);
        if(!inspected.keySet().equals(observations.keySet()))throw new IllegalStateException("input batch scope mismatch");
        var result=new LinkedHashMap<UUID,Result>();inspected.forEach((binding,value)->result.put(binding,evaluate(value)));return Map.copyOf(result);
    }
    private Result evaluate(NeutralEnrichmentInputStore.Inspection read) {
        Instant now=read.now().truncatedTo(ChronoUnit.SECONDS);
        if(!read.ownerActive()) return denied(State.OWNER_INACTIVE,now);
        if(!read.currentEpoch()) return denied(State.STALE_TARGET,now);
        if(read.rightsPurged()) return denied(State.CAPABILITY_EXPIRED,now);
        if(read.input()==null || read.current()==null) return denied(State.STALE_TARGET,now);
        var input=read.input(); var current=read.current();
        if(!sameTarget(input,current)) return denied(State.STALE_TARGET,now);
        try {
            var registry=Map.copyOf(configurations.get());
            if(!(fixedPolicy?authorizedPolicy(input)&&authorizedPolicy(current):authorized(input,registry,now)&&authorized(current,registry,now))) return denied(State.CAPABILITY_EXPIRED,now);
            Source primary=primary(input.evidenceKind());
            Set<String> query=new HashSet<>();
            for(var pin:input.rights()) {
                if(!primary.name().equals(pin.source())) continue;
                var configuration=registry.get(primary);
                if(fixedPolicy?NaverServicePolicy.permits(binding(pin)):configuration.profile().permits(binding(pin),Set.of(Capability.THIRD_PARTY_EXTRACTION),now,configuration.account(),configuration.app())) {
                    for(String field:List.of("name","roadAddress","lotAddress")) if(pin.effectiveFieldAllowlist().contains(field)) query.add(field);
                }
            }
            Instant deadline=fixedPolicy?now.plus(24,ChronoUnit.HOURS):input.rights().stream().flatMap(r->java.util.stream.Stream.of(r.validUntil(),r.retentionDeadline()))
                .min(Comparator.naturalOrder()).orElseThrow().truncatedTo(ChronoUnit.SECONDS);
            if(!now.isBefore(deadline)) return denied(State.CAPABILITY_EXPIRED,now);
            return new Result(State.AVAILABLE,new Input(input.name(),input.roadAddress(),input.lotAddress(),input.category(),deadline,query,selection(input)),now);
        } catch(IllegalArgumentException | NullPointerException invalid) { return denied(State.CAPABILITY_EXPIRED,now); }
    }
    private static Selection selection(NeutralEnrichmentInputStore.Projection input) {
        if(input.observedAt()==null)return null;
        UUID publicId=input.publicPlaceId();
        if(publicId==null && NaverPublicPlaceIdentity.SCHEME.equals(input.identityScheme())) {
            publicId=NaverPublicPlaceIdentity.fromProjection(input.name(),input.roadAddress(),input.lotAddress()).publicId().value();
        }
        return publicId==null?null:new Selection(publicId,input.id(),input.observedAt());
    }
    private static boolean authorizedPolicy(NeutralEnrichmentInputStore.Projection value) {
        return value.covered()&&!value.rights().isEmpty()&&value.rights().size()==value.rights().stream().map(NeutralEnrichmentInputStore.Right::source).distinct().count()
            &&value.rights().stream().allMatch(r->NaverServicePolicy.permits(binding(r)));
    }
    private static boolean authorized(NeutralEnrichmentInputStore.Projection value,Map<Source,Configuration> registry,Instant now) {
        if(!value.covered() || value.rights().isEmpty() || value.rights().stream().map(NeutralEnrichmentInputStore.Right::source).distinct().count()!=value.rights().size()) return false;
        for(var pin:value.rights()) {
            var source=Source.valueOf(pin.source()); var config=registry.get(source); if(config==null) return false;
            var required=EnumSet.of(Capability.DISPLAY,Capability.MAP_DISPLAY,Capability.SELECTED_PROJECTION_PERSISTENCE,Capability.DERIVED_KEY_PERSISTENCE);
            if(source==Source.NAVER_SERP_DISCOVERY) required.add(Capability.THIRD_PARTY_EXTRACTION);
            if(pin.effectiveFieldAllowlist().contains("externalAlias")) required.add(Capability.EXTERNAL_ID_PERSISTENCE);
            if(!config.profile().permits(binding(pin),required,now,config.account(),config.app())) return false;
        }
        return true;
    }
    private static RightsBinding binding(NeutralEnrichmentInputStore.Right pin) {
        return new RightsBinding(Source.valueOf(pin.source()),pin.rightsProfileId(),pin.rightsProfileDigest(),pin.effectiveFieldAllowlist(),pin.validUntil(),pin.retentionDeadline());
    }
    private static Source primary(String evidence) {
        return switch(evidence) { case "NAVER_LOCAL" -> Source.NAVER_LOCAL; case "SERP_ADDRESS_BLOCK" -> Source.NAVER_SERP_DISCOVERY; default -> throw new IllegalArgumentException("invalid input source"); };
    }
    private static boolean sameTarget(NeutralEnrichmentInputStore.Projection left,NeutralEnrichmentInputStore.Projection right) {
        return normalize(left.name()).equals(normalize(right.name())) && Objects.equals(left.category(),right.category())
            && (left.roadAddress()==null || normalize(left.roadAddress()).equals(normalize(right.roadAddress())))
            && (left.lotAddress()==null || normalize(left.lotAddress()).equals(normalize(right.lotAddress())));
    }
    private static String normalize(String value) {
        return value==null?"":Normalizer.normalize(value,Normalizer.Form.NFKC).replaceAll("[\\u200B\\u200C\\u200D\\uFEFF]","")
            .replaceAll("[\\p{Z}\\s]+"," ").strip().toLowerCase(Locale.ROOT);
    }
    private static Result denied(State reason,Instant now) { return new Result(reason,null,now.truncatedTo(ChronoUnit.SECONDS)); }
}
