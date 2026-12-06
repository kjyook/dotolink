package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralPlaceAuthorityStore;
import com.pinpop.placeidentity.application.port.in.PlaceRightsProfile;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Capability;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** One authority for search, proof, persistence, replay and reader checks; no cached epoch or rights. */
public final class NeutralPlaceAccessService implements NeutralPlaceAccessUseCase {
    public record Configuration(PlaceRightsProfile profile,String account,String app) {
        public Configuration{Objects.requireNonNull(profile);Objects.requireNonNull(account);Objects.requireNonNull(app);}
        @Override public String toString(){return "NeutralRightsConfiguration[redacted]";}
    }
    private final NeutralPlaceAuthorityStore store;
    private final Supplier<Map<Source,Configuration>> profiles;
    private final BooleanSupplier producerEnabled;
    private final Clock clock;
    private final boolean fixedPolicy;
    private java.util.function.Predicate<String> bookmarkReadable = revision -> false;
    public NeutralPlaceAccessService withBookmarkRights(java.util.function.Predicate<String> readable) {
        this.bookmarkReadable = Objects.requireNonNull(readable);
        return this;
    }
    public NeutralPlaceAccessService(NeutralPlaceAuthorityStore store,Supplier<Map<Source,Configuration>> profiles,BooleanSupplier producerEnabled,Clock clock) {
        this.store=Objects.requireNonNull(store);this.profiles=Objects.requireNonNull(profiles);this.producerEnabled=Objects.requireNonNull(producerEnabled);this.clock=Objects.requireNonNull(clock);this.fixedPolicy=false;
    }
    public NeutralPlaceAccessService(NeutralPlaceAuthorityStore store,BooleanSupplier producerEnabled,Clock clock) {
        this.store=Objects.requireNonNull(store);this.profiles=Map::of;this.producerEnabled=Objects.requireNonNull(producerEnabled);this.clock=Objects.requireNonNull(clock);this.fixedPolicy=true;
    }
    @Override public State state(UUID owner) {
        Objects.requireNonNull(owner);
        try {
            var state=store.current(owner);
            return new State(state.epoch(),state.generation(),state.producerEnabled()&&producerEnabled.getAsBoolean(),state.rightsPurged());
        } catch(Rejected rejected){throw rejected;}catch(RuntimeException unavailable){throw new Rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);}
    }
    @Override public State readableState(UUID owner){
        State state=state(owner);if(fixedPolicy)return state;var now=clock.instant();
        try{for(var entry:Map.copyOf(profiles.get()).entrySet()){
            var source=entry.getKey();var config=entry.getValue();var fields=source==Source.NAVER_GEOCODE?List.of("coordinate"):List.of("name");
            try{var binding=config.profile().bind(fields,now);if(config.profile().permits(binding,required(source,fields,false),now,config.account(),config.app()))return state;}catch(IllegalArgumentException unavailable){ }
        }}catch(RuntimeException unavailable){throw new Rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);}
        throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
    }
    @Override public Binding bind(UUID owner,UUID epoch,Source source,List<String> fields) {
        if (source == Source.NAVER_BOOKMARK) throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        State state=state(owner);epoch(state,epoch);
        if(!state.producerEnabled())throw new Rejected(Code.PLACE_PRODUCER_UNAVAILABLE);
        try {
            if(fixedPolicy){var b=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.bind(NeutralPlaceContracts.Source.valueOf(source.name()),fields);return new Binding(source,b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline());}
            var configuration=profiles.get().get(source);if(configuration==null)throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
            var bound=configuration.profile().bind(fields.stream().distinct().sorted().toList(),clock.instant());
            if(!configuration.profile().permits(bound,required(source,fields,true),clock.instant(),configuration.account(),configuration.app())
                    ||!bound.source().name().equals(source.name()))throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
            return new Binding(source,bound.rightsProfileId(),bound.rightsProfileDigest(),bound.effectiveFieldAllowlist(),bound.validUntil(),bound.retentionDeadline());
        }catch(Rejected rejected){throw rejected;}catch(RuntimeException denied){throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
    }
    @Override public State require(UUID owner,UUID epoch,List<Binding> bindings,boolean producer) {
        State state=state(owner);epoch(state,epoch);
        if(producer&&!state.producerEnabled())throw new Rejected(Code.PLACE_PRODUCER_UNAVAILABLE);
        if(bindings.isEmpty())throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        try {
            if (bindings.stream().anyMatch(binding -> binding.source() == Source.NAVER_BOOKMARK)) {
                if (producer || state.rightsPurged()) throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
                for (var binding : bindings) {
                    if (binding.source() == Source.NAVER_BOOKMARK
                            && (!com.pinpop.placeidentity.application.port.in.NaverBookmarkRightsProfile.matches(identityBinding(binding))
                                || !bookmarkReadable.test(binding.rightsProfileId()))) {
                        throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
                    }
                }
                bindings = bindings.stream().filter(binding -> binding.source() != Source.NAVER_BOOKMARK).toList();
                if (bindings.isEmpty()) return state;
            }
            if(fixedPolicy){for(var b:bindings)if(!com.pinpop.placeidentity.application.port.in.NaverServicePolicy.permits(identityBinding(b)))throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);return state;}
            var current=Map.copyOf(profiles.get());var now=clock.instant();
            for(var binding:bindings) {
                var configuration=current.get(binding.source());
                if(configuration==null)throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
                var bound=new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.valueOf(binding.source().name()),binding.rightsProfileId(),binding.rightsProfileDigest(),binding.effectiveFieldAllowlist(),binding.validUntil(),binding.retentionDeadline());
                if(!configuration.profile().permits(bound,required(binding.source(),binding.effectiveFieldAllowlist(),producer),now,configuration.account(),configuration.app()))
                    throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
            }
            return state;
        }catch(Rejected rejected){throw rejected;}catch(RuntimeException denied){throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
    }
    @Override public State requireShared(UUID owner,UUID epoch,Binding binding,boolean producer) {
        if(binding.source()!=Source.NAVER_LOCAL)throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        State state=require(owner,epoch,List.of(binding),producer);
        if(fixedPolicy)return state;
        try {
            var config=profiles.get().get(Source.NAVER_LOCAL);
            var bound=new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.NAVER_LOCAL,binding.rightsProfileId(),
                    binding.rightsProfileDigest(),binding.effectiveFieldAllowlist(),binding.validUntil(),binding.retentionDeadline());
            var needed=required(Source.NAVER_LOCAL,binding.effectiveFieldAllowlist(),producer);needed.add(Capability.SHARED_PROJECTION_REUSE);
            if(config==null||!config.profile().permits(bound,needed,clock.instant(),config.account(),config.app()))throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
            return state;
        }catch(Rejected rejected){throw rejected;}catch(RuntimeException denied){throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}
    }
    public static Instant cap(Binding binding,Instant upper) {
        return com.pinpop.placeidentity.application.port.in.NaverServicePolicy.cap(identityBinding(binding),upper);
    }
    private static NeutralPlaceContracts.RightsBinding identityBinding(Binding binding) {
        return new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.valueOf(binding.source().name()),
                binding.rightsProfileId(),binding.rightsProfileDigest(),binding.effectiveFieldAllowlist(),binding.validUntil(),binding.retentionDeadline());
    }
    private static void epoch(State state,UUID expected){if(!state.dataEpoch().equals(expected))throw new Rejected(Code.PLACE_DATA_EPOCH_CHANGED);}
    private static EnumSet<Capability> required(Source source,List<String> fields,boolean producer) {
        var capabilities=EnumSet.of(Capability.DISPLAY,Capability.MAP_DISPLAY,Capability.SELECTED_PROJECTION_PERSISTENCE,Capability.DERIVED_KEY_PERSISTENCE);
        if(producer)capabilities.addAll(EnumSet.of(Capability.CALL,Capability.COMPARE_AND_FILTER,Capability.REORDER,Capability.SOURCE_COMBINATION));
        if(producer&&source==Source.NAVER_LOCAL)capabilities.add(Capability.SHARED_PROJECTION_REUSE);
        if(source==Source.NAVER_SERP_DISCOVERY)capabilities.add(Capability.THIRD_PARTY_EXTRACTION);
        if(fields.contains("externalAlias"))capabilities.add(Capability.EXTERNAL_ID_PERSISTENCE);
        return capabilities;
    }
}
