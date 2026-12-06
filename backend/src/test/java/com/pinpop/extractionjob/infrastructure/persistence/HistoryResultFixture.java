package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.NaverData;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Right;
import com.pinpop.extractionjob.domain.ExtractionEnvelopeAad;
import com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.Durable;
import com.pinpop.placeresolution.application.port.in.NaverPlaceSelection;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4.Recovery;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/** Publishes a synthetic quote-free example using the actual result envelope and digest contract. */
public final class HistoryResultFixture {
    private HistoryResultFixture() { }

    public static void insertEmpty(JdbcClient admin, ExtractionDataCipher cipher,
            NeutralPlaceAccessUseCase access, UUID owner, UUID epoch, UUID job, String canonicalUrl,
            String title, String thumbnail) throws Exception {
        var json = JsonMapper.builder().build();
        var time = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        var binding = access.bind(owner, epoch, NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, List.of("name"));
        var rights = List.of(new Right(binding.source().name(), binding.rightsProfileId(), binding.rightsProfileDigest(),
                binding.effectiveFieldAllowlist(), binding.validUntil(), binding.retentionDeadline()));
        byte[] bindings = json.writeValueAsBytes(rights);
        UUID rightsId = UUID.randomUUID();
        admin.sql("""
                insert into pinpop.place_observation_rights
                    (id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at)
                values (:id,:owner,:epoch,:digest,cast(:bindings as jsonb),:valid,:retention,:time)
                """).param("id", rightsId).param("owner", owner).param("epoch", epoch)
                .param("digest", MessageDigest.getInstance("SHA-256").digest(bindings))
                .param("bindings", new String(bindings, java.nio.charset.StandardCharsets.UTF_8))
                .param("valid", OffsetDateTime.ofInstant(binding.validUntil(), java.time.ZoneOffset.UTC))
                .param("retention", OffsetDateTime.ofInstant(binding.retentionDeadline(), java.time.ZoneOffset.UTC))
                .param("time", time).update();
        var preview = new VerifiedPlaceSaveHandoff.PreviewObservation(thumbnail, time.toEpochSecond(),
                "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
        var selectionSource = new PreparedAsyncPlaceCandidateResolution.Source(
                "INSTAGRAM", canonicalUrl, "POST", thumbnail, title, List.of());
        var selection = new NaverPlaceSelection(selectionSource, List.of(), new Recovery("NO_CANDIDATE_FOUND", "SEARCH"), null);
        var source = new VerifiedPlaceSaveHandoff.Source(canonicalUrl, "INSTAGRAM", "POST", preview);
        var durable = new Durable(epoch, selection, source, List.of(), List.of(binding), null);
        byte[] payload = RecoveryJson.encode(durable, 262144);
        var envelope = new NaverResultEnvelopeCodec.Envelope("extraction-job-result-envelope.naver.v2", "NAVER_V1",
                new NaverData(epoch, payload, 0, false, rights), null, null, null, time.toInstant());
        byte[] serialized = json.writeValueAsBytes(envelope);
        byte[] digest = NaverResultEnvelopeCodec.digest(serialized);
        var encrypted = cipher.encrypt(serialized, ExtractionEnvelopeAad.naverResult(owner, job, 1, digest, null, epoch));
        admin.sql("""
                insert into pinpop.extraction_job_results
                    (job_id,owner_id,result_revision,result_digest,result_key_id,result_nonce,result_ciphertext,
                     original_observed_at,expires_at,created_at,result_profile,data_epoch,neutral_rights_id)
                select id,owner_id,1,:digest,:key,:nonce,:cipher,:observed,expires_at,:observed,'NAVER_V1',data_epoch,:rights
                from pinpop.extraction_jobs where id=:job
                """).param("job", job).param("digest", digest).param("key", encrypted.keyId())
                .param("nonce", encrypted.nonce()).param("cipher", encrypted.ciphertext()).param("observed", time)
                .param("rights", rightsId).update();
    }
}
