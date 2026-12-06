package com.pinpop.placeenrichment.infrastructure.persistence;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCallObservation.Stage;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.AttemptReason;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real runtime-role CAS and immutable reservations, never a configured service DB. */
class DescriptionCallLedgerIntegrationTest {
    private static DisposableNaverDatabase database;
    private static JdbcClient admin;
    private static JdbcPlaceEnrichmentPersistenceAdapter persistence;
    private static TransactionTemplate writes;
    private static final AtomicInteger serial = new AtomicInteger(280100);
    @BeforeAll static void start() throws Exception {
        database = new DisposableNaverDatabase(); database.migrate(28); database.provision(); admin = database.admin;
        persistence = new JdbcPlaceEnrichmentPersistenceAdapter(JdbcClient.create(database.runtime));
        writes = new TransactionTemplate(new JdbcTransactionManager(database.runtime));
    }
    @AfterAll static void stop() { if (database != null) database.close(); }

    @Test void oldNullPolicyKeepsItsLedgerAndCannotUseTheWritingSlot() {
        var lease = create(false);
        assertThat(lease.job().descriptionPolicyVersion()).isNull();
        assertThat(reserve(lease, Stage.MODEL_DESCRIPTION).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
        // Preserve the historical DB counter semantics; the legacy coordinator still owns 6/9 per admission.
        for (int i = 0; i < 15; i++) assertThat(reserve(lease, Stage.MODEL_WEB).ordinal()).isEqualTo(i);
        assertThat(reserve(lease, Stage.MODEL_WEB).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
        assertThat(persistence.find(lease.job().id(), false).orElseThrow().providerCallCount()).isEqualTo(15);
    }
    @ParameterizedTest
    @ValueSource(ints = {0, 1100})
    void unknownDescriptionStaysConsumedAcrossRedeliveryAndGeneralSlotsRemainIndependent(int delayMillis) {
        var first = create(true);
        assertThat(reserve(first, Stage.MODEL_DESCRIPTION).ordinal()).isZero();
        assertThat(writes.<Boolean>execute(s -> persistence.markRetryPending(new RetryPending(first.job().id(), first.job().processingFence(),
            first.job().processingToken(), AttemptReason.PROVIDER_TIMEOUT, 60)))).isTrue();
        assertThat(writes.<Boolean>execute(s -> persistence.markRetryPublished(first.job().id(), first.job().processingFence()))).isTrue();
        // Both timestamps describe the same retry. One transaction keeps them equal across second boundaries.
        new TransactionTemplate(new JdbcTransactionManager(database.migrator)).executeWithoutResult(status -> {
            admin.sql("update pinpop.place_enrichment_attempts set retry_not_before=date_trunc('second',transaction_timestamp()) where job_id=:job")
                .param("job", first.job().id()).update();
            if (delayMillis > 0) {
                admin.sql("select pg_sleep(:delay)").param("delay", delayMillis / 1000.0)
                    .query((row, number) -> 1).single();
            }
            admin.sql("update pinpop.place_enrichment_jobs set next_attempt_at=date_trunc('second',transaction_timestamp()) where id=:job")
                .param("job", first.job().id()).update();
        });
        assertThat(admin.sql("""
            select a.retry_not_before is not null and j.next_attempt_at is not null
                and a.retry_not_before=j.next_attempt_at
            from pinpop.place_enrichment_attempts a join pinpop.place_enrichment_jobs j on j.id=a.job_id
            where j.id=:job
            """).param("job", first.job().id()).query(Boolean.class).single()).isTrue();
        var second = writes.execute(s -> persistence.claimDue(first.job().id(), UUID.randomUUID(), UUID.randomUUID()).orElseThrow());
        assertThat(second.job().processingFence()).isGreaterThan(first.job().processingFence());
        assertThat(second.job().descriptionPolicyVersion()).isEqualTo("map-first-description.v1");
        assertThat(second.job().providerCallCount()).isOne();
        assertThat(reserve(second, Stage.MODEL_DESCRIPTION).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
        for (int i = 0; i < 6; i++) assertThat(reserve(second, Stage.TAVILY_MAP).status()).isEqualTo(CallReservationStatus.RESERVED);
        assertThat(reserve(second, Stage.TAVILY_MAP).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
        for (int i = 0; i < 9; i++) assertThat(reserve(second, Stage.MODEL_WEB).status()).isEqualTo(CallReservationStatus.RESERVED);
        assertThat(reserve(second, Stage.MODEL_WEB).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
        assertThat(persistence.find(first.job().id(), false).orElseThrow().providerCallCount()).isEqualTo(16);
        assertThat(admin.sql("select provider_call_observations->0->>'outcome' from pinpop.place_enrichment_jobs where id=:job")
            .param("job", first.job().id()).query(String.class).single()).isEqualTo("UNKNOWN");
        assertThat(writes.<Boolean>execute(s -> persistence.completeMapFirstCall(first.job().id(), first.job().processingFence(),
            first.job().processingToken(), 0, new MapFirstCallObservation(Stage.MODEL_DESCRIPTION, MapFirstCallObservation.Outcome.SUCCEEDED,
                1, 1, null, 1L, 1L, 2L, null)))).isFalse();
    }
    @Test void generalBudgetCannotConsumeReservedDescriptionSlotAndLostFenceCannotReserve() {
        var lease = create(true);
        for (int i = 0; i < 6; i++) assertThat(reserve(lease, Stage.TAVILY_MAP).status()).isEqualTo(CallReservationStatus.RESERVED);
        for (int i = 0; i < 9; i++) assertThat(reserve(lease, Stage.MODEL_MAP).status()).isEqualTo(CallReservationStatus.RESERVED);
        assertThat(reserve(lease, Stage.MODEL_WEB).status()).isEqualTo(CallReservationStatus.CALL_LIMIT);
        assertThat(reserve(lease, Stage.MODEL_DESCRIPTION).ordinal()).isEqualTo(15);
        assertThat(writes.execute(s -> persistence.reserveMapFirstCall(lease.job().id(), lease.job().processingFence(), UUID.randomUUID(), Stage.MODEL_DESCRIPTION)).status())
            .isEqualTo(CallReservationStatus.FENCE_LOST);
        assertThatThrownBy(() -> writes.executeWithoutResult(s -> JdbcClient.create(database.runtime)
            .sql("update pinpop.place_enrichment_jobs set description_policy_version=null where id=:job").param("job", lease.job().id()).update()))
            .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    private static CallReservation reserve(AttemptLease lease, Stage stage) {
        return writes.execute(s -> persistence.reserveMapFirstCall(lease.job().id(), lease.job().processingFence(), lease.job().processingToken(), stage));
    }
    private static AttemptLease create(boolean description) {
        UUID place = UUID.randomUUID(), snapshot = UUID.randomUUID(), job = UUID.randomUUID();
        String external = Integer.toString(serial.incrementAndGet());
        var tx = new TransactionTemplate(new JdbcTransactionManager(database.migrator));
        tx.executeWithoutResult(s -> {
            admin.sql("insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at) values(:id,'KAKAO',:external,:snapshot,date_trunc('second',now()),date_trunc('second',now()))")
                .param("id", place).param("external", external).param("snapshot", snapshot).update();
            admin.sql("insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,observation_digest,recorded_at,place_name,longitude,latitude,place_url) values(:id,:place,date_trunc('second',now()),1,decode(repeat('00',32),'hex'),date_trunc('second',now()),'합성 카페',127,37,:url)")
                .param("id", snapshot).param("place", place).param("url", "https://place.map.kakao.com/" + external).update();
        });
        writes.execute(s -> persistence.schedule(new ScheduleCommand(place, job, UUID.randomUUID(), 2, description ? "map-first-description.v1" : null)));
        return writes.execute(s -> persistence.claimDue(job, UUID.randomUUID(), UUID.randomUUID()).orElseThrow());
    }
}
