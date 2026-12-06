package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.*;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Command;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Saved;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.application.port.out.SavedPlaceCardPersistenceFailure;
import com.pinpop.savedplacecard.domain.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import java.util.*;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.function.Supplier;
import static com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code;
import static com.pinpop.savedplacecard.application.service.neutral.SaveNaverMapPlaceService.*;

/** One owner transaction: frozen preflight of every selection/description, then ordered writes and one receipt. */
public final class NeutralPlaceBatchCore {
    private final ScheduleNeutralEnrichmentUseCase enrichment;
    private com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation recommendation=com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation.disabled();
    public NeutralPlaceBatchCore withRecommendation(com.pinpop.savedplacecard.application.port.out.recommendation.RefreshSavedRecommendation value){recommendation=Objects.requireNonNull(value);return this;}
    private com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase sharedEnrichment=com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.disabled();
    public NeutralPlaceBatchCore withSharedEnrichment(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase value){sharedEnrichment=Objects.requireNonNull(value);return this;}
    private java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> intents=()->null;
    public NeutralPlaceBatchCore withEnrichmentIntents(java.util.function.Supplier<com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase> value){intents=Objects.requireNonNull(value);return this;}
    private java.util.function.BooleanSupplier automaticEnrichmentEnabled = () -> false;
    public NeutralPlaceBatchCore withAutomaticEnrichment(java.util.function.BooleanSupplier enabled) {
        automaticEnrichmentEnabled = Objects.requireNonNull(enabled);
        return this;
    }
    private final NeutralPlaceTransactions transactions;private final NeutralPlacePersistenceStore store;
    private final NaverSelectionProofUseCase proofs;private final NeutralPlaceAccessUseCase access;private final NaverCandidateAuthorityUseCase identities;
    private final ReadNaverExtractionSourceUseCase sources;private final NaverDurableSourceUseCase durable;private final CheckExtractionSelectionAuthorityUseCase authority;
    private final RecordMyHomeActivityUseCase activities;private final java.util.function.BooleanSupplier writes;
    public NeutralPlaceBatchCore(NeutralPlaceTransactions transactions,NeutralPlacePersistenceStore store,NaverSelectionProofUseCase proofs,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,
            ReadNaverExtractionSourceUseCase sources,NaverDurableSourceUseCase durable,CheckExtractionSelectionAuthorityUseCase authority,RecordMyHomeActivityUseCase activities,java.util.function.BooleanSupplier writes){
        this(transactions,store,proofs,access,identities,sources,durable,authority,activities,writes,ScheduleNeutralEnrichmentUseCase.disabled());
    }
    public NeutralPlaceBatchCore(NeutralPlaceTransactions transactions,NeutralPlacePersistenceStore store,NaverSelectionProofUseCase proofs,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,
            ReadNaverExtractionSourceUseCase sources,NaverDurableSourceUseCase durable,CheckExtractionSelectionAuthorityUseCase authority,RecordMyHomeActivityUseCase activities,java.util.function.BooleanSupplier writes,ScheduleNeutralEnrichmentUseCase enrichment){
        this.transactions=transactions;this.store=store;this.proofs=proofs;this.access=access;this.identities=identities;this.sources=sources;this.durable=durable;this.authority=authority;this.activities=activities;this.writes=writes;this.enrichment=Objects.requireNonNull(enrichment);
    }
    public Compared compare(Comparison c){return guarded(()->transactions.write(c.deadlineNanos(),()->{
        if(c.contractRevision()!=com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2)throw rejected(Code.PLACE_CONTRACT_REQUIRED);
        store.lockOwner(c.owner());var verified=verify(c);var writer=new NeutralPlaceSelectionWriter(store,identities,access);
        var context=source(c.owner(),verified,c.deadlineNanos(),false);var items=new ArrayList<Item>();
        for(var selected:verified.selections()){
            var binding=stable(c.owner(),verified,selected);var plan=binding==null?writer.prepare(c.owner(),verified.dataEpoch(),selected,c.deadlineNanos()):new NeutralPlaceSelectionWriter.Plan(binding.placeId(),false,NeutralPlaceSelectionWriter.tuple(selected));
            var comparison=store.compareInformation(c.owner(),plan.ownerBindingId(),source(context,selected),items.size());
            requireRepresentableInformation(c.sourceContract(), comparison.existingInformation());
            items.add(new Item(selected.observation().candidateId(),comparison.cardId(),comparison.revision(),comparison.action().name(),comparison.existingInformation(),comparison.incomingInformation(),plan.tuple().publicId().value(),"NAVER_LOCAL_PUBLIC_V1"));
        }
        return new Compared(c.sourceContract().includesYoutube() ? "saved-place-source-information-comparison.social.v2"
                : c.tiktokContract() ? "saved-place-source-information-comparison.tiktok.v1"
                : "saved-place-source-information-comparison.v3",verified.dataEpoch(),items);
    }));}
    public Saved save(Command c){return save(c,null);}
    record AutomaticResult(Saved saved,String selectionDigest) { }
    AutomaticResult saveAutomatically(AutomaticallySaveNaverPlacesUseCase.Command command) {
        var raw = sources.readSource(command.owner(),command.dataEpoch(),command.jobId(),command.resultRevision(),
                command.deadlineNanos(), SocialSourceContract.SOCIAL_V2);
        if (raw == null || !command.resultDigest().equals(raw.resultDigest()) || !command.expiresAt().equals(raw.expiresAt()))
            throw rejected(Code.PROOF_INVALID);
        var verified = raw.youtube()
                ? durable.automaticYoutubeSelection(command.owner(), command.jobId(), command.resultRevision(),
                    command.resultDigest(), command.expiresAt(), command.dataEpoch(), raw.projection(), command.deadlineNanos())
                : raw.tiktok()
                ? durable.automaticTikTokSelection(command.owner(), command.jobId(), command.resultRevision(),
                    command.resultDigest(), command.expiresAt(), command.dataEpoch(), raw.projection(), command.deadlineNanos())
                : durable.automaticSelection(command.owner(), command.jobId(), command.resultRevision(),
                    command.resultDigest(), command.expiresAt(), command.dataEpoch(), raw.projection(), command.deadlineNanos());
        var selections = verified.selections().stream().map(s -> new Selection(s.observation().candidateId(),null,null)).toList();
        return new AutomaticResult(save(new Command(command.owner(),verified.sourceUrl(),"automatic:"+command.resultDigest(),command.operationKey().toString(),
                selections,command.deadlineNanos(),com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V2,true,
                raw.youtube() ? SocialSourceContract.SOCIAL_V2 : SocialSourceContract.tiktok(raw.tiktok())),verified),verified.selectionDigest());
    }
    private Saved save(Command c,NaverSelectionProofUseCase.Verified automatic){return guarded(()->{
        if(c.owner()==null||c.idempotencyKey()==null||!c.idempotencyKey().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")||c.selections().isEmpty()||c.selections().size()>10)throw rejected(Code.REQUEST_INVALID);
        boolean tiktok = com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(c.url()).isPresent();
        boolean youtube = YoutubeVideoUrl.parseCanonical(c.url()).isPresent();
        if (tiktok && !c.tiktokContract() || youtube && !c.sourceContract().includesYoutube())
            throw rejected(Code.PLACE_CONTRACT_REQUIRED);
        boolean legacy=c.contractRevision()==com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision.NEUTRAL_V1;String schema=youtube?"saved-place-card-batch.youtube.v1":tiktok?"saved-place-card-batch.tiktok.v1":legacy?"saved-place-card-batch.v3":"saved-place-card-batch.v4";
        var named=c.selections().stream().filter(s->s.privatePlace()==null).toList();if(named.isEmpty())throw rejected(Code.REQUEST_INVALID);
        if(c.selections().stream().filter(s->s.privatePlace()!=null).map(s->s.privatePlace().draftId()).distinct().count()!=c.selections().size()-named.size())throw rejected(Code.REQUEST_INVALID);
        var confirmations=named.stream().filter(s->s.identityChoice()!=null).map(s->new IdentityConfirmation(s.candidateId(),s.identityChoice())).toList();
        var comparison=new Comparison(c.owner(),c.url(),c.saveProof(),named.stream().map(Selection::candidateId).toList(),confirmations,c.deadlineNanos(),c.contractRevision(),c.sourceContract());
        var fields=new ArrayList<String>();fields.addAll(List.of(youtube?"pinpop.neutral-source-save.youtube.v1":tiktok?"pinpop.neutral-source-save.tiktok.v1":legacy?"pinpop.neutral-source-save.v3":"pinpop.neutral-source-save.v4",c.owner().toString(),c.url(),c.saveProof()));
        for(var s:c.selections()){if(s.privatePlace()!=null){var p=s.privatePlace();fields.addAll(Arrays.asList("USER_CONFIRMED",p.draftId().toString(),p.name(),p.address(),p.longitude(),p.latitude(),p.note()));continue;}fields.add(s.candidateId());var choice=s.identityChoice();fields.add(choice==null?null:choice.kind());fields.add(choice==null?null:Objects.toString(choice.placeId(),null));fields.add(choice==null?null:Objects.toString(choice.cardId(),null));fields.add(choice==null?null:Long.toString(choice.expectedRevision()));var info=s.sourceInformationChoice();fields.add(info==null?null:Objects.toString(info.expectedCardId(),null));fields.add(info==null?null:Objects.toString(info.expectedRevision(),null));fields.add(info==null?null:info.decision().name());}
        byte[] fingerprint=hash(CanonicalSavedPlaceDigests.framedBytes(fields)),key=CanonicalSavedPlaceDigests.idempotency(c.idempotencyKey());
        return transactions.write(c.deadlineNanos(),()->{
            store.lockOwner(c.owner());activities.prepareOwner(c.owner());UUID epoch=access.state(c.owner()).dataEpoch();
            var receipt=store.receipt(c.owner(),key);
            if(receipt.isPresent()){
                var old=receipt.orElseThrow();if(!epoch.equals(old.epoch())||!"NAVER_V1".equals(old.profile()))throw rejected(Code.PLACE_DATA_EPOCH_EXPIRED);
                access.require(c.owner(),epoch,rights(old.rights()),false);
                if(!MessageDigest.isEqual(fingerprint,old.fingerprint())||!schema.equals(old.schema()))throw rejected(Code.IDEMPOTENCY_CONFLICT);
                return saveResponse(c.owner(), epoch, old.items(), legacy, youtube);
            }
            if(legacy)throw rejected(Code.PLACE_CONTRACT_REQUIRED);
            if(named.size()!=c.selections().size())throw rejected(Code.REQUEST_INVALID);
            var verified=automatic==null?verify(comparison):automatic;var context=source(c.owner(),verified,c.deadlineNanos(),true);
            var writer=new NeutralPlaceSelectionWriter(store,identities,access);var prepared=new ArrayList<Prepared>();
            // No mutation until all original option/revision/description snapshots have passed.
            for(int i=0;i<verified.selections().size();i++){
                var selected=verified.selections().get(i);var binding=stable(c.owner(),verified,selected);
                var plan=binding==null?writer.prepare(c.owner(),epoch,selected,c.deadlineNanos()):new NeutralPlaceSelectionWriter.Plan(binding.placeId(),false,NeutralPlaceSelectionWriter.tuple(selected));
                if(binding==null&&plan.newIdentity()){
                    var matching=prepared.stream().filter(p->p.plan().newIdentity()&&sameFreshIdentity(c.owner(),p.selected(),selected)).map(Prepared::plan).distinct().toList();
                    if(matching.size()>1)throw rejected(Code.IDENTITY_CONFLICT);if(!matching.isEmpty())plan=matching.getFirst();
                }
                if(automatic!=null){
                    var existing=store.card(c.owner(),plan.ownerBindingId());
                    if(existing.isPresent() && (!"CONFIRMED".equals(existing.orElseThrow().status()) || "REMOVED".equals(existing.orElseThrow().storageState())))
                        throw rejected(Code.IDENTITY_SELECTION_CHANGED);
                    var content=selected.observation().observation().content();
                    if(plan.newIdentity() && identityKeys(c.owner(),content.name(),content.roadAddress(),content.lotAddress()).isEmpty())
                        throw rejected(Code.IDENTITY_SELECTION_CHANGED);
                }
                var incoming=source(context,selected);var info=store.compareInformation(c.owner(),plan.ownerBindingId(),incoming,i);
                requireRepresentableInformation(c.sourceContract(), info.existingInformation());
                // Automatic completion may accept only a deterministic comparison snapshot.
                // A CHOOSE decision always needs the existing manual confirmation flow.
                var choice=automatic==null?named.get(i).sourceInformationChoice():
                    new SourceInformationChoice(info.cardId(),info.revision(),SourceInformationChoice.Decision.AUTO);
                if(binding==null&&!info.accepts(choice))throw rejected(Code.SOURCE_INFORMATION_CHANGED);
                boolean useIncoming=info.action()==SourceInformationComparison.Action.NEW||info.action()==SourceInformationComparison.Action.FILL_EMPTY||info.action()==SourceInformationComparison.Action.CHOOSE&&choice!=null&&choice.decision()==SourceInformationChoice.Decision.USE_INCOMING;
                prepared.add(new Prepared(selected,plan,incoming.selected(useIncoming&&info.incomingInformation()!=null,info.existingSourceId()),binding,info.incomingInformation(),info.existingInformation()));
            }
            // One source URL projects one chosen entry per card; every candidate keeps its own binding.
            chooseSourceProjections(prepared);
            writer.lock(prepared.stream().filter(p->p.binding()==null).map(Prepared::plan).toList());
            var items=new ArrayList<NeutralPlacePersistenceStore.Item>();var allRights=new ArrayList<NeutralPlacePersistenceStore.Right>();Instant now=store.now();
            var pendingEnrichment=new LinkedHashMap<UUID,PendingEnrichment>();
            for(var p:prepared){
                if(p.binding()!=null){var b=p.binding();items.add(new NeutralPlacePersistenceStore.Item(items.size(),b.cardId(),"ALREADY_SAVED",b.cardRevision()));allRights.addAll(b.rights());continue;}
                if(!writes.getAsBoolean())throw rejected(Code.UNAVAILABLE);
                var state=access.require(c.owner(),epoch,p.selected().observation().rightsBindings(),true);
                var prior=pendingEnrichment.get(p.plan().ownerBindingId());
                var previous=prior==null?store.card(c.owner(),p.plan().ownerBindingId()).orElse(null):null;
                var original=prior==null?(previous==null?null:previous.observation()):prior.original();
                boolean initiallyRemoved=prior==null?previous!=null&&"REMOVED".equals(previous.storageState()):prior.initiallyRemoved();
                var result=writer.write(c.owner(),epoch,p.selected(),p.plan(),"SOURCE_RESULT",verified.context().id(),verified.context().revision(),p.selected().observation().sourceEntryId(),p.source(),now);
                pendingEnrichment.put(result.ownerBindingId(),new PendingEnrichment(original,result,initiallyRemoved,!initiallyRemoved&&(result.rootEligible()||prior!=null&&prior.rootEligible())));
                items.add(new NeutralPlacePersistenceStore.Item(items.size(),result.cardId(),result.outcome(),result.revision()));allRights.addAll(p.selected().observation().rightsBindings().stream().map(SaveNaverMapPlaceService::right).toList());
                if(result.rewardGroupId()!=null)activities.recordNeutral(new RecordMyHomeActivityUseCase.NeutralActivity(c.owner(),RecordMyHomeActivityUseCase.Kind.SAVE,result.rewardGroupId(),result.cardId(),now,result.newRewardGroup(),result.confirmed()&&!state.rightsPurged()));
            }
            UUID rightsId=UUID.randomUUID();var receiptRights=combineRights(allRights);access.require(c.owner(),epoch,rights(receiptRights),false);store.rights(rightsId,c.owner(),epoch,receiptRights,now);
            store.receipt(UUID.randomUUID(),c.owner(),epoch,key,fingerprint,rightsId,schema,items,now);
            for(var p:prepared)access.require(c.owner(),epoch,p.selected().observation().rightsBindings(),p.binding()==null);
            // Multiple selections may adopt one binding. Only its final input can outlive this transaction.
            if (automatic != null) {
                if (automaticEnrichmentEnabled.getAsBoolean()) {
                    var intentWriter = intents.get();
                    if (intentWriter == null) throw rejected(Code.UNAVAILABLE);
                    for (var cardId : items.stream().map(NeutralPlacePersistenceStore.Item::cardId).distinct().toList())
                        SharedSaveEnrichment.recordAutomatic(store, intentWriter, c.owner(), epoch, cardId, c.idempotencyKey());
                }
            } else if(c.sharedEnrichment()){
                for(var cardId:items.stream().map(NeutralPlacePersistenceStore.Item::cardId).distinct().toList())
                    SharedSaveEnrichment.schedule(store,sharedEnrichment,intents.get(),c.owner(),epoch,cardId,c.idempotencyKey());
            }else for(var pending:pendingEnrichment.values()){
                var result=pending.latest();var current=store.card(c.owner(),result.ownerBindingId()).orElseThrow();
                boolean adopted=pending.original()==null||!NeutralPlaceSelectionWriter.sameEnrichmentInput(pending.original(),current.observation());
                enrichment.schedule(new ScheduleNeutralEnrichmentUseCase.Request(c.owner(),epoch,result.ownerBindingId(),result.observationId(),pending.rootEligible(),adopted));
            }
            return saveResponse(c.owner(), epoch, items, false, youtube);
        });
    });}
    private Saved saveResponse(UUID owner, UUID epoch, List<NeutralPlacePersistenceStore.Item> items,
            boolean legacy, boolean youtube) {
        var response = saved(owner, epoch, items, legacy);
        return youtube ? new Saved("saved-place-card-batch.youtube.v1", epoch, response.items()) : response;
    }

    private record Prepared(NaverSelectionProofUseCase.Selected selected,NeutralPlaceSelectionWriter.Plan plan,NeutralPlacePersistenceStore.Source source,NeutralPlacePersistenceStore.Selection binding,SavedPlaceSourceInformation incomingInformation,SavedPlaceSourceInformation existingInformation) { }
    private record PendingEnrichment(NeutralPlacePersistenceStore.Observation original,NeutralPlaceSelectionWriter.Written latest,boolean initiallyRemoved,boolean rootEligible) { }
    private static void chooseSourceProjections(List<Prepared> prepared){
        var groups=new LinkedHashMap<UUID,List<Integer>>();for(int i=0;i<prepared.size();i++)groups.computeIfAbsent(prepared.get(i).plan().ownerBindingId(),ignored->new ArrayList<>()).add(i);
        for(var members:groups.values()){
            if(members.size()<2)continue;int winner=members.getFirst();SavedPlaceSourceInformation selected=null;boolean incomingChosen=false;
            for(int index:members){var item=prepared.get(index);var intended=item.source().selectIncoming()?item.incomingInformation():item.existingInformation();
                if(intended!=null){if(selected!=null&&!selected.sameInformation(intended))throw rejected(Code.SOURCE_INFORMATION_CHANGED);selected=intended;}
                if(item.source().selectIncoming()){if(item.incomingInformation()==null)throw rejected(Code.SOURCE_INFORMATION_CHANGED);if(!incomingChosen){winner=index;incomingChosen=true;}}
            }
            for(int index:members)if(index!=winner){var item=prepared.get(index);prepared.set(index,new Prepared(item.selected(),item.plan(),item.source().withoutProjectionAttachment(),item.binding(),item.incomingInformation(),item.existingInformation()));}
        }
    }
    private static void requireRepresentableInformation(SocialSourceContract contract, SavedPlaceSourceInformation information) {
        if (information != null && (!contract.includesTikTok()
                && com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(information.sourceUrl()).isPresent()
                || !contract.includesYoutube() && YoutubeVideoUrl.parseCanonical(information.sourceUrl()).isPresent()))
            throw rejected(Code.PLACE_CONTRACT_REQUIRED);
    }
    private NaverSelectionProofUseCase.Verified verify(Comparison c){
        if(c.owner()==null||c.saveProof()==null||c.saveProof().length()>135168||c.url()==null)throw rejected(Code.REQUEST_INVALID);
        boolean tiktok = com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(c.url()).isPresent();
        if (tiktok && !c.tiktokContract()) throw rejected(Code.PLACE_CONTRACT_REQUIRED);
        boolean youtube = YoutubeVideoUrl.parseCanonical(c.url()).isPresent();
        if (youtube && !c.sourceContract().includesYoutube()) throw rejected(Code.PLACE_CONTRACT_REQUIRED);
        if (!tiktok && !youtube) new SavedPlaceCardBatch.Source(c.url(),"INSTAGRAM","UNKNOWN",null);
        var v=youtube ? proofs.verifyYoutube(c.owner(),c.saveProof(),c.selectedCandidateIds(),c.deadlineNanos())
                : tiktok ? proofs.verifyTikTok(c.owner(),c.saveProof(),c.selectedCandidateIds(),c.deadlineNanos())
                : proofs.verify(c.owner(),c.saveProof(),c.selectedCandidateIds(),c.deadlineNanos());
        if(v.proofVersion()!=(youtube?9:tiktok?8:7)||v.context().kind()!=NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT||!Objects.equals(c.url(),v.sourceUrl())||v.sourceBinding()==null)throw rejected(Code.PROOF_INVALID);
        var expected=v.selections().stream().filter(s->s.identityChoice()!=null).toList();if(expected.size()!=c.identityChoices().size())throw rejected(Code.IDENTITY_SELECTION_CHANGED);
        for(int i=0;i<expected.size();i++){var e=expected.get(i);var a=c.identityChoices().get(i);if(!e.observation().candidateId().equals(a.candidateId())||!Objects.equals(e.identityChoice(),choice(a.identityChoice())))throw rejected(Code.IDENTITY_SELECTION_CHANGED);}
        return v;
    }
    private record DurableSource(NaverDurableSourceUseCase.Stored instagram, TikTokDurableSelection tiktok, YoutubeDurableSelection youtube) {}

    private DurableSource source(UUID owner,NaverSelectionProofUseCase.Verified v,long deadline,boolean lock){
        var b=v.sourceBinding();if(lock&&!authority.lockNaverForSave(owner,v.dataEpoch(),b.jobId(),b.resultRevision(),HexFormat.of().parseHex(b.resultDigest()),b.expiresAt().getEpochSecond(),v.expiresAt().getEpochSecond()))throw rejected(Code.PROOF_EXPIRED);
        boolean tiktok = v.proofVersion() == 8;
        boolean youtube = v.proofVersion() == 9;
        var raw=youtube ? sources.readSource(owner,v.dataEpoch(),b.jobId(),b.resultRevision(),deadline,SocialSourceContract.SOCIAL_V2)
                : tiktok ? sources.readSource(owner,v.dataEpoch(),b.jobId(),b.resultRevision(),deadline)
                : sources.readNaverSource(owner,v.dataEpoch(),b.jobId(),b.resultRevision(),deadline);
        if(raw==null||raw.tiktok()!=tiktok||raw.youtube()!=youtube||!b.resultDigest().equals(raw.resultDigest())||!b.expiresAt().equals(raw.expiresAt()))throw rejected(Code.PROOF_INVALID);
        if (youtube) {
            var result = durable.openYoutube(owner,v.dataEpoch(),raw.projection(),deadline);
            if (!v.sourceUrl().equals(result.source().canonicalUrl())) throw rejected(Code.PROOF_INVALID);
            return new DurableSource(null, null, result);
        }
        if (tiktok) {
            var result = durable.openTikTok(owner,v.dataEpoch(),raw.projection(),deadline);
            if (!v.sourceUrl().equals(result.source().canonicalUrl())) throw rejected(Code.PROOF_INVALID);
            return new DurableSource(null, result, null);
        }
        var result=durable.open(owner,v.dataEpoch(),raw.projection(),deadline);
        if(!Objects.equals(v.sourceUrl(),result.source().normalizedUrl()))throw rejected(Code.PROOF_INVALID);
        return new DurableSource(result, null, null);
    }
    private static NeutralPlacePersistenceStore.Source source(DurableSource durable,NaverSelectionProofUseCase.Selected selected){
        if(selected.sourceAssociation()==null)throw rejected(Code.PROOF_INVALID);
        if (durable.youtube() != null) {
            if (selected.sourceAssociation() != NaverSelectionProofUseCase.SourceAssociation.AUTO_SOURCE)
                throw rejected(Code.PROOF_INVALID);
            var source = durable.youtube().source();
            var observedAt = durable.youtube().observedAt();
            var preview = source.previewUrl() == null ? null : new SavedPlaceCardBatch.Preview(
                    source.previewUrl(), observedAt, observedAt.getEpochSecond(), "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
            return new NeutralPlacePersistenceStore.Source(source.canonicalUrl(), null, null, null, null, null,
                    false, null, false, "VIDEO", preview, null, source.videoId());
        }
        if (durable.tiktok() != null) {
            if (durable.tiktok().isOcrEntry(selected.observation().sourceEntryId())
                    && selected.sourceAssociation() == NaverSelectionProofUseCase.SourceAssociation.MANUAL_ADDRESS_MATCHED)
                throw rejected(Code.PROOF_INVALID);
            var source = durable.tiktok().source();
            var preview = source.previewUrl() == null ? null : new SavedPlaceCardBatch.Preview(
                    source.previewUrl(), source.observedAt(), source.observedAt().getEpochSecond(), "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
            return new NeutralPlacePersistenceStore.Source(source.canonicalUrl(), null, null, null, null, null,
                    false, null, false, source.contentType().name(), preview, source.postId());
        }
        var d = durable.instagram();
        boolean detached=selected.sourceAssociation()==NaverSelectionProofUseCase.SourceAssociation.MANUAL_DETACHED;
        String entryId = selected.observation().sourceEntryId();
        var entry = detached ? null : d.selection().places().stream().filter(p -> p.placeContextId().equals(entryId))
                .findFirst().orElseThrow(() -> rejected(Code.PROOF_INVALID));
        boolean photo = d.isOcrEntry(entryId);
        if (photo && selected.sourceAssociation() == NaverSelectionProofUseCase.SourceAssociation.MANUAL_ADDRESS_MATCHED)
            throw rejected(Code.PROOF_INVALID);
        if (photo) entry = null;
        var preview = photo ? null : d.source().previewObservation();
        var storedPreview = preview == null ? null : new SavedPlaceCardBatch.Preview(
                preview.url(), Instant.ofEpochSecond(preview.observedAt()), preview.observedAt(), preview.retentionClass());
        var ref=entry==null?null:d.snapshotReference();return new NeutralPlacePersistenceStore.Source(d.source().normalizedUrl(),ref==null?null:ref.snapshotId(),entry==null?null:entry.placeContextId(),ref==null?null:ref.sourceContentSha256(),ref==null?null:ref.extractionContractSha256(),ref==null?null:ref.extractionOutputSha256(),false,null,true,d.source().resolvedContentType(),storedPreview);
    }
    private NeutralPlacePersistenceStore.Selection stable(UUID owner,NaverSelectionProofUseCase.Verified v,NaverSelectionProofUseCase.Selected s){
        var binding=store.selection(owner,v.dataEpoch(),"SOURCE_RESULT",v.context().id(),v.context().revision(),s.observation().candidateId()).orElse(null);
        if(binding!=null){access.require(owner,v.dataEpoch(),rights(binding.rights()),false);if(!s.candidateSelectionDigest().equals(binding.digest()))throw rejected(Code.IDENTITY_SELECTION_CHANGED);}return binding;
    }
    private static NaverSelectionProofUseCase.Choice choice(SaveNaverMapPlaceUseCase.Choice c){return c==null?null:new NaverSelectionProofUseCase.Choice(c.kind(),c.placeId(),c.cardId(),c.expectedRevision());}
    private static boolean sameFreshIdentity(UUID owner,NaverSelectionProofUseCase.Selected first,NaverSelectionProofUseCase.Selected second){
        if(!NeutralPlaceSelectionWriter.tuple(first).equals(NeutralPlaceSelectionWriter.tuple(second)))return false;
        var a=first.observation().observation().content().coordinate();var b=second.observation().observation().content().coordinate();
        if(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.poiConflict(a==null?null:a.lng(),a==null?null:a.lat(),a==null?null:a.kind().name(),b==null?null:b.lng(),b==null?null:b.lat(),b==null?null:b.kind().name()))throw rejected(Code.IDENTITY_CONFLICT);
        return true;
    }
    private static List<NeutralPlacePersistenceStore.Right> combineRights(List<NeutralPlacePersistenceStore.Right> values){
        var combined=new TreeMap<String,NeutralPlacePersistenceStore.Right>();
        for(var value:values){var old=combined.get(value.source());if(old==null){combined.put(value.source(),value);continue;}
            if(!old.rightsProfileId().equals(value.rightsProfileId())||!old.rightsProfileDigest().equals(value.rightsProfileDigest())||!old.validUntil().equals(value.validUntil())||!old.retentionDeadline().equals(value.retentionDeadline()))throw rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);
            var fields=new TreeSet<>(old.effectiveFieldAllowlist());fields.addAll(value.effectiveFieldAllowlist());combined.put(value.source(),new NeutralPlacePersistenceStore.Right(value.source(),value.rightsProfileId(),value.rightsProfileDigest(),List.copyOf(fields),value.validUntil(),value.retentionDeadline()));
        }return List.copyOf(combined.values());
    }
    private Saved saved(UUID owner,UUID epoch,List<NeutralPlacePersistenceStore.Item> items,boolean legacy){
        var result=new ArrayList<SavedItem>();
        for(var item:items){
            if(legacy||!store.contains(owner,item.cardId())){result.add(new SavedItem(item.selectionIndex(),item.cardId(),item.outcome(),item.revision()));continue;}
            var card=store.cardById(owner,item.cardId()).orElseThrow(()->rejected(Code.PLACE_CAPABILITY_UNAVAILABLE));
            access.require(owner,epoch,rights(NeutralCardRights.all(store,owner,card)),false);
            if(card.identityScheme()==null)throw rejected(Code.PLACE_CONTRACT_REQUIRED);
            recommendation.refresh(owner,item.cardId());
            result.add(new SavedItem(item.selectionIndex(),item.cardId(),item.outcome(),item.revision(),card.wirePlaceId(),card.identityScheme()));
        }
        return new Saved(legacy?"saved-place-card-batch.v3":"saved-place-card-batch.v4",epoch,result);
    }
    private static byte[] hash(byte[] b){try{return MessageDigest.getInstance("SHA-256").digest(b);}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private static SaveNaverMapPlaceUseCase.Rejected rejected(Code code){return new SaveNaverMapPlaceUseCase.Rejected(code);}
    private static <T>T guarded(Supplier<T> action){try{return action.get();}
        catch(NeutralPlaceAccessUseCase.Rejected r){throw rejected(r.code()==NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Code.PLACE_DATA_EPOCH_EXPIRED:Code.PLACE_CAPABILITY_UNAVAILABLE);}
        catch(NaverSelectionProofUseCase.Rejected r){throw rejected(Code.valueOf(r.code().name()));}
        catch(NaverCandidateAuthorityUseCase.Rejected r){throw rejected(r.code()==NaverCandidateAuthorityUseCase.Code.IDENTITY_OPTIONS_UNAVAILABLE?Code.UNAVAILABLE:Code.valueOf(r.code().name()));}
        catch(SavedPlaceCardPersistenceFailure r){throw rejected(r.kind()==SavedPlaceCardPersistenceFailure.Kind.DRAFT_CONFLICT?Code.SOURCE_INFORMATION_CHANGED:Code.UNAVAILABLE);}
        catch(com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Rejected denied){
            throw rejected(denied.code()==com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase.Code.ACCESS_DENIED
                    ? Code.PLACE_CAPABILITY_UNAVAILABLE : Code.UNAVAILABLE);
        }
        catch(NeutralPlacePersistenceStore.RightsUnavailable denied){throw rejected(Code.PLACE_CAPABILITY_UNAVAILABLE);}
        catch(NeutralPlacePersistenceStore.Rejected r){throw rejected(switch(r.code()){case OWNER_MISSING,UNAVAILABLE->Code.UNAVAILABLE;default->Code.valueOf(r.code().name());});}
    }
}
