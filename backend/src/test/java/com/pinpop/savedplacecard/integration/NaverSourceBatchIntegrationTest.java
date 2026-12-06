package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.*;
import com.pinpop.savedplacecard.infrastructure.neutral.*;
import com.pinpop.savedplacecard.domain.*;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Actual observation AEAD -> composition -> comparison -> V26 mixed commit; synthetic source authority only. */
class NaverSourceBatchIntegrationTest {
    @BeforeAll static void start()throws Exception{NaverMapSaveIntegrationTest.database=new MapVisitPostgresFixture(30);}
    @AfterAll static void stop(){NaverMapSaveIntegrationTest.database.close();}
    @Test void confirmationUsesTheExistingSaveProofDescriptionAndDeduplicatedCardPath()throws Exception{
        try(var f=new Fixture(1,false,"SAME",List.of(),false,preview(),false,null,false,null,true)){
            var raw=f.sources.readNaverSource(f.flow.owner,null,f.job,1,NaverMapSaveIntegrationTest.deadline());
            assertThatThrownBy(()->f.durable.automaticSelection(f.flow.owner,f.job,1,raw.resultDigest(),raw.expiresAt(),raw.dataEpoch(),raw.projection(),NaverMapSaveIntegrationTest.deadline()))
                    .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            var command=f.command();
            var saved=f.service.save(command);var card=saved.items().getFirst().cardId();
            assertThat(f.flow.reader.detail(f.flow.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation().summary())
                    .contains("라떼가 맛있는 공간");
            assertThat(f.service.save(command)).isEqualTo(saved);
            assertThat(NaverMapSaveIntegrationTest.database.count("user_place_cards")).isOne();
            assertThat(f.flow.dispatches).hasValue(1);
            assertThat(f.scheduled).hasSize(1);
        }
    }
    @Test void internalAutomaticSaveSharesV7BindingsAndManualReplayWithoutIssuingAnotherProof()throws Exception{
        try(var f=new Fixture(2,false,"SAME")){
            var db=NaverMapSaveIntegrationTest.database;
            var raw=f.sources.readNaverSource(f.flow.owner,null,f.job,1,NaverMapSaveIntegrationTest.deadline());
            var verified=f.durable.automaticSelection(f.flow.owner,f.job,1,raw.resultDigest(),raw.expiresAt(),raw.dataEpoch(),raw.projection(),NaverMapSaveIntegrationTest.deadline());
            var publicVerified=f.flow.proofs.verify(f.flow.owner,f.proof.saveProof(),f.ids,NaverMapSaveIntegrationTest.deadline());
            assertThat(verified.selectionDigest()).isEqualTo(publicVerified.selectionDigest());
            assertThat(verified.selections()).extracting(NaverSelectionProofUseCase.Selected::candidateSelectionDigest)
                .containsExactlyElementsOf(publicVerified.selections().stream().map(NaverSelectionProofUseCase.Selected::candidateSelectionDigest).toList());
            var core=new NeutralPlaceBatchCore(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                new JdbcNeutralPlacePersistenceStore(db.jdbc),null,f.flow.access,f.flow.identities,f.sources,f.durable,f.authority,
                RecordMyHomeActivityUseCase.disabled(),()->true);
            var automatic=new AutomaticallySaveNaverPlacesService(core);
            var command=new AutomaticallySaveNaverPlacesUseCase.Command(f.flow.owner,raw.dataEpoch(),f.job,1,raw.resultDigest(),raw.expiresAt(),UUID.randomUUID(),NaverMapSaveIntegrationTest.deadline());
            var saved=automatic.save(command);
            assertThat(saved.savedPlaceCount()).isOne();assertThat(saved.createdPlaceCount()).isOne();
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_selection_bindings")).isEqualTo(2);
            var manual=f.service.save(f.command());assertThat(manual.items()).allMatch(i->"ALREADY_SAVED".equals(i.outcome()));
            assertThat(db.count("user_place_cards")).isOne();assertThat(f.flow.dispatches).hasValue(1);
            assertThat(automatic.save(command)).isEqualTo(saved);
        }
    }
    @Test void historicalV6CompletedSourceCannotCreateANewCardOrCompareIncomingInformation()throws Exception{
        try(var f=new Fixture()){
            var keys=PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");
            String legacy=NaverSourceProofTestCodec.legacyCompletedSource(f.proof.saveProof(),keys);
            assertThat(f.flow.proofs.verify(f.flow.owner,legacy,f.ids,NaverMapSaveIntegrationTest.deadline()).proofVersion()).isEqualTo(6);
            var comparison=new SaveNaverPlaceBatchUseCase.Comparison(f.flow.owner,f.url,legacy,f.ids,List.of(),NaverMapSaveIntegrationTest.deadline());
            assertThatThrownBy(()->f.service.compare(comparison)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PROOF_INVALID));
            assertThatThrownBy(()->f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,legacy,UUID.randomUUID().toString(),List.of(f.selection()),NaverMapSaveIntegrationTest.deadline()))).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,r->assertThat(r.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PROOF_INVALID));
            assertThat(NaverMapSaveIntegrationTest.database.count("user_place_cards")).isZero();
        }
    }
    @Test void historicalV6NamedAndMixedReceiptsReplayBeforeNewProofAndPrivateMutationGates()throws Exception{
        for(boolean mixed:List.of(false,true))try(var f=new Fixture()){
            var original=f.command();var saved=f.service.save(original);var db=NaverMapSaveIntegrationTest.database;
            var keys=PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");
            String legacy=NaverSourceProofTestCodec.legacyCompletedSource(f.proof.saveProof(),keys);
            var selections=new ArrayList<SaveNaverPlaceBatchUseCase.Selection>();
            var historicalItems=new ArrayList<com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Item>();
            var store=new JdbcNeutralPlacePersistenceStore(db.jdbc);
            if(mixed){
                var place=new UserConfirmedPlace(UUID.randomUUID(),"과거 개인 장소","과거 개인 주소","126.987388200000000","37.566610300000000",null);
                var p=db.tx.execute(tx->store.privateCard(f.flow.owner,f.url,place,Instant.now()));
                selections.add(new SaveNaverPlaceBatchUseCase.Selection(null,null,null,place));
                historicalItems.add(new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Item(0,p.cardId(),p.outcome(),p.revision()));
            }
            selections.add(f.selection());var item=saved.items().getFirst();
            historicalItems.add(new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Item(historicalItems.size(),item.cardId(),item.outcome(),item.revision()));
            var command=new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,legacy,UUID.randomUUID().toString(),selections,NaverMapSaveIntegrationTest.deadline());
            var fields=new ArrayList<String>(List.of("pinpop.neutral-source-save.v4",f.flow.owner.toString(),f.url,legacy));
            for(var selection:selections){
                if(selection.privatePlace()!=null){var p=selection.privatePlace();fields.addAll(Arrays.asList("USER_CONFIRMED",p.draftId().toString(),p.name(),p.address(),p.longitude(),p.latitude(),p.note()));}
                else fields.addAll(Arrays.asList(selection.candidateId(),null,null,null,null,null,null,"AUTO"));
            }
            byte[] fingerprint=java.security.MessageDigest.getInstance("SHA-256").digest(CanonicalSavedPlaceDigests.framedBytes(fields));
            db.tx.executeWithoutResult(tx->{
                var prior=store.receipt(f.flow.owner,CanonicalSavedPlaceDigests.idempotency(original.idempotencyKey())).orElseThrow();UUID rights=UUID.randomUUID();
                store.rights(rights,f.flow.owner,prior.epoch(),prior.rights(),store.now());
                store.receipt(UUID.randomUUID(),f.flow.owner,prior.epoch(),CanonicalSavedPlaceDigests.idempotency(command.idempotencyKey()),fingerprint,rights,"saved-place-card-batch.v4",historicalItems,store.now());
            });
            f.flow.producer.set(false);f.flow.sourceAuthority.set(null);
            var replayed=f.service.save(command);assertThat(replayed.items()).hasSize(mixed?2:1);
            assertThat(replayed.items().getLast().cardId()).isEqualTo(item.cardId());assertThat(f.lockCalls).hasValue(1);
            assertThat(db.count("user_place_cards")).isEqualTo(mixed?2:1);assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void manualPlacesSaveWithDifferentSourceNamesAndOnlyExactOriginalAddressesAttachDescriptions()throws Exception{
        for(String address:Arrays.asList(null,"서울특별시 중구 세종대로 1","서울 중구 태평로1가 1","서울 중구 세종대로 2","서울 중구 세종대로","서울 중구","부산 중구 세종대로 1","서울 중구 세종대로 1 2층","서울 중구 세종대로 1 201호","주소 미확인")){
            boolean attached=Set.of("서울특별시 중구 세종대로 1","서울 중구 태평로1가 1").contains(address==null?"":address);
            try(var f=new Fixture(1,false,"SAME",List.of(),false,preview(),true,address,false)){
                var compared=f.service.compare(f.comparison()).items().getFirst();
                assertThat(compared.incomingInformation()!=null).as("address %s",address).isEqualTo(attached);
                var saved=f.service.save(f.command());var card=saved.items().getFirst().cardId();
                var detail=f.flow.reader.detail(f.flow.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow();
                assertThat(detail.sourceInformation()!=null).isEqualTo(attached);
                if(attached)assertThat(detail.sourceInformation().summary()).contains("라떼가 맛있는 공간");
                assertThat(f.flow.reader.read(f.flow.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().observation().name()).isEqualTo("샘플카페");
                var db=NaverMapSaveIntegrationTest.database;
                assertThat(db.admin.sql("select source_context_snapshot_id is not null and source_place_context_id is not null from pinpop.user_place_card_sources where card_id=:card").param("card",card).query(Boolean.class).single()).isEqualTo(attached);
                if(!attached)assertThat(db.admin.sql("select ai_annotation->>'origin' from pinpop.user_place_card_sources where card_id=:card").param("card",card).query(String.class).single()).isEqualTo("USER_SELECTED");
                assertThat(db.admin.sql("select normalized_url||'|'||preview_url from pinpop.user_sources where user_id=:owner and platform='INSTAGRAM'").param("owner",f.flow.owner).query(String.class).single()).isEqualTo(f.url+"|"+PREVIEW);
                var page=NaverNeutralLibraryIntegrationTest.reader(f.flow).read(NaverNeutralLibraryIntegrationTest.query(f.flow,"LIBRARY_UX","ALL",20,null),NaverMapSaveIntegrationTest.deadline());
                assertThat(page.items()).hasSize(1);assertThat(page.items().getFirst().cardId()).isEqualTo(card);
                assertThat(f.flow.dispatches).hasValue(1);assertThat(f.service.save(f.command())).isNotNull();assertThat(db.count("user_place_cards")).isOne();
            }
        }
    }
    @Test void additionalManualSlotDoesNotBorrowAnExistingEntriesDescription()throws Exception{
        try(var f=new Fixture(1,false,"SAME",List.of(),false,preview(),true,"서울 중구 세종대로 1",true)){
            assertThat(f.service.compare(f.comparison()).items().getFirst().incomingInformation()).isNull();
            var saved=f.service.save(f.command());var card=saved.items().getFirst().cardId();
            assertThat(f.flow.reader.detail(f.flow.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation()).isNull();
            var db=NaverMapSaveIntegrationTest.database;
            assertThat(db.admin.sql("select source_entry_id from pinpop.place_selection_bindings where selection_context_kind='SOURCE_RESULT'").query(String.class).single()).isEqualTo("pc-2");
            assertThat(db.admin.sql("select source_place_context_id is null from pinpop.user_place_card_sources where card_id=:card").param("card",card).query(Boolean.class).single()).isTrue();
        }
    }
    @Test void detachedManualSelectionPreservesAnExistingOtherSourcesSelectedIntroduction()throws Exception{
        try(var f=new Fixture(1,true,"SAME",List.of(),false,preview(),true,null,false)){
            var db=NaverMapSaveIntegrationTest.database;UUID oldSource=UUID.randomUUID();String oldUrl="https://www.instagram.com/p/ExistingSourceInfo/";
            var snapshot=sourceSnapshot(1,"샘플카페","서울 중구 세종대로 1","서울 중구 태평로1가 1","SAME");
            db.adminTx.executeWithoutResult(tx->{
                db.admin.sql("insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url) values(:source,:owner,'INSTAGRAM','POST',:url)").param("source",oldSource).param("owner",f.flow.owner).param("url",oldUrl).update();
                db.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,data_epoch,neutral_place_id,source_context_snapshot_id,source_place_context_id) select id,:source,user_id,'NAVER',clock_timestamp(),data_epoch,neutral_place_id,:snapshot,'pc-1' from pinpop.user_place_cards where id=:card and user_id=:owner").param("source",oldSource).param("snapshot",snapshot.snapshotId()).param("card",f.existingCard).param("owner",f.flow.owner).update();
                db.admin.sql("update pinpop.user_place_cards set selected_source_information_source_id=:source where id=:card").param("source",oldSource).param("card",f.existingCard).update();
            });
            assertThat(f.service.compare(f.comparison()).items().getFirst().incomingInformation()).isNull();
            var saved=f.service.save(f.command());assertThat(saved.items().getFirst().cardId()).isEqualTo(f.existingCard);
            var detail=f.flow.reader.detail(f.flow.owner,f.existingCard,NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            assertThat(detail.sourceInformation().sourceUrl()).isEqualTo(oldUrl);assertThat(detail.sourceInformation().summary()).contains("라떼가 맛있는 공간");
            assertThat(db.admin.sql("select selected_source_information_source_id from pinpop.user_place_cards where id=:card").param("card",f.existingCard).query(UUID.class).single()).isEqualTo(oldSource);
        }
    }
    @Test void automaticAndDetachedManualSelectionsKeepTheirOwnInformationAuthorityInOneAtomicBatch()throws Exception{
        try(var f=new Fixture(2,false,"SAME")){
            var original=f.flow.proofs.verify(f.flow.owner,f.proof.saveProof(),f.ids,NaverMapSaveIntegrationTest.deadline());
            var first=original.selections().getFirst().observation();var second=original.selections().getLast().observation();
            var base=f.flow.proofs.issue(new NaverSelectionProofUseCase.Inventory(f.flow.owner,original.dataEpoch(),original.context(),NaverSelectionProofUseCase.Origin.AUTO,f.url,original.sourceBinding(),List.of(first),original.expiresAt()),NaverMapSaveIntegrationTest.deadline());
            var manual=new NaverSelectionProofUseCase.Observed(second.candidateId(),null,second.observation(),second.regionMatch(),second.floorUnitMatch(),second.identitySelection(),second.exactPlaceId(),second.exactCardId(),second.exactRevision(),second.identityOptionsSnapshotDigest(),second.rightsBindings());
            var search=f.flow.proofs.issue(new NaverSelectionProofUseCase.Inventory(f.flow.owner,original.dataEpoch(),new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),NaverSelectionProofUseCase.Origin.MANUAL,f.url,null,List.of(manual),original.expiresAt()),NaverMapSaveIntegrationTest.deadline());
            var proof=f.flow.proofs.compose(new NaverSelectionProofUseCase.Command(f.flow.owner,original.context(),f.url,null,base.saveProof(),List.of(search.saveProof()),List.of(new NaverSelectionProofUseCase.Input(first.candidateId(),"pc-1","AUTO",null,null),new NaverSelectionProofUseCase.Input(second.candidateId(),"pc-2","MANUAL",null,null)),NaverMapSaveIntegrationTest.deadline()));
            var compared=f.service.compare(new SaveNaverPlaceBatchUseCase.Comparison(f.flow.owner,f.url,proof.saveProof(),f.ids,List.of(),NaverMapSaveIntegrationTest.deadline()));
            assertThat(compared.items().getFirst().incomingInformation()).isNotNull();assertThat(compared.items().getLast().incomingInformation()).isNull();
            var selections=compared.items().stream().map(i->new SaveNaverPlaceBatchUseCase.Selection(i.candidateId(),null,new SourceInformationChoice(i.expectedCardId(),i.expectedRevision(),SourceInformationChoice.Decision.AUTO))).toList();
            var saved=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,proof.saveProof(),UUID.randomUUID().toString(),selections,NaverMapSaveIntegrationTest.deadline()));
            assertThat(saved.items()).hasSize(2);assertThat(saved.items().getFirst().cardId()).isEqualTo(saved.items().getLast().cardId());
            var db=NaverMapSaveIntegrationTest.database;assertThat(db.count("place_selection_bindings")).isEqualTo(2);assertThat(db.count("user_place_card_sources")).isOne();
            assertThat(db.admin.sql("select source_place_context_id from pinpop.user_place_card_sources").query(String.class).single()).isEqualTo("pc-1");
            assertThat(f.flow.reader.detail(f.flow.owner,saved.items().getFirst().cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation().summary()).contains("라떼가 맛있는 공간");
            assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void comparisonHasNoSideEffectsAndNewMixedPrivateSaveIsRejectedBeforeAnyMutation()throws Exception{
        try(var f=new Fixture()){
            var comparison=f.service.compare(f.comparison());assertThat(comparison.items()).hasSize(1);assertThat(comparison.items().getFirst().action()).isEqualTo("NEW");
            var db=NaverMapSaveIntegrationTest.database;assertThat(db.count("place_identities")).isZero();assertThat(db.count("user_place_cards")).isZero();
            var privatePlace=new UserConfirmedPlace(UUID.randomUUID(),"내 장소","서울 중구 개인 주소","126.987388200000000","37.566610300000000",null);
            String key=UUID.randomUUID().toString();var mixedCommand=new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),key,List.of(new SaveNaverPlaceBatchUseCase.Selection(null,null,null,privatePlace),f.selection()),NaverMapSaveIntegrationTest.deadline());
            assertThatThrownBy(()->f.service.save(mixedCommand)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.REQUEST_INVALID));
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();assertThat(f.lockCalls).hasValue(0);
            var command=new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),key,List.of(f.selection()),NaverMapSaveIntegrationTest.deadline());
            var saved=f.service.save(command);assertThat(saved.items()).hasSize(1);
            assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("place_identities")).isOne();assertThat(db.count("provider_places")).isZero();assertThat(db.count("place_enrichment_jobs")).isZero();assertThat(f.lockCalls).hasValue(1);assertThat(f.flow.dispatches).hasValue(1);
            f.flow.producer.set(false);db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            assertThat(f.service.save(command)).isEqualTo(saved);assertThat(f.flow.dispatches).hasValue(1);assertThat(f.lockCalls).hasValue(1);
            f.flow.profiles.set(Map.of());assertThatThrownBy(()->f.service.save(command)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE));
        }
    }
    @Test void comparisonRevisionRaceAndNewPrivateMutationLeaveHistoricalPrivateCardsUntouched()throws Exception{
        try(var f=new Fixture()){
            var stale=new SaveNaverPlaceBatchUseCase.Selection(f.id,null,new SourceInformationChoice(UUID.randomUUID(),1L,SourceInformationChoice.Decision.AUTO));
            assertThatThrownBy(()->f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),List.of(stale),NaverMapSaveIntegrationTest.deadline())))
                .isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED));
            var db=NaverMapSaveIntegrationTest.database;assertThat(db.count("place_identities")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();
            var draft=UUID.randomUUID();var first=new UserConfirmedPlace(draft,"내 장소","내 주소","126.987388200000000","37.566610300000000",null);
            db.tx.executeWithoutResult(tx->new JdbcNeutralPlacePersistenceStore(db.jdbc).privateCard(f.flow.owner,f.url,first,Instant.now()));
            assertThat(db.admin.sql("select resolved_content_type='UNKNOWN' and preview_url is null and preview_observed_at is null and retention_class is null from pinpop.user_sources where user_id=:owner").param("owner",f.flow.owner).query(Boolean.class).single()).isTrue();
            var changed=new UserConfirmedPlace(draft,"변경된 이름","내 주소","126.987388200000000","37.566610300000000",null);
            assertThatThrownBy(()->f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),List.of(f.selection(),new SaveNaverPlaceBatchUseCase.Selection(null,null,null,changed)),NaverMapSaveIntegrationTest.deadline()))).isInstanceOf(RuntimeException.class);
            assertThat(db.count("place_identities")).isZero();assertThat(db.count("place_observations")).isZero();assertThat(db.count("place_selection_bindings")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();assertThat(db.count("user_place_cards")).isOne();
        }
    }
    @Test void twoSourceEntriesForOneNewExactPlaceReuseOneUuidWithoutInvalidatingTheirPreflightSnapshots()throws Exception{
        try(var f=new Fixture(2)){
            var compared=f.service.compare(f.comparison());assertThat(compared.items()).extracting(SaveNaverPlaceBatchUseCase.Item::action).containsExactly("NEW","NEW");
            var selected=f.ids.stream().map(id->new SaveNaverPlaceBatchUseCase.Selection(id,null,new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO))).toList();
            var saved=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),selected,NaverMapSaveIntegrationTest.deadline()));
            assertThat(saved.items()).hasSize(2);assertThat(saved.items().get(0).cardId()).isEqualTo(saved.items().get(1).cardId());assertThat(saved.items().get(0).revision()).isEqualTo(1);assertThat(saved.items().get(1).revision()).isEqualTo(2);
            var db=NaverMapSaveIntegrationTest.database;assertThat(db.count("place_identities")).isOne();assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_selection_bindings")).isEqualTo(2);assertThat(db.count("user_place_card_sources")).isOne();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void multipleExactExistingMatchesUseTheirSharedPreMutationRevisionAndKeepOneUuid()throws Exception{
        try(var f=new Fixture(2,true)){
            var compared=f.service.compare(f.comparison());assertThat(compared.items()).extracting(SaveNaverPlaceBatchUseCase.Item::action).containsExactly("KEEP_EXISTING","KEEP_EXISTING");
            assertThat(f.confirmations).isEmpty();assertThat(compared.items().getFirst().expectedRevision()).isOne();
            var selections=compared.items().stream().map(item->new SaveNaverPlaceBatchUseCase.Selection(item.candidateId(),null,new SourceInformationChoice(item.expectedCardId(),item.expectedRevision(),SourceInformationChoice.Decision.AUTO))).toList();
            var saved=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),selections,NaverMapSaveIntegrationTest.deadline()));
            assertThat(saved.items()).hasSize(2);assertThat(saved.items().getFirst().cardId()).isEqualTo(saved.items().getLast().cardId());assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::revision).containsExactly(2L,3L);
            var db=NaverMapSaveIntegrationTest.database;assertThat(db.count("place_identities")).isOne();assertThat(db.count("user_place_cards")).isOne();assertThat(f.flow.dispatches).hasValue(2);assertThat(db.count("place_enrichment_jobs")).isZero();
        }
    }
    @Test void revisionChangedAfterComparisonRejectsAllExplicitChoicesWithoutPartiallyAttachingTheirSource()throws Exception{
        try(var f=new Fixture(2,true)){
            var compared=f.service.compare(f.comparison());var selections=compared.items().stream().map(item->new SaveNaverPlaceBatchUseCase.Selection(item.candidateId(),null,new SourceInformationChoice(item.expectedCardId(),item.expectedRevision(),SourceInformationChoice.Decision.AUTO))).toList();
            var db=NaverMapSaveIntegrationTest.database;db.admin.sql("update pinpop.user_place_cards set is_favorite=true,revision=revision+1,updated_at=clock_timestamp() where id=:card").param("card",compared.items().getFirst().expectedCardId()).update();
            assertThatThrownBy(()->f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),selections,NaverMapSaveIntegrationTest.deadline())))
                .isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.IDENTITY_SELECTION_CHANGED));
            assertThat(db.count("place_identities")).isOne();assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("saved_place_card_batch_requests")).isOne();
            assertThat(db.admin.sql("select count(*) from pinpop.place_selection_bindings where selection_context_kind='SOURCE_RESULT'").query(Integer.class).single()).isZero();assertThat(db.count("user_place_card_sources")).isOne();assertThat(f.flow.dispatches).hasValue(2);
        }
    }
    @Test void repeatedExistingTargetKeepsTheChosenOldInformationAndRejectsIncompatibleUseIncomingChoice()throws Exception{
        try(var f=new Fixture(2,true,"CONFLICT")){
            var db=NaverMapSaveIntegrationTest.database;UUID card=f.existingCard,oldSource=UUID.randomUUID();String oldUrl="https://www.instagram.com/p/ExistingSourceInfo/";
            var snapshot=sourceSnapshot(1,"샘플카페","서울특별시 중구 세종대로 1","서울특별시 중구 태평로1가 1","SAME");
            // Old private description has no Naver source observation; never borrow MAP provenance.
            db.adminTx.executeWithoutResult(tx->{
                db.admin.sql("insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url) values(:source,:owner,'INSTAGRAM','POST',:url)").param("source",oldSource).param("owner",f.flow.owner).param("url",oldUrl).update();
                db.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id,source_context_snapshot_id,source_place_context_id) select id,:source,user_id,'NAVER',clock_timestamp(),data_epoch,neutral_place_id,null,null,:snapshot,'pc-1' from pinpop.user_place_cards where id=:card and user_id=:owner").param("source",oldSource).param("snapshot",snapshot.snapshotId()).param("card",card).param("owner",f.flow.owner).update();
                db.admin.sql("update pinpop.user_place_cards set selected_source_information_source_id=:source where id=:card and user_id=:owner").param("source",oldSource).param("card",card).param("owner",f.flow.owner).update();
            });
            var compared=f.service.compare(f.comparison());assertThat(compared.items()).extracting(SaveNaverPlaceBatchUseCase.Item::action).containsExactly("ATTACH_ONLY","CHOOSE");
            var keep=new ArrayList<SaveNaverPlaceBatchUseCase.Selection>();for(int i=0;i<2;i++){var item=compared.items().get(i);keep.add(new SaveNaverPlaceBatchUseCase.Selection(f.ids.get(i),null,new SourceInformationChoice(item.expectedCardId(),item.expectedRevision(),i==0?SourceInformationChoice.Decision.AUTO:SourceInformationChoice.Decision.KEEP_EXISTING)));}
            var conflicting=new ArrayList<>(keep);var second=compared.items().get(1);conflicting.set(1,new SaveNaverPlaceBatchUseCase.Selection(f.ids.get(1),null,new SourceInformationChoice(second.expectedCardId(),second.expectedRevision(),SourceInformationChoice.Decision.USE_INCOMING)));
            assertThatThrownBy(()->f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),conflicting,NaverMapSaveIntegrationTest.deadline()))).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED));assertThat(db.count("place_observations")).isOne();
            var saved=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),keep,NaverMapSaveIntegrationTest.deadline()));assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::cardId).containsOnly(card);assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::revision).containsExactly(2L,3L);
            var detail=f.flow.reader.detail(f.flow.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow();assertThat(detail.sourceInformation().sourceUrl()).isEqualTo(oldUrl);assertThat(detail.sourceInformation().summary()).contains("라떼가 맛있는 공간");assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_identities")).isOne();
        }
    }
    private static final String PREVIEW="https://scontent.cdninstagram.com/synthetic-preview.jpg";
    private static final long PREVIEW_AT=1757894400L;
    private static VerifiedPlaceSaveHandoff.PreviewObservation preview(){return new VerifiedPlaceSaveHandoff.PreviewObservation(PREVIEW,PREVIEW_AT,"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");}
    @Test void trustedPreviewRoundTripsThroughVerifiedNamedSaveWithoutRefreshOnReplay()throws Exception{
        for(long observedAt:List.of(0L,PREVIEW_AT))try(var f=new Fixture(1,false,"NONE",List.of(),false,new VerifiedPlaceSaveHandoff.PreviewObservation(PREVIEW,observedAt,"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"))){
            var selections=new ArrayList<SaveNaverPlaceBatchUseCase.Selection>();
            var personal=new SaveNaverPlaceBatchUseCase.Selection(null,null,null,new UserConfirmedPlace(UUID.randomUUID(),"내 장소","서울 중구 개인 주소","126.987388200000000","37.566610300000000",null));
            selections.add(f.selection());
            var command=new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),selections,NaverMapSaveIntegrationTest.deadline());
            var saved=f.service.save(command);assertThat(f.service.save(command)).isEqualTo(saved);
            var db=NaverMapSaveIntegrationTest.database;
            assertThat(db.admin.sql("select resolved_content_type||'|'||preview_url||'|'||extract(epoch from preview_observed_at)::bigint||'|'||retention_class from pinpop.user_sources where user_id=:owner and platform='INSTAGRAM'").param("owner",f.flow.owner).query(String.class).single()).isEqualTo("POST|"+PREVIEW+"|"+observedAt+"|PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
            var reader=NaverNeutralLibraryIntegrationTest.reader(f.flow);
            var page=reader.read(NaverNeutralLibraryIntegrationTest.query(f.flow,"LIBRARY_UX","ALL",20,null),NaverMapSaveIntegrationTest.deadline());
            assertThat(page.items()).hasSize(selections.size()).allSatisfy(item->{assertThat(item.thumbnail().kind()).isEqualTo("SOURCE_PREVIEW");assertThat(item.thumbnail().url()).isEqualTo(PREVIEW);});
            assertThat(reader.read(new com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.Query(UUID.randomUUID(),"LIBRARY_UX",null,"ALL","ALL","RECENT",false,20,null,true,true,null),NaverMapSaveIntegrationTest.deadline()).items()).isEmpty();
            assertThat(f.lockCalls).hasValue(1);assertThat(db.count("user_sources")).isOne();
        }
    }
    @Test void firstSourceMetadataIncludingNullIsImmutableWhenIncomingPreviewExists()throws Exception{
        for(boolean oldPreview:List.of(false,true))try(var f=new Fixture(1,false,"NONE",List.of(),false,preview())){
            var db=NaverMapSaveIntegrationTest.database;String old=oldPreview?"https://scontent.cdninstagram.com/first-preview.jpg":null;
            db.admin.sql("insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url,preview_url,preview_observed_at,retention_class) values(:id,:owner,'INSTAGRAM','REEL',:url,:preview,:observed,:retention)")
                .param("id",UUID.randomUUID()).param("owner",f.flow.owner).param("url",f.url).param("preview",old).param("observed",oldPreview?OffsetDateTime.ofInstant(Instant.ofEpochSecond(PREVIEW_AT-60),ZoneOffset.UTC):null).param("retention",oldPreview?"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1":null).update();
            var saved=f.service.save(f.command());f.service.save(f.command());
            assertThat(db.admin.sql("select resolved_content_type from pinpop.user_sources where user_id=:owner and platform='INSTAGRAM'").param("owner",f.flow.owner).query(String.class).single()).isEqualTo("REEL");
            assertThat(db.admin.sql("select coalesce(preview_url||'|'||extract(epoch from preview_observed_at)::bigint||'|'||retention_class,'NULL') from pinpop.user_sources where user_id=:owner and platform='INSTAGRAM'").param("owner",f.flow.owner).query(String.class).single()).isEqualTo(oldPreview?old+"|"+(PREVIEW_AT-60)+"|PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1":"NULL");
            var item=NaverNeutralLibraryIntegrationTest.reader(f.flow).read(NaverNeutralLibraryIntegrationTest.query(f.flow,"LIBRARY_UX","ALL",20,null),NaverMapSaveIntegrationTest.deadline()).items().getFirst();
            assertThat(item.cardId()).isEqualTo(saved.items().getFirst().cardId());if(oldPreview)assertThat(item.thumbnail().url()).isEqualTo(old);else assertThat(item.thumbnail()).isNull();
        }
    }
    @Test void sourceHelpersRetainTrustedMetadataAndLegacyUrlOnlyStaysNullable(){
        var image=new SavedPlaceCardBatch.Preview(PREVIEW,Instant.ofEpochSecond(PREVIEW_AT),PREVIEW_AT,"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
        var source=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Source("https://www.instagram.com/p/SourceBatch1/",null,"pc-1",null,null,null,false,null,true,"POST",image);
        var selected=source.selected(true,UUID.randomUUID()).withoutProjectionAttachment();
        assertThat(selected.resolvedContentType()).isEqualTo("POST");assertThat(selected.preview()).isEqualTo(image);assertThat(selected.attachProjection()).isFalse();assertThat(selected.selectIncoming()).isTrue();
        var legacy=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Source(source.url(),null,null,null,null,null,false,null);
        assertThat(legacy.resolvedContentType()).isEqualTo("UNKNOWN");assertThat(legacy.preview()).isNull();
        assertThatThrownBy(()->new SavedPlaceCardBatch.Preview("https://untrusted.example/image.jpg",Instant.ofEpochSecond(PREVIEW_AT),PREVIEW_AT,image.retentionClass())).isInstanceOf(IllegalArgumentException.class);
    }
    record CachedCaption(String caption, SourceContextCacheRecord record, SourceContextCacheRecord missWinner) { }

    static com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord sourceSnapshot(int count,String name,String road,String lot,String information)throws Exception{
        return cachedCaption(count,name,road,lot,information).record();
    }

    @SuppressWarnings("unchecked") static CachedCaption cachedCaption(int count,String name,String road,String lot,String information)throws Exception{
        var json=tools.jackson.databind.json.JsonMapper.builder().build();var root=new LinkedHashMap<String,Object>(json.readValue(NaverSourcePipelineIntegrationTest.MODEL_JSON,Map.class));var prototype=(Map<String,Object>)((List<?>)root.get("places")).getFirst();var entries=new ArrayList<Map<String,Object>>();var caption=new StringBuilder();
        for(int i=0;i<count;i++){
            // Keep ten distinct accepted source entries instead of mapper-deduplicating repeated address hints.
            String rawAddress=i%2==0?road:lot;String address=rawAddress==null?null:rawAddress+(count>2?" "+(i+1)+"층":"");String text=information.equals("CONFLICT")?(i==0?"라떼가 맛있는 공간":"케이크가 맛있는 공간"):"라떼가 맛있는 공간";boolean available=!information.equals("NONE")&&(!information.equals("SECOND")||i==1);
            // An explicit place marker grounds the entry even when the source contains no address.
            String entryName=information.startsWith("DISTINCT")?name+(i+1):name;String block=(i+1)+". 📍"+entryName+(address==null?"":"\n"+address)+(available?"\n"+text:"");caption.append(block).append("\n");var entry=new LinkedHashMap<String,Object>(prototype);
            entry.put("placeName",Map.of("value",entryName,"evidenceQuote",entryName));entry.put("branchHint",modelField(null));entry.put("regionHint",modelField(null));entry.put("addressHint",modelField(address));entry.put("entryEvidenceQuote",block);entry.put("contextHint",modelField(null));entry.put("attribution",Map.of("status",available?"AVAILABLE":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes",List.of()));
            var summary=new LinkedHashMap<String,Object>();summary.put("value",available?"게시글에는 "+text+"이라고 적혀 있어요.":null);summary.put("evidenceQuotes",available?List.of(text):List.of());entry.put("summary",summary);entry.put("keywords",List.of());entry.put("mentionedItems",List.of());entry.put("businessHours",List.of());entries.add(entry);
        }
        boolean partial=information.equals("DISTINCT_PARTIAL");
        if(partial) {
            // A distinct caption must not reuse the normal fixture's already-cached winner.
            caption.append("방문 기록\n");
            entries.getFirst().put("keywords",List.of(Map.of("text","근거 없는 키워드","evidenceQuote","원문에 없는 인용")));
        }
        root.put("places",entries);var profile=new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3();var decisions=new ArrayList<com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Decision>();var mapped=new com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV3().validate(json.writeValueAsString(root),caption.toString(),profile.extraction(),decisions::add);assertThat(mapped.snapshot()).as(mapped.outcome().toString()).isNotNull();assertThat(mapped.snapshot().placeContexts()).hasSize(count);
        for(int i=0;i<count;i++){boolean available=!information.equals("NONE")&&(!information.equals("SECOND")||i==1);assertThat(mapped.snapshot().placeContexts().get(i).placeContext().summary()!=null).as("mode=%s entry=%s decisions=%s",information,i,decisions).isEqualTo(available);}
        try(var cache=new com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter(NaverMapSaveIntegrationTest.database.runtimeData)){
            var write=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite(UUID.randomUUID(),caption.toString(),mapped.snapshot(),mapped.digests(),Instant.now());
            var result=cache.insertOrRead(write,5000);
            assertThat(result).isInstanceOf(SourceContextCacheResult.Found.class);
            var winner=(SourceContextCacheResult.Found)result;
            if (!partial) return new CachedCaption(caption.toString(),winner.record(),null);
            assertThat(mapped.outcome().reasonCode()).isEqualTo("EVIDENCE_MISMATCH");
            assertThat(winner.origin()).isEqualTo(SourceContextCacheResult.Origin.MISS_WON);
            var hit=cache.find(write.key(),caption.toString(),5000);
            assertThat(hit).isInstanceOfSatisfying(SourceContextCacheResult.Found.class,
                    found -> assertThat(found.origin()).isEqualTo(SourceContextCacheResult.Origin.HIT));
            return new CachedCaption(caption.toString(),((SourceContextCacheResult.Found)hit).record(),winner.record());
        }
    }
    static Map<String,Object> modelField(String value){var field=new LinkedHashMap<String,Object>();field.put("value",value);field.put("evidenceQuote",value);return field;}
    @Test void realSnapshotRepeatedTargetKeepsOneChosenEntryProjectionAndRejectsOnlyConflictingIncomingInformation()throws Exception{
        for(String mode:List.of("NONE","SECOND","SAME","CONFLICT"))try(var f=new Fixture(2,false,mode)){
            var compared=f.service.compare(f.comparison());assertThat(compared.items()).extracting(SaveNaverPlaceBatchUseCase.Item::action).containsExactly("NEW","NEW");
            var selected=f.ids.stream().map(id->new SaveNaverPlaceBatchUseCase.Selection(id,null,new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO))).toList();var command=new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),selected,NaverMapSaveIntegrationTest.deadline());var db=NaverMapSaveIntegrationTest.database;
            if(mode.equals("CONFLICT")){assertThatThrownBy(()->f.service.save(command)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED));assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("place_identities")).isZero();assertThat(db.count("place_selection_bindings")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();continue;}
            var saved=f.service.save(command);assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::cardId).containsOnly(saved.items().getFirst().cardId());assertThat(saved.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::revision).containsExactly(1L,2L);
            String winner=mode.equals("SECOND")?"pc-2":"pc-1";assertThat(db.admin.sql("select source_place_context_id from pinpop.user_place_card_sources where user_id=:owner").param("owner",f.flow.owner).query(String.class).single()).isEqualTo(winner);
            assertThat(db.admin.sql("select count(*) from pinpop.user_place_card_sources l join pinpop.place_selection_bindings b on b.observation_id=l.neutral_observation_id and b.owner_id=l.user_id where l.user_id=:owner and b.source_entry_id=l.source_place_context_id and l.source_context_snapshot_id is not null").param("owner",f.flow.owner).query(Long.class).single()).isOne();
            assertThat(db.count("place_selection_bindings")).isEqualTo(2);assertThat(db.count("place_observations")).isEqualTo(2);
            var detail=f.flow.reader.detail(f.flow.owner,saved.items().getFirst().cardId(),NaverMapSaveIntegrationTest.deadline()).orElseThrow();if(mode.equals("NONE"))assertThat(detail.sourceInformation()).isNull();else assertThat(detail.sourceInformation().summary()).contains("라떼가 맛있는 공간");
            var replay=f.service.save(new SaveNaverPlaceBatchUseCase.Command(f.flow.owner,f.url,f.proof.saveProof(),UUID.randomUUID().toString(),selected,NaverMapSaveIntegrationTest.deadline()));assertThat(replay.items()).extracting(SaveNaverPlaceBatchUseCase.SavedItem::cardId).containsOnly(saved.items().getFirst().cardId());assertThat(db.count("place_observations")).isEqualTo(2);assertThat(db.count("user_place_cards")).isOne();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void oneBindingSchedulesOnlyItsFinalAdoptedObservationAndReceiptReplaySchedulesNothing()throws Exception{
        try(var f=new Fixture(2,false,"NONE",List.of(NaverPlaceCandidate.LibraryCategory.CAFE,NaverPlaceCandidate.LibraryCategory.FOOD),false)){
            var command=f.command();var saved=f.service.save(command);
            assertThat(saved.items().getFirst().cardId()).isEqualTo(saved.items().getLast().cardId());
            assertThat(f.scheduled).hasSize(1);var request=f.scheduled.getFirst();
            assertFinalInput(f,request,"FOOD");assertThat(request.rootEligible()).isTrue();assertThat(request.newlyAdoptedObservation()).isTrue();
            assertThat(f.service.save(command)).isEqualTo(saved);assertThat(f.scheduled).hasSize(1);
            f.service.save(f.command());assertThat(f.scheduled).hasSize(1);
        }
    }
    @Test void repeatedExistingBindingUsesNetInputChangeAndRestorationCannotRegainRootEligibility()throws Exception{
        for(boolean removed:List.of(false,true))for(var category:List.of(NaverPlaceCandidate.LibraryCategory.CAFE,NaverPlaceCandidate.LibraryCategory.FOOD))try(var f=new Fixture(3,true,"SECOND",List.of(NaverPlaceCandidate.LibraryCategory.CAFE,NaverPlaceCandidate.LibraryCategory.FOOD,category),removed)){
            f.service.save(f.command());assertThat(f.scheduled).hasSize(1);var request=f.scheduled.getFirst();
            assertFinalInput(f,request,category.name());assertThat(request.newlyAdoptedObservation()).isEqualTo(category==NaverPlaceCandidate.LibraryCategory.FOOD);
            assertThat(request.rootEligible()).isEqualTo(!removed);
        }
    }
    private static void assertFinalInput(Fixture f,ScheduleNeutralEnrichmentUseCase.Request request,String category){
        var db=NaverMapSaveIntegrationTest.database;
        assertThat(db.admin.sql("select neutral_observation_id from pinpop.user_place_cards where user_id=:owner and neutral_place_id=:binding").param("owner",f.flow.owner).param("binding",request.ownerBindingId()).query(UUID.class).single()).isEqualTo(request.inputObservationId());
        assertThat(db.admin.sql("select library_category from pinpop.place_observations where id=:id").param("id",request.inputObservationId()).query(String.class).single()).isEqualTo(category);
    }
    static final class Fixture implements AutoCloseable {
        final NaverMapSaveIntegrationTest.Flow flow;final UUID job;final String url="https://www.instagram.com/p/SourceBatch1/",id;
        final UUID existingCard;final List<String> ids;final List<SaveNaverPlaceBatchUseCase.IdentityConfirmation> confirmations;final NaverSelectionProofUseCase.Issued proof;final SaveNaverPlaceBatchService service;final AtomicInteger lockCalls=new AtomicInteger();
        Fixture()throws Exception{this(1);}
        Fixture(int count)throws Exception{this(count,false);}
        Fixture(int count,boolean choose)throws Exception{this(count,choose,"NONE");}
        ReadNaverExtractionSourceUseCase sources; NaverDurableSourceUseCase durable; CheckExtractionSelectionAuthorityUseCase authority;
        final List<ScheduleNeutralEnrichmentUseCase.Request> scheduled=new ArrayList<>();
        Fixture(int count,boolean choose,String information)throws Exception{this(count,choose,information,List.of(),false);}
        Fixture(int count,boolean choose,String information,List<NaverPlaceCandidate.LibraryCategory> categories,boolean removed)throws Exception{this(count,choose,information,categories,removed,null);}
        Fixture(int count,boolean choose,String information,List<NaverPlaceCandidate.LibraryCategory> categories,boolean removed,VerifiedPlaceSaveHandoff.PreviewObservation preview)throws Exception{
            this(count,choose,information,categories,removed,preview,false,null,false);
        }
        Fixture(int count,boolean choose,String information,List<NaverPlaceCandidate.LibraryCategory> categories,boolean removed,VerifiedPlaceSaveHandoff.PreviewObservation preview,boolean manual,String sourceAddress,boolean additional)throws Exception{
            this(count,choose,information,categories,removed,preview,manual,sourceAddress,additional,null);
        }
        Fixture(int count,boolean choose,String information,List<NaverPlaceCandidate.LibraryCategory> categories,boolean removed,VerifiedPlaceSaveHandoff.PreviewObservation preview,boolean manual,String sourceAddress,boolean additional,java.util.function.BiFunction<NaverMapSaveIntegrationTest.Flow,String,UUID> admission)throws Exception{
            this(count,choose,information,categories,removed,preview,manual,sourceAddress,additional,admission,false);
        }
        Fixture(int count,boolean choose,String information,List<NaverPlaceCandidate.LibraryCategory> categories,boolean removed,VerifiedPlaceSaveHandoff.PreviewObservation preview,boolean manual,String sourceAddress,boolean additional,java.util.function.BiFunction<NaverMapSaveIntegrationTest.Flow,String,UUID> admission,boolean confirmation)throws Exception{
            flow=new NaverMapSaveIntegrationTest.Flow(true,null,information.equals("SHARED"));
            job=admission==null?UUID.randomUUID():admission.apply(flow,url);
            if(choose){
                var json=tools.jackson.databind.json.JsonMapper.builder().build();var floor=new java.util.concurrent.atomic.AtomicReference<>(" 1층");flow.server.removeContext("/search/v1/local");
                flow.server.createContext("/search/v1/local",exchange->{flow.dispatches.incrementAndGet();byte[] body=json.writeValueAsBytes(Map.of("items",List.of(Map.of("title","샘플카페","roadAddress","서울특별시 중구 세종대로 1"+floor.get(),"address","서울특별시 중구 태평로1가 1"+floor.get(),"category","카페,디저트>카페","mapx","1269873882","mapy","375666103"))));exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
                var first=flow.search();var initial=(NaverPlaceCandidate)first.results().getFirst();flow.save(flow.compose(first,initial),initial,UUID.randomUUID().toString());
                if(removed)NaverMapSaveIntegrationTest.database.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where user_id=:owner").param("owner",flow.owner).update();
            }
            var searched=flow.search();var c=(NaverPlaceCandidate)searched.results().getFirst();id=confirmation?"pc-1:naver:confirmation:1":c.candidateId();
            existingCard=c.savedCardId();
            if(choose)assertThat(c.identitySelection()).isEqualTo(NaverPlaceCandidate.IdentitySelection.EXACT);
            NaverSelectionProofUseCase.Issued mapProof=flow.compose(searched,c);
            var old=flow.proofs.verify(flow.owner,mapProof.saveProof(),List.of(c.candidateId()),NaverMapSaveIntegrationTest.deadline()).selections().getFirst().observation();
            var observed=new NaverSelectionProofUseCase.Observed(id,"pc-1",old.observation(),old.regionMatch(),old.floorUnitMatch(),old.identitySelection(),old.exactPlaceId(),old.exactCardId(),old.exactRevision(),old.identityOptionsSnapshotDigest(),old.rightsBindings());
            var candidate=new NaverPlaceCandidate(c.candidateId(),"pc-1",c.name(),c.providerCategoryRaw(),c.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),confirmation?NaverPlaceCandidate.Match.UNVERIFIABLE:c.regionMatch(),c.floorUnitMatch(),c.coordinate(),c.externalAlias(),c.websiteUrl(),c.observedPlaceUrl(),c.savedCardId(),c.identitySelection(),c.identityOptions(),c.mapAction(),c.evidenceKind(),c.observationDigest(),c.rightsProfileId(),c.dataEpoch(),c.placeId(),c.identityScheme(),c.mapActionEvidenceKind());
            String sourceName=manual||confirmation?"예전샘플카페":c.name();String originalAddress=manual?sourceAddress:c.roadAddress();
            var observations=new ArrayList<NaverSelectionProofUseCase.Observed>();var candidates=new ArrayList<NaverPlaceCandidate>();var sourceEntries=new ArrayList<NeutralProofAuthority.Entry>();
            for(int i=1;i<=count;i++){
                String entryId="pc-"+i,candidateId=i==1?id:id+":"+i;var observation=old.observation();
                // Keep this synthetic observation safely before the independent PostgreSQL clock.
                if(information.equals("SHARED"))observation=new NaverPlaceObservation(observation.content(),observation.observationDigest(),NaverMapSaveIntegrationTest.database.admin.sql("select clock_timestamp()-interval '1 second'").query(java.time.OffsetDateTime.class).single().toInstant());
                if(!categories.isEmpty()){
                    var category=categories.get(i-1);var content=observation.content();
                    var changed=new NaverPlaceObservation.Content(content.name(),category==NaverPlaceCandidate.LibraryCategory.FOOD?"음식점>한식":"카페,디저트>카페",category,content.categoryPolicyVersion(),content.roadAddress(),content.lotAddress(),content.coordinate(),content.externalAlias(),content.websiteUrl(),content.observedPlaceUrl(),content.evidenceKind(),content.mapActionEvidenceKind());
                    observation=new NaverPlaceObservation(changed,changed.digest(),observation.observedAt().plusMillis(i));
                }
                if(information.equals("DISTINCT")){
                    var content=observation.content();
                    var changed=new NaverPlaceObservation.Content(content.name()+i,content.providerCategoryRaw(),content.libraryCategory(),content.categoryPolicyVersion(),content.roadAddress(),content.lotAddress(),content.coordinate(),content.externalAlias(),content.websiteUrl(),content.observedPlaceUrl(),content.evidenceKind(),content.mapActionEvidenceKind());
                    observation=new NaverPlaceObservation(changed,changed.digest(),observation.observedAt());
                }
                var content=observation.content();
                var identity=flow.identities.inspect(flow.owner,c.dataEpoch(),observation,old.floorUnitMatch(),NaverMapSaveIntegrationTest.deadline());
                observations.add(new NaverSelectionProofUseCase.Observed(candidateId,entryId,observation,confirmation?NaverPlaceCandidate.Match.UNVERIFIABLE:old.regionMatch(),old.floorUnitMatch(),old.identitySelection(),old.exactPlaceId(),old.exactCardId(),old.exactRevision(),identity.identityOptionsSnapshotDigest(),old.rightsBindings()));
                candidates.add(new NaverPlaceCandidate(candidateId,entryId,content.name(),content.providerCategoryRaw(),content.libraryCategory(),c.categoryPolicyVersion(),c.roadAddress(),c.lotAddress(),confirmation?NaverPlaceCandidate.Match.UNVERIFIABLE:c.regionMatch(),c.floorUnitMatch(),c.coordinate(),c.externalAlias(),c.websiteUrl(),c.observedPlaceUrl(),c.savedCardId(),c.identitySelection(),c.identityOptions(),com.pinpop.placeresolution.application.service.NaverCandidateFactory.action(content),c.evidenceKind(),observation.observationDigest(),c.rightsProfileId(),c.dataEpoch(),com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(content.name(),content.roadAddress(),content.lotAddress()).publicId().value(),c.identityScheme(),c.mapActionEvidenceKind()));
                sourceEntries.add(new NeutralProofAuthority.Entry(entryId,information.equals("DISTINCT")?content.name():sourceName,null,originalAddress,null,null));
            }ids=observations.stream().map(NaverSelectionProofUseCase.Observed::candidateId).toList();
            Instant expiry=Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);String digest="c".repeat(64);
            flow.sourceAuthority.set(new NeutralProofAuthority.Source(url,digest,expiry,sourceEntries));
            var inventory=flow.proofs.issue(new NaverSelectionProofUseCase.Inventory(flow.owner,c.dataEpoch(),new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,1),NaverSelectionProofUseCase.Origin.AUTO,url,new NaverSelectionProofUseCase.SourceBinding(job,1,digest,expiry),observations,expiry),NaverMapSaveIntegrationTest.deadline());
            confirmations=List.of();
            if(manual){
                var o=observations.getFirst();var manualCandidate=new NaverSelectionProofUseCase.Observed(o.candidateId(),null,o.observation(),o.regionMatch(),o.floorUnitMatch(),o.identitySelection(),o.exactPlaceId(),o.exactCardId(),o.exactRevision(),o.identityOptionsSnapshotDigest(),o.rightsBindings());
                var searchedProof=flow.proofs.issue(new NaverSelectionProofUseCase.Inventory(flow.owner,c.dataEpoch(),new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),NaverSelectionProofUseCase.Origin.MANUAL,url,null,List.of(manualCandidate),expiry),NaverMapSaveIntegrationTest.deadline());
                proof=flow.proofs.compose(new NaverSelectionProofUseCase.Command(flow.owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,1),url,null,null,List.of(searchedProof.saveProof()),List.of(new NaverSelectionProofUseCase.Input(id,additional?"pc-2":"pc-1","MANUAL",additional?null:new NaverSelectionProofUseCase.SourceContext(job,1,"pc-1"),null)),NaverMapSaveIntegrationTest.deadline()));
            }else{
            proof=flow.proofs.compose(new NaverSelectionProofUseCase.Command(flow.owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,1),url,null,inventory.saveProof(),List.of(),observations.stream().map(o->{var choice=confirmations.stream().filter(v->v.candidateId().equals(o.candidateId())).findFirst().map(SaveNaverPlaceBatchUseCase.IdentityConfirmation::identityChoice).orElse(null);return new NaverSelectionProofUseCase.Input(o.candidateId(),o.sourceEntryId(),"AUTO",null,choice==null?null:new NaverSelectionProofUseCase.Choice(choice.kind(),choice.placeId(),choice.cardId(),choice.expectedRevision()));}).toList(),NaverMapSaveIntegrationTest.deadline()));
            }
            var field=new QualityPlaceSelection.Field(null,List.of());var recovery=confirmation?new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SELECT"):PlaceCandidateResolutionResponseV4.Recovery.NONE;
            var snapshot=sourceSnapshot(count,sourceName,originalAddress,manual?originalAddress:c.lotAddress(),information);
            var rows=new ArrayList<NaverPlaceSelection.Entry>();for(var observedCandidate:candidates){
                var lookup=new NaverPlaceCandidateResolutionResponse.Lookup(NaverPlaceLookup.Status.SINGLE_CANDIDATE,null,List.of(),false,1,1,0,"korean-admin-region-v2",new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,0),true,List.of(observedCandidate),null);
                rows.add(new NaverPlaceSelection.Entry(observedCandidate.sourceEntryId(),new QualityPlaceSelection.Field(information.equals("DISTINCT")?observedCandidate.name():sourceName,List.of()),field,field,new QualityPlaceSelection.Field(originalAddress,List.of()),field,null,PlaceCandidateResolutionResponse.RegionStatus.MISSING,lookup,"NAMED",recovery,null));
            }
            var selection=new NaverPlaceSelection(new PreparedAsyncPlaceCandidateResolution.Source("INSTAGRAM",url,"POST",preview==null?null:preview.url(),"공유한 장소",List.of()),rows,recovery,null);
            NaverDurableSourceUseCase.Stored data=new NaverDurableSourceUseCase.Durable(c.dataEpoch(),selection,new VerifiedPlaceSaveHandoff.Source(url,"INSTAGRAM","POST",preview),observations,old.rightsBindings(),new VerifiedPlaceSaveHandoff.SourceContextReference(snapshot.snapshotId(),snapshot.digests().sourceContentSha256(),snapshot.digests().extractionContractSha256(),snapshot.digests().extractionOutputSha256()));
            if(confirmation) data=new NaverDurableSourceUseCase.ConfirmationDurable(data.dataEpoch(),data.selection(),data.source(),
                    data.observations(),data.rightsBindings(),data.snapshotReference(),NaverDurableSourceUseCase.CONFIRMATION_SCHEMA,null,
                    List.of(new NaverDurableSourceUseCase.Confirmation("pc-1",id,observations.getFirst().observation().observationDigest(),1,1,
                            new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,1,0,0,0,0,0),old.regionMatch(),old.floorUnitMatch())));
            var storedData=data;
            byte[] payload=RecoveryJson.encode(data,262144);durable=new NaverDurableSourceService(flow.access,flow.proofs,Clock.systemUTC());
            sources=(a,b,d,e,t)->new ReadNaverExtractionSourceUseCase.Source(job,1,digest,expiry,c.dataEpoch(),payload);
            authority=new CheckExtractionSelectionAuthorityUseCase(){public boolean permits(UUID a,UUID b,long c,byte[] d,long e,long f){throw new AssertionError();}public boolean lockNaverForSave(UUID owner,UUID epoch,UUID actualJob,long revision,byte[] actualDigest,long resultExpiry,long proofExpiry){assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();assertThat(owner).isEqualTo(flow.owner);assertThat(epoch).isEqualTo(storedData.dataEpoch());assertThat(actualJob).isEqualTo(job);assertThat(revision).isOne();assertThat(HexFormat.of().formatHex(actualDigest)).isEqualTo(digest);lockCalls.incrementAndGet();return true;}};
            var db=NaverMapSaveIntegrationTest.database;
            if(admission==null)db.admin.sql("""
                insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at,result_profile,data_epoch)
                values(:job,:owner,:request,'HOST_CREATE','test',decode(repeat('11',32),'hex'),'test',decode(repeat('22',32),'hex'),'QUEUED',false,1,1,'test',decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),transaction_timestamp(),transaction_timestamp()+interval '15 minutes',transaction_timestamp()+interval '24 hours',transaction_timestamp()+interval '48 hours',transaction_timestamp(),transaction_timestamp(),'NAVER_V1',:epoch)
                """).param("job",job).param("owner",flow.owner).param("request",UUID.randomUUID()).param("epoch",c.dataEpoch()).update();
            service=new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),new JdbcNeutralPlacePersistenceStore(db.jdbc),flow.proofs,flow.access,flow.identities,sources,durable,authority,RecordMyHomeActivityUseCase.disabled(),()->true,request->{scheduled.add(request);return ScheduleNeutralEnrichmentUseCase.Result.NONE;});
        }
        SaveNaverPlaceBatchUseCase.Command command(){
            var compared=service.compare(comparison());
            var selections=compared.items().stream().map(item->new SaveNaverPlaceBatchUseCase.Selection(item.candidateId(),null,new SourceInformationChoice(item.expectedCardId(),item.expectedRevision(),SourceInformationChoice.Decision.AUTO))).toList();
            return new SaveNaverPlaceBatchUseCase.Command(flow.owner,url,proof.saveProof(),UUID.randomUUID().toString(),selections,NaverMapSaveIntegrationTest.deadline());
        }
        SaveNaverPlaceBatchUseCase.Comparison comparison(){return new SaveNaverPlaceBatchUseCase.Comparison(flow.owner,url,proof.saveProof(),ids,confirmations,NaverMapSaveIntegrationTest.deadline());}
        SaveNaverPlaceBatchUseCase.Selection selection(){return new SaveNaverPlaceBatchUseCase.Selection(id,null,new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO));}
        public void close(){flow.close();}
    }
}
