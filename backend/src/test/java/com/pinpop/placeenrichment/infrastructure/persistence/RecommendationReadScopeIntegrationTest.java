package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Proof;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore;
import com.pinpop.placeenrichment.application.service.query.SharedQueryInputPolicy;
import com.pinpop.placeenrichment.application.service.recommendation.SharedRecommendationService;
import com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings;
import com.pinpop.placeenrichment.bootstrap.neutral.SharedRecommendationApiAdapter;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.service.SharedPlaceInputService;
import com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore;
import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.service.*;
import com.pinpop.recommendation.bootstrap.RecommendationTransactionsAdapter;
import com.pinpop.recommendation.domain.Vector768;
import com.pinpop.recommendation.infrastructure.RecommendationJsonSelection;
import com.pinpop.recommendation.infrastructure.persistence.JdbcRecommendationStore;
import com.pinpop.savedplacecard.application.service.recommendation.ReadDayRecommendationPlacesService;
import com.pinpop.savedplacecard.bootstrap.recommendation.DayRecommendationSourceAdapter;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcDayRecommendationPlaces;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.sql.Connection;
import java.sql.SQLException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import static com.pinpop.recommendation.application.port.in.RecommendationUseCase.Scope.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RecommendationReadScopeIntegrationTest {
    private static final Clock CLOCK = Clock.systemUTC();
    private static final Instant USED_AT = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS);
    private static final String REGION = "서울특별시 성동구";
    private static final String ADDRESS = REGION + " 합성로 1";
    private static final String QUERY = "합성 카페 추천";
    private static final RecommendationSourcePermissions LEGACY = new RecommendationSourcePermissions(List.of());
    private static final List<Float> EMBEDDING = Collections.nCopies(768, 0.1f);
    private static final Vector768 VECTOR = Vector768.from(EMBEDDING);
    private final NeutralEnrichmentDatabaseFixture db = new NeutralEnrichmentDatabaseFixture(MapVisitPostgresFixture.vectorImage());
    private final SharedEnrichmentJsonCodec json = new SharedEnrichmentJsonCodec();
    private final List<SharedEnrichmentSourceProfile> profiles = List.of(
            SharedEnrichmentPolicyTest.shared(Source.NAVER_PUBLIC_HTML), SharedEnrichmentPolicyTest.shared(Source.TAVILY_WEB));
    private final SharedUsePolicy policy = new SharedUsePolicy(
            new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED, false, null,
                    profiles.getFirst().information().retentionLimit()), profiles);
    private final List<String> statements = new ArrayList<>();
    private JdbcTransactionManager manager;
    private JdbcSharedEnrichmentStore seedStore;
    private JdbcRecommendationStore documents;
    private RecommendationPlacesService seedPlaces;
    private SharedRecommendationService service;
    private TransactionTemplate dayRead;
    private TransactionTemplate placesRead;
    private UUID epoch;

    @BeforeAll
    void start() throws Exception {
        db.start(48);
        epoch = db.admin.sql("select epoch from pinpop.place_runtime_state where singleton").query(UUID.class).single();
        seedStore = new JdbcSharedEnrichmentStore(db.admin);
        seedPlaces = new RecommendationPlacesService(new JdbcRecommendationStore(db.admin), CLOCK);
        var runtime = ((JdbcTransactionManager) db.tx.getTransactionManager()).getDataSource();
        var dataSource = new AbstractDataSource() {
            @Override public Connection getConnection() throws SQLException {
                return countStatements(runtime.getConnection());
            }
            @Override public Connection getConnection(String username, String password) throws SQLException {
                throw new UnsupportedOperationException();
            }
        };
        var jdbc = JdbcClient.create(dataSource);
        manager = new JdbcTransactionManager(dataSource);
        placesRead = read(2);
        dayRead = read(3);
        documents = new JdbcRecommendationStore(jdbc);
        var places = new RecommendationPlacesService(documents, CLOCK);
        var shared = new JdbcSharedEnrichmentStore(jdbc).withReadDataSource(dataSource);
        var policies = new JdbcSharedUsePolicyState(jdbc, manager);
        var environment = new MockEnvironment().withProperty("pinpop.shared-place-enrichment.enabled", "true")
                .withProperty("pinpop.shared-place-enrichment.policy", json.writePolicy(policy));
        var settings = new SharedEnrichmentSettings(environment, policies);
        var inputs = new SharedPlaceInputService(new JdbcSharedPlaceInputStore(jdbc),
                new SharedQueryInputPolicy(settings, false, policies), CLOCK);
        var retention = new RecommendationRetentionUseCase() {
            @Override public List<MaintainRecommendationPlacesUseCase.Current> page(UUID after, int limit) {
                return places.publicRepairs(after, limit);
            }
            @Override public List<MaintainRecommendationPlacesUseCase.Current> savedPage(UUID owner, UUID after, int limit) {
                return places.savedPublicDocuments(owner, after, limit);
            }
            @Override public Set<UUID> retainedSources() { return documents.retainedSources(); }
            @Override public boolean remove(UUID id, MaintainRecommendationPlacesUseCase.ExpectedCurrent expected) {
                return places.remove(id, expected);
            }
        };
        service = new SharedRecommendationService(new JdbcSharedRecommendationStore(jdbc, shared), shared,
                settings, inputs, places, null, retention, policies, CLOCK);
    }

    @BeforeEach
    void reset() {
        db.admin.sql("truncate pinpop.recommendation_places, pinpop.shared_place_enrichment_roots cascade").update();
        db.admin.sql("""
                update pinpop.shared_place_enrichment_policy_state
                set active_policy=cast(:policy as jsonb), active_digest=:digest, input_revoked_before=null
                where singleton
                """).param("policy", json.writePolicy(policy)).param("digest", policy.digest()).update();
    }

    @AfterAll void stop() { db.close(); }

    @Test
    void unrelatedDocumentsDoNotAddQueriesToMyPlacesAndDayInterpretationRunsForAnEmptyLibrary() {
        var owned = seed(0, 2, false);
        var saved = db.seed(epoch);
        link(saved, owned.getFirst());
        link(db.seed(epoch, saved.scope().ownerId()), owned.getFirst());
        var removed = db.seed(epoch, saved.scope().ownerId());
        link(removed, owned.getLast());
        remove(removed);
        link(db.seed(epoch), owned.getLast());
        var empty = emptyOwner();
        seed(2, 100, false);
        var emptyCounts = assertMyScope(empty, Set.of());
        var savedCounts = assertMyScope(saved.scope().ownerId(), Set.of(owned.getFirst().id()));
        seed(102, 1_300, false);
        assertThat(assertMyScope(empty, Set.of())).isEqualTo(emptyCounts);
        assertThat(assertMyScope(saved.scope().ownerId(), Set.of(owned.getFirst().id()))).isEqualTo(savedCounts);

        var placesCalls = mock(RecommendationCalls.class);
        var places = placesApi(placesCalls);
        assertThat(places.recommend(placeRequest(empty, MY_PLACES)).status()).isEqualTo("EMPTY");
        verifyNoInteractions(placesCalls);

        var session = daySession();
        var day = dayApi(session);
        assertThat(day.recommend(dayRequest(empty, MY_PLACES, false)).items()).isEmpty();
        verify(session).interpret(eq(QUERY), anyString());
        verify(session, never()).search(anyString());
    }

    @Test
    void sameBatchUsesTheSameNumberOfQueriesAndFullScopeIncludesTheLastPage() {
        seed(0, 1, false);
        statements.clear();
        assertThat(eligible(Optional.empty())).hasSize(1);
        var one = counts();
        seed(1, 7, true);
        statements.clear();
        assertThat(eligible(Optional.empty())).hasSize(8);
        assertThat(counts()).isEqualTo(one);
        assertThat(one).isEqualTo(new Reads(1, 1, 1, 1, 1));

        seed(8, 15, false);
        statements.clear();
        var full = eligible(Optional.empty());
        assertThat(full).hasSize(23);
        assertThat(counts()).isEqualTo(new Reads(2, 2, 2, 2, 1));
        var last = db.admin.sql("""
                select place_id, naver_public_place_id, name from pinpop.recommendation_places
                order by place_id desc limit 1
                """).query((row, ignored) -> new Document(row.getObject(1,UUID.class), row.getObject(2,UUID.class),
                row.getString(3))).single();
        vectorize(last);
        var owner = emptyOwner();
        var session = daySession();
        selectFirstDayCandidate(session, () -> {});
        assertThat(dayApi(session).recommend(dayRequest(owner, ALL_PLACES, false)).items())
                .extracting(DayRecommendationUseCase.Item::publicPlaceId).containsExactly(last.publicId());
        assertThat(dayApi(session).recommend(dayRequest(owner, MY_PLACES, true)).items())
                .extracting(DayRecommendationUseCase.Item::publicPlaceId).containsExactly(last.publicId());
        var calls = placesCalls(last, () -> {});
        assertThat(placesApi(calls).recommend(placeRequest(owner, ALL_PLACES)).items())
                .extracting(RecommendationUseCase.Item::placeId).containsExactly(last.id());
    }

    @Test
    void savedCardRemovedDuringV1GenerationIsExcludedOnReturn() {
        var document = seed(0, 1, false).getFirst();
        vectorize(document);
        var card = db.seed(epoch);
        link(card, document);
        var calls = placesCalls(document, () -> remove(card));
        assertThat(placesApi(calls).recommend(placeRequest(card.scope().ownerId(), MY_PLACES)).status()).isEqualTo("EMPTY");
        verify(calls).open(eq(card.scope().ownerId()), anyLong());
    }

    @Test
    void eachContributorIsCheckedAndV2UsesFreshPolicyAfterGeneration() {
        var document = seed(0, 1, true).getFirst();
        vectorize(document);
        updateUse(Source.TAVILY_WEB, "display_until=clock_timestamp()-interval '1 second'");
        assertThat(eligible(Optional.empty())).isEmpty();
        updateUse(Source.TAVILY_WEB, "display_until=null");
        assertThat(eligible(Optional.empty())).containsOnlyKeys(document.id());

        var owner = emptyOwner();
        var session = daySession();
        selectFirstDayCandidate(session, () -> {
            db.adminTx.executeWithoutResult(ignored -> {
                boolean lock = db.admin.sql("select pg_try_advisory_xact_lock(hashtextextended('pinpop.shared-policy.v1',0))")
                        .query(Boolean.class).single();
                assertThat(lock).isTrue();
                db.admin.sql("""
                        update pinpop.shared_place_enrichment_policy_state
                        set input_revoked_before=date_trunc('second',clock_timestamp()) where singleton
                        """).update();
            });
        });
        statements.clear();
        var result = dayApi(session).recommend(dayRequest(owner, ALL_PLACES, false));
        assertThat(result.items()).isEmpty();
        verify(session).generate(any());
        assertThat(counts().policy()).isEqualTo(2);
        assertThat(counts().source()).isEqualTo(2);
    }

    private Reads assertMyScope(UUID owner, Set<UUID> expected) {
        statements.clear();
        assertThat(eligible(Optional.of(owner))).containsOnlyKeys(expected);
        var reads = counts();
        assertThat(reads).isEqualTo(expected.isEmpty() ? new Reads(1, 0, 0, 0, 1) : new Reads(1, 1, 1, 1, 1));
        return reads;
    }

    private Map<UUID,Proof> eligible(Optional<UUID> owner) {
        try (var lease = service.beginRead()) {
            return placesRead.execute(ignored -> service.eligible(owner));
        }
    }

    private TransactionTemplate read(int seconds) {
        var tx = new TransactionTemplate(manager);
        tx.setReadOnly(true);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setTimeout(seconds);
        return tx;
    }

    private SharedRecommendationApiAdapter placesApi(RecommendationCalls calls) {
        var core = new RecommendPlacesService(documents, new RecommendationTransactionsAdapter(manager), calls,
                new RecommendationJsonSelection(), LEGACY, CLOCK);
        var transactions = new NeutralEnrichmentTransactions() {
            @Override public <T> T read(Supplier<T> work) { return placesRead.execute(ignored -> work.get()); }
            @Override public <T> T write(Supplier<T> work) { throw new UnsupportedOperationException(); }
        };
        return new SharedRecommendationApiAdapter(core, core, service, LEGACY, transactions);
    }

    private DayRecommendationSourceAdapter dayApi(DayRecommendationCalls.Session session) {
        var dataSource = manager.getDataSource();
        var access = new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(new JdbcTemplate(dataSource)), () -> true, CLOCK);
        var places = new ReadDayRecommendationPlacesService(new JdbcDayRecommendationPlaces(JdbcClient.create(dataSource)), access, CLOCK);
        var core = new RecommendDayService(documents, new RecommendationTransactionsAdapter(manager),
                (owner, dataEpoch, deadline) -> session, CLOCK);
        return new DayRecommendationSourceAdapter(core, places, service, LEGACY, dayRead);
    }

    private DayRecommendationCalls.Session daySession() {
        var session = mock(DayRecommendationCalls.Session.class);
        when(session.interpret(eq(QUERY), anyString())).thenAnswer(ignored -> {
            assertOutsideRead();
            return new DayRecommendationCalls.Interpretation("PLACE", REGION, null, null, List.of(), List.of());
        });
        when(session.embed(anyList())).thenReturn(new EmbeddingPort.Result(List.of(VECTOR), null));
        return session;
    }

    private void selectFirstDayCandidate(DayRecommendationCalls.Session session, Runnable duringGeneration) {
        when(session.generate(any())).thenAnswer(invocation -> {
            assertOutsideRead();
            var generation = invocation.getArgument(0, DayRecommendationCalls.Generation.class);
            assertThat(generation.candidates()).hasSize(1);
            duringGeneration.run();
            return List.of(new DayRecommendationCalls.Selection(generation.candidates().getFirst().candidateId(),
                    "합성 장소", null, null));
        });
    }

    private RecommendationCalls placesCalls(Document document, Runnable duringGeneration) {
        var calls = mock(RecommendationCalls.class);
        var session = mock(RecommendationCalls.Session.class);
        when(calls.open(any(), anyLong())).thenReturn(session);
        when(session.embed(anyList(), any())).thenReturn(new EmbeddingPort.Result(List.of(VECTOR), null));
        when(session.generate(anyString(), anyString(), anyString(), anyList(), any())).thenAnswer(invocation -> {
            assertOutsideRead();
            List<RecommendationCalls.Candidate> candidates = invocation.getArgument(3);
            assertThat(candidates).extracting(RecommendationCalls.Candidate::placeId).containsExactly(document.id());
            duringGeneration.run();
            return """
                    {"items":[{"placeId":"%s","reason":"합성 장소"}]}
                    """.formatted(document.id());
        });
        return calls;
    }

    private static void assertOutsideRead() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(TransactionSynchronizationManager.hasResource(JdbcSharedEnrichmentStore.POLICY_READ_GUARD)).isFalse();
    }

    private RecommendationUseCase.Request placeRequest(UUID owner, RecommendationUseCase.Scope scope) {
        return new RecommendationUseCase.Request(owner, scope, RecommendationUseCase.Mode.PLACE, QUERY, REGION, "CAFE", deadline());
    }

    private DayRecommendationUseCase.Request dayRequest(UUID owner, RecommendationUseCase.Scope scope, boolean external) {
        return new DayRecommendationUseCase.Request(owner, scope, QUERY, REGION, null, null, null, external,
                "PLACE", List.of(), List.of(), deadline());
    }

    private static long deadline() { return System.nanoTime() + Duration.ofSeconds(15).toNanos(); }

    private record Document(UUID id, UUID publicId, String name) { }

    private List<Document> seed(int start, int count, boolean mixed) {
        return db.adminTx.execute(ignored -> {
            var rows = new ArrayList<Document>();
            for (int i = start; i < start + count; i++) rows.add(seedDocument(i, mixed));
            return rows;
        });
    }

    private Document seedDocument(int index, boolean mixed) {
        var tuple = new NaverPublicPlaceIdentity.Tuple("합성 카페 " + index, NaverPublicPlaceIdentity.AddressKind.ROAD, ADDRESS);
        var rights = NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL, List.of("name", "roadAddress"));
        var pin = new ReadSharedPlaceInputUseCase.QueryRights(policy.digest(), USED_AT, null, null);
        var input = new ReadSharedPlaceInputUseCase.Input(tuple.publicId().value(), tuple.digest(), tuple.title(),
                tuple.fullAddress(), tuple.addressKind().name(), rights, pin);
        var root = seedStore.createRoot(epoch, input);
        var job = seedStore.schedule(root, profiles, NeutralEnrichmentDatabaseFixture.pins().budget());
        UUID snapshotId = UUID.randomUUID();
        var permissions = new ArrayList<MaintainRecommendationPlacesUseCase.Permission>();
        permissions.add(contributor(root, job, snapshotId, profiles.getFirst(), !mixed));
        if (mixed) permissions.add(contributor(root, job, snapshotId, profiles.getLast(), true));
        var update = seedPlaces.accept(new MaintainRecommendationPlacesUseCase.Input("NAVER", input.publicPlaceId(), null, null, null,
                input.name(), input.address(), "CAFE", mixed ? "조용한 실내" : null, List.of("카페"),
                USED_AT, snapshotId, "PARTIAL", snapshotId, permissions, null), null);
        return new Document(update.placeId(), input.publicPlaceId(), input.name());
    }

    private MaintainRecommendationPlacesUseCase.Permission contributor(SharedEnrichmentStore.Root root,
            SharedEnrichmentStore.Job job, UUID snapshot, SharedEnrichmentSourceProfile profile, boolean keyword) {
        UUID use = UUID.randomUUID();
        db.admin.sql("""
                insert into pinpop.shared_place_enrichment_source_uses
                    (id,job_id,source,profile_id,revision_digest,source_profile,fields,purpose,used_at)
                values (:id,:job,:source,:profile,:revision,cast(:profiles as jsonb)->0,
                    cast(:fields as text[]),'GRAPH',:usedAt)
                """).param("id", use).param("job", job.id()).param("source", profile.source().name())
                .param("profile", profile.profileId()).param("revision", profile.revisionDigest())
                .param("profiles", json.writeProfiles(List.of(profile)))
                .param("fields", keyword ? "{keywords}" : "{introduction}").param("usedAt", USED_AT.atOffset(ZoneOffset.UTC)).update();
        var metadata = Map.of("kind", "shared-recommendation-v1", "epoch", epoch.toString(), "sourceUse", use.toString(),
                "root", root.id().toString(), "incarnation", root.incarnation().toString(), "snapshot", snapshot.toString(),
                "generation", Long.toString(job.generation()));
        var fields = new MaintainRecommendationPlacesUseCase.FieldUse(!keyword, keyword ? List.of("카페") : List.of());
        return new MaintainRecommendationPlacesUseCase.Permission(profile.source().name(), profile.profileId(),
                profile.revisionDigest(), null, fields, metadata);
    }

    private void vectorize(Document document) {
        var current = seedPlaces.current(document.publicId()).orElseThrow();
        assertThat(seedPlaces.storeVector(document.id(), current.inputHash(), EMBEDDING)).isTrue();
    }

    private void updateUse(Source source, String assignment) {
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set " + assignment + " where source=:source")
                .param("source", source.name()).update();
    }

    private UUID emptyOwner() {
        UUID owner = UUID.randomUUID();
        db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())")
                .param("id", owner).update();
        return owner;
    }

    private void link(NeutralEnrichmentDatabaseFixture.Seed card, Document document) {
        db.admin.sql("insert into pinpop.recommendation_card_links(card_id,user_id,place_id) values(:card,:owner,:place)")
                .param("card", card.card()).param("owner", card.scope().ownerId()).param("place", document.id()).update();
    }

    private void remove(NeutralEnrichmentDatabaseFixture.Seed card) {
        db.admin.sql("""
                update pinpop.user_place_cards set storage_state='REMOVED', removed_at=now(), is_favorite=false
                where id=:id
                """).param("id", card.card()).update();
    }

    private Connection countStatements(Connection connection) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName()) && args[0] instanceof String sql) {
                        statements.add(sql.strip());
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                });
    }

    private record Reads(long documents, long source, long roots, long inputs, long policy) { }

    private Reads counts() {
        return new Reads(count("select * from pinpop.recommendation_places", "select p.* from pinpop.recommendation_places"),
                count("from pinpop.shared_place_enrichment_source_uses u"), count("select * from pinpop.shared_place_enrichment_roots"),
                count("select public_place_id,input_rights"), count("select active_revision,active_policy"));
    }

    private long count(String... q) {
        return statements.stream().filter(sql -> Arrays.stream(q).anyMatch(sql::contains)).count();
    }
}
