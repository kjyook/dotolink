package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.domain.region.NaverBuildingAddress;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.time.Clock;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;
import static com.pinpop.placeresolution.application.port.in.NaverMapPlaceSearchUseCase.*;

/** Raw input: one Local, or one clear-address Geocode. A normal Local empty may add one Geocode; no SERP. */
public final class NaverMapPlaceSearchService implements NaverMapPlaceSearchUseCase,NaverManualPlaceSearchUseCase,NaverRecommendationSearchUseCase {
    private final BooleanSupplier enabled;private final SyncExtractionAdmission paid;private final ProviderConcurrencyCoordinator concurrency;
    private final NaverDiscoveryDispatcher dispatcher;private final NeutralPlaceAccessUseCase access;private final NaverCandidateAuthorityUseCase identities;
    private final NaverSelectionProofUseCase proofs;private final Clock clock;
    public NaverMapPlaceSearchService(BooleanSupplier enabled,SyncExtractionAdmission paid,ProviderConcurrencyCoordinator concurrency,NaverDiscoveryDispatcher dispatcher,
            NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,NaverSelectionProofUseCase proofs,Clock clock) {
        this.enabled=enabled;this.paid=paid;this.concurrency=concurrency;this.dispatcher=dispatcher;this.access=access;this.identities=identities;this.proofs=proofs;this.clock=clock;
    }
    private NeutralProofAuthority.SourceReader manualSources = (owner, epoch, job, revision, deadline) -> null;
    public NaverMapPlaceSearchService withManualSources(NeutralProofAuthority.SourceReader sources) {
        this.manualSources = Objects.requireNonNull(sources);
        return this;
    }

