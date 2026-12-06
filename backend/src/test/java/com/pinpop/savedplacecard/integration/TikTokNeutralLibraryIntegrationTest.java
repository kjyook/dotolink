package com.pinpop.savedplacecard.integration;

import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;
import com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase;
import com.pinpop.placeresolution.application.port.in.TikTokDurableSelection;
import com.pinpop.placeresolution.application.port.in.TikTokSelectionSource;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceDetail;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TikTokNeutralLibraryIntegrationTest {
    private static final String URL = "https://www.tiktok.com/@pinpop/video/12345";

    public record LegacyTikTokV4(String schemaVersion, UUID dataEpoch, TikTokSelectionSource source,
            List<com.pinpop.placeresolution.application.port.in.NaverPlaceSelection.Entry> places,
            com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4.Recovery recovery,
            com.pinpop.placeresolution.application.port.in.PlaceProviderDiagnostic lookupDiagnostic,
            List<NaverSelectionProofUseCase.Observed> observations,
            List<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Binding> rightsBindings) { }

    @BeforeAll static void start() throws Exception {
        NaverMapSaveIntegrationTest.database = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage());
    }

    @AfterAll static void stop() {
        if (NaverMapSaveIntegrationTest.database != null) NaverMapSaveIntegrationTest.database.close();
    }

    @Test void v8SelectionWritesSourceAndReturnsTheSameV4ReceiptOnReplay() throws Exception {
        try (var fixture = new NaverSourceBatchIntegrationTest.Fixture()) {
            var flow = fixture.flow;
            var db = NaverMapSaveIntegrationTest.database;
            var legacy = fixture.sources.readNaverSource(flow.owner, null, fixture.job, 1, NaverMapSaveIntegrationTest.deadline());
            var original = fixture.durable.open(flow.owner, legacy.dataEpoch(), legacy.projection(), NaverMapSaveIntegrationTest.deadline());
            var source = new TikTokSelectionSource("TIKTOK", "12345", URL, TikTokSelectionSource.ContentType.VIDEO,
                    null, Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            // Preserve the exact persisted V4 shape independently of the current in-memory reader model.
            var v4 = new LegacyTikTokV4(TikTokDurableSelection.SCHEMA_VERSION, original.dataEpoch(), source,
                    original.selection().places(), original.selection().recovery(), null,
                    original.observations(), original.rightsBindings());
            var payload = RecoveryJson.encode(v4, 262144);
            var json = new String(payload, java.nio.charset.StandardCharsets.UTF_8);
            var malformed = (json.substring(0, json.length() - 1) + ",\"ocrEntryIds\":[]}")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertThatThrownBy(() -> fixture.durable.openTikTok(flow.owner, original.dataEpoch(),
                    malformed, NaverMapSaveIntegrationTest.deadline())).isInstanceOf(IllegalArgumentException.class);
            var raw = new ReadNaverExtractionSourceUseCase.Source(fixture.job, 1, legacy.resultDigest(),
                    legacy.expiresAt(), legacy.dataEpoch(), payload, true);
            ReadNaverExtractionSourceUseCase sourceReader = (owner, epoch, job, revision, deadline) -> raw;
            var previousAuthority = flow.sourceAuthority.get();
            flow.sourceAuthority.set(new NeutralProofAuthority.Source(URL, raw.resultDigest(), raw.expiresAt(), previousAuthority.entries()));
            var projected = fixture.durable.projectTikTok(flow.owner, fixture.job, 1, raw.resultDigest(), raw.expiresAt(),
                    raw.dataEpoch(), payload, NaverMapSaveIntegrationTest.deadline());
            var proof = flow.proofs.composeTikTok(new NaverSelectionProofUseCase.Command(flow.owner,
                    new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT, fixture.job, 1),
                    URL, null, projected.saveProof(), List.of(), List.of(new NaverSelectionProofUseCase.Input(
                            fixture.id, "pc-1", "AUTO", null, null)), NaverMapSaveIntegrationTest.deadline()));
            var service = new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc), flow.proofs, flow.access, flow.identities,
                    sourceReader, fixture.durable, fixture.authority,
                    com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
            var compared = service.compare(new SaveNaverPlaceBatchUseCase.Comparison(flow.owner, URL, proof.saveProof(),
                    fixture.ids, List.of(), NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2, true));
            assertThat(compared.schemaVersion()).isEqualTo("saved-place-source-information-comparison.tiktok.v1");
            var item = compared.items().getFirst();
            assertThat(item.incomingInformation()).isNull();
            var selected = List.of(new SaveNaverPlaceBatchUseCase.Selection(item.candidateId(), null,
                    new SourceInformationChoice(item.expectedCardId(), item.expectedRevision(), SourceInformationChoice.Decision.AUTO)));
            String key = UUID.randomUUID().toString();
            var command = new SaveNaverPlaceBatchUseCase.Command(flow.owner, URL, proof.saveProof(), key, selected,
                    NaverMapSaveIntegrationTest.deadline(), ContractRevision.NEUTRAL_V2, false, true);
            var saved = service.save(command);
            assertThat(saved.schemaVersion()).isEqualTo("saved-place-card-batch.v4");
            assertThat(service.save(command)).isEqualTo(saved);
            assertThat(fixture.lockCalls).hasValue(1);
            assertThatThrownBy(() -> service.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner, URL, proof.saveProof(),
                    key, selected, NaverMapSaveIntegrationTest.deadline()))).isInstanceOfSatisfying(
                        SaveNaverMapPlaceUseCase.Rejected.class, error -> assertThat(error.code())
                            .isEqualTo(SaveNaverMapPlaceUseCase.Code.PLACE_CONTRACT_REQUIRED));
            assertThat(db.admin.sql("select response_schema_version from pinpop.saved_place_card_batch_requests")
                    .query(String.class).single()).isEqualTo("saved-place-card-batch.tiktok.v1");
            UUID card = saved.items().getFirst().cardId();
            assertThat(db.admin.sql("""
                    select source.source_event_key from pinpop.user_place_card_sources link
                    join pinpop.user_sources source on source.id=link.source_id and source.user_id=link.user_id
                    where link.card_id=:card and link.source_context_snapshot_id is null and source.platform='TIKTOK'
                    """).param("card", card).query(String.class).single()).isEqualTo("TIKTOK:12345");
        }
    }

    @Test void legacyReaderHidesSelectedTikTokDescriptionAndCannotOverwriteIt() throws Exception {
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
                    update pinpop.user_sources set platform='TIKTOK',resolved_content_type='VIDEO',
                        normalized_url=:url,source_event_key='TIKTOK:12345'
                    where id=(select selected_source_information_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("card", card).update();
            });
            var legacy = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            assertThat(legacy.sourceInformation()).isNull();
            assertThat(legacy.detail().sources().count()).isOne();
            var opted = flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), true).orElseThrow();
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
            assertThat(flow.reader.detail(flow.owner, card, NaverMapSaveIntegrationTest.deadline(), true)
                    .orElseThrow().sourceInformation()).isEqualTo(opted.sourceInformation());
        }
    }

    @Test void coursePreservesActiveStopAndNegotiatesRepresentativeSource() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var db = NaverMapSaveIntegrationTest.database;
            var cards = NaverNeutralLibraryIntegrationTest.saveThree(flow);
            var preview = "https://p16-common-sign.tiktokcdn.com/preview?signature=1";
            db.admin.sql("""
                    update pinpop.user_sources
                    set platform='TIKTOK', resolved_content_type='VIDEO', normalized_url=:url, source_event_key='TIKTOK:12345',
                        data_epoch=null, neutral_place_id=null, preview_url=:preview,
                        preview_observed_at=date_trunc('second',now()),retention_class='PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1'
                    where id=(select representative_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("preview", preview).param("card", cards.getFirst()).update();
            var mvc = NaverNeutralCourseIntegrationTest.mvc(flow);
            var created = NaverNeutralCourseIntegrationTest.ok(mvc, flow,
                    NaverNeutralCourseIntegrationTest.create("틱톡 코스", List.of(cards.getFirst()), UUID.randomUUID().toString()), 201);
            String path = "/api/v1/saved-place-courses/" + created.required("result").required("courseId").asString();
            var legacy = NaverNeutralCourseIntegrationTest.ok(mvc, flow, MockMvcRequestBuilders.get(path), 200);
            var stop = legacy.required("stops").get(0);
            assertThat(stop.required("cardId").asString()).isEqualTo(cards.getFirst().toString());
            assertThat(stop.required("availability").asString()).isEqualTo("ACTIVE");
            assertThat(stop.required("place").required("thumbnail").isNull()).isTrue();
            assertThat(stop.required("place").has("primarySource")).isFalse();
            var opted = NaverNeutralCourseIntegrationTest.request(mvc, flow, MockMvcRequestBuilders.get(path)
                    .header("X-PinPop-Source-Contract","tiktok-v1"),true);
            assertThat(opted.getStatus()).as(opted.getContentAsString()).isEqualTo(200);
            assertThat(opted.getHeaders("X-PinPop-Source-Contract")).containsExactly("tiktok-v1");
            var json = JsonMapper.builder().build().readTree(opted.getContentAsByteArray());
            assertThat(json.required("schemaVersion").asString()).isEqualTo("saved-place-course.tiktok.v1");
            var place = json.required("stops").get(0).required("place");
            assertThat(place.required("primarySource").required("url").asString()).isEqualTo(URL);
            assertThat(place.required("thumbnail").required("url").asString()).isEqualTo(preview);
            var list = NaverNeutralCourseIntegrationTest.ok(mvc, flow, MockMvcRequestBuilders.get("/api/v1/saved-place-courses")
                    .header("X-PinPop-Source-Contract","tiktok-v1"),200);
            assertThat(list.required("items").get(0).required("representativeSource").required("url").asString()).isEqualTo(URL);
        }
    }

    @Test void courseListPreviewCarriesLeadingActiveStopsOnlyWhenOptedIn() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var db = NaverMapSaveIntegrationTest.database;
            var cards = NaverNeutralLibraryIntegrationTest.saveThree(flow);
            var mvc = NaverNeutralCourseIntegrationTest.mvc(flow);
            NaverNeutralCourseIntegrationTest.ok(mvc, flow,
                    NaverNeutralCourseIntegrationTest.create("미리보기 코스", cards, UUID.randomUUID().toString()), 201);
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now() where id=:card")
                    .param("card", cards.getFirst()).update();
            var opted = NaverNeutralCourseIntegrationTest.request(mvc, flow, MockMvcRequestBuilders.get("/api/v1/saved-place-courses")
                    .header("X-PinPop-Source-Contract", "tiktok-v1").header("X-PinPop-Course-List-Projection", "list-preview-v1"), true);
            assertThat(opted.getStatus()).as(opted.getContentAsString()).isEqualTo(200);
            assertThat(opted.getHeaders("X-PinPop-Course-List-Projection")).containsExactly("list-preview-v1");
            var row = JsonMapper.builder().build().readTree(opted.getContentAsByteArray()).required("items").get(0);
            var preview = row.required("previewStops");
            assertThat(preview.size()).isEqualTo(2);
            assertThat(preview.get(0).required("ordinal").asInt()).isEqualTo(1);
            assertThat(preview.get(0).required("cardId").asString()).isEqualTo(cards.get(1).toString());
            assertThat(preview.get(1).required("ordinal").asInt()).isEqualTo(2);
            assertThat(preview.get(1).required("cardId").asString()).isEqualTo(cards.get(2).toString());
            var plain = NaverNeutralCourseIntegrationTest.request(mvc, flow, MockMvcRequestBuilders.get("/api/v1/saved-place-courses")
                    .header("X-PinPop-Source-Contract", "tiktok-v1"), true);
            assertThat(plain.getHeader("X-PinPop-Course-List-Projection")).isNull();
            assertThat(JsonMapper.builder().build().readTree(plain.getContentAsByteArray()).required("items").get(0).has("previewStops")).isFalse();
            assertThat(NaverNeutralCourseIntegrationTest.request(mvc, flow, MockMvcRequestBuilders.get("/api/v1/saved-place-courses")
                    .header("X-PinPop-Source-Contract", "tiktok-v1").header("X-PinPop-Course-List-Projection", "list-preview-v2"), true).getStatus()).isEqualTo(400);
            var missingSource = NaverNeutralCourseIntegrationTest.request(mvc, flow, MockMvcRequestBuilders.get("/api/v1/saved-place-courses")
                    .header("X-PinPop-Course-List-Projection", "list-preview-v1"), true);
            assertThat(missingSource.getStatus()).isEqualTo(409);
            assertThat(missingSource.getHeader("X-PinPop-Course-List-Projection")).isNull();
        }
    }

    @Test void filtersTikTokOnlyBeforeCountsWhileBindingEachCursorToItsOwnProjection() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var cards = NaverNeutralLibraryIntegrationTest.saveThree(flow);
            var db = NaverMapSaveIntegrationTest.database;
            UUID tiktokCard = cards.getFirst();
            assertThat(db.admin.sql("""
                    update pinpop.user_sources source
                    set platform='TIKTOK', resolved_content_type='VIDEO', normalized_url=:url,
                        source_event_key='TIKTOK:12345', data_epoch=null, neutral_place_id=null
                    where source.id=(select representative_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("card", tiktokCard).update()).isEqualTo(1);
            var reader = NaverNeutralLibraryIntegrationTest.reader(flow);
            long deadline = NaverMapSaveIntegrationTest.deadline();
            var detail = flow.reader.detail(flow.owner, tiktokCard, deadline, true).orElseThrow();
            assertThat(detail.detail().sources().items()).singleElement().isInstanceOf(NeutralSavedPlaceDetail.TikTokSource.class);
            assertThat(flow.reader.detail(flow.owner, tiktokCard, deadline)).isEmpty();
            for (String family : List.of("CARD_LIST_V1", "CARD_LIST_V2", "LIBRARY_UX")) {
                var legacy = reader.read(query(flow.owner, family, false, 1, null), NaverMapSaveIntegrationTest.deadline());
                var opted = reader.read(query(flow.owner, family, true, 1, null), NaverMapSaveIntegrationTest.deadline());
                assertThat(legacy.counts().total()).isEqualTo(2);
                assertThat(legacy.library().activeTotal()).isEqualTo(2);
                assertThat(opted.counts().total()).isEqualTo(3);
                assertThat(opted.library().activeTotal()).isEqualTo(3);
                assertThat(legacy.page().nextCursor()).isNotNull();
                assertThat(opted.page().nextCursor()).isNotNull();
                var complete = reader.read(query(flow.owner, family, true, 20, null), NaverMapSaveIntegrationTest.deadline());
                assertThat(complete.schemaVersion()).isEqualTo("saved-place-library.tiktok.v1");
                assertThat(complete.items()).filteredOn(item -> item.cardId().equals(tiktokCard)).singleElement()
                        .satisfies(item -> assertThat(item.primarySource())
                                .isEqualTo(new ReadNeutralLibraryUseCase.SourceSummary("TIKTOK", URL)));
                assertThatThrownBy(() -> reader.read(query(flow.owner, family, true, 1, legacy.page().nextCursor()),
                        NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
                assertThatThrownBy(() -> reader.read(query(flow.owner, family, false, 1, opted.page().nextCursor()),
                        NaverMapSaveIntegrationTest.deadline())).isInstanceOf(ReadNeutralLibraryUseCase.InvalidCursor.class);
            }
        }
    }

    @Test void venueFilterRespectsTheTikTokSelectorBeforeCounts() throws Exception {
        try (var flow = new NaverMapSaveIntegrationTest.Flow()) {
            var cards = NaverNeutralLibraryIntegrationTest.saveCategories(flow, List.of(
                    List.of("동쪽 호텔", "숙박>호텔"), List.of("서쪽 호텔", "숙박>관광호텔"),
                    List.of("전망대", "여행,명소>전망대")));
            var db = NaverMapSaveIntegrationTest.database;
            var tiktokCard = cards.getFirst();
            db.admin.sql("""
                    update pinpop.user_sources source
                    set platform='TIKTOK', resolved_content_type='VIDEO', normalized_url=:url,
                        source_event_key='TIKTOK:12345', data_epoch=null, neutral_place_id=null
                    where source.id=(select representative_source_id from pinpop.user_place_cards where id=:card)
                    """).param("url", URL).param("card", tiktokCard).update();
            var reader = NaverNeutralLibraryIntegrationTest.reader(flow);
            var legacy = reader.read(hotelQuery(flow.owner, false), NaverMapSaveIntegrationTest.deadline());
            var opted = reader.read(hotelQuery(flow.owner, true), NaverMapSaveIntegrationTest.deadline());
            assertThat(legacy.counts().total()).isEqualTo(1);
            assertThat(legacy.items()).extracting(ReadNeutralLibraryUseCase.Item::cardId).containsExactly(cards.get(1));
            assertThat(opted.counts().total()).isEqualTo(2);
            assertThat(opted.query().category()).isEqualTo("HOTEL");
            assertThat(opted.items()).filteredOn(item -> item.cardId().equals(tiktokCard)).singleElement()
                    .satisfies(item -> assertThat(item.primarySource()).isEqualTo(new ReadNeutralLibraryUseCase.SourceSummary("TIKTOK", URL)));
        }
    }

    private static ReadNeutralLibraryUseCase.Query hotelQuery(UUID owner, boolean tiktok) {
        return new ReadNeutralLibraryUseCase.Query(owner, "LIBRARY_UX", null, "HOTEL", "ALL", "RECENT", false,
                20, null, true, true, null, "neutral-v2", false, tiktok);
    }

    private static ReadNeutralLibraryUseCase.Query query(UUID owner, String family, boolean tiktok, int limit, String cursor) {
        return new ReadNeutralLibraryUseCase.Query(owner, family, null, "ALL", "ALL", "RECENT", false, limit,
                cursor, true, true, null, "neutral-v2", false, tiktok);
    }
}
