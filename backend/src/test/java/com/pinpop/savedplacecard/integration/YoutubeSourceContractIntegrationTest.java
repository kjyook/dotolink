package com.pinpop.savedplacecard.integration;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extraction.application.port.in.YoutubeVideoUrl;
import com.pinpop.extractionjob.application.port.in.CheckExtractionSelectionAuthorityUseCase;
import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.YoutubeDurableSelection;
import com.pinpop.placeresolution.application.port.in.YoutubeSelectionSource;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceSourceContract;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceDetail;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceReadFailure;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.jdbc.support.JdbcTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class YoutubeSourceContractIntegrationTest {
    private static final String URL = "https://www.youtube.com/watch?v=DemoPlace5_";

    @BeforeAll static void start() throws Exception {
        NaverMapSaveIntegrationTest.database = new MapVisitPostgresFixture(63, MapVisitPostgresFixture.vectorImage());
    }

    @AfterAll static void stop() {
        if (NaverMapSaveIntegrationTest.database != null) NaverMapSaveIntegrationTest.database.close();
    }

    @Test void youtubeSelectionWritesCanonicalSourceAndRejectsManualSearchProofs() throws Exception {
        try (var fixture = new NaverSourceBatchIntegrationTest.Fixture()) {
            var flow = fixture.flow;
            var db = NaverMapSaveIntegrationTest.database;
            var legacy = fixture.sources.readNaverSource(flow.owner, null, fixture.job, 1, NaverMapSaveIntegrationTest.deadline());
            var original = fixture.durable.open(flow.owner, legacy.dataEpoch(), legacy.projection(), NaverMapSaveIntegrationTest.deadline());
            var source = new YoutubeSelectionSource("YOUTUBE", "DemoPlace5_", URL, "VIDEO", null, null);
            var selection = new YoutubeDurableSelection(YoutubeDurableSelection.SCHEMA_VERSION, original.dataEpoch(), source,
                    original.selection().places(), original.selection().recovery(), null, original.observations(),
                    original.rightsBindings(), Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            var payload = RecoveryJson.encode(selection, 262144);
            var raw = new ReadNaverExtractionSourceUseCase.Source(fixture.job, 1, legacy.resultDigest(),
                    legacy.expiresAt(), legacy.dataEpoch(), payload, "YOUTUBE");
            ReadNaverExtractionSourceUseCase sourceReader = (owner, epoch, job, revision, deadline) -> raw;
            var previousAuthority = flow.sourceAuthority.get();
            flow.sourceAuthority.set(new NeutralProofAuthority.Source(URL, raw.resultDigest(), raw.expiresAt(), previousAuthority.entries()));
            var projected = fixture.durable.projectYoutube(flow.owner, fixture.job, 1, raw.resultDigest(), raw.expiresAt(),
                    raw.dataEpoch(), payload, NaverMapSaveIntegrationTest.deadline());
            var context = new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT, fixture.job, 1);
            var proof = flow.proofs.composeYoutube(new NaverSelectionProofUseCase.Command(flow.owner, context,
                    URL, null, projected.saveProof(), List.of(), List.of(new NaverSelectionProofUseCase.Input(
                            fixture.id, "pc-1", "AUTO", null, null)), NaverMapSaveIntegrationTest.deadline()));
            assertThatThrownBy(() -> flow.proofs.composeYoutube(new NaverSelectionProofUseCase.Command(flow.owner, context,
                    URL, null, projected.saveProof(), List.of(projected.saveProof()), List.of(new NaverSelectionProofUseCase.Input(
                            fixture.id, "pc-1", "MANUAL", null, null)), NaverMapSaveIntegrationTest.deadline())))
                    .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            assertThatThrownBy(() -> flow.proofs.verifyTikTok(flow.owner, proof.saveProof(), fixture.ids, NaverMapSaveIntegrationTest.deadline()))
                    .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            var service = new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc), flow.proofs, flow.access, flow.identities,
                    sourceReader, fixture.durable, fixture.authority,
                    com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
            var compared = service.compare(new SaveNaverPlaceBatchUseCase.Comparison(flow.owner, URL, proof.saveProof(),
                    fixture.ids, List.of(), NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2, SocialSourceContract.SOCIAL_V2));
            assertThat(compared.schemaVersion()).isEqualTo("saved-place-source-information-comparison.social.v2");
            var item = compared.items().getFirst();
            assertThat(item.incomingInformation()).isNull();
            var selected = List.of(new SaveNaverPlaceBatchUseCase.Selection(item.candidateId(), null,
                    new SourceInformationChoice(item.expectedCardId(), item.expectedRevision(), SourceInformationChoice.Decision.AUTO)));
            String key = UUID.randomUUID().toString();
            var command = new SaveNaverPlaceBatchUseCase.Command(flow.owner, URL, proof.saveProof(), key, selected,
                    NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2, false, SocialSourceContract.SOCIAL_V2);
            var saved = service.save(command);
            assertThat(saved.schemaVersion()).isEqualTo("saved-place-card-batch.youtube.v1");
            assertThat(service.save(command)).isEqualTo(saved);
            assertThat(fixture.lockCalls).hasValue(1);
            assertThatThrownBy(() -> service.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner, URL, proof.saveProof(),
                    key, selected, NaverMapSaveIntegrationTest.deadline()))).isInstanceOfSatisfying(
                        SaveNaverMapPlaceUseCase.Rejected.class, error -> assertThat(error.code())
                            .isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CONTRACT_REQUIRED));
            assertThat(db.admin.sql("select response_schema_version from pinpop.saved_place_card_batch_requests")
                    .query(String.class).single()).isEqualTo("saved-place-card-batch.youtube.v1");
            UUID card = saved.items().getFirst().cardId();
            assertThat(db.admin.sql("""
                    select source.source_event_key from pinpop.user_place_card_sources link
                    join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
                    where link.card_id=:card and link.source_context_snapshot_id is null and source.platform='YOUTUBE'
                    """).param("card", card).query(String.class).single()).isEqualTo("YOUTUBE:DemoPlace5_");
            saveAliasForAnotherJob(fixture, original, raw, card);
        }
    }

    private static void saveAliasForAnotherJob(NaverSourceBatchIntegrationTest.Fixture fixture,
            com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.Stored original,
            ReadNaverExtractionSourceUseCase.Source first, UUID card) {
        var flow = fixture.flow;
        var db = NaverMapSaveIntegrationTest.database;
        UUID secondJob = UUID.randomUUID();
        String secondDigest = "ba".repeat(32);
        assertThat(db.admin.sql("""
                insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,caller_hmac_key_id,caller_hmac,
                    effective_hmac_key_id,effective_hmac,status,retryable,revision,notification_revision,url_key_id,url_nonce,
                    url_ciphertext,accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at,
                    result_profile,data_epoch,source_platform)
                select :job,owner_id,:request,operation,caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,
                    status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,accepted_at,
                    processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at,result_profile,data_epoch,'YOUTUBE'
                from pinpop.extraction_jobs where id=:original
                """).param("job", secondJob).param("request", UUID.randomUUID()).param("original", first.jobId()).update()).isEqualTo(1);
        var video = YoutubeVideoUrl.parse("https://youtu.be/DemoPlace5_?t=12").orElseThrow();
        var source = new YoutubeSelectionSource("YOUTUBE", video.videoId(), video.canonicalUrl(), "VIDEO", null, null);
        var observation = original.observations().getFirst();
        var decision = flow.identities.inspect(flow.owner, original.dataEpoch(), observation.observation(),
                observation.floorUnitMatch(), NaverMapSaveIntegrationTest.deadline());
        var refreshed = new NaverSelectionProofUseCase.Observed(observation.candidateId(), observation.sourceEntryId(),
                observation.observation(), observation.regionMatch(), observation.floorUnitMatch(), decision.identitySelection(),
                decision.exactPlaceId(), decision.exactCardId(), decision.exactRevision(), decision.identityOptionsSnapshotDigest(),
                observation.rightsBindings());
        var payload = RecoveryJson.encode(new YoutubeDurableSelection(YoutubeDurableSelection.SCHEMA_VERSION, original.dataEpoch(),
                source, original.selection().places(), original.selection().recovery(), null, List.of(refreshed),
                original.rightsBindings(), Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)), 262144);
        var second = new ReadNaverExtractionSourceUseCase.Source(secondJob, 1, secondDigest, first.expiresAt(),
                original.dataEpoch(), payload, "YOUTUBE");
        var entries = flow.sourceAuthority.get().entries();
        flow.sourceAuthority.set(new NeutralProofAuthority.Source(source.canonicalUrl(), secondDigest, second.expiresAt(), entries));
        var projected = fixture.durable.projectYoutube(flow.owner, secondJob, 1, secondDigest, second.expiresAt(),
                second.dataEpoch(), payload, NaverMapSaveIntegrationTest.deadline());
        var composed = flow.proofs.composeYoutube(new NaverSelectionProofUseCase.Command(flow.owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT, secondJob, 1),
                source.canonicalUrl(), null, projected.saveProof(), List.of(),
                List.of(new NaverSelectionProofUseCase.Input(fixture.id, "pc-1", "AUTO", null, null)),
                NaverMapSaveIntegrationTest.deadline()));
        CheckExtractionSelectionAuthorityUseCase authority = new CheckExtractionSelectionAuthorityUseCase() {
            public boolean permits(UUID owner, UUID job, long revision, byte[] digest, long expiry, long proofExpiry) {
                return false;
            }
            public boolean lockNaverForSave(UUID owner, UUID epoch, UUID job, long revision, byte[] digest, long expiry, long proofExpiry) {
                return flow.owner.equals(owner) && second.dataEpoch().equals(epoch) && secondJob.equals(job) && revision == 1
                        && secondDigest.equals(java.util.HexFormat.of().formatHex(digest)) && second.expiresAt().getEpochSecond() == expiry;
            }
        };
        var service = new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                new JdbcNeutralPlacePersistenceStore(db.jdbc), flow.proofs, flow.access, flow.identities,
                (owner, epoch, job, revision, deadline) -> secondJob.equals(job) ? second : null,
                fixture.durable, authority, com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
        var compared = service.compare(new SaveNaverPlaceBatchUseCase.Comparison(flow.owner, source.canonicalUrl(), composed.saveProof(),
                fixture.ids, List.of(), NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2, SocialSourceContract.SOCIAL_V2));
        var item = compared.items().getFirst();
        var selection = new SaveNaverPlaceBatchUseCase.Selection(item.candidateId(), null,
                new SourceInformationChoice(item.expectedCardId(), item.expectedRevision(), SourceInformationChoice.Decision.AUTO));
        var result = service.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner, source.canonicalUrl(), composed.saveProof(),
                UUID.randomUUID().toString(), List.of(selection), NaverMapSaveIntegrationTest.deadline(),
                ContractRevision.NEUTRAL_V2, false, SocialSourceContract.SOCIAL_V2));
        assertThat(result.items().getFirst().cardId()).isEqualTo(card);
        assertThat(result.items().getFirst().outcome()).isEqualTo("ALREADY_SAVED");
        assertThat(db.count("user_sources")).isOne();
        assertThat(db.count("place_reward_groups")).isOne();
        UUID instagram = UUID.randomUUID();
        db.admin.sql("""
                insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url)
                values(:id,:owner,'INSTAGRAM','POST','https://www.instagram.com/p/VisibleSource/')
                """).param("id", instagram).param("owner", flow.owner).update();
        db.admin.sql("""
                insert into pinpop.user_place_card_sources(card_id, source_id, user_id, place_origin, linked_at, data_epoch,
                    neutral_place_id, ai_annotation)
                select id,:source,user_id,'NAVER',clock_timestamp(),data_epoch,neutral_place_id,
                    '{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}'::jsonb
                from pinpop.user_place_cards where id=:card
                """).param("source", instagram).param("card", card).update();
        assertThat(db.admin.sql("""
                update pinpop.place_observation_rights r set binding_digest=decode(repeat('00',32),'hex')
                from pinpop.user_place_card_sources link join pinpop.user_sources source on source.id=link.source_id
                join pinpop.user_place_cards card on card.id=link.card_id and card.user_id=link.user_id
                where link.card_id=:card and source.platform='YOUTUBE'
                    and r.id=link.neutral_rights_id and r.id<>card.neutral_rights_id
                """).param("card", card).update()).isEqualTo(1);
        for (boolean tiktok : List.of(false, true)) {
            var visible = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), tiktok).orElseThrow();
            assertThat(visible.detail().sources().items()).extracting(NeutralSavedPlaceDetail.SourceItem::platform)
                    .containsExactly("INSTAGRAM");
        }
        assertThatThrownBy(() -> flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), SavedPlaceSourceContract.SOCIAL_V2))
                .isInstanceOfSatisfying(NeutralSavedPlaceReadFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo(NeutralSavedPlaceReadFailure.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
    }

    @Test void filtersYoutubeOnlyBeforeCountsWhileBindingEachCursorToItsOwnProjection() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var cards = NaverNeutralLibraryIntegrationTest.saveThree(flow);
            var db = NaverMapSaveIntegrationTest.database;
            UUID youtubeCard = cards.getFirst();
            assertThat(db.admin.sql("""
                    update pinpop.user_sources source
                    set platform='YOUTUBE', resolved_content_type='VIDEO', normalized_url=:url,
                        source_event_key='YOUTUBE:DemoPlace5_', data_epoch=null, neutral_place_id=null
                    where source.id=(select representative_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("card", youtubeCard).update()).isEqualTo(1);
            var reader = NaverNeutralLibraryIntegrationTest.reader(flow);
            long deadline = NaverMapSaveIntegrationTest.deadline();
            var detail = flow.reader.detail(flow.owner, youtubeCard, deadline, SavedPlaceSourceContract.SOCIAL_V2).orElseThrow();
            assertThat(detail.detail().sources().items()).singleElement().isInstanceOf(NeutralSavedPlaceDetail.YoutubeSource.class);
            assertThat(flow.reader.detail(flow.owner, youtubeCard, deadline)).isEmpty();
            assertThat(flow.reader.detail(flow.owner, youtubeCard, deadline, true)).isEmpty();
            for (String family : List.of("CARD_LIST_V1", "CARD_LIST_V2", "LIBRARY_UX")) {
                var legacy = reader.read(query(flow.owner, family, SavedPlaceSourceContract.LEGACY, 1, null), NaverMapSaveIntegrationTest.deadline());
                var opted = reader.read(query(flow.owner, family, SavedPlaceSourceContract.SOCIAL_V2, 1, null), NaverMapSaveIntegrationTest.deadline());
                assertThat(legacy.counts().total()).isEqualTo(2);
                var tiktok = reader.read(query(flow.owner, family, SavedPlaceSourceContract.TIKTOK_V1, 1, null),
                        NaverMapSaveIntegrationTest.deadline());
                assertThat(tiktok.counts().total()).isEqualTo(2);
                assertThat(legacy.library().activeTotal()).isEqualTo(2);
                assertThat(opted.counts().total()).isEqualTo(3);
                assertThat(opted.library().activeTotal()).isEqualTo(3);
                assertThat(legacy.page().nextCursor()).isNotNull();
                assertThat(opted.page().nextCursor()).isNotNull();
                var complete = reader.read(query(flow.owner, family, SavedPlaceSourceContract.SOCIAL_V2, 20, null), NaverMapSaveIntegrationTest.deadline());
                assertThat(complete.schemaVersion()).isEqualTo("saved-place-library.social.v2");
                assertThat(complete.items()).filteredOn(item -> item.cardId().equals(youtubeCard)).singleElement()
                        .satisfies(item -> assertThat(item.primarySource())
                                .isEqualTo(new ReadNeutralLibraryUseCase.SourceSummary("YOUTUBE", URL)));
                assertThatThrownBy(() -> reader.read(query(flow.owner, family, SavedPlaceSourceContract.SOCIAL_V2, 1, legacy.page().nextCursor()),
                        NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
                assertThatThrownBy(() -> reader.read(query(flow.owner, family, SavedPlaceSourceContract.LEGACY, 1, opted.page().nextCursor()),
                        NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
                assertThatThrownBy(() -> reader.read(query(flow.owner, family, SavedPlaceSourceContract.TIKTOK_V1, 1, opted.page().nextCursor()),
                        NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
                assertPagination(reader, flow.owner, family, SavedPlaceSourceContract.LEGACY, legacy, 2);
                assertPagination(reader, flow.owner, family, SavedPlaceSourceContract.TIKTOK_V1, tiktok, 2);
                assertPagination(reader, flow.owner, family, SavedPlaceSourceContract.SOCIAL_V2, opted, 3);
            }
        }
    }

    private static void assertPagination(ReadNeutralLibraryUseCase reader, UUID owner, String family,
            SavedPlaceSourceContract contract, ReadNeutralLibraryUseCase.Page first, int count) {
        var observed = new java.util.ArrayList<UUID>();
        var page = first;
        for (int index = 0; index < count; index++) {
            assertThat(page.items()).hasSize(1);
            observed.add(page.items().getFirst().cardId());
            if (index + 1 == count) {
                assertThat(page.page().nextCursor()).isNull();
            } else {
                assertThat(page.page().nextCursor()).isNotNull();
                page = reader.read(query(owner, family, contract, 1, page.page().nextCursor()),
                        NaverMapSaveIntegrationTest.deadline());
            }
        }
        var all = reader.read(query(owner, family, contract, 20, null), NaverMapSaveIntegrationTest.deadline());
        assertThat(observed).doesNotHaveDuplicates()
                .containsExactlyElementsOf(all.items().stream().map(ReadNeutralLibraryUseCase.Item::cardId).toList());
    }

    @Test void oldReadersHideSelectedYoutubeDescriptionAndCannotOverwriteIt() throws Exception {
        try (var fixture = new NaverSourceBatchIntegrationTest.Fixture(1, false, "SAME")) {
            var flow = fixture.flow;
            var db = NaverMapSaveIntegrationTest.database;
            var original = fixture.command();
            UUID card = fixture.service.save(original).items().getFirst().cardId();
            var stored = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation();
            assertThat(stored).isNotNull();
            db.adminTx.executeWithoutResult(tx -> {
                UUID sourceId = UUID.randomUUID();
                db.admin.sql("""
                    insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url)
                    values(:id,:owner,'INSTAGRAM','POST','https://www.instagram.com/p/CompatibleSource/')
                    """).param("id", sourceId).param("owner", flow.owner).update();
                db.admin.sql("""
                    insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,data_epoch,neutral_place_id,ai_annotation)
                    select id,:source,user_id,'NAVER',clock_timestamp(),data_epoch,neutral_place_id,
                        '{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}'::jsonb
                    from pinpop.user_place_cards where id=:card
                    """).param("source", sourceId).param("card", card).update();
                db.admin.sql("""
                    update pinpop.user_sources set platform='YOUTUBE',resolved_content_type='VIDEO',
                        normalized_url=:url,source_event_key='YOUTUBE:DemoPlace5_'
                    where id=(select selected_source_information_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("card", card).update();
            });
            var legacy = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            assertThat(legacy.sourceInformation()).isNull();
            assertThat(legacy.detail().sources().count()).isOne();
            var tiktok = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), true).orElseThrow();
            assertThat(tiktok.sourceInformation()).isNull();
            assertThat(tiktok.detail().sources().count()).isOne();
            var opted = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), SavedPlaceSourceContract.SOCIAL_V2).orElseThrow();
            assertThat(opted.sourceInformation().sourceUrl()).isEqualTo(URL);
            assertThat(opted.sourceInformation().summary()).isEqualTo(stored.summary());
            assertThat(opted.detail().sources().count()).isEqualTo(2);
            assertThatThrownBy(() -> fixture.service.compare(fixture.comparison())).isInstanceOfSatisfying(
                    SaveNaverMapPlaceUseCase.Rejected.class, error -> assertThat(error.code())
                        .isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CONTRACT_REQUIRED));
            var legacyWrite = new SaveNaverPlaceBatchUseCase.Command(flow.owner, fixture.url, fixture.proof.saveProof(),
                    UUID.randomUUID().toString(), original.selections(), NaverMapSaveIntegrationTest.deadline());
            assertThatThrownBy(() -> fixture.service.save(legacyWrite)).isInstanceOfSatisfying(
                    SaveNaverMapPlaceUseCase.Rejected.class, error -> assertThat(error.code())
                        .isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CONTRACT_REQUIRED));
            assertThat(flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), SavedPlaceSourceContract.SOCIAL_V2)
                    .orElseThrow().sourceInformation()).isEqualTo(opted.sourceInformation());
        }
    }

    @Test void courseReadersKeepTheStopWithoutExposingTheYoutubePreview() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var db = NaverMapSaveIntegrationTest.database;
            UUID card = NaverNeutralLibraryIntegrationTest.saveThree(flow).getFirst();
            db.admin.sql("""
                    update pinpop.user_sources set platform='YOUTUBE', resolved_content_type='VIDEO', normalized_url=:url,
                        source_event_key='YOUTUBE:DemoPlace5_',data_epoch=null,neutral_place_id=null,
                        preview_url='https://i.ytimg.com/vi/DemoPlace5_/default.jpg',
                        preview_observed_at=date_trunc('second',now()),retention_class='PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1'
                    where id=(select representative_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("card", card).update();
            var mvc = NaverNeutralCourseIntegrationTest.mvc(flow);
            var created = NaverNeutralCourseIntegrationTest.ok(mvc, flow,
                    NaverNeutralCourseIntegrationTest.create("장소 코스", List.of(card), UUID.randomUUID().toString()), 201);
            String courseId = created.required("result").required("courseId").asString();
            String path = "/api/v1/saved-place-courses/" + courseId;
            String date = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(1).toString();
            var scheduled = NaverNeutralCourseIntegrationTest.ok(mvc, flow,
                    MockMvcRequestBuilders.post("/api/v1/saved-place-schedules")
                            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json")
                            .content(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(java.util.Map.of(
                                    "courseId", courseId, "expectedCourseRevision", 1, "plannedForDate", date))), 201);
            String schedulePath = "/api/v1/saved-place-schedules/" + scheduled.required("result").required("scheduleId").asString();
            for (String selector : List.of("", "tiktok-v1", "social-v2")) {
                var request = MockMvcRequestBuilders.get(path);
                if (!selector.isEmpty()) request.header("X-PinPop-Source-Contract", selector);
                var response = NaverNeutralCourseIntegrationTest.ok(mvc, flow, request, 200);
                var stop = response.required("stops").get(0);
                assertThat(stop.required("cardId").asString()).isEqualTo(card.toString());
                assertThat(stop.required("availability").asString()).isEqualTo("ACTIVE");
                var place = stop.required("place");
                assertThat(place.required("thumbnail").isNull()).isTrue();
                if (!selector.isEmpty()) assertThat(place.required("primarySource").isNull()).isTrue();
                var scheduleRequest = MockMvcRequestBuilders.get(schedulePath);
                if (!selector.isEmpty()) scheduleRequest.header("X-PinPop-Source-Contract", selector);
                var schedule = NaverNeutralCourseIntegrationTest.ok(mvc, flow, scheduleRequest, 200);
                assertThat(schedule.required("course").required("stops").get(0)).isEqualTo(stop);
            }
        }
    }

    private static ReadNeutralLibraryUseCase.Query query(UUID owner, String family, SavedPlaceSourceContract contract,
            int limit, String cursor) {
        return new ReadNeutralLibraryUseCase.Query(owner, family, null, "ALL", "ALL", "RECENT", false, limit,
                cursor, true, true, null, "neutral-v2", false, contract);
    }
}
