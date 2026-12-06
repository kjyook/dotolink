package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeidentity.application.port.in.NeutralIdentityKeys;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import static com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.*;

/** Bookmark revision lock, then owner lock, rights, replay and any new mutation in one transaction. */
public final class SaveNaverMapPlaceService implements SaveNaverMapPlaceUseCase {
    private final ScheduleNeutralEnrichmentUseCase enrichment;
    private com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation recommendation=com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation.disabled();
    public SaveNaverMapPlaceService withRecommendation(com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation value){recommendation=Objects.requireNonNull(value);return this;}
    private com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase sharedEnrichment=com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.disabled();
    public SaveNaverMapPlaceService withSharedEnrichment(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase value){sharedEnrichment=Objects.requireNonNull(value);return this;}
    private VerifyNaverBookmarkSaveAuthorizationUseCase importAuthorization;
    private NaverMapPlaceSearchUseCase.BookmarkSaveProof bookmarkProof = proof -> proof;
    public SaveNaverMapPlaceService withBookmarkSaveProof(NaverMapPlaceSearchUseCase.BookmarkSaveProof proof) {
        bookmarkProof = Objects.requireNonNull(proof);
        return this;
    }
    private com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase intents;
    public SaveNaverMapPlaceService withBookmarkImport(VerifyNaverBookmarkSaveAuthorizationUseCase authorization,com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase value){importAuthorization=authorization;intents=value;return this;}
    private final NeutralPlaceTransactions transactions;private final NeutralPlacePersistenceStore store;
    private final NaverSelectionProofUseCase proofs;private final NeutralPlaceAccessUseCase access;private final NaverCandidateAuthorityUseCase identities;
    private final RecordMyHomeActivityUseCase activities;
    private java.util.function.BooleanSupplier writesEnabled=()->true;
    public SaveNaverMapPlaceService withWritesEnabled(java.util.function.BooleanSupplier value){writesEnabled=Objects.requireNonNull(value);return this;}
    public SaveNaverMapPlaceService(NeutralPlaceTransactions transactions,NeutralPlacePersistenceStore store,NaverSelectionProofUseCase proofs,
            NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,RecordMyHomeActivityUseCase activities) {
        this(transactions,store,proofs,access,identities,activities,ScheduleNeutralEnrichmentUseCase.disabled());
    }
    public SaveNaverMapPlaceService(NeutralPlaceTransactions transactions,NeutralPlacePersistenceStore store,NaverSelectionProofUseCase proofs,
            NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,RecordMyHomeActivityUseCase activities,ScheduleNeutralEnrichmentUseCase enrichment) {
        this.transactions=transactions;this.store=store;this.proofs=proofs;this.access=access;this.identities=identities;this.activities=activities;this.enrichment=Objects.requireNonNull(enrichment);
    }
    @Override public Saved save(Command command) {
        try{return execute(command);}
        catch(NeutralPlaceAccessUseCase.Rejected rejected){throw rejected(rejected.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Code.PLACE_DATA_EPOCH_EXPIRED:Code.PLACE_CAPABILITY_UNAVAILABLE);}
        catch(NaverSelectionProofUseCase.Rejected rejected){throw rejected(switch(rejected.code()){case PROOF_INVALID->Code.PROOF_INVALID;case PROOF_EXPIRED->Code.PROOF_EXPIRED;case IDENTITY_SELECTION_CHANGED->Code.IDENTITY_SELECTION_CHANGED;case CATEGORY_POLICY_CHANGED->Code.CATEGORY_POLICY_CHANGED;case PAYLOAD_TOO_LARGE->Code.PAYLOAD_TOO_LARGE;case UNAVAILABLE->Code.UNAVAILABLE;});}
        catch(NaverCandidateAuthorityUseCase.Rejected rejected){throw rejected(switch(rejected.code()){case IDENTITY_CONFLICT->Code.IDENTITY_CONFLICT;case IDENTITY_SELECTION_CHANGED->Code.IDENTITY_SELECTION_CHANGED;case IDENTITY_OPTIONS_UNAVAILABLE->Code.UNAVAILABLE;});}
        catch(NeutralPlacePersistenceStore.RightsUnavailable denied){throw rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);}
        catch(NeutralPlacePersistenceStore.Rejected rejected){throw rejected(switch(rejected.code()){case IDENTITY_CONFLICT->Code.IDENTITY_CONFLICT;case IDENTITY_SELECTION_CHANGED->Code.IDENTITY_SELECTION_CHANGED;case IDEMPOTENCY_CONFLICT->Code.IDEMPOTENCY_CONFLICT;case OWNER_MISSING,UNAVAILABLE->Code.UNAVAILABLE;});}
    }
    private Saved execute(Command command) {
        if(command.owner()==null||command.saveProof()==null||command.saveProof().isEmpty()||command.saveProof().length()>135168||command.candidateId()==null||command.candidateId().isBlank()
                ||command.idempotencyKey()==null||!command.idempotencyKey().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"))throw rejected(Code.REQUEST_INVALID);
        boolean legacy=command.contractRevision()==com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V1;
        String schema=legacy?"map-save.v2":"map-save.v3";
        var confirmation=choice(command.identityChoice());
        byte[] key=CanonicalSavedPlaceDigests.idempotency(command.idempotencyKey());var slots=new ArrayList<String>();
        slots.addAll(List.of(legacy?"pinpop.neutral-map-save.v2":"pinpop.neutral-map-save.v3",command.owner().toString(),command.candidateId(),hex(hash(command.saveProof().getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
        if(command.importAuthorization()!=null){
            var authorization=command.importAuthorization();
            if(legacy||authorization.itemId()==null||authorization.token()==null||authorization.token().isEmpty()||authorization.token().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32768)throw rejected(Code.REQUEST_INVALID);
            slots.set(0,"pinpop.naver-bookmark-import-row.v1");slots.add(authorization.itemId().toString());slots.add(hex(hash(authorization.token().getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        }
        if(confirmation==null)slots.add(null);else {slots.add(confirmation.kind());slots.add(Objects.toString(confirmation.placeId(),null));slots.add(Objects.toString(confirmation.cardId(),null));slots.add(Long.toString(confirmation.expectedRevision()));}
        byte[] fingerprint=hash(CanonicalSavedPlaceDigests.framedBytes(slots));
        return transactions.write(command.deadlineNanos(),()->{
            if (command.importAuthorization() != null) bookmarkProof.lockRevision();
            store.lockOwner(command.owner());activities.prepareOwner(command.owner());
            var state=access.state(command.owner());UUID epoch=state.dataEpoch();
            if(command.importAuthorization()!=null&&state.rightsPurged())throw new NaverBookmarkImportUseCase.Rejected(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED);
            var previous=store.receipt(command.owner(),key);
            if(previous.isPresent()) {
                var receipt=previous.orElseThrow();if(!epoch.equals(receipt.epoch())||!"NAVER_V1".equals(receipt.profile()))throw rejected(Code.PLACE_DATA_EPOCH_EXPIRED);
                access.require(command.owner(),epoch,rights(receipt.rights()),false);
                if(!MessageDigest.isEqual(fingerprint,receipt.fingerprint())||!schema.equals(receipt.schema()))throw rejected(Code.IDEMPOTENCY_CONFLICT);
                if(receipt.items().size()!=1||receipt.items().getFirst().selectionIndex()!=0)throw rejected(Code.UNAVAILABLE);
                var item=receipt.items().getFirst();return saved(command.owner(),epoch,item,legacy);
            }
            if(legacy)throw rejected(Code.PLACE_CONTRACT_REQUIRED);
            if(command.importAuthorization()!=null){
                if(importAuthorization==null||intents==null||!intents.available())throw rejected(Code.UNAVAILABLE);
                var authorization=command.importAuthorization();
                importAuthorization.verify(command.owner(),epoch,authorization.itemId(),authorization.token(),command.candidateId(),command.saveProof(),command.deadlineNanos());
            }
            String proof = command.importAuthorization() == null ? command.saveProof()
                    : bookmarkProof.unwrapForImport(command.saveProof());
            var verified=proofs.verify(command.owner(),proof,List.of(command.candidateId()),command.deadlineNanos());
            if(verified.context().kind()!=NaverSelectionProofUseCase.ContextKind.MAP_SEARCH||verified.context().revision()!=0||!epoch.equals(verified.dataEpoch())||verified.selections().size()!=1)throw rejected(Code.REQUEST_INVALID);
            var selected=verified.selections().getFirst();if(!Objects.equals(confirmation,selected.identityChoice()))throw rejected(Code.IDENTITY_SELECTION_CHANGED);
            var original=selected.observation();access.require(command.owner(),epoch,original.rightsBindings(),false);
            var binding=store.selection(command.owner(),epoch,"MAP_SEARCH",verified.context().id(),0,command.candidateId());
            Instant now=store.now();
            if(binding.isPresent()) {
                var committed=binding.orElseThrow();access.require(command.owner(),epoch,rights(committed.rights()),false);
                if(!committed.digest().equals(selected.candidateSelectionDigest()))throw rejected(Code.IDENTITY_SELECTION_CHANGED);
                var item=new NeutralPlacePersistenceStore.Item(0,committed.cardId(),"ALREADY_SAVED",committed.cardRevision());
                if(command.importAuthorization()!=null)recordImport(command,epoch,committed.cardId(),fingerprint);
                else if(command.sharedEnrichment())SharedSaveEnrichment.schedule(store,sharedEnrichment,intents,command.owner(),epoch,committed.cardId(),command.idempotencyKey());
                store.receipt(UUID.randomUUID(),command.owner(),epoch,key,fingerprint,committed.rightsId(),schema,List.of(item),now);
                return saved(command.owner(),epoch,item,false);
            }
            if(!writesEnabled.getAsBoolean())throw rejected(Code.UNAVAILABLE);
            state=access.require(command.owner(),epoch,original.rightsBindings(),true);
            var writer=new NeutralPlaceSelectionWriter(store,identities,access);
            boolean localImport = !proof.equals(command.saveProof());
            var plan = localImport ? prepareLocalImport(command, epoch, selected, writer)
                    : writer.prepare(command.owner(), epoch, selected, command.deadlineNanos());
            writer.lock(List.of(plan));
            var written=writer.write(command.owner(),epoch,selected,plan,"MAP_SEARCH",verified.context().id(),0,null,null,now);
            if(command.importAuthorization()!=null)recordImport(command,epoch,written.cardId(),fingerprint);
            else if(command.sharedEnrichment())SharedSaveEnrichment.schedule(store,sharedEnrichment,intents,command.owner(),epoch,written.cardId(),command.idempotencyKey());
            else enrichment.schedule(new ScheduleNeutralEnrichmentUseCase.Request(command.owner(),epoch,written.ownerBindingId(),written.observationId(),written.rootEligible(),written.newlyAdoptedObservation()));
            var item=new NeutralPlacePersistenceStore.Item(0,written.cardId(),written.outcome(),written.revision());
            store.receipt(UUID.randomUUID(),command.owner(),epoch,key,fingerprint,written.rightsId(),schema,List.of(item),now);
            if(written.rewardGroupId()!=null)activities.recordNeutral(new RecordMyHomeActivityUseCase.NeutralActivity(command.owner(),RecordMyHomeActivityUseCase.Kind.SAVE,written.rewardGroupId(),written.cardId(),now,written.newRewardGroup(),written.confirmed()&&!state.rightsPurged()));
            access.require(command.owner(),epoch,original.rightsBindings(),true);
            return saved(command.owner(),epoch,item,false);
        });
    }
    private NeutralPlaceSelectionWriter.Plan prepareLocalImport(Command command, UUID epoch,
            NaverSelectionProofUseCase.Selected selected, NeutralPlaceSelectionWriter writer) {
        var original = selected.observation();
        var current = identities.inspect(command.owner(), epoch, original.observation(), original.floorUnitMatch(),
                command.deadlineNanos());
        if (current.exactCardActive() && (original.identitySelection() == NaverPlaceCandidate.IdentitySelection.NEW
                || current.exactCardId().equals(original.exactCardId()))) {
            var tuple = NeutralPlaceSelectionWriter.tuple(selected);
            var existing = store.card(command.owner(), current.exactPlaceId()).orElseThrow(() -> rejected(Code.IDENTITY_SELECTION_CHANGED));
            if (existing.epoch().equals(epoch) && "ACTIVE".equals(existing.storageState())
                    && existing.cardId().equals(current.exactCardId())
                    && existing.wirePlaceId().equals(tuple.publicId().value())) {
                access.require(command.owner(), epoch, rights(NeutralCardRights.all(store, command.owner(), existing)), false);
                return new NeutralPlaceSelectionWriter.Plan(existing.ownerBindingId(), false, tuple);
            }
        }
        return writer.prepare(command.owner(), epoch, selected, command.deadlineNanos());
    }
    private void recordImport(Command command,UUID epoch,UUID cardId,byte[] fingerprint){
        var card=store.cardById(command.owner(),cardId).orElseThrow(()->rejected(Code.UNAVAILABLE));
        if(card.identityScheme()==null||!"ACTIVE".equals(card.storageState()))throw rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);
        var rights=NeutralCardRights.all(store,command.owner(),card);
        var deadline=rights.stream().map(r->com.pinpop.placeidentity.application.port.in.NaverServicePolicy.cap(new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding(com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(r.source()),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline()),Instant.MAX)).min(Comparator.naturalOrder()).orElseThrow(()->rejected(Code.PLACE_CAPABILITY_UNAVAILABLE));
        intents.recordSaved(command.owner(),epoch,cardId,card.wirePlaceId(),hex(fingerprint),deadline);
    }
    private Saved saved(UUID owner,UUID epoch,NeutralPlacePersistenceStore.Item item,boolean legacy){
        if(legacy)return new Saved(epoch,item.cardId(),SavePlaceCardBatchResult.Outcome.valueOf(item.outcome()),item.revision());
        var card=store.cardById(owner,item.cardId()).orElseThrow(()->rejected(Code.PLACE_CAPABILITY_UNAVAILABLE));
        access.require(owner,epoch,rights(NeutralCardRights.all(store,owner,card)),false);
        if(card.identityScheme()==null)throw rejected(Code.PLACE_CONTRACT_REQUIRED);
        recommendation.refresh(owner,item.cardId());
        return new Saved(epoch,item.cardId(),SavePlaceCardBatchResult.Outcome.valueOf(item.outcome()),item.revision(),card.wirePlaceId(),card.identityScheme());
    }
    private static NaverSelectionProofUseCase.Choice choice(Choice choice){return choice==null?null:new NaverSelectionProofUseCase.Choice(choice.kind(),choice.placeId(),choice.cardId(),choice.expectedRevision());}
    static List<NeutralPlacePersistenceStore.Key> identityKeys(UUID owner,String name,String road,String lot) {
        var result=new ArrayList<NeutralPlacePersistenceStore.Key>();for(var kind:NeutralIdentityKeys.AddressKind.values()) {
            String address=kind==NeutralIdentityKeys.AddressKind.ROAD?road:lot;if(address==null)continue;
            try{var tuple=new NeutralIdentityKeys.Tuple(owner,name.replace("&","&amp;"),kind,address);result.add(new NeutralPlacePersistenceStore.Key(tuple.identityDigest(),tuple.name(),kind.name(),tuple.addressTuple()));}catch(IllegalArgumentException incomplete){ }
        }return List.copyOf(result);
    }
    static List<NeutralPlacePersistenceStore.Key> rewardKeys(UUID owner,String name,List<NeutralPlacePersistenceStore.Key> identities) {
        var result=new ArrayList<NeutralPlacePersistenceStore.Key>();for(var key:identities) {
            var match=java.util.regex.Pattern.compile("^(.+(?:대로|로|길|동|리|가)) ((?:산\\s*)?[0-9]+(?:-[0-9]+)?)(?: .*)?$").matcher(key.address());if(!match.matches())continue;
            String building=match.group(1)+" "+match.group(2);var tuple=new NeutralIdentityKeys.Tuple(owner,name.replace("&","&amp;"),NeutralIdentityKeys.AddressKind.valueOf(key.kind()),key.address());
            result.add(new NeutralPlacePersistenceStore.Key(tuple.rewardDigest(building),tuple.name(),key.kind(),building));
        }return List.copyOf(result);
    }
    static NeutralPlacePersistenceStore.Right right(NeutralPlaceAccessUseCase.Binding b){return new NeutralPlacePersistenceStore.Right(b.source().name(),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline());}
    static List<NeutralPlaceAccessUseCase.Binding> rights(List<NeutralPlacePersistenceStore.Right> stored){return stored.stream().map(b->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(b.source()),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline())).toList();}
    private static byte[] hash(byte[] bytes){try{return MessageDigest.getInstance("SHA-256").digest(bytes);}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static String hex(byte[] bytes){return HexFormat.of().formatHex(bytes);}
    private static Rejected rejected(Code code){return new Rejected(code);}
}
