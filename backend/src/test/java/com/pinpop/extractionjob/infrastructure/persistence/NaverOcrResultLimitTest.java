package com.pinpop.extractionjob.infrastructure.persistence;

import java.time.*;
import java.security.SecureRandom;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV3;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import tools.jackson.databind.json.JsonMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.service.NaverCandidateFactory;
import com.pinpop.placeresolution.application.service.proof.*;
import static com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.*;
import static com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate.*;
import static com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.*;

class NaverOcrResultLimitTest {
    static final UUID EPOCH = UUID.randomUUID();
    static final Instant AT = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    static final String DIGEST = "a".repeat(64);
    static final String URL = "https://www.instagram.com/p/ABCDE/";
    static final PlaceCandidateResolutionResponseV4.Recovery NONE = PlaceCandidateResolutionResponseV4.Recovery.NONE;
    static final NaverCandidateAuthorityUseCase.Decision NEW =
        new NaverCandidateAuthorityUseCase.Decision(IdentitySelection.NEW, null, null, 0, List.of(), DIGEST);
    static final FloorUnitMatch FLOOR = new FloorUnitMatch(Match.NOT_CONSTRAINED, Match.NOT_CONSTRAINED);
    static final NullableStringField ABSENT = new NullableStringField(null, null, List.of());
    static final QualityPlaceSelection.Field EMPTY = new QualityPlaceSelection.Field(null, List.of());
    static final VerifiedPlaceSaveHandoff.SourceContextReference SNAPSHOT =
        new VerifiedPlaceSaveHandoff.SourceContextReference(UUID.randomUUID(), new byte[32], new byte[32], new byte[32]);
    static final NeutralPlaceAccessUseCase.Binding RIGHT = new NeutralPlaceAccessUseCase.Binding(
        NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, "profile", DIGEST,
        List.of("categoryPolicyVersion","identityKey","libraryCategory","lotAddress","name","observationDigest","providerCategoryRaw","rewardKey","roadAddress","selectionBinding","websiteUrl"),
        AT.plusSeconds(3600),AT.plusSeconds(3600));
    static final NeutralPlaceAccessUseCase.Binding CAPTION_RIGHT = new NeutralPlaceAccessUseCase.Binding(
            RIGHT.source(),RIGHT.rightsProfileId(),RIGHT.rightsProfileDigest(),
            RIGHT.effectiveFieldAllowlist().stream().filter(field -> !List.of("websiteUrl","providerCategoryRaw").contains(field)).toList(),
            RIGHT.validUntil(),RIGHT.retentionDeadline());
    static final NaverDurableSourceUseCase SERVICE = new NaverDurableSourceService(null, () -> null, Clock.systemUTC());

