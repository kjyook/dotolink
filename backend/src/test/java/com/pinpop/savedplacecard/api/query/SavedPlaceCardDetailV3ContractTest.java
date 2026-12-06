package com.pinpop.savedplacecard.api.query;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.query.*;
import com.pinpop.savedplacecard.application.service.query.SavedPlaceCardDetailV3QueryService;
import com.pinpop.savedplacecard.bootstrap.query.TransactionTemplateSavedPlaceCardReadTransaction;
import com.pinpop.savedplacecard.domain.*;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV2QueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardDetailV3QueryAdapter;
import com.pinpop.savedplacecard.infrastructure.query.JdbcSavedPlaceCardQueryAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

class SavedPlaceCardDetailV3ContractTest {
    @Test void persistedCaptionLineBreakCompletesOwnerReadProjectionAndV3Serialization() throws Exception {
        UUID owner = UUID.fromString("00000000-0000-4000-8000-000000000301");
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000302");
        UUID place = UUID.fromString("00000000-0000-4000-8000-000000000303");
        UUID snapshot = UUID.fromString("00000000-0000-4000-8000-000000000304");
        UUID card = UUID.fromString("00000000-0000-4000-8000-000000000305");
        UUID source = UUID.fromString("00000000-0000-4000-8000-000000000306");
        UUID context = UUID.fromString("00000000-0000-4000-8000-000000000307");
        String hours = "평일 12:00 - 21:00\n화요일 휴무";
        try (var postgres = new PostgreSQLContainer("postgres:18.4-trixie")
                .withDatabaseName("pinpop").withUsername("pinpop_migrator")) {
            postgres.start();
            var data = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            try (var connection = data.getConnection(); var paths = Files.list(Path.of("../infra/postgresql/sql"))) {
                for (var path : paths.filter(p -> p.getFileName().toString().matches("V(?:[1-9]|1[0-5])__.*\\.sql"))
                        .sorted(Comparator.comparingInt(p -> Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1)))).toList())
                    try (var statement = connection.createStatement()) { statement.execute(Files.readString(path)); }
            }
            var jdbc = JdbcClient.create(data);
            var writes = new TransactionTemplate(new JdbcTransactionManager(data));
            writes.executeWithoutResult(status -> {
                jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())")
                        .param("id", owner).update();
                jdbc.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values (:id,'ACTIVE',now(),now())")
                        .param("id", other).update();
                jdbc.sql("set constraints all deferred").update();
                jdbc.sql("""
                    insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at)
                    values (:id,'KAKAO','301',:snapshot,now(),now())
                    """).param("id", place).param("snapshot", snapshot).update();
                jdbc.sql("""
                    insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,
                      observation_digest,recorded_at,place_name,category_name,category_group_code,category_group_name,
                      phone,address_name,road_address_name,longitude,latitude,place_url)
                    values (:id,:place,date_trunc('second',now()) - interval '1 second',1,decode(repeat('00',32),'hex'),now(),'이지지커피','카페','CE7','카페',
                      null,'대구 중구 동덕로 84-7','대구 중구 동덕로 84-7',128.1,35.8,'https://place.map.kakao.com/301')
                    """).param("id", snapshot).param("place", place).update();
                jdbc.sql("""
                    insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type)
                    values (:id,:owner,'INSTAGRAM','https://www.instagram.com/p/Caption301/','POST')
                    """).param("id", source).param("owner", owner).update();
                jdbc.sql("""
                    insert into pinpop.user_place_cards(id,user_id,provider_place_fk,storage_state,representative_source_id,
                      saved_at,last_saved_at,updated_at,revision)
                    values (:id,:owner,:place,'ACTIVE',:source,now(),now(),now(),1)
                    """).param("id", card).param("owner", owner).param("place", place).param("source", source).update();
                jdbc.sql("""
                    insert into pinpop.source_context_snapshots(id,source_content_sha256,extraction_contract_sha256,
                      extraction_output_sha256,schema_version,model_id,profile_version,policy_version,prompt_sha256,
                      schema_sha256,mapper_contract_version,context_extraction,collection_context,source_presentation,
                      shared_place_claims,recorded_at)
                    values (:id,decode(repeat('01',32),'hex'),decode(repeat('02',32),'hex'),decode(repeat('03',32),'hex'),
                      'source-context-snapshot.v1','fixture','fixture-v1','fixture-v1',decode(repeat('04',32),'hex'),
                      decode(repeat('05',32),'hex'),'fixture-v1',
                      '{"status":"SUCCEEDED","reasonCode":null,"retryable":false,"warningCodes":[],"counts":{"rawPlaceItemCount":1,"namedPlaceCount":1,"duplicatePlaceCount":0,"evidenceMismatchFieldCount":0}}'::jsonb,
                      '{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
                      '{"status":"NOT_STATED","title":{"value":null,"evidenceRefs":[]},"tags":[]}'::jsonb,
                      '[]'::jsonb,now())
                    """).param("id", context).update();
                jdbc.sql("""
                    insert into pinpop.source_place_contexts(source_context_snapshot_id,place_context_id,place_ordinal,
                      identity_context,place_context)
                    values (:id,'pc-1',1,
                      '{"placeName":{"value":"이지지커피","evidenceRef":{"channel":"CAPTION","startCodePoint":0,"endCodePoint":1},"warningCodes":[]},"branchHint":{"value":null,"evidenceRef":null,"warningCodes":[]},"regionHint":{"value":null,"evidenceRef":null,"warningCodes":[]},"addressHint":{"value":null,"evidenceRef":null,"warningCodes":[]},"contextHint":{"value":null,"evidenceRef":null,"warningCodes":[]}}'::jsonb,
                      jsonb_build_object('status','NOT_STATED_FOR_PLACE','summary',null,'keywords',jsonb_build_array(),
                        'mentionedItems',jsonb_build_array(),'businessHours',jsonb_build_array(jsonb_build_object(
                          'text',:hours,'evidenceRef',jsonb_build_object('channel','CAPTION','startCodePoint',0,'endCodePoint',1)))))
                    """).param("id", context).param("hours", hours).update();
                jdbc.sql("""
                    insert into pinpop.user_place_card_sources(card_id,source_id,user_id,provider_place_fk,
                      provider_snapshot_id,linked_at,source_context_snapshot_id,source_place_context_id)
                    values (:card,:source,:owner,:place,:snapshot,now(),:context,'pc-1')
                    """).param("card", card).param("source", source).param("owner", owner)
                        .param("place", place).param("snapshot", snapshot).param("context", context).update();
            });
            var inherited = new JdbcSavedPlaceCardDetailV2QueryAdapter(jdbc, new JdbcSavedPlaceCardQueryAdapter(jdbc));
            var repository = new JdbcSavedPlaceCardDetailV3QueryAdapter(jdbc, inherited);
            var read = new TransactionTemplate(new JdbcTransactionManager(data));
            read.setReadOnly(true);
            read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            read.setTimeout(2);
            var service = new SavedPlaceCardDetailV3QueryService(repository,
                    new TransactionTemplateSavedPlaceCardReadTransaction(read));
            assertThat(service.get(other, card)).isEmpty();
            var response = SavedPlaceCardDetailV3HttpResponses.detail(service.get(owner, card).orElseThrow());
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(SavedPlaceCardQueryJson.mapper().readTree(response.getBody())
                    .at("/detail/sourceContexts/0/businessHours/0/text").asString()).isEqualTo(hours);
            assertThat(response.getHeaders().getCacheControl()).contains("private", "no-store");
        }
    }
    @Test void kakaoDetailPreservesCaptionLineBreaksAndReturnsSuccess() {
        var inherited = SavedPlaceCardQueryContractTest.detail();
        UUID source = inherited.sources().items().getFirst().id();
        String hours = "평일 12:00 - 21:00\n화요일 휴무";
        var context = new SavedPlaceCardDetailV2.SourceContext(source, "pc-1",
                "AVAILABLE", "카페 소개", List.of(), List.of(),
                List.of(new SavedPlaceCardDetailV2.CaptionBusinessHours(hours)));
        var detail = new SavedPlaceCardDetailV2(inherited, List.of(context), List.of(), null);

        var response = SavedPlaceCardDetailV3HttpResponses.detail(
                new SavedPlaceCardDetailV3.Kakao(detail, null));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(SavedPlaceCardQueryJson.mapper().readTree(response.getBody())
                .at("/detail/sourceContexts/0/businessHours/0/text").asString()).isEqualTo(hours);
        assertThat(response.getHeaders().getCacheControl()).contains("private", "no-store");
    }

    @Test void providerPayloadIsUnchangedAndSelectionIsIndependentOfHistory() {
        var original = new SavedPlaceCardDetailV2(SavedPlaceCardQueryContractTest.detail(), List.of(), List.of(), null);
        var selected = new SavedPlaceCardDetailV3.Information("https://www.instagram.com/p/NewSelected/", "선택한 설명", List.of("작업"));
        var response = SavedPlaceCardDetailV3HttpResponses.detail(new SavedPlaceCardDetailV3.Kakao(original, selected));
        var mapper = SavedPlaceCardQueryJson.mapper();
        var root = mapper.readTree(response.getBody());
        assertThat(root.size()).isEqualTo(4);
        assertThat(root.get("origin").asString()).isEqualTo("KAKAO_VERIFIED");
        assertThat(root.get("detail")).isEqualTo(mapper.readTree(SavedPlaceCardDetailV2HttpResponses.detail(original).getBody()));
        assertThat(root.at("/sourceInformation/sourceUrl").asString()).isEqualTo(selected.sourceUrl());
        assertThat(response.getHeaders().getCacheControl()).contains("private", "no-store");
    }
    @Test void personalHasOnlyPersonalNamespacesAndExactSavedCardShape() {
        var card = SavedPlaceCardQueryContractTest.detail().card();
        var personal = new SavedPlaceCardDetailV3.Personal(card, "https://www.instagram.com/p/PrivatePlace/",
                new SavedPlaceCardDetailV3.Place( "사용자 이름", "주소 직접 확인", "128.000000000000000", "35.000000000000000", "장소 메모\n두 번째 줄"), card.savedAt());
        var response = SavedPlaceCardDetailV3HttpResponses.detail(personal);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        var root = SavedPlaceCardQueryJson.mapper().readTree(response.getBody());
        assertThat(root.size()).isEqualTo(4); assertThat(root.get("sourceInformation").isNull()).isTrue();
        assertThat(root.get("detail").size()).isEqualTo(4);
        assertThat(root.at("/detail/place").size()).isEqualTo(6);
        assertThat(root.at("/detail/privateNote").asString()).isEqualTo("장소 메모\n두 번째 줄");
        assertThat(root.at("/detail/source").size()).isEqualTo(2);
        assertThat(root.at("/detail/card/revision").asLong()).isEqualTo(card.revision());
        assertThat(new String(response.getBody(), java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("provider", "sourceContext", "enrichment", "draftId");
    }
    @Test void rejectsMalformedPathAndResolvesOwnerBeforeReadingRequest() {
        var request = mock(jakarta.servlet.http.HttpServletRequest.class);
        @SuppressWarnings("unchecked") ObjectProvider<GetSavedPlaceCardDetailV3UseCase> useCases = mock(ObjectProvider.class);
        var controller = new SavedPlaceCardDetailV3Controller(useCases, authentication -> null);
        assertThat(controller.detail(request, null).getStatusCode().value()).isEqualTo(503);
        verifyNoInteractions(request, useCases);
        for (String path : List.of("/api/v2/saved-place-card-details/not-uuid", "/api/v2/saved-place-card-details/00000000-0000-4000-8000-000000000210/extra"))
            assertThat(SavedPlaceCardQueryRequestDecoder.detailV3(new MockHttpServletRequest("GET", path))).isInstanceOf(SavedPlaceCardQueryRequestDecoder.DetailRejected.class);
    }
}