    @Override public boolean available(){return enabled.getAsBoolean()&&proofs.available();}
    @Override public Result search(NaverManualPlaceSearchUseCase.Command c){
        var command = new NaverMapPlaceSearchUseCase.Command(c.owner(), c.query(), c.deadlineNanos(), c.cancelled());
        if (c.sourceContext() != null) {
            if (com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(c.url()).isEmpty())
                return new Rejected(Code.REQUEST_INVALID);
            return search(command, c.url(), c.addressOnly(), null, null, c.sourceContext());
        }
        try { new VerifiedPlaceSaveHandoff.Source(c.url(), "INSTAGRAM", "UNKNOWN", null); }
        catch (IllegalArgumentException invalid) { return new Rejected(Code.REQUEST_INVALID); }
        return search(command, c.url(), c.addressOnly(), null, null, null);
    }
    @Override public Result search(NaverMapPlaceSearchUseCase.Command command){return search(command,null,false,null,null,null);}
    @Override public Result searchBookmark(NaverMapPlaceSearchUseCase.Command command, BooleanSupplier authorized,
            ToIntFunction<NaverPlaceObservation.Content> addressRank) {
        return search(command, null, false, Objects.requireNonNull(authorized), Objects.requireNonNull(addressRank), null);
    }
    private Result search(NaverMapPlaceSearchUseCase.Command command,String sourceUrl,boolean addressOnly,BooleanSupplier bookmarkAuthorization,
            ToIntFunction<NaverPlaceObservation.Content> addressRank, NaverManualPlaceSearchUseCase.SourceContext sourceContext) {
        String query=command.query();
        if(command.owner()==null||query==null||query.isBlank()||query.codePointCount(0,query.length())<2||query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>512
                ||query.codePoints().anyMatch(Character::isISOControl)||!wellFormed(query))return new Rejected(Code.REQUEST_INVALID);
        if(!available())return new Rejected(Code.SEARCH_UNAVAILABLE);
        long deadline=Math.min(command.deadlineNanos(),System.nanoTime()+8_000_000_000L);
        BooleanSupplier cancelled=()->command.cancelled().getAsBoolean()||Thread.currentThread().isInterrupted();
        var state=access.state(command.owner());UUID epoch=state.dataEpoch();
        var sourceBinding = manualBinding(command.owner(), epoch, sourceUrl, sourceContext, deadline);
        if (sourceContext != null && sourceBinding == null) return new Rejected(Code.REQUEST_INVALID);
        BooleanSupplier dispatchAuthority = sourceBinding != null
                ? () -> sourceBinding.equals(manualBinding(command.owner(), epoch, sourceUrl, sourceContext, deadline))
                : bookmarkAuthorization;
        boolean focus=bookmarkAuthorization==null&&(sourceUrl==null?NaverBuildingAddress.addressOnly(query):addressOnly);
        var kind=focus?PlaceDiscovery.Kind.ADDRESS_LOCATION:PlaceDiscovery.Kind.NAMED_SEARCH;
        var source=focus?NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE:NeutralPlaceAccessUseCase.Source.NAVER_LOCAL;
        if(!dispatcher.configured(kind))return new Rejected(Code.SEARCH_UNAVAILABLE);
        // Authorize the stage before reservation and actual dispatch, then bind the fields actually used below.
        var stageRights=access.bind(command.owner(),epoch,source,focus?NaverCandidateFactory.GEOCODE_FIELDS:NaverCandidateFactory.LOCAL_FIELDS);
        if(!focus)access.requireShared(command.owner(),epoch,stageRights,true);
        var operation = focus ? PaidExtractionOperation.NAVER_ADDRESS_FOCUS
                : sourceUrl == null && bookmarkAuthorization == null ? PaidExtractionOperation.NAVER_MAP
                : PaidExtractionOperation.NAVER_MANUAL;
        try(var admission=paid.admit(command.owner(),operation,cancelled);
            var boundary=admission.enterProviderBoundary()) {
            var route=sourceUrl!=null&&!focus?ProviderRoute.MANUAL_PLACE_SEARCH:ProviderRoute.MAP_PLACE_SEARCH;
            var admitted=concurrency.acquireRequest(new RequestAdmissionCommand(route,deadline,cancelled::getAsBoolean));
            if(!(admitted instanceof AdmissionResult.Granted granted))return new Rejected(Code.SEARCH_CONCURRENCY_LIMITED,1);
            try(var request=granted.lease()) {
                concurrency.activateNaverDiscovery(request,focus?NaverDiscoveryMode.ADDRESS_FOCUS:sourceUrl==null?NaverDiscoveryMode.MAP:NaverDiscoveryMode.MANUAL);
                UUID searchId=UUID.randomUUID();
                var result = dispatchAuthority == null ? dispatcher.dispatch(request,kind,query,null,deadline,cancelled)
                        : dispatcher.dispatch(request,kind,query,null,deadline,cancelled,dispatchAuthority);
                if(result instanceof PlaceDiscovery.Delivered local&&bookmarkAuthorization==null&&sourceUrl==null&&!focus&&local.places().isEmpty()&&local.observedCount()==0) {
                    if(!dispatcher.configured(PlaceDiscovery.Kind.ADDRESS_LOCATION))return new Rejected(Code.SEARCH_UNAVAILABLE);
                    access.bind(command.owner(),epoch,NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE,NaverCandidateFactory.GEOCODE_FIELDS);
                    result=dispatcher.dispatch(request,PlaceDiscovery.Kind.ADDRESS_LOCATION,query,null,deadline,cancelled);focus=true;
                }
                if(result instanceof PlaceDiscovery.Failed failed)return provider(failed);
                if(result instanceof PlaceDiscovery.Cancelled)return new Rejected(Code.SEARCH_TIMED_OUT);
                if(!(result instanceof PlaceDiscovery.Delivered delivered))return new Rejected(Code.SEARCH_UNAVAILABLE);
                if(cancelled.getAsBoolean()||deadline-System.nanoTime()<=0)return new Rejected(Code.SEARCH_TIMED_OUT);
                if (sourceBinding != null && !dispatchAuthority.getAsBoolean()) return new Rejected(Code.REQUEST_INVALID);
                if(bookmarkAuthorization!=null&&delivered.rejectedCount()!=0)return response(epoch,searchId,List.of(),null,null);
                if(focus) {
                    var address=delivered.addresses().stream().filter(a->a.coordinate()!=null).findFirst();
                    if(address.isEmpty())return response(epoch,searchId,List.of(),null,null);
                    var point=address.orElseThrow();String display=point.roadAddress()!=null?point.roadAddress():point.lotAddress();
                    var coordinate=new NaverPlaceCandidate.Coordinate(point.coordinate().latitude(),point.coordinate().longitude(),NaverPlaceCandidate.CoordinateKind.ADDRESS_GEOCODE);
                    var action=new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.COORDINATE,"https://map.naver.com/p?c="+coordinate.lng().toPlainString()+","+coordinate.lat().toPlainString(),NaverPlaceCandidate.MapActionProvenance.ADDRESS_GEOCODE);
                    var binding=access.bind(command.owner(),epoch,NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE,point.roadAddress()!=null?List.of("coordinate","roadAddress"):List.of("coordinate","lotAddress"));
                    access.require(command.owner(),epoch,List.of(binding),true);
                    return response(epoch,searchId,List.of(new AddressFocus("ADDRESS",searchId+":address:1",display,display,coordinate,action,epoch)),null,null);
                }
                var candidates=new ArrayList<Item>();var inventory=new ArrayList<NaverSelectionProofUseCase.Observed>();var observedAt=clock.instant();
                var observations = delivered.places().stream()
                        .map(place -> NaverCandidateFactory.observation(place, NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL, observedAt))
                        .toList();
                if (addressRank != null) {
                    NaverPlaceObservation selected = null;
                    int highestRank = 0;
                    for (var observation : observations) {
                        int rank = addressRank.applyAsInt(observation.content());
                        if (rank > highestRank) {
                            selected = observation;
                            highestRank = rank;
                        }
                    }
                    observations = selected == null ? List.of() : List.of(selected);
                }
                for(var observation:observations) {
                    var binding=access.bind(command.owner(),epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NaverCandidateFactory.fields(observation));
                    var floor=new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED);
                    var identity=identities.inspect(command.owner(),epoch,observation,floor,deadline);
                    String id=searchId+":naver:"+(candidates.size()+1);
                    candidates.add(NaverCandidateFactory.candidate(id,null,observation,NaverPlaceCandidate.Match.NOT_CONSTRAINED,floor,identity,binding.rightsProfileId(),epoch));
                    inventory.add(new NaverSelectionProofUseCase.Observed(id,null,observation,NaverPlaceCandidate.Match.NOT_CONSTRAINED,floor,identity.identitySelection(),identity.exactPlaceId(),identity.exactCardId(),identity.exactRevision(),identity.identityOptionsSnapshotDigest(),List.of(binding)));
                }
                if(inventory.isEmpty())return response(epoch,searchId,List.of(),null,null);
                var proofInventory = new NaverSelectionProofUseCase.Inventory(command.owner(),epoch,
                        new NaverSelectionProofUseCase.Context(sourceUrl==null ? NaverSelectionProofUseCase.ContextKind.MAP_SEARCH
                                : NaverSelectionProofUseCase.ContextKind.MANUAL_SEARCH,searchId,0),
                        sourceUrl == null ? NaverSelectionProofUseCase.Origin.MAP : NaverSelectionProofUseCase.Origin.MANUAL,
                        sourceUrl, sourceBinding, inventory, observedAt.plusSeconds(sourceUrl == null ? 600 : 900));
                var issued = sourceBinding == null ? proofs.issue(proofInventory, deadline)
                        : proofs.issueTikTokInventory(proofInventory, deadline);
                access.require(command.owner(),epoch,inventory.stream().flatMap(c->c.rightsBindings().stream()).toList(),true);
                if(cancelled.getAsBoolean())return new Rejected(Code.SEARCH_TIMED_OUT);
                return response(epoch,searchId,candidates,issued.saveProof(),issued.expiresAt());
            }
        }catch(SyncExtractionAdmissionException rejected) {
            return new Rejected(switch(rejected.code()){case SYNC_EXTRACTION_DISABLED,SYNC_EXTRACTION_CAPACITY_UNAVAILABLE->Code.SEARCH_UNAVAILABLE;default->Code.SEARCH_CONCURRENCY_LIMITED;},rejected.retryAfterSeconds(), switch (rejected.code()) {
                case SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, SYNC_EXTRACTION_CONCURRENCY_LIMITED -> true;
                default -> false;
            });
        }catch(NaverDiscoveryDispatcher.Rejected rejected){return new Rejected(rejected.outcome()==AdmissionOutcome.QUEUE_FULL?Code.SEARCH_CONCURRENCY_LIMITED:Code.SEARCH_TIMED_OUT,1);}
        catch(NaverSelectionProofUseCase.Rejected rejected){return new Rejected(rejected.code()==NaverSelectionProofUseCase.Code.PAYLOAD_TOO_LARGE?Code.SEARCH_PROOF_TOO_LARGE:Code.SEARCH_UNAVAILABLE);}
    }
    private NaverSelectionProofUseCase.SourceBinding manualBinding(UUID owner, UUID epoch, String url,
            NaverManualPlaceSearchUseCase.SourceContext context, long deadline) {
        if (context == null || deadline - System.nanoTime() <= 0) return null;
        var source = manualSources.read(owner, epoch, context.jobId(), context.resultRevision(), deadline);
        if (source == null || !url.equals(source.url()) || !clock.instant().isBefore(source.expiresAt())) return null;
        return new NaverSelectionProofUseCase.SourceBinding(context.jobId(), context.resultRevision(),
                source.resultDigest(), source.expiresAt());
    }

    private NaverRecommendationSearchUseCase.Snapshot observed(UUID owner,UUID epoch,String sourceUrl,long deadline,BooleanSupplier cancelled,PlaceDiscovery.Delivered delivered) {
        UUID searchId=UUID.randomUUID();
                var candidates=new ArrayList<Item>();var inventory=new ArrayList<NaverSelectionProofUseCase.Observed>();var observedAt=clock.instant();
                for(var place:delivered.places()) {
                    var observation=NaverCandidateFactory.observation(place,NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,observedAt);
                    var binding=access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NaverCandidateFactory.fields(observation));
                    var floor=new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED);
                    var identity=identities.inspect(owner,epoch,observation,floor,deadline);
                    String id=searchId+":naver:"+(candidates.size()+1);
                    candidates.add(NaverCandidateFactory.candidate(id,null,observation,NaverPlaceCandidate.Match.NOT_CONSTRAINED,floor,identity,binding.rightsProfileId(),epoch));
                    inventory.add(new NaverSelectionProofUseCase.Observed(id,null,observation,NaverPlaceCandidate.Match.NOT_CONSTRAINED,floor,identity.identitySelection(),identity.exactPlaceId(),identity.exactCardId(),identity.exactRevision(),identity.identityOptionsSnapshotDigest(),List.of(binding)));
                }
                if(inventory.isEmpty())return new NaverRecommendationSearchUseCase.Snapshot(response(epoch,searchId,List.of(),null,null),List.of());
                var issued=proofs.issue(new NaverSelectionProofUseCase.Inventory(owner,epoch,new NaverSelectionProofUseCase.Context(sourceUrl==null?NaverSelectionProofUseCase.ContextKind.MAP_SEARCH:NaverSelectionProofUseCase.ContextKind.MANUAL_SEARCH,searchId,0),
                        sourceUrl==null?NaverSelectionProofUseCase.Origin.MAP:NaverSelectionProofUseCase.Origin.MANUAL,sourceUrl,null,inventory,observedAt.plusSeconds(sourceUrl==null?600:900)),deadline);
                access.require(owner,epoch,inventory.stream().flatMap(c->c.rightsBindings().stream()).toList(),true);
                if(cancelled.getAsBoolean())throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.UNAVAILABLE);
                return new NaverRecommendationSearchUseCase.Snapshot(response(epoch,searchId,candidates,issued.saveProof(),issued.expiresAt()),inventory.stream().flatMap(c->c.rightsBindings().stream()).distinct().toList());
    }
    @Override public NaverRecommendationSearchUseCase.Snapshot searchAdmitted(NaverRecommendationSearchUseCase.Command command) {
        String query=command.query();
        var lease=concurrency.requireDayRecommendation(command.admissionId());
        if(!available()
                ||query==null||query.isBlank()||query.codePointCount(0,query.length())<2||query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>512
                ||query.codePoints().anyMatch(Character::isISOControl)||!wellFormed(query))throw new IllegalArgumentException("invalid admitted Local search");
        var state=access.state(command.owner());if(!state.dataEpoch().equals(command.epoch()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        var binding=access.bind(command.owner(),command.epoch(),NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NaverCandidateFactory.LOCAL_FIELDS);
        access.requireShared(command.owner(),command.epoch(),binding,true);
        long deadline=Math.min(command.deadlineNanos(),System.nanoTime()+8_000_000_000L);
        var result=dispatcher.dispatch(lease,PlaceDiscovery.Kind.NAMED_SEARCH,query,null,deadline,command.cancelled());
        if(!(result instanceof PlaceDiscovery.Delivered delivered)||command.cancelled().getAsBoolean()||deadline-System.nanoTime()<=0)
            throw new NaverSelectionProofUseCase.Rejected(NaverSelectionProofUseCase.Code.UNAVAILABLE);
        return observed(command.owner(),command.epoch(),null,deadline,command.cancelled(),delivered);
    }
    @Override public NaverRecommendationSearchUseCase.Snapshot restore(NaverRecommendationSearchUseCase.Confirmation c) {
        if(c.inventoryProof()==null||c.inventoryProof().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32768)throw new IllegalArgumentException("invalid inventory");
        var context=new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MAP_SEARCH,c.searchId(),0);
        var composed=proofs.compose(new NaverSelectionProofUseCase.Command(c.owner(),context,null,c.inventoryProof(),null,List.of(),
                List.of(new NaverSelectionProofUseCase.Input(c.candidateId(),null,null,null,c.choice())),c.deadlineNanos()));
        var verified=proofs.verify(c.owner(),composed.saveProof(),List.of(c.candidateId()),c.deadlineNanos());
        if(!c.epoch().equals(verified.dataEpoch()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        var selected=verified.selections().getFirst().observation();
        var decision=identities.inspect(c.owner(),c.epoch(),selected.observation(),selected.floorUnitMatch(),c.deadlineNanos());
        var candidate=NaverCandidateFactory.candidate(c.candidateId(),null,selected.observation(),selected.regionMatch(),selected.floorUnitMatch(),decision,selected.rightsBindings().getFirst().rightsProfileId(),c.epoch());
        return new NaverRecommendationSearchUseCase.Snapshot(response(c.epoch(),c.searchId(),List.of(candidate),c.inventoryProof(),verified.expiresAt()),selected.rightsBindings());
    }
    @Override public void requireAccess(UUID owner,UUID epoch,List<NeutralPlaceAccessUseCase.Binding> frozen) {access.require(owner,epoch,frozen,false);}
    private static Response response(UUID epoch,UUID id,List<Item> items,String proof,java.time.Instant expires){return new Response("map-search.v3","NAVER_V1",epoch,id,items.isEmpty()?"NO_RESULTS":"FOUND",items,proof,expires);}
    private static ProviderRejected provider(PlaceDiscovery.Failed failed){var d=failed.diagnostic();return new ProviderRejected(NaverProviderProblem.of(new PlaceProviderDiagnostic(PlaceProviderDiagnostic.Stage.valueOf(d.stage().name()),PlaceProviderDiagnostic.Code.valueOf(d.code().name()),d.retryable())));}
    private static boolean wellFormed(String value){for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))return false;}else if(Character.isLowSurrogate(c))return false;}return true;}
}
