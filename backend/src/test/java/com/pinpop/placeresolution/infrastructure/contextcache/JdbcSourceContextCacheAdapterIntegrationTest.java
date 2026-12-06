package com.pinpop.placeresolution.infrastructure.contextcache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofCommand;
import com.pinpop.placeresolution.application.port.out.context.CaptionEvidenceRef;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionCounts;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.EvidenceChannel;
import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtractionResult;
import com.pinpop.placeresolution.application.port.out.context.SourceContextField;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionResolution;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofClaims;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofClaimsV2;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssueResult;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofService;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Service;
import com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer;
import com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV2;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

class JdbcSourceContextCacheAdapterIntegrationTest {

	private static final String CAPTION = "성수\n카페";

	private static PostgreSQLContainer postgres;

	private static DataSource dataSource;

	private static JdbcClient jdbc;

	private static JdbcSourceContextCacheAdapter cache;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop")
				.withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		dataSource = new DriverManagerDataSource(
				postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			for (String migration : List.of(
					"V1__initialize_pinpop_schema.sql",
					"V2__create_auth_session_lifecycle.sql",
					"V3__create_saved_place_card_persistence.sql",
					"V4__add_saved_place_card_query_indexes.sql",
					"V5__add_source_context_snapshot_cache.sql")) {
				ScriptUtils.executeSqlScript(connection, new FileSystemResource(
						Path.of("..", "infra", "postgresql", "sql", migration)));
			}
		}
		jdbc = JdbcClient.create(dataSource);
		cache = new JdbcSourceContextCacheAdapter(dataSource);
	}

	@AfterAll
	static void stopPostgresql() {
		if (cache != null) {
			cache.close();
		}
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void reset() {
		jdbc.sql("truncate pinpop.source_context_snapshots cascade").update();
	}

	@ParameterizedTest
	@ValueSource(ints = { 3, 4, 10 })
	void normalizedTitleSurvivesActualJdbcHitAndProofRoundtrip(int count) {
		List<String> quotes = IntStream.range(0, count).mapToObj(i -> "근거" + i).toList();
		String caption = "😀 " + String.join(" ", quotes) + "\nA카페";
		SourceContextProfileV2 profile = new SourceContextProfileV2();
		SourceContextExtractionResult mapped = new SourceContextMapperV2().validate(
				titleResponse(quotes.reversed()), caption, profile.extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(mapped.snapshot().sourcePresentation().title().evidenceRefs()).hasSize(3);
		SourceContextCacheWrite write = new SourceContextCacheWrite(
				UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
		assertThat(cache.find(write.key(), caption, 750)).isInstanceOf(SourceContextCacheResult.NotFound.class);
		SourceContextCacheResult.Found inserted = (SourceContextCacheResult.Found)
				cache.insertOrRead(write, 1_500);
		SourceContextCacheResult.Found hit = (SourceContextCacheResult.Found)
				cache.find(write.key(), caption, 750);

		assertThat(inserted.origin()).isEqualTo(SourceContextCacheResult.Origin.MISS_WON);
		assertThat(hit.origin()).isEqualTo(SourceContextCacheResult.Origin.HIT);
		assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
		assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
		assertThat(hit.record().digests().canonicalOutputJson()).doesNotContain("evidenceQuotes", caption);
		var stored = JsonMapper.builder().build().readTree(hit.record().digests().canonicalOutputJson());
		assertThat(stored.at("/sourcePresentation/title/evidenceRefs").size()).isEqualTo(3);
		assertThat(stored.get("schemaVersion").stringValue()).isEqualTo("source-context-snapshot.v1");

		PlaceSaveProofV2Service proof = proofService();
		PlaceSaveProofIssueResult.Issued issued = (PlaceSaveProofIssueResult.Issued)
				proof.issueV2(proofInput(hit.record().digests()));
		VerifiedPlaceSaveHandoff verified = (VerifiedPlaceSaveHandoff) proof.verify(
				new VerifyPlaceSaveProofCommand(issued.saveProof(), List.of("pc-1:kakao:123")));
		assertThat(verified.sourceContextReference().snapshotId()).isEqualTo(inserted.record().snapshotId());
		assertThat(verified.selectedCandidates()).hasSize(1);
		assertThat(verified.selectedCandidates().getFirst().captionPlaceName()).isEqualTo("A카페");
		assertThat(jdbc.sql("select count(*) from pinpop.source_context_snapshots")
				.query(Long.class).single()).isEqualTo(1);
	}

	@Test
	void asyncProjectionReadsTheExactImmutableSnapshotWithoutWritingCacheRows() {
		String caption = "😀 안내\nA카페";
		var mapped = new SourceContextMapperV2().validate(
				titleResponse(List.of("안내")), caption,
				new SourceContextProfileV2().extraction());
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption,
				mapped.snapshot(), mapped.digests(), Instant.now());
		var inserted = (SourceContextCacheResult.Found) cache.insertOrRead(write, 1_500);
		long snapshotsBefore = jdbc.sql("select count(*) from pinpop.source_context_snapshots")
				.query(Long.class).single();
		long placesBefore = jdbc.sql("select count(*) from pinpop.source_place_contexts")
				.query(Long.class).single();

		var exact = cache.resolve(new AsyncSourceContextProjectionQuery(
				inserted.record().snapshotId(), mapped.digests().sourceContentSha256(),
				mapped.digests().extractionContractSha256(),
				mapped.digests().extractionOutputSha256(), List.of("pc-1")), 750);
		var projected = (AsyncSourceContextProjectionResolution.Resolved) exact;
		assertThat(projected.title()).isEqualTo("주말 카페 안내");
		assertThat(projected.captionPlaceNames()).containsEntry("pc-1", "A카페");
		assertThat(projected.canonicalOutputJson())
				.isEqualTo(mapped.digests().canonicalOutputJson());

		assertThat(cache.resolve(new AsyncSourceContextProjectionQuery(
				UUID.randomUUID(), mapped.digests().sourceContentSha256(),
				mapped.digests().extractionContractSha256(),
				mapped.digests().extractionOutputSha256(), List.of("pc-1")), 750))
				.isInstanceOf(AsyncSourceContextProjectionResolution.Invalid.class);
		assertThat(cache.resolve(new AsyncSourceContextProjectionQuery(
				inserted.record().snapshotId(), mapped.digests().sourceContentSha256(),
				mapped.digests().extractionContractSha256(), new byte[32],
				List.of("pc-1")), 750))
				.isInstanceOf(AsyncSourceContextProjectionResolution.Invalid.class);
		assertThat(cache.resolve(new AsyncSourceContextProjectionQuery(
				inserted.record().snapshotId(), mapped.digests().sourceContentSha256(),
				mapped.digests().extractionContractSha256(),
				mapped.digests().extractionOutputSha256(), List.of("pc-missing")), 750))
				.isInstanceOf(AsyncSourceContextProjectionResolution.Invalid.class);
		jdbc.sql("""
				update pinpop.source_context_snapshots
				set extraction_output_sha256 = decode(repeat('00', 32), 'hex')
				where id = :id
				""").param("id", inserted.record().snapshotId()).update();
		assertThat(cache.resolve(new AsyncSourceContextProjectionQuery(
				inserted.record().snapshotId(), mapped.digests().sourceContentSha256(),
				mapped.digests().extractionContractSha256(),
				new byte[32], List.of("pc-1")), 750))
				.describedAs("stored canonical digest corruption is permanent")
				.isInstanceOf(AsyncSourceContextProjectionResolution.Invalid.class);
		assertThat(jdbc.sql("select count(*) from pinpop.source_context_snapshots")
				.query(Long.class).single()).isEqualTo(snapshotsBefore);
		assertThat(jdbc.sql("select count(*) from pinpop.source_place_contexts")
				.query(Long.class).single()).isEqualTo(placesBefore);
	}

	@Test
	void asyncProjectionTreatsCheckoutUnavailableAndTimeoutAsTemporary() throws Exception {
		var query = new AsyncSourceContextProjectionQuery(
				UUID.randomUUID(), new byte[32], new byte[32], new byte[32], List.of("pc-1"));
		DataSource unavailable = new AbstractDataSource() {
			@Override public Connection getConnection() throws SQLException {
				throw new SQLException("synthetic unavailable", "08006");
			}

			@Override public Connection getConnection(String username, String password)
					throws SQLException {
				return getConnection();
			}
		};
		try (var adapter = new JdbcSourceContextCacheAdapter(unavailable)) {
			assertThat(adapter.resolve(query, 200))
					.isInstanceOf(AsyncSourceContextProjectionResolution.TemporarilyUnavailable.class);
		}

		CountDownLatch release = new CountDownLatch(1);
		DataSource blocked = new AbstractDataSource() {
			@Override public Connection getConnection() throws SQLException {
				while (true) {
					try {
						release.await();
						throw new SQLException("synthetic stopped", "08006");
					}
					catch (InterruptedException ignored) {
						// Exercise the adapter's bounded checkout even if a driver ignores interrupt.
					}
				}
			}

			@Override public Connection getConnection(String username, String password)
					throws SQLException {
				return getConnection();
			}
		};
		try (var adapter = new JdbcSourceContextCacheAdapter(blocked)) {
			assertThat(adapter.resolve(query, 50))
					.isInstanceOf(AsyncSourceContextProjectionResolution.TemporarilyUnavailable.class);
		}
		finally {
			release.countDown();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void newSchemaOrMapperMissesTheOldIdentityWithoutChangingItsRowOrProofReference(boolean mapperOnly) {
		SourceContextProfileV2 profile = new SourceContextProfileV2();
		SourceContextSnapshot.Extraction current = profile.extraction();
		SourceContextSnapshot.Extraction old = new SourceContextSnapshot.Extraction(
				current.modelId(), current.profileVersion(), current.policyVersion(),
				current.promptSha256(),
				mapperOnly ? current.schemaSha256()
						: "55667c9a5a4f067b19e385b8977fda7f5a222edd9b6f8b489049faa01b536515",
				mapperOnly ? "place-context-mapper-v2" : current.mapperContractVersion());
		String caption = "근거0 근거1 근거2\nA카페";
		String response = titleResponse(List.of("근거0", "근거1", "근거2"));
		SourceContextMapperV2 mapper = new SourceContextMapperV2();
		SourceContextExtractionResult before = mapper.validate(response, caption, old);
		SourceContextExtractionResult after = mapper.validate(response, caption, current);
		SourceContextCacheWrite oldWrite = new SourceContextCacheWrite(UUID.randomUUID(),
				caption, before.snapshot(), before.digests(), Instant.now());
		SourceContextCacheWrite newWrite = new SourceContextCacheWrite(UUID.randomUUID(),
				caption, after.snapshot(), after.digests(), Instant.now());
		assertThat(before.digests().sourceContentHex()).isEqualTo(after.digests().sourceContentHex());
		assertThat(before.digests().extractionContractHex()).isNotEqualTo(after.digests().extractionContractHex());
		assertThat(before.snapshot().sourcePresentation()).isEqualTo(after.snapshot().sourcePresentation());
		cache.insertOrRead(oldWrite, 1_500);
		PlaceSaveProofV2Service proof = proofService();
		PlaceSaveProofIssueResult.Issued issued = (PlaceSaveProofIssueResult.Issued)
				proof.issueV2(proofInput(before.digests()));

		assertThat(cache.find(newWrite.key(), caption, 750)).isInstanceOf(SourceContextCacheResult.NotFound.class);
		cache.insertOrRead(newWrite, 1_500);
		SourceContextCacheResult.Found oldHit = (SourceContextCacheResult.Found)
				cache.find(oldWrite.key(), caption, 750);
		assertThat(oldHit.record().digests().canonicalOutputJson()).isEqualTo(before.digests().canonicalOutputJson());
		assertThat(oldHit.record().snapshotId()).isEqualTo(oldWrite.proposedSnapshotId());
		VerifiedPlaceSaveHandoff verified = (VerifiedPlaceSaveHandoff) proof.verify(
				new VerifyPlaceSaveProofCommand(issued.saveProof(), List.of("pc-1:kakao:123")));
		assertThat(verified.sourceContextReference().snapshotId()).isEqualTo(oldWrite.proposedSnapshotId());
		assertThat(jdbc.sql("select count(*) from pinpop.source_context_snapshots")
				.query(Long.class).single()).isEqualTo(2);
	}

	@Test
	void repeatedAssignedNamesSurviveActualMissHitAndProofForBothPlaces() {
		String caption = "😀 안내\nA카페\n성수점\nA카페\n합정점";
		var json = JsonMapper.builder().build();
		var root = (tools.jackson.databind.node.ObjectNode) json.readTree(titleResponse(List.of("안내")));
		var places = (tools.jackson.databind.node.ArrayNode) root.get("places");
		var second = places.get(0).deepCopy();
		((tools.jackson.databind.node.ObjectNode) places.get(0).get("branchHint"))
				.put("value", "성수점").put("evidenceQuote", "성수점");
		((tools.jackson.databind.node.ObjectNode) second.get("branchHint"))
				.put("value", "합정점").put("evidenceQuote", "합정점");
		places.add(second);
		var mapped = new SourceContextMapperV2().validate(root.toString(), caption,
				new SourceContextProfileV2().extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(mapped.snapshot().placeContexts()).hasSize(2);
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption,
				mapped.snapshot(), mapped.digests(), Instant.now());
		assertThat(cache.find(write.key(), caption, 750)).isInstanceOf(SourceContextCacheResult.NotFound.class);
		var inserted = (SourceContextCacheResult.Found) cache.insertOrRead(write, 1_500);
		var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
		assertThat(inserted.origin()).isEqualTo(SourceContextCacheResult.Origin.MISS_WON);
		assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
		assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
		assertThat(hit.record().digests().extractionOutputSha256()).isEqualTo(mapped.digests().extractionOutputSha256());
		var firstInput = proofInput(hit.record().digests());
		var candidates = new java.util.ArrayList<>(firstInput.candidates());
		candidates.add(new PlaceSaveProofClaimsV2.Candidate(
				"pc-2", "pc-2:kakao:456", "KAKAO", "456", "A카페", null, null, null, null,
				"서울 마포구", null, new BigDecimal("126.91"), new BigDecimal("37.55"),
				"https://place.map.kakao.com/456", 1, "VERIFIED"));
		var proof = proofService();
		var issued = (PlaceSaveProofIssueResult.Issued) proof.issueV2(new PlaceSaveProofClaimsV2.Input(
				firstInput.requestId(), firstInput.source(), firstInput.digests(), candidates));
		var verified = (VerifiedPlaceSaveHandoff) proof.verify(new VerifyPlaceSaveProofCommand(
				issued.saveProof(), List.of("pc-1:kakao:123", "pc-2:kakao:456")));
		assertThat(verified.sourceContextReference().snapshotId()).isEqualTo(write.proposedSnapshotId());
		assertThat(verified.selectedCandidates()).extracting(candidate -> candidate.captionPlaceName())
				.containsExactly("A카페", "A카페");
	}

	@Test
	void persistedWrongCaptionSliceFailsCurrentHitButCaptionFreeReferenceRetainsLegacySemantics() throws Exception {
		String caption = "😀 안내\nA카페";
		var mapped = new SourceContextMapperV2().validate(titleResponse(List.of("안내")), caption,
				new SourceContextProfileV2().extraction());
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption,
				mapped.snapshot(), mapped.digests(), Instant.now());
		cache.insertOrRead(write, 1_500);
		var json = JsonMapper.builder().build();
		var root = (tools.jackson.databind.node.ObjectNode) json.readTree(mapped.digests().canonicalOutputJson());
		var identity = (tools.jackson.databind.node.ObjectNode) root.at("/placeContexts/0/identityContext");
		((tools.jackson.databind.node.ObjectNode) identity.at("/placeName/evidenceRef"))
				.put("startCodePoint", 0).put("endCodePoint", 3);
		// Preserve canonical/digest integrity so failure proves current-caption ownership.
		String hostileJson = root.toString();
		byte[] hostileOutput = java.security.MessageDigest.getInstance("SHA-256").digest(
				SourceContextCanonicalizer.framedBytes(List.of("pinpop.source-context.output.v1", hostileJson)));
		jdbc.sql("""
				update pinpop.source_place_contexts set identity_context = cast(:identity as jsonb)
				where source_context_snapshot_id = :id
				""").param("identity", identity.toString()).param("id", write.proposedSnapshotId()).update();
		jdbc.sql("update pinpop.source_context_snapshots set extraction_output_sha256 = :output where id = :id")
				.param("output", hostileOutput).param("id", write.proposedSnapshotId()).update();
		assertThat(cache.find(write.key(), caption, 750)).isEqualTo(
				new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
		assertThat(cache.resolve(new SourceContextReferenceQuery(mapped.digests().sourceContentSha256(),
				mapped.digests().extractionContractSha256(), hostileOutput, List.of("pc-1")), 750))
				.isInstanceOf(SourceContextReferenceResolution.Resolved.class);
	}

	@Test
	void rejectedLotAddressMenuRemainsAbsentOnCurrentCaptionHit() {
		var fixture = com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture("single-explicit-header-unicode");
		String address = "서울 중구 남산동1가 2";
		String caption = "📍 파이하우스\n주소: " + address;
		var model = (tools.jackson.databind.node.ObjectNode) fixture.get("narrow").deepCopy();
		var place = (tools.jackson.databind.node.ObjectNode) model.get("places").get(0);
		place.set("contextHint", JsonMapper.builder().build().readTree("{\"value\":null,\"evidenceQuote\":null}"));
		place.set("keywords", JsonMapper.builder().build().createArrayNode());
		place.set("mentionedItems", JsonMapper.builder().build().readTree("[{\"type\":\"MENU_ITEM\",\"text\":\"" + address + "\",\"evidenceQuote\":\"" + address + "\"}]"));
		var mapped = new SourceContextMapperV2().validate(model.toString(), caption, new SourceContextProfileV2().extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.PARTIAL);
		assertThat(mapped.snapshot().placeContexts().getFirst().placeContext().mentionedItems()).isEmpty();
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
		assertThat(cache.insertOrRead(write, 1_500)).isInstanceOf(SourceContextCacheResult.Found.class);
		var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
		assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
	}

	@Test
	void numericProseAndUnrelatedDuplicateDescriptionsSurviveActualCurrentCaptionHit() {
		for (var fixture : com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture("bot-regressions")) {
			reset();
			String caption = fixture.get("caption").stringValue();
			var mapped = new SourceContextMapperV2().validate(fixture.get("model").toString(), caption,
					new SourceContextProfileV2().extraction());
			assertThat(mapped.outcome().status().name()).as(fixture.get("id").stringValue()).isEqualTo(fixture.get("status").stringValue());
			var write = new SourceContextCacheWrite(UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
			assertThat(cache.insertOrRead(write, 1_500)).isInstanceOf(SourceContextCacheResult.Found.class);
			var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
			assertThat(hit.origin()).isEqualTo(SourceContextCacheResult.Origin.HIT);
			assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
			var detail = hit.record().snapshot().placeContexts().get(fixture.get("index").intValue()).placeContext();
			assertThat(detail.summary() == null ? null : detail.summary().text()).isEqualTo(
					fixture.get("summary").isNull() ? null : fixture.get("summary").stringValue());
			assertThat(mapped.snapshot().sourcePresentation().title().value()).isEqualTo(
					fixture.get("title") == null || fixture.get("title").isNull() ? null : fixture.get("title").stringValue());
			assertThat(detail.keywords()).hasSize(fixture.get("keywordCount").intValue());
			assertThat(detail.mentionedItems()).hasSize(fixture.get("itemCount").intValue());
		}
	}

	@Test
	void boundarySnapshotsUseTheSameOwnershipOnInsertAndCurrentCaptionHit() {
		for (var fixture : com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture("ownership-boundaries")) {
			// Variants can share a Caption/cache key while intentionally differing in optional fields.
			reset();
			String caption = fixture.get("caption").stringValue();
			var mapped = new SourceContextMapperV2().validate(fixture.get("broad").toString(), caption,
					new SourceContextProfileV2().extraction());
			assertThat(mapped.outcome().status().name()).isEqualTo(fixture.get("status").stringValue());
			var write = new SourceContextCacheWrite(UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
			assertThat(cache.insertOrRead(write, 1_500)).isInstanceOf(SourceContextCacheResult.Found.class);
			var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
			assertThat(hit.origin()).isEqualTo(SourceContextCacheResult.Origin.HIT);
			assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
			assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "nine-numbered-regions", "single-late-pin-address", "eight-numbered-three-branches",
			"eight-pin-addresses", "single-explicit-header-unicode" })
	void ownedSyntheticShapesRoundTripActualJdbcHitProofAndBackendWire(String id) {
		var fixture = com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture(id);
		String caption = fixture.get("caption").stringValue();
		var mapped = new SourceContextMapperV2().validate(fixture.get("broad").toString(), caption,
				new SourceContextProfileV2().extraction());
		assertThat(mapped.outcome().status()).isEqualTo(ContextExtractionStatus.SUCCEEDED);
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
		assertThat(cache.find(write.key(), caption, 750)).isInstanceOf(SourceContextCacheResult.NotFound.class);
		var inserted = (SourceContextCacheResult.Found) cache.insertOrRead(write, 1_500);
		var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
		assertThat(hit.origin()).isEqualTo(SourceContextCacheResult.Origin.HIT);
		assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
		assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(mapped.digests().canonicalOutputJson());
		var candidates = new java.util.ArrayList<PlaceSaveProofClaimsV2.Candidate>();
		for (var place : hit.record().snapshot().placeContexts()) {
			String providerId = Integer.toString(101 + candidates.size());
			candidates.add(new PlaceSaveProofClaimsV2.Candidate(place.placeContextId(),
					place.placeContextId() + ":kakao:" + providerId, "KAKAO", providerId,
					place.identityContext().placeName().value(), null, null, null, null,
					"서울 성동구", null, new BigDecimal("127.055"), new BigDecimal("37.544"),
					"https://place.map.kakao.com/" + providerId, 1, "VERIFIED"));
		}
		var first = proofInput(hit.record().digests());
		var proof = proofService();
		var issued = (PlaceSaveProofIssueResult.Issued) proof.issueV2(new PlaceSaveProofClaimsV2.Input(
				first.requestId(), first.source(), first.digests(), candidates));
		var verified = (VerifiedPlaceSaveHandoff) proof.verify(new VerifyPlaceSaveProofCommand(issued.saveProof(),
				candidates.stream().map(PlaceSaveProofClaimsV2.Candidate::candidateId).toList()));
		assertThat(verified.sourceContextReference().snapshotId()).isEqualTo(inserted.record().snapshotId());
		assertThat(verified.selectedCandidates()).extracting(candidate -> candidate.captionPlaceName())
				.containsExactlyElementsOf(hit.record().snapshot().placeContexts().stream()
						.map(place -> place.identityContext().placeName().value()).toList());
		var wire = JsonMapper.builder().build().treeToValue(fixture.get("wire"),
				com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.class);
		for (int index = 0; index < wire.places().size(); index++) {
			var actual = hit.record().snapshot().placeContexts().get(index).identityContext();
			var published = wire.places().get(index);
			assertThat(published.placeName().value()).isEqualTo(actual.placeName().value());
			assertThat(published.placeName().evidence().startCodePoint()).isEqualTo(actual.placeName().evidenceRef().startCodePoint());
			assertThat(published.addressHint().value()).isEqualTo(actual.addressHint().value());
			assertThat(published.branchHint().value()).isEqualTo(actual.branchHint().value());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "duplicate", "unresolved", "optional" })
	void persistedCountSingleGateAndOperatingContextRemainIdenticalOnHit(String variant) {
		var fixture = com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture("single-late-pin-address");
		String caption = fixture.get("caption").stringValue() + "\n달빛피자";
		var model = (tools.jackson.databind.node.ObjectNode) fixture.get("narrow").deepCopy();
		var places = (tools.jackson.databind.node.ArrayNode) model.get("places");
		if (variant.equals("duplicate")) places.add(places.get(0).deepCopy());
		if (variant.equals("unresolved")) {
			var dropped = (tools.jackson.databind.node.ObjectNode) places.get(0).deepCopy();
			((tools.jackson.databind.node.ObjectNode) dropped.get("placeName")).putNull("value").putNull("evidenceQuote");
			places.add(dropped);
		}
		if (variant.equals("optional")) ((tools.jackson.databind.node.ObjectNode) places.get(0).get("branchHint"))
				.put("value", "없는점").put("evidenceQuote", "없는점");
		var mapped = new SourceContextMapperV2().validate(model.toString(), caption, new SourceContextProfileV2().extraction());
		assertThat(mapped.snapshot()).isNotNull();
		var write = new SourceContextCacheWrite(UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
		cache.insertOrRead(write, 1_500);
		var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
		assertThat(hit.record().snapshot()).isEqualTo(mapped.snapshot());
		var details = hit.record().snapshot().placeContexts().getFirst().placeContext();
		assertThat(details.summary() != null).isEqualTo(!variant.equals("unresolved"));
		assertThat(details.businessHours()).hasSize(1);
		var counts = hit.record().snapshot().contextExtraction().counts();
		assertThat(counts.rawPlaceItemCount()).isEqualTo(variant.equals("optional") ? 1 : 2);
		assertThat(counts.namedPlaceCount()).isEqualTo(variant.equals("duplicate") ? 2 : 1);
		assertThat(counts.duplicatePlaceCount()).isEqualTo(variant.equals("duplicate") ? 1 : 0);
	}

	@Test
	void eachMapperVersionAloneCreatesANewMissWithoutRewritingPreviousRowsOrProofs() {
		var current = new SourceContextProfileV2().extraction();
		String caption = "안내\nA카페";
		var ids = new java.util.ArrayList<UUID>();
		var issued = new java.util.ArrayList<String>();
		var writes = new java.util.ArrayList<SourceContextCacheWrite>();
		var proof = proofService();
		for (String version : List.of("place-context-mapper-v2", "place-context-mapper-v2-assigned-occurrences",
				"place-context-mapper-v3-owned-value-spans")) {
			var extraction = new SourceContextSnapshot.Extraction(current.modelId(), current.profileVersion(), current.policyVersion(),
					current.promptSha256(), current.schemaSha256(), version);
			var mapped = new SourceContextMapperV2().validate(titleResponse(List.of("안내")), caption, extraction);
			var write = new SourceContextCacheWrite(UUID.randomUUID(), caption, mapped.snapshot(), mapped.digests(), Instant.now());
			assertThat(cache.find(write.key(), caption, 750)).isInstanceOf(SourceContextCacheResult.NotFound.class);
			var inserted = (SourceContextCacheResult.Found) cache.insertOrRead(write, 1_500);
			ids.add(inserted.record().snapshotId());
			writes.add(write);
			issued.add(((PlaceSaveProofIssueResult.Issued) proof.issueV2(proofInput(mapped.digests()))).saveProof());
		}
		assertThat(ids.stream().distinct().count()).isEqualTo(3);
		for (int index = 0; index < writes.size(); index++) {
			var write = writes.get(index);
			var hit = (SourceContextCacheResult.Found) cache.find(write.key(), caption, 750);
			assertThat(hit.record().digests().canonicalOutputJson()).isEqualTo(write.digests().canonicalOutputJson());
			var verified = (VerifiedPlaceSaveHandoff) proof.verify(new VerifyPlaceSaveProofCommand(issued.get(index), List.of("pc-1:kakao:123")));
			assertThat(verified.sourceContextReference().snapshotId()).isEqualTo(ids.get(index));
		}
	}

	private static String titleResponse(List<String> quotes) {
		return """
				{"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},
				"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
				"sourcePresentation":{"status":"AVAILABLE","title":{"value":"주말 카페 안내",
				"evidenceQuotes":%s},"tags":[]},"sharedPlaceClaims":[],"places":[{
				"placeName":{"value":"A카페","evidenceQuote":"A카페"},
				"branchHint":{"value":null,"evidenceQuote":null},
				"regionHint":{"value":null,"evidenceQuote":null},
				"addressHint":{"value":null,"evidenceQuote":null},
				"contextHint":{"value":null,"evidenceQuote":null},
				"attribution":{"status":"NOT_STATED_FOR_PLACE","ambiguousEvidenceQuotes":[]},
				"summary":{"value":null,"evidenceQuotes":[]},
				"keywords":[],"mentionedItems":[],"businessHours":[]}]}
				""".formatted(JsonMapper.builder().build().writeValueAsString(quotes));
	}

	private static PlaceSaveProofV2Service proofService() {
		PlaceSaveProofKeyring keyring = PlaceSaveProofKeyring.parse(
				"fixture=" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]), "fixture");
		Clock clock = Clock.systemUTC();
		SecureRandom random = new SecureRandom();
		return new PlaceSaveProofV2Service(new PlaceSaveProofService(keyring, clock, random),
				keyring, clock, random, cache);
	}

	private static PlaceSaveProofClaimsV2.Input proofInput(SourceContextDigests digests) {
		return new PlaceSaveProofClaimsV2.Input("fixture-request",
				new PlaceSaveProofClaims.Source("https://www.instagram.com/p/FIXTURE/", "INSTAGRAM", "POST", null),
				digests, List.of(new PlaceSaveProofClaimsV2.Candidate(
						"pc-1", "pc-1:kakao:123", "KAKAO", "123", "A카페", null, null, null, null,
						"서울 성동구", null, new BigDecimal("127.055"), new BigDecimal("37.544"),
						"https://place.map.kakao.com/123", 1, "VERIFIED")));
	}

	@Test
	void concurrentMissesWithDifferentValidatedOutputsConvergeOnOneWinner()
			throws Exception {
		SourceContextSnapshot firstSnapshot = snapshot(0);
		SourceContextSnapshot secondSnapshot = snapshot(11);
		SourceContextCacheWrite first = write(
				UUID.fromString("00000000-0000-4000-8000-000000000001"),
				digests(firstSnapshot), firstSnapshot);
		SourceContextCacheWrite second = write(
				UUID.fromString("00000000-0000-4000-8000-000000000002"),
				digests(secondSnapshot), secondSnapshot);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<SourceContextCacheResult> left = executor.submit(
					() -> together(first, ready, start));
			Future<SourceContextCacheResult> right = executor.submit(
					() -> together(second, ready, start));
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			List<SourceContextCacheResult.Found> results = List.of(
					(SourceContextCacheResult.Found) left.get(5, TimeUnit.SECONDS),
					(SourceContextCacheResult.Found) right.get(5, TimeUnit.SECONDS));

			assertThat(results).extracting(SourceContextCacheResult.Found::origin)
					.containsExactlyInAnyOrder(
							SourceContextCacheResult.Origin.MISS_WON,
							SourceContextCacheResult.Origin.MISS_LOST);
			assertThat(results.get(0).record().snapshotId())
					.isEqualTo(results.get(1).record().snapshotId());
			assertThat(results.get(0).record().digests().extractionOutputSha256())
					.containsExactly(results.get(1).record().digests().extractionOutputSha256());
			assertThat(results.getFirst().record().snapshot().contextExtraction()
					.counts().evidenceMismatchFieldCount()).isIn(0, 11);
			assertThat(jdbc.sql("select count(*) from pinpop.source_context_snapshots")
					.query(Long.class).single()).isEqualTo(1);
			assertThat(jdbc.sql("select count(*) from pinpop.source_place_contexts")
					.query(Long.class).single()).isEqualTo(1);
		}
		finally {
			executor.shutdownNow();
			assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
		}
	}

	@Test
	void hitAndProofReferenceResolutionReturnTheExactCommittedContextOnly() {
		SourceContextSnapshot snapshot = snapshot(0);
		SourceContextDigests digests = digests(snapshot);
		SourceContextCacheResult inserted = cache.insertOrRead(
				write(UUID.randomUUID(), digests, snapshot), 1_500);

		SourceContextCacheResult found = cache.find(new SourceContextCacheKey(
				digests.sourceContentSha256(), digests.extractionContractSha256()), CAPTION, 750);
		SourceContextReferenceResolution resolved = cache.resolve(
				new SourceContextReferenceQuery(
						digests.sourceContentSha256(), digests.extractionContractSha256(),
						digests.extractionOutputSha256(), List.of("pc-1")), 750);

		assertThat(inserted).isInstanceOf(SourceContextCacheResult.Found.class);
		assertThat(((SourceContextCacheResult.Found) found).origin())
				.isEqualTo(SourceContextCacheResult.Origin.HIT);
		assertThat(resolved).isInstanceOf(SourceContextReferenceResolution.Resolved.class);
		assertThat(((SourceContextReferenceResolution.Resolved) resolved)
				.captionPlaceNames()).containsEntry("pc-1", "카페");
	}

	@Test
	void sameKeyWithDifferentValidatedOutputReturnsTheCommittedWinner() {
		SourceContextSnapshot original = snapshot(0);
		SourceContextDigests digests = digests(original);
		assertThat(cache.insertOrRead(write(UUID.randomUUID(), digests, original), 1_500))
				.isInstanceOf(SourceContextCacheResult.Found.class);
		SourceContextSnapshot changed = snapshot(1);
		SourceContextDigests changedDigests = digests(changed);
		SourceContextDigests conflicting = new SourceContextDigests(
				digests.sourceContentSha256(), digests.extractionContractSha256(),
				changedDigests.extractionOutputSha256(), changedDigests.canonicalOutputJson());

		SourceContextCacheResult.Found winner = (SourceContextCacheResult.Found)
				cache.insertOrRead(write(UUID.randomUUID(), conflicting, changed), 1_500);
		assertThat(winner.origin()).isEqualTo(SourceContextCacheResult.Origin.MISS_LOST);
		assertThat(winner.record().digests().extractionOutputSha256())
				.containsExactly(digests.extractionOutputSha256());
		assertThat(cache.find(new SourceContextCacheKey(
				digests.sourceContentSha256(), digests.extractionContractSha256()),
				"다른 캡션", 750))
				.isEqualTo(new SourceContextCacheResult.Failed(
						SourceContextCacheResult.Reason.INTEGRITY_FAILURE));
		assertThat(cache.find(new SourceContextCacheKey(
				digests.sourceContentSha256(), digests.extractionContractSha256()), CAPTION, 0))
				.isEqualTo(new SourceContextCacheResult.Failed(
						SourceContextCacheResult.Reason.TIMED_OUT));
	}

	@Test
	void wholeDeadlineAbortsSlowCommitAndRollbackAndReleasesAFiveConnectionPool()
			throws Exception {
		BlockingTransactionDataSource slowCommits = new BlockingTransactionDataSource(
				dataSource, BlockingMethod.COMMIT, 5, 5);
		try (JdbcSourceContextCacheAdapter bounded =
				new JdbcSourceContextCacheAdapter(slowCommits)) {
			ExecutorService executor = Executors.newFixedThreadPool(5);
			try {
				List<Future<SourceContextCacheResult>> calls = new java.util.ArrayList<>();
				for (int index = 0; index < 5; index++) {
					byte[] content = new byte[32];
					content[0] = (byte) (index + 1);
					calls.add(executor.submit(() -> bounded.find(
							new SourceContextCacheKey(content, new byte[32]), CAPTION, 500)));
				}
				assertThat(slowCommits.blocked.await(2, TimeUnit.SECONDS)).isTrue();
				for (Future<SourceContextCacheResult> call : calls) {
					assertThat(call.get(2, TimeUnit.SECONDS)).isEqualTo(
							new SourceContextCacheResult.Failed(
									SourceContextCacheResult.Reason.TIMED_OUT));
				}
				assertThat(slowCommits.closed.await(2, TimeUnit.SECONDS)).isTrue();
				assertThat(slowCommits.abortCount).hasValue(5);
				assertThat(slowCommits.activeCount).hasValue(0);
				assertThat(slowCommits.maximumActive).hasValue(5);
			}
			finally {
				executor.shutdownNow();
				assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
			}
		}

		SourceContextSnapshot original = snapshot(0);
		SourceContextDigests originalDigests = digests(original);
		assertThat(cache.insertOrRead(
				write(UUID.randomUUID(), originalDigests, original), 1_500))
				.isInstanceOf(SourceContextCacheResult.Found.class);
		BlockingTransactionDataSource slowRollback = new BlockingTransactionDataSource(
				dataSource, BlockingMethod.ROLLBACK, 1, 1);
		try (JdbcSourceContextCacheAdapter bounded =
				new JdbcSourceContextCacheAdapter(slowRollback)) {
			SourceContextCacheWrite validWrite = write(UUID.randomUUID(), originalDigests, original);
			assertThat(bounded.insertOrRead(
					validWrite, 500))
					.isEqualTo(new SourceContextCacheResult.Failed(
							SourceContextCacheResult.Reason.TIMED_OUT));
			assertThat(slowRollback.blocked.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(slowRollback.closed.await(2, TimeUnit.SECONDS)).isTrue();
			assertThat(slowRollback.abortCount).hasValue(1);
			assertThat(slowRollback.activeCount).hasValue(0);
		}
	}

	@Test
	void v5CatalogAndChildConstraintsKeepTypedIdsSeparateFromJsonValues() {
		assertThat(jdbc.sql("""
				select column_name || ':' || data_type || ':' ||
				  case when is_nullable = 'NO' then 'required' else 'nullable' end
				from information_schema.columns
				where table_schema = 'pinpop' and table_name = 'source_context_snapshots'
				order by ordinal_position
				""").query(String.class).list()).containsExactly(
				"id:uuid:required",
				"source_content_sha256:bytea:required",
				"extraction_contract_sha256:bytea:required",
				"extraction_output_sha256:bytea:required",
				"schema_version:text:required",
				"model_id:text:required",
				"profile_version:text:required",
				"policy_version:text:required",
				"prompt_sha256:bytea:required",
				"schema_sha256:bytea:required",
				"mapper_contract_version:text:required",
				"context_extraction:jsonb:required",
				"collection_context:jsonb:required",
				"source_presentation:jsonb:required",
				"shared_place_claims:jsonb:required",
				"recorded_at:timestamp with time zone:required");
		assertThat(jdbc.sql("""
				select column_name || ':' || data_type || ':' ||
				  case when is_nullable = 'NO' then 'required' else 'nullable' end
				from information_schema.columns
				where table_schema = 'pinpop' and table_name = 'source_place_contexts'
				order by ordinal_position
				""").query(String.class).list()).containsExactly(
				"source_context_snapshot_id:uuid:required",
				"place_context_id:text:required",
				"place_ordinal:smallint:required",
				"identity_context:jsonb:required",
				"place_context:jsonb:required");
		SourceContextSnapshot snapshot = snapshot(0);
		SourceContextDigests digests = digests(snapshot);
		SourceContextCacheResult.Found inserted = (SourceContextCacheResult.Found)
				cache.insertOrRead(write(UUID.randomUUID(), digests, snapshot), 1_500);

		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.source_place_contexts (
				  source_context_snapshot_id, place_context_id, place_ordinal,
				  identity_context, place_context
				) select :id, 'pc-11', 11, identity_context, place_context
				  from pinpop.source_place_contexts limit 1
				""").param("id", inserted.record().snapshotId()).update())
				.isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.source_place_contexts (
				  source_context_snapshot_id, place_context_id, place_ordinal,
				  identity_context, place_context
				) select :id, 'pc-2', null, identity_context, place_context
				  from pinpop.source_place_contexts limit 1
				""").param("id", inserted.record().snapshotId()).update())
				.isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				insert into pinpop.source_place_contexts (
				  source_context_snapshot_id, place_context_id, place_ordinal,
				  identity_context, place_context
				) select :id, 'pc-2', 3, identity_context, place_context
				  from pinpop.source_place_contexts limit 1
				""").param("id", inserted.record().snapshotId()).update())
				.isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				update pinpop.source_context_snapshots
				set collection_context = jsonb_set(
				  collection_context, '{regionText,evidenceRef,unknown}', 'true'::jsonb)
				where id = :id
				""").param("id", inserted.record().snapshotId()).update())
				.isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				update pinpop.source_place_contexts
				set identity_context = jsonb_set(
				  identity_context, '{placeName,evidenceRef,startCodePoint}', '-1'::jsonb)
				where source_context_snapshot_id = :id
				""").param("id", inserted.record().snapshotId()).update())
				.isInstanceOf(RuntimeException.class);
		assertThatThrownBy(() -> jdbc.sql("""
				update pinpop.source_place_contexts
				set place_context = jsonb_set(place_context, '{keywords}',
				  '[{"text":"카페","evidenceRef":{"channel":"CAPTION",'
				  '"startCodePoint":0,"endCodePoint":2},"unknown":true}]'::jsonb)
				where source_context_snapshot_id = :id
				""").param("id", inserted.record().snapshotId()).update())
				.isInstanceOf(RuntimeException.class);
		assertThat(jdbc.sql("select count(*) from pinpop.source_place_contexts")
				.query(Long.class).single()).isEqualTo(1);
	}

	private static SourceContextCacheResult together(
			SourceContextCacheWrite write, CountDownLatch ready, CountDownLatch start)
			throws Exception {
		ready.countDown();
		if (!start.await(5, TimeUnit.SECONDS)) {
			throw new IllegalStateException("cache race did not start");
		}
		return cache.insertOrRead(write, 1_500);
	}

	private static SourceContextCacheWrite write(
			UUID id, SourceContextDigests digests, SourceContextSnapshot snapshot) {
		return new SourceContextCacheWrite(id, CAPTION, snapshot, digests,
				Instant.ofEpochSecond(1_700_000_000L));
	}

	private static SourceContextDigests digests(SourceContextSnapshot snapshot) {
		return new SourceContextCanonicalizer().digests(CAPTION, snapshot);
	}

	private static SourceContextSnapshot snapshot(int mismatchCount) {
		SourceContextSnapshot.Extraction extraction = new SourceContextSnapshot.Extraction(
				"gemini-3.5-flash-lite", "gemini-place-collection-context-v2",
				"caption-source-presentation-and-place-context-v2", "1".repeat(64),
				"2".repeat(64), "place-context-mapper-v2");
		SourceContextSnapshot.ContextExtraction context =
				new SourceContextSnapshot.ContextExtraction(
						mismatchCount == 0 ? ContextExtractionStatus.SUCCEEDED
								: ContextExtractionStatus.PARTIAL,
						mismatchCount == 0 ? null : ContextReasonCodes.EVIDENCE_MISMATCH,
						false, List.of(), new ContextExtractionCounts(1, 1, 0, mismatchCount));
		SourceContextSnapshot.Collection collection = new SourceContextSnapshot.Collection(
				new SourceContextField("성수", ref(0, 2), List.of()),
				new SourceContextSnapshot.IntegerField(null, null, List.of()),
				new SourceContextSnapshot.BooleanField(null, null, List.of()));
		SourceContextSnapshot.SourcePresentation presentation =
				new SourceContextSnapshot.SourcePresentation(
						SourceContextSnapshot.SourcePresentationStatus.NOT_STATED,
						new SourceContextSnapshot.Title(null, List.of()), List.of());
		SourceContextSnapshot.IdentityContext identity = new SourceContextSnapshot.IdentityContext(
				new SourceContextField("카페", ref(3, 5), List.of()),
				SourceContextField.absent(), SourceContextField.absent(),
				SourceContextField.absent(), SourceContextField.absent());
		SourceContextSnapshot.PlaceContextDetails details =
				new SourceContextSnapshot.PlaceContextDetails(
						SourceContextSnapshot.PlaceContextStatus.NOT_STATED_FOR_PLACE,
						null, List.of(), List.of(), List.of());
		return new SourceContextSnapshot(
				SourceContextSnapshot.SCHEMA_VERSION, extraction, context, collection,
				presentation, List.of(), List.of(new SourceContextSnapshot.Place(
						"pc-1", 1, identity, details)));
	}

	private static CaptionEvidenceRef ref(int start, int end) {
		return new CaptionEvidenceRef(EvidenceChannel.CAPTION, start, end);
	}

	private enum BlockingMethod {
		COMMIT,
		ROLLBACK
	}

	private static final class BlockingTransactionDataSource extends AbstractDataSource {

		private final DataSource delegate;

		private final BlockingMethod method;

		private final Semaphore permits;

		private final CountDownLatch blocked;

		private final CountDownLatch closed;

		private final AtomicInteger abortCount = new AtomicInteger();

		private final AtomicInteger activeCount = new AtomicInteger();

		private final AtomicInteger maximumActive = new AtomicInteger();

		BlockingTransactionDataSource(
				DataSource delegate, BlockingMethod method, int poolSize, int expectedConnections) {
			this.delegate = delegate;
			this.method = method;
			this.permits = new Semaphore(poolSize);
			this.blocked = new CountDownLatch(expectedConnections);
			this.closed = new CountDownLatch(expectedConnections);
		}

		@Override
		public Connection getConnection() throws SQLException {
			try {
				this.permits.acquire();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new SQLException("interrupted while waiting for test pool", exception);
			}
			Connection delegateConnection;
			try {
				delegateConnection = this.delegate.getConnection();
			}
			catch (SQLException exception) {
				this.permits.release();
				throw exception;
			}
			int active = this.activeCount.incrementAndGet();
			this.maximumActive.accumulateAndGet(active, Math::max);
			CountDownLatch release = new CountDownLatch(1);
			AtomicBoolean connectionClosed = new AtomicBoolean();
			return (Connection) Proxy.newProxyInstance(
					Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
					(proxy, reflected, arguments) -> {
						String name = reflected.getName();
						if (this.method == BlockingMethod.ROLLBACK && "prepareStatement".equals(name)) {
							// A valid write reaches SQL; only the transaction failure is injected.
							throw new SQLException("synthetic statement failure", "08006");
						}
						if ((this.method == BlockingMethod.COMMIT && "commit".equals(name))
								|| (this.method == BlockingMethod.ROLLBACK && "rollback".equals(name))) {
							this.blocked.countDown();
							boolean done = false;
							while (!done) {
								try {
									done = release.await(1, TimeUnit.SECONDS);
								}
								catch (InterruptedException ignored) {
									// Model a driver operation that ignores thread interruption.
								}
							}
							return null;
						}
						if ("abort".equals(name)) {
							this.abortCount.incrementAndGet();
							release.countDown();
							return null;
						}
						if ("close".equals(name)) {
							release.countDown();
							if (connectionClosed.compareAndSet(false, true)) {
								delegateConnection.close();
								this.activeCount.decrementAndGet();
								this.permits.release();
								this.closed.countDown();
							}
							return null;
						}
						try {
							return reflected.invoke(delegateConnection, arguments);
						}
						catch (InvocationTargetException exception) {
							throw exception.getCause();
						}
					});
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			return getConnection();
		}
	}
}