    static NaverPlaceCandidateResolutionResponse.Lookup lookup(int entry, int count, int bytes, List<NaverSelectionProofUseCase.Observed> observations) {
        List<NaverPlaceCandidate> candidates = new ArrayList<>();
        String name = "가게" + entry;
        for (int i = 0; i < count; i++) {
            String road = "서울 중구 세종대로 " + (entry * 5 + i);
            String lot = "서울 중구 태평로 " + (entry * 5 + i);
            String category = bytes == 0 ? null : "음식점>" + "c".repeat(bytes);
            String website = bytes == 0 ? null : "https://example.test/" + "w".repeat(1950);
            var place = new PlaceDiscovery.Place(name,road,lot,category,null,website,null,null);
            var observation = NaverCandidateFactory.observation(place, EvidenceKind.NAVER_LOCAL, AT);
            String candidateId = "candidate-" + entry + "-" + i;
            String entryId = "pc-" + entry;
            candidates.add(NaverCandidateFactory.candidate(candidateId,entryId,observation,Match.MATCHED,FLOOR,NEW,"profile",EPOCH));
            observations.add(new NaverSelectionProofUseCase.Observed(candidateId,entryId,observation,Match.MATCHED,FLOOR,IdentitySelection.NEW,
                null,null,0,DIGEST,List.of(bytes == 0 ? CAPTION_RIGHT : RIGHT)));
        }
        var status = count == 1 ? NaverPlaceLookup.Status.SINGLE_CANDIDATE : NaverPlaceLookup.Status.AMBIGUOUS;
        return new NaverPlaceCandidateResolutionResponse.Lookup(status,null,List.of(),false,count,count,0,"korean-admin-region-v2",
            new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,0),true,candidates,null);
    }

    static Prepared prepared(int ocrCount, int bytes) {
        return prepared(ocrCount, bytes, SNAPSHOT);
    }

    static Prepared prepared(int ocrCount, int bytes, VerifiedPlaceSaveHandoff.SourceContextReference snapshot) {
        String name = "가게1";
        var named = new NullableStringField(name, new Evidence(EvidenceChannel.CAPTION,name,0,name.length()), List.of());
        List<NaverSelectionProofUseCase.Observed> observations = new ArrayList<>();
        var base = new NaverPlaceCandidateResolutionResponse.Place("pc-1",named,ABSENT,ABSENT,ABSENT,ABSENT,null,RegionStatus.MISSING,
            lookup(1,1,0,observations),"NAMED",NONE,null);
        var projection = new SourceProjection(new VerifiedPlaceSaveHandoff.Source(URL,"INSTAGRAM","POST",null),null,
            List.of(base),"SUCCEEDED","READY",null,false,List.of(),NONE,null);
        List<NaverPlaceSelection.Entry> ocr = new ArrayList<>();
        for (int i = 2; i < 2+ocrCount; i++) {
            ocr.add(new NaverPlaceSelection.Entry("pc-"+i,new QualityPlaceSelection.Field("가게"+i,List.of()),EMPTY,EMPTY,EMPTY,EMPTY,
                null,RegionStatus.CANONICAL,lookup(i,5,bytes,observations),"NAMED",NONE,null));
        }
        return new Prepared(null,observations,snapshot,List.of(ocr.isEmpty() ? CAPTION_RIGHT : RIGHT),projection,ocr,
                ocr.isEmpty() ? null : List.of(CAPTION_RIGHT));
    }

    @Test void photoOverflowUsesTheOriginalCaptionAtBothEncodingBoundaries() {
        var original = SERVICE.encode(EPOCH, prepared(0, 0));
        var rawOverflow = SERVICE.encode(EPOCH, prepared(7, 800));
        assertThat(rawOverflow.payload()).isEqualTo(original.payload());
        assertThat(rawOverflow.candidateCount()).isEqualTo(1);
        assertThat(rawOverflow.captionFallback()).isNull();

        var outerOverflow = SERVICE.encode(EPOCH, prepared(5, 800));
        assertThat(outerOverflow.candidateCount()).isEqualTo(26);
        assertThat(outerOverflow.captionFallback()).isNotNull();
        assertThatThrownBy(() -> NaverResultEnvelopeCodec.encode(completion(outerOverflow), AT))
                .isInstanceOf(NaverResultEnvelopeCodec.TooLarge.class);
        var captionEnvelope = NaverResultEnvelopeCodec.encode(completion(outerOverflow.captionFallback()), AT);
        var decoded = NaverResultEnvelopeCodec.decode(captionEnvelope);
        assertThat(decoded.schemaVersion()).isEqualTo("extraction-job-result-envelope.naver.v2");
        assertThat(decoded.naver().payload()).isEqualTo(original.payload());
    }

    @Test void theFencedWorkerTransactionCommitsTheCaptionWhenTheOuterEnvelopeOverflows() throws Exception {
        try (var db = new MapVisitPostgresFixture(30);
                var cache = new JdbcSourceContextCacheAdapter(db.runtimeData)) {
            UUID owner = UUID.randomUUID();
            db.reset(owner);
            String caption = "가게1";
            String model = """
                    {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
                     "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
                     "sharedPlaceClaims":[],"places":[],"nonCandidateMentions":[]}
                    """;
            var mapped = new SourceContextMapperV3().validate(model, caption, new SourceContextProfileV3().extraction());
            var stored = (SourceContextCacheResult.Found) cache.insertOrRead(new SourceContextCacheWrite(
                    UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now()), 3000);
            var reference = new VerifiedPlaceSaveHandoff.SourceContextReference(stored.record().snapshotId(),
                    mapped.digests().sourceContentSha256(), mapped.digests().extractionContractSha256(), mapped.digests().extractionOutputSha256());
            var encoded = SERVICE.encode(EPOCH, prepared(5,800,reference));
            assertThatThrownBy(() -> NaverResultEnvelopeCodec.encode(completion(encoded),AT))
                    .isInstanceOf(NaverResultEnvelopeCodec.TooLarge.class);

            var authority = new NaverResultAuthority() {
                public UUID currentEpoch(UUID id, boolean producer) {
                    assertThat(id).isEqualTo(owner);
                    return EPOCH;
                }
                public void requireMetadata(UUID id, UUID epoch) {
                    assertThat(id).isEqualTo(owner);
                    assertThat(epoch).isEqualTo(EPOCH);
                }
                public void require(UUID id, UUID epoch, List<ExtractionJobWorkerStore.Right> rights, boolean producer) {
                    requireMetadata(id,epoch);
                    assertThat(rights).hasSize(1);
                }
            };
            byte[] key = new byte[32];
            Arrays.fill(key, (byte) 51);
            var cipher = new AesGcmExtractionDataCipher(Map.of("test",key),"test",new SecureRandom());
            var digests = new InMemoryExtractionDigestKeys(Map.of("test",key),"test");
            var jobs = new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,digests).withNaverAuthority(authority);
            UUID request = UUID.randomUUID();
            var operation = ExtractionJobOperation.HOST_CREATE;
            var profile = ExtractionResultProfile.NAVER_V1;
            var input = new ExtractionJobRequestDigests.CallerInput(owner,request,operation,null,URL,null,null,null,profile);
            var effective = new ExtractionJobRequestDigests.EffectiveInput(owner,request,operation,null,URL,null,null,null,null,profile);
            var accepted = (ExtractionJobStore.Accepted) jobs.admit(new ExtractionJobStore.AdmissionCommand(
                    owner,UUID.randomUUID(),request,operation,null,URL,URL,null,null,null,null,input,effective,Instant.now(),true,true,true));
            UUID job = accepted.job().jobId();
            var json = JsonMapper.builder().build();
            var store = new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,digests,json,true)
                    .withNaverAuthority(authority).withNaverBudget(() -> true);
            var lease = ((ExtractionJobWorkerStore.Execute)store.claim(job)).lease();
            assertThat(store.admitProviderDispatch(lease)).isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
            assertThat(store.complete(lease,completion(encoded))).isTrue();
            assertThat(jobs.findNaver(owner,EPOCH,job).orElseThrow().status().name()).isEqualTo("READY");
            var resultStore = new JdbcExtractionJobResultService(db.jdbc,cipher,json,true).withNaverAuthority(authority);
            var result = (ExtractionJobResultStore.StoredNaver) resultStore.loadV3(owner,job,EPOCH);
            assertThat(result.naver().payload()).isEqualTo(encoded.captionFallback().payload());
            assertThat(result.naver().candidateCount()).isEqualTo(1);
            assertThat(result.naver().rightsBindings().getFirst().effectiveFieldAllowlist()).doesNotContain("websiteUrl");
            assertThat(result.snapshotReference().snapshotId()).isEqualTo(reference.snapshotId());
            assertThat(db.count("extraction_job_results")).isOne();
        }
    }

    private static ExtractionJobWorkerStore.Completion completion(NaverDurableSourceUseCase.Encoded encoded) {
        var rights = encoded.rightsBindings().stream().map(binding -> new ExtractionJobWorkerStore.Right(
                binding.source().name(),binding.rightsProfileId(),binding.rightsProfileDigest(),binding.effectiveFieldAllowlist(),
                binding.validUntil(),binding.retentionDeadline())).toList();
        var data = new ExtractionJobWorkerStore.NaverData(EPOCH, encoded.payload(), encoded.candidateCount(), encoded.partial(), rights);
        var reference = encoded.snapshotReference();
        var snapshot = new ExtractionJobWorkerStore.SnapshotIdentity(reference.snapshotId(),
                reference.sourceContentSha256(), reference.extractionContractSha256(), reference.extractionOutputSha256(), AT);
        return new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,snapshot,null,data,null,
                encoded.autoSaveDecision().name(), encoded.captionFallback() == null ? null : completion(encoded.captionFallback()));
    }
}
