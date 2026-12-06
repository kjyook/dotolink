package com.pinpop.placeresolution.application.service.asyncselection;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionResolution;
import org.junit.jupiter.api.Test;

class AsyncPlaceResultProjectionServiceTest {

	private static final UUID SNAPSHOT_ID = UUID.fromString(
			"00000000-0000-4000-8000-000000000123");

	@Test
	void projectsPresentationAndProofMaterialWithoutTrustingTheDurableSelectionCopy() {
		byte[] sourceDigest = digest(1);
		byte[] contractDigest = digest(2);
		byte[] outputDigest = digest(3);
		var captured = new AtomicReference<AsyncSourceContextProjectionQuery>();
		var service = new AsyncPlaceResultProjectionService((query, budgetMillis) -> {
			captured.set(query);
			assertThat(budgetMillis).isEqualTo(750);
			return new AsyncSourceContextProjectionResolution.Resolved(
					SNAPSHOT_ID, "주말 카페 안내", List.of("카페", "성수"),
					Map.of("pc-1", "A카페"), "{\"schemaVersion\":\"source-context-snapshot.v1\"}");
		});
		var identity = new ProjectAsyncPlaceResultUseCase.SnapshotIdentity(
				SNAPSHOT_ID, sourceDigest, contractDigest, outputDigest,
				Instant.parse("2026-09-18T00:00:00Z"));
		Arrays.fill(sourceDigest, (byte) 9);
		Arrays.fill(contractDigest, (byte) 9);
		Arrays.fill(outputDigest, (byte) 9);

		var result = service.project(new ProjectAsyncPlaceResultUseCase.Command(
				selection("복제하면 안 되는 제목", List.of("복제 금지"), "A카페"), identity));

		var projected = (ProjectAsyncPlaceResultUseCase.Projected) result;
		assertThat(projected.selection().source().title()).isEqualTo("주말 카페 안내");
		assertThat(projected.selection().source().tags()).containsExactly("카페", "성수");
		assertThat(projected.snapshotReference().canonicalOutputJson())
				.isEqualTo("{\"schemaVersion\":\"source-context-snapshot.v1\"}");
		assertThat(projected.snapshotReference().providerSnapshotObservedAt())
				.isEqualTo(Instant.parse("2026-09-18T00:00:00Z"));
		assertThat(captured.get().placeContextIds()).containsExactly("pc-1");
		assertThat(captured.get().sourceContentSha256()).containsOnly((byte) 1);
		byte[] exposed = captured.get().sourceContentSha256();
		Arrays.fill(exposed, (byte) 7);
		assertThat(captured.get().sourceContentSha256()).containsOnly((byte) 1);
	}

	@Test
	void rejectsSnapshotOrPlaceIdentityMismatch() {
		var identity = new ProjectAsyncPlaceResultUseCase.SnapshotIdentity(
				SNAPSHOT_ID, digest(1), digest(2), digest(3), Instant.EPOCH);
		var wrongSnapshot = new AsyncPlaceResultProjectionService((query, budget) ->
				new AsyncSourceContextProjectionResolution.Resolved(
						UUID.randomUUID(), "제목", List.of(), Map.of("pc-1", "A카페"), "{}"));
		var wrongName = new AsyncPlaceResultProjectionService((query, budget) ->
				new AsyncSourceContextProjectionResolution.Resolved(
						SNAPSHOT_ID, "제목", List.of(), Map.of("pc-1", "다른 장소"), "{}"));
		var command = new ProjectAsyncPlaceResultUseCase.Command(
				selection("제목", List.of(), "A카페"), identity);

		assertThat(wrongSnapshot.project(command))
				.isInstanceOf(ProjectAsyncPlaceResultUseCase.Invalid.class);
		assertThat(wrongName.project(command))
				.isInstanceOf(ProjectAsyncPlaceResultUseCase.Invalid.class);
	}

	@Test
	void preservesTemporaryInfrastructureFailureAsRetryableProjectionState() {
		var service = new AsyncPlaceResultProjectionService((query, budget) ->
				new AsyncSourceContextProjectionResolution.TemporarilyUnavailable());
		var identity = new ProjectAsyncPlaceResultUseCase.SnapshotIdentity(
				SNAPSHOT_ID, digest(1), digest(2), digest(3), Instant.EPOCH);

		assertThat(service.project(new ProjectAsyncPlaceResultUseCase.Command(
				selection("제목", List.of(), "A카페"), identity)))
				.isInstanceOf(ProjectAsyncPlaceResultUseCase.TemporarilyUnavailable.class);
	}

	private static PreparedAsyncPlaceCandidateResolution.Selection selection(
			String title, List<String> tags, String captionPlaceName) {
		var source = new PreparedAsyncPlaceCandidateResolution.Source(
				"INSTAGRAM", "https://www.instagram.com/p/FIXTURE/", "POST",
				null, title, tags);
		var candidate = new PreparedAsyncPlaceCandidateResolution.Candidate(
				"pc-1:kakao:123", "KAKAO", "123", "A카페", null, null, null,
				null, "서울 성동구", null, new BigDecimal("127.055"),
				new BigDecimal("37.544"), "https://place.map.kakao.com/123", 1,
				"VERIFIED");
		return new PreparedAsyncPlaceCandidateResolution.Selection(source, List.of(
				new PreparedAsyncPlaceCandidateResolution.Place(
						"pc-1", captionPlaceName, "CANDIDATES", List.of(candidate))));
	}

	private static byte[] digest(int value) {
		byte[] digest = new byte[32];
		Arrays.fill(digest, (byte) value);
		return digest;
	}
}
