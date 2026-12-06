package com.pinpop.extractionjob.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;
import org.junit.jupiter.api.Test;

class ExtractionJobResultServiceTest {

	private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
	private static final UUID JOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
	private static final UUID SNAPSHOT = UUID.fromString("00000000-0000-4000-8000-000000000003");

	private final ExtractionJobResultStore store = mock(ExtractionJobResultStore.class);
	private final ProjectAsyncPlaceResultUseCase projections = mock(ProjectAsyncPlaceResultUseCase.class);
	private final IssueAsyncPlaceSaveProofUseCase proofs = mock(IssueAsyncPlaceSaveProofUseCase.class);
	private final ExtractionJobResultService service = new ExtractionJobResultService(
			this.store, this.projections, this.proofs);

	@Test
	void permanentProjectionMismatchIsNonRetryableAndDoesNotIssueAProof() {
		when(this.store.load(OWNER, JOB)).thenReturn(stored());
		when(this.projections.project(any())).thenReturn(new ProjectAsyncPlaceResultUseCase.Invalid());

		assertThat(this.service.read(OWNER, JOB)).isEqualTo(
				new ExtractionJobResultUseCase.Rejected(
						ExtractionJobResultUseCase.Reason.RESULT_PROJECTION_INVALID));
		verifyNoInteractions(this.proofs);
	}

	@Test
	void permanentStoredProjectionCorruptionDoesNotProjectOrIssueAProof() {
		when(this.store.load(OWNER, JOB)).thenReturn(new ExtractionJobResultStore.Rejected(
				ExtractionJobResultStore.Reason.RESULT_PROJECTION_INVALID));

		assertThat(this.service.read(OWNER, JOB)).isEqualTo(
				new ExtractionJobResultUseCase.Rejected(
						ExtractionJobResultUseCase.Reason.RESULT_PROJECTION_INVALID));
		verifyNoInteractions(this.projections, this.proofs);
	}

	@Test
	void temporaryProjectionFailureRemainsRetryableAndDoesNotIssueAProof() {
		when(this.store.load(OWNER, JOB)).thenReturn(stored());
		when(this.projections.project(any())).thenReturn(
				new ProjectAsyncPlaceResultUseCase.TemporarilyUnavailable());

		assertThat(this.service.read(OWNER, JOB)).isEqualTo(
				new ExtractionJobResultUseCase.Rejected(
						ExtractionJobResultUseCase.Reason.INTERNAL_RETRYABLE));
		verifyNoInteractions(this.proofs);
	}

    @Test void naverResultReadersKeepExplicitVersionAndNeverFallbackAcrossPayloads() {
        var epoch=UUID.randomUUID();var now=Instant.now();var jobs=mock(com.pinpop.extractionjob.application.port.out.ExtractionJobStore.class);
        var authority=mock(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.class);
        var naver=mock(com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.class);
        when(authority.currentEpoch(OWNER,false)).thenReturn(epoch);
        var row=new com.pinpop.extractionjob.domain.ExtractionJobRecord(JOB,OWNER,com.pinpop.extractionjob.domain.ExtractionJobStatus.READY,3,2,now.minusSeconds(10),now.plusSeconds(890),now.plusSeconds(86390),now.plusSeconds(172790),now.minusSeconds(1),null,1,null,null,false,com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1,epoch,false,null);
        when(jobs.findNaver(OWNER,epoch,JOB)).thenReturn(java.util.Optional.of(row));
        var expiry=now.plusSeconds(600);byte[] payload={1};
        var data=new ExtractionJobWorkerStore.NaverData(epoch,payload,1,false,List.of(new ExtractionJobWorkerStore.Right("NAVER_LOCAL","fixture","a".repeat(64),List.of("name"),expiry,expiry)));
        var loaded=new ExtractionJobResultStore.StoredNaver(JOB,1,new byte[32],expiry,epoch,data,null);
        when(store.loadV3(OWNER,JOB,epoch)).thenReturn(loaded);
        var projection=new com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase.Projected(java.util.Map.of(),"synthetic-proof",expiry);
        when(naver.project(org.mockito.ArgumentMatchers.eq(OWNER),org.mockito.ArgumentMatchers.eq(JOB),org.mockito.ArgumentMatchers.eq(1L),any(),org.mockito.ArgumentMatchers.eq(expiry),org.mockito.ArgumentMatchers.eq(epoch),any(),org.mockito.ArgumentMatchers.anyLong())).thenReturn(projection);
        when(naver.projectLegacy(org.mockito.ArgumentMatchers.eq(OWNER),org.mockito.ArgumentMatchers.eq(JOB),org.mockito.ArgumentMatchers.eq(1L),any(),org.mockito.ArgumentMatchers.eq(expiry),org.mockito.ArgumentMatchers.eq(epoch),any(),org.mockito.ArgumentMatchers.anyLong())).thenReturn(projection);
        var reader=new ExtractionJobResultService(store).withNaver(naver,authority,jobs);
        when(naver.supportsCurrent(any())).thenReturn(false);
        assertThat(((ExtractionJobResultUseCase.NaverFound)reader.readV3(OWNER,JOB,"neutral-v1")).schemaVersion()).isEqualTo("extraction-job-selection.v3");
        assertThat(reader.readV3(OWNER,JOB,"neutral-v2")).isEqualTo(new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.RESULT_PROFILE_UNSUPPORTED));
        org.mockito.Mockito.verify(naver,org.mockito.Mockito.never()).project(any(),any(),org.mockito.ArgumentMatchers.anyLong(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyLong());
        when(naver.supportsCurrent(any())).thenReturn(true);
        assertThat(reader.readV3(OWNER,JOB,"neutral-v1")).isEqualTo(new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.PLACE_CONTRACT_REQUIRED));
        assertThat(((ExtractionJobResultUseCase.NaverFound)reader.readV3(OWNER,JOB,"neutral-v2")).schemaVersion()).isEqualTo("extraction-job-selection.v4");
        org.mockito.Mockito.verify(naver,org.mockito.Mockito.times(1)).projectLegacy(any(),any(),org.mockito.ArgumentMatchers.anyLong(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyLong());
        org.mockito.Mockito.clearInvocations(store,jobs,authority,naver);
        assertThat(reader.readV3(OWNER,JOB,null)).isEqualTo(new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.PLACE_CONTRACT_REQUIRED));
        verifyNoInteractions(store,jobs,authority,naver);
    }
	private static ExtractionJobResultStore.Stored stored() {
		byte[] digest = new byte[32];
		var candidate = new ExtractionJobWorkerStore.Candidate(
				"pc-1:kakao:123", "KAKAO", "123", "A카페", null, null, null, null,
				"서울 성동구", null, new BigDecimal("127.055"), new BigDecimal("37.544"),
				"https://place.map.kakao.com/123", 1, "VERIFIED");
		var selection = new ExtractionJobWorkerStore.Selection(
				new ExtractionJobWorkerStore.Source(
						"INSTAGRAM", "https://www.instagram.com/p/FIXTURE/", "POST", null),
				List.of(new ExtractionJobWorkerStore.Place(
						"pc-1", "A카페", "CANDIDATES", List.of(candidate))));
		var identity = new ExtractionJobWorkerStore.SnapshotIdentity(
				SNAPSHOT, digest, digest, digest, Instant.parse("2026-09-18T00:00:00Z"));
		return new ExtractionJobResultStore.Stored(
				JOB, 2, digest, Instant.parse("2026-09-19T00:00:00Z"), selection, identity);
	}
}
