package com.pinpop.placeresolution.infrastructure.contextcache;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionResolution;
import com.pinpop.placeresolution.application.port.out.contextcache.AsyncSourceContextProjectionResolver;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceQuery;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolution;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextReferenceResolver;
import com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bounded READ COMMITTED insert-or-read adapter for the immutable source-context cache.
 * It creates no pool and self-registers nowhere; Work 3 supplies the existing shared DataSource.
 */
public final class JdbcSourceContextCacheAdapter
		implements SourceContextCache, SourceContextReferenceResolver,
		AsyncSourceContextProjectionResolver, AutoCloseable {

	private static final int MAX_LOCK_TIMEOUT_MILLIS = 250;

	private static final int MAX_STATEMENT_TIMEOUT_MILLIS = 750;

	private static final int MAX_TRANSACTION_TIMEOUT_MILLIS = 1_500;

	private static final String OUTPUT_CONTEXT = "pinpop.source-context.output.v1";

	private static final String CONTRACT_CONTEXT =
			"pinpop.source-context.extraction-contract.v1";

	private final DataSource dataSource;

	private final Logger logger;

	private final ObjectMapper mapper = JsonMapper.builder().build();

	private final SourceContextCanonicalizer canonicalizer = new SourceContextCanonicalizer();

	private final ExecutorService checkoutExecutor = Executors.newThreadPerTaskExecutor(
			Thread.ofVirtual().name("source-context-cache-checkout-", 0).factory());

	public JdbcSourceContextCacheAdapter(DataSource dataSource) {
		this(dataSource, LoggerFactory.getLogger(JdbcSourceContextCacheAdapter.class));
	}

	JdbcSourceContextCacheAdapter(DataSource dataSource, Logger logger) {
		this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
		this.logger = Objects.requireNonNull(logger, "logger");
	}

	@Override
	public SourceContextCacheResult find(
			SourceContextCacheKey key, String exactCaption, long remainingBudgetMillis) {
		Objects.requireNonNull(key, "key");
		Objects.requireNonNull(exactCaption, "exactCaption");
		ObservedCacheResult observed = boundedOperation(
				remainingBudgetMillis,
				observed(SourceContextCacheResult.Reason.TIMED_OUT,
						Diagnostic.BUDGET_EXHAUSTED),
				(lease, deadline) -> findWithin(key, exactCaption, lease, deadline));
		observe(Stage.CACHE_LOOKUP, observed);
		return observed.result();
	}

	private ObservedCacheResult findWithin(
			SourceContextCacheKey key,
			String exactCaption,
			OperationLease lease,
			long deadline) {
		Connection connection = null;
		try {
			connection = connection(deadline, lease);
			configure(connection, deadline, true);
			SourceContextCacheRecord record = select(
					connection, key, null, exactCaption, deadline);
			connection.commit();
			return new ObservedCacheResult(record == null
					? new SourceContextCacheResult.NotFound()
					: new SourceContextCacheResult.Found(
							record, SourceContextCacheResult.Origin.HIT), Diagnostic.NONE);
		}
		catch (BudgetTimeoutException exception) {
			return observed(SourceContextCacheResult.Reason.TIMED_OUT,
					Diagnostic.BUDGET_EXHAUSTED);
		}
		catch (IntegrityException exception) {
			return observed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE,
					Diagnostic.STORED_INTEGRITY);
		}
		catch (SQLException exception) {
			return observedSqlFailure(exception);
		}
		catch (RuntimeException exception) {
			return observed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE,
					Diagnostic.RUNTIME_UNAVAILABLE);
		}
		finally {
			if (lease.release(connection)) {
				close(connection);
			}
		}
	}

	@Override
	public SourceContextCacheResult insertOrRead(
			SourceContextCacheWrite write, long remainingBudgetMillis) {
		Objects.requireNonNull(write, "write");
		ObservedCacheResult observed = boundedOperation(
				remainingBudgetMillis,
				observed(SourceContextCacheResult.Reason.TIMED_OUT,
						Diagnostic.BUDGET_EXHAUSTED),
				(lease, deadline) -> insertOrReadWithin(write, null, lease, deadline));
		observe(Stage.CACHE_FILL, observed);
		return observed.result();
	}

	private ObservedCacheResult insertOrReadWithin(
			SourceContextCacheWrite write, SourceContextCacheFlights.Handle flight, OperationLease lease, long deadline) {
		Connection connection = null;
		boolean validated = false;
		try {
			remainingMillis(deadline);
			validateWrite(write);
			validated = true;
			connection = connection(deadline, lease);
			configure(connection, deadline, false);
			if (flight != null && (!flight.key().equals(write.key()) || !lockFlight(connection, flight, deadline))) throw new IntegrityException();
            boolean inserted = insertParent(connection, write, deadline);
			if (inserted) {
				insertChildren(connection, write, deadline);
			}
			SourceContextCacheRecord winner = select(
					connection, write.key(), inserted
							? write.digests().extractionOutputSha256() : null,
					write.exactCaption(), deadline);
			if (winner == null) {
				throw new IntegrityException();
			}
			if (flight != null && !settleFlight(connection, flight, SourceContextCacheFlights.State.COMPLETED, deadline)) throw new IntegrityException();
            connection.commit();
			return new ObservedCacheResult(new SourceContextCacheResult.Found(winner, inserted
					? SourceContextCacheResult.Origin.MISS_WON
					: SourceContextCacheResult.Origin.MISS_LOST), Diagnostic.NONE);
		}
		catch (BudgetTimeoutException exception) {
			rollback(connection);
			return observed(SourceContextCacheResult.Reason.TIMED_OUT,
					Diagnostic.BUDGET_EXHAUSTED);
		}
		catch (IntegrityException exception) {
			rollback(connection);
			return observed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE,
					validated ? Diagnostic.STORED_INTEGRITY : Diagnostic.PRE_SQL_INTEGRITY);
		}
		catch (SQLException exception) {
			rollback(connection);
			return observedSqlFailure(exception);
		}
		catch (RuntimeException exception) {
			rollback(connection);
			return observed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE,
					validated ? Diagnostic.RUNTIME_UNAVAILABLE : Diagnostic.PRE_SQL_INTEGRITY);
		}
		finally {
			if (lease.release(connection)) {
				close(connection);
			}
		}
	}


    boolean flightReady(boolean required,long budget) {
        return Boolean.TRUE.equals(flightOperation(budget,(connection,deadline)-> {
            int available=SourceContextFlightCatalog.availability(connection);
            return available==1 || available==0 && !required;
        }));
    }
    SourceContextCacheFlights.Claim claimFlight(SourceContextCacheKey key, boolean enabled, long waitMillis, long budget) {
        var result = flightOperation(budget, (connection, deadline) -> {
            int available = SourceContextFlightCatalog.availability(connection);
            if (available == 0 && !enabled) return new SourceContextCacheFlights.Bypass();
            if (available != 1) return new SourceContextCacheFlights.Rejected();
            if (enabled) {
                UUID leader = UUID.randomUUID();
                try (var statement = connection.prepareStatement("""
                    insert into pinpop.source_context_cache_flights as f
                    (source_content_sha256, extraction_contract_sha256, leader_id, fence, state, wait_until, updated_at)
                    values (?, ?, ?, 1, 'ARMED', clock_timestamp() + (? * interval '1 millisecond'), clock_timestamp())
                    on conflict (source_content_sha256, extraction_contract_sha256) do update
                    set leader_id=excluded.leader_id, fence=f.fence+1, state='ARMED',
                        wait_until=excluded.wait_until, updated_at=clock_timestamp()
                    where f.state in ('COMPLETED','NOT_STARTED') and f.fence < 9223372036854775807
                    returning fence
                    """)) {
                    bindKey(statement,key); statement.setObject(3,leader); statement.setLong(4,waitMillis); bounded(statement,deadline);
                    try(var rows=statement.executeQuery()) {
                        if(rows.next()) return new SourceContextCacheFlights.Leader(new SourceContextCacheFlights.Handle(key,leader,rows.getLong(1)));
                    }
                }
            }
            try(var statement=connection.prepareStatement("select leader_id,fence,state from pinpop.source_context_cache_flights where source_content_sha256=? and extraction_contract_sha256=?")) {
                bindKey(statement,key); bounded(statement,deadline);
                try(var rows=statement.executeQuery()) {
                    if (!rows.next()) return enabled ? new SourceContextCacheFlights.Rejected() : new SourceContextCacheFlights.Bypass();
                    var state=SourceContextCacheFlights.State.valueOf(rows.getString(3));
                    if (!enabled && (state==SourceContextCacheFlights.State.COMPLETED || state==SourceContextCacheFlights.State.NOT_STARTED)) return new SourceContextCacheFlights.Bypass();
                    return new SourceContextCacheFlights.Follower(new SourceContextCacheFlights.Handle(key,rows.getObject(1,UUID.class),rows.getLong(2)));
                }
            }
        });
        return result == null ? new SourceContextCacheFlights.Rejected() : result;
    }
    SourceContextCacheFlights.State flightState(SourceContextCacheFlights.Handle handle,long budget) {
        return flightOperation(budget,(connection,deadline) -> {
            if (SourceContextFlightCatalog.availability(connection)!=1) return null;
            try(var statement=connection.prepareStatement("select state from pinpop.source_context_cache_flights where source_content_sha256=? and extraction_contract_sha256=? and leader_id=? and fence=?")) {
                bindHandle(statement,handle); bounded(statement,deadline);
                try(var rows=statement.executeQuery()) { return rows.next()?SourceContextCacheFlights.State.valueOf(rows.getString(1)):null; }
            }
        });
    }
    boolean finishFlight(SourceContextCacheFlights.Handle handle,SourceContextCacheFlights.State state,long budget) {
        if(state==SourceContextCacheFlights.State.ARMED) return false;
        return Boolean.TRUE.equals(flightOperation(budget,(connection,deadline) -> {
            if(SourceContextFlightCatalog.availability(connection)!=1) return false;
            return settleFlight(connection,handle,state,deadline);
        }));
    }
    SourceContextCacheResult publishFlight(SourceContextCacheFlights.Handle handle,SourceContextCacheWrite write,long budget) {
        return boundedOperation(budget, observed(SourceContextCacheResult.Reason.TIMED_OUT,Diagnostic.BUDGET_EXHAUSTED),
                (lease,deadline)->insertOrReadWithin(write,handle,lease,deadline)).result();
    }
    private static boolean lockFlight(Connection connection,SourceContextCacheFlights.Handle handle,long deadline) throws SQLException {
        if(SourceContextFlightCatalog.availability(connection)!=1) return false;
        try(var statement=connection.prepareStatement("select fence from pinpop.source_context_cache_flights where source_content_sha256=? and extraction_contract_sha256=? and leader_id=? and fence=? and state='ARMED' for update")) {
            bindHandle(statement,handle); bounded(statement,deadline);
            try(var rows=statement.executeQuery()) { return rows.next(); }
        }
    }
    private static boolean settleFlight(Connection connection,SourceContextCacheFlights.Handle handle,SourceContextCacheFlights.State state,long deadline) throws SQLException {
        try(var statement=connection.prepareStatement("update pinpop.source_context_cache_flights set state=?, updated_at=clock_timestamp() where source_content_sha256=? and extraction_contract_sha256=? and leader_id=? and fence=? and state in ('ARMED','UNKNOWN')")) {
            statement.setString(1,state.name()); statement.setBytes(2,handle.key().sourceContentSha256());
            statement.setBytes(3,handle.key().extractionContractSha256()); statement.setObject(4,handle.leader()); statement.setLong(5,handle.fence());
            bounded(statement,deadline); return statement.executeUpdate()==1;
        }
    }
    private static void bindKey(PreparedStatement statement,SourceContextCacheKey key) throws SQLException {
        statement.setBytes(1,key.sourceContentSha256()); statement.setBytes(2,key.extractionContractSha256());
    }
    private static void bindHandle(PreparedStatement statement,SourceContextCacheFlights.Handle handle) throws SQLException {
        bindKey(statement,handle.key()); statement.setObject(3,handle.leader()); statement.setLong(4,handle.fence());
    }
    @FunctionalInterface private interface FlightOperation<T> { T run(Connection connection,long deadline) throws SQLException; }
    private <T> T flightOperation(long budget,FlightOperation<T> operation) {
        return boundedOperation(Math.min(budget,1_500),null,(lease,deadline)-> {
            Connection connection=null;
            try {
                connection=connection(deadline,lease); configure(connection,deadline,false);
                T result=operation.run(connection,deadline); connection.commit(); return result;
            } catch(SQLException | RuntimeException unavailable) { rollback(connection); return null; }
            finally { if(lease.release(connection)) close(connection); }
        });
    }

	private void validateWrite(SourceContextCacheWrite write) {
		SourceContextDigests actual = this.canonicalizer.digests(write.exactCaption(), write.snapshot());
		SourceContextDigests supplied = write.digests();
		if (!Arrays.equals(actual.sourceContentSha256(), supplied.sourceContentSha256())
				|| !Arrays.equals(actual.extractionContractSha256(), supplied.extractionContractSha256())
				|| !Arrays.equals(actual.extractionOutputSha256(), supplied.extractionOutputSha256())
				|| !actual.canonicalOutputJson().equals(supplied.canonicalOutputJson())) {
			throw new IntegrityException();
		}
	}

	@Override
	public SourceContextReferenceResolution resolve(
			SourceContextReferenceQuery query, long remainingBudgetMillis) {
		Objects.requireNonNull(query, "query");
		return boundedOperation(
				remainingBudgetMillis,
				rejected(SourceContextReferenceResolution.Reason.TIMED_OUT),
				(lease, deadline) -> resolveWithin(query, lease, deadline));
	}

	@Override
	public AsyncSourceContextProjectionResolution resolve(
			AsyncSourceContextProjectionQuery query, long remainingBudgetMillis) {
		Objects.requireNonNull(query, "query");
		return boundedOperation(remainingBudgetMillis,
				new AsyncSourceContextProjectionResolution.TemporarilyUnavailable(),
				(lease, deadline) -> resolveAsyncWithin(query, lease, deadline));
	}

	private AsyncSourceContextProjectionResolution resolveAsyncWithin(
			AsyncSourceContextProjectionQuery query, OperationLease lease, long deadline) {
		Connection connection = null;
		try {
			connection = connection(deadline, lease);
			configure(connection, deadline, true);
			SourceContextCacheRecord record = select(connection,
					new SourceContextCacheKey(query.sourceContentSha256(),
							query.extractionContractSha256()),
					query.extractionOutputSha256(), null, deadline);
			connection.commit();
			if (record == null || !record.snapshotId().equals(query.snapshotId())
					|| !Arrays.equals(record.digests().sourceContentSha256(),
							query.sourceContentSha256())
					|| !Arrays.equals(record.digests().extractionContractSha256(),
							query.extractionContractSha256())
					|| !Arrays.equals(record.digests().extractionOutputSha256(),
							query.extractionOutputSha256())) {
				return new AsyncSourceContextProjectionResolution.Invalid();
			}
			Map<String, String> names = new LinkedHashMap<>();
			for (SourceContextSnapshot.Place place : record.snapshot().placeContexts()) {
				if (query.placeContextIds().contains(place.placeContextId())) {
					names.put(place.placeContextId(), place.identityContext().placeName().value());
				}
			}
			if (names.size() != query.placeContextIds().size()) {
				return new AsyncSourceContextProjectionResolution.Invalid();
			}
			String title = record.snapshot().sourcePresentation().title().value();
			if (title == null || title.codePointCount(0, title.length()) > 200) {
				title = "공유한 장소";
			}
			List<String> tags = record.snapshot().sourcePresentation().tags().stream()
					.map(SourceContextSnapshot.Tag::text)
					.filter(value -> value.codePointCount(0, value.length()) <= 30)
					.distinct().limit(3).toList();
			return new AsyncSourceContextProjectionResolution.Resolved(
					record.snapshotId(), title, tags, names,
					record.digests().canonicalOutputJson());
		}
		catch (BudgetTimeoutException failure) {
			rollback(connection);
			return new AsyncSourceContextProjectionResolution.TemporarilyUnavailable();
		}
		catch (IntegrityException failure) {
			rollback(connection);
			return new AsyncSourceContextProjectionResolution.Invalid();
		}
		catch (SQLException failure) {
			rollback(connection);
			return new AsyncSourceContextProjectionResolution.TemporarilyUnavailable();
		}
		catch (RuntimeException failure) {
			rollback(connection);
			// Once JDBC has returned bytes, canonical/schema/runtime mapping failures describe
			// immutable stored projection state. Retrying the same snapshot cannot repair it.
			return new AsyncSourceContextProjectionResolution.Invalid();
		}
		finally {
			if (lease.release(connection)) close(connection);
		}
	}

	private SourceContextReferenceResolution resolveWithin(
			SourceContextReferenceQuery query, OperationLease lease, long deadline) {
		SourceContextCacheRecord record;
		Connection connection = null;
		try {
			connection = connection(deadline, lease);
			configure(connection, deadline, true);
			record = select(connection, query.key(), query.extractionOutputSha256(), null, deadline);
			connection.commit();
		}
		catch (BudgetTimeoutException exception) {
			return rejected(SourceContextReferenceResolution.Reason.TIMED_OUT);
		}
		catch (IntegrityException exception) {
			return rejected(SourceContextReferenceResolution.Reason.MISMATCH);
		}
		catch (SQLException exception) {
			return rejected(SourceContextReferenceResolution.Reason.UNAVAILABLE);
		}
		catch (RuntimeException exception) {
			return rejected(SourceContextReferenceResolution.Reason.MISMATCH);
		}
		finally {
			if (lease.release(connection)) {
				close(connection);
			}
		}
		if (record == null) {
			return rejected(SourceContextReferenceResolution.Reason.NOT_FOUND);
		}
		if (!Arrays.equals(record.digests().extractionOutputSha256(),
				query.extractionOutputSha256())) {
			return rejected(SourceContextReferenceResolution.Reason.MISMATCH);
		}
		Map<String, String> names = new LinkedHashMap<>();
        Map<String, SourceContextReferenceResolution.SourceEntry> entries = new LinkedHashMap<>();
		for (SourceContextSnapshot.Place place : record.snapshot().placeContexts()) {
			if (query.placeContextIds().contains(place.placeContextId())) {
				names.put(place.placeContextId(), place.identityContext().placeName().value());
                var identity = place.identityContext();
                entries.put(place.placeContextId(), new SourceContextReferenceResolution.SourceEntry(
                        identity.placeName().value(), identity.branchHint().value(), identity.addressHint().value()));
			}
		}
		if (names.size() != query.placeContextIds().size()) {
			return rejected(SourceContextReferenceResolution.Reason.MISMATCH);
		}
		return new SourceContextReferenceResolution.Resolved(record.snapshotId(), names, entries);
	}

	private boolean insertParent(
			Connection connection, SourceContextCacheWrite write, long deadline)
			throws SQLException {
		JsonNode root = readTree(write.digests().canonicalOutputJson());
		SourceContextSnapshot.Extraction extraction = write.snapshot().extraction();
		try (PreparedStatement statement = connection.prepareStatement("""
				insert into pinpop.source_context_snapshots (
				  id, source_content_sha256, extraction_contract_sha256,
				  extraction_output_sha256, schema_version, model_id, profile_version,
				  policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
				  context_extraction, collection_context, source_presentation,
				  shared_place_claims, recorded_at
				) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb),
				  cast(? as jsonb), cast(? as jsonb), ?)
				on conflict (source_content_sha256, extraction_contract_sha256)
				do nothing returning id
				""")) {
			statement.setObject(1, write.proposedSnapshotId());
			statement.setBytes(2, write.digests().sourceContentSha256());
			statement.setBytes(3, write.digests().extractionContractSha256());
			statement.setBytes(4, write.digests().extractionOutputSha256());
			statement.setString(5, write.snapshot().schemaVersion());
			statement.setString(6, extraction.modelId());
			statement.setString(7, extraction.profileVersion());
			statement.setString(8, extraction.policyVersion());
			statement.setBytes(9, HexFormat.of().parseHex(extraction.promptSha256()));
			statement.setBytes(10, HexFormat.of().parseHex(extraction.schemaSha256()));
			statement.setString(11, extraction.mapperContractVersion());
			statement.setString(12, root.get("contextExtraction").toString());
			statement.setString(13, root.get("collectionContext").toString());
			statement.setString(14, root.get("sourcePresentation").toString());
			statement.setString(15, root.get("sharedPlaceClaims").toString());
			statement.setObject(16, write.recordedAt().atOffset(ZoneOffset.UTC));
			bounded(statement, deadline);
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next();
			}
		}
	}

	private void insertChildren(
			Connection connection, SourceContextCacheWrite write, long deadline)
			throws SQLException {
		JsonNode places = readTree(write.digests().canonicalOutputJson()).get("placeContexts");
		boolean quality = SourceContextSnapshot.QUALITY_SCHEMA_VERSION.equals(write.snapshot().schemaVersion());
        try (PreparedStatement statement = connection.prepareStatement(quality ? """
				insert into pinpop.source_place_contexts (
				  source_context_snapshot_id, place_context_id, place_ordinal,
				  identity_context, place_context, schema_version
				) values (?, ?, ?, cast(? as jsonb), cast(? as jsonb), ?)
				""" : "insert into pinpop.source_place_contexts (source_context_snapshot_id, place_context_id, place_ordinal, identity_context, place_context) values (?, ?, ?, cast(? as jsonb), cast(? as jsonb))")) {
			for (int index = 0; index < write.snapshot().placeContexts().size(); index++) {
				SourceContextSnapshot.Place place = write.snapshot().placeContexts().get(index);
				JsonNode json = places.get(index);
				statement.setObject(1, write.proposedSnapshotId());
				statement.setString(2, place.placeContextId());
				statement.setInt(3, place.placeOrdinal());
				statement.setString(4, json.get("identityContext").toString());
				statement.setString(5, json.get("placeContext").toString());
                if (quality) statement.setString(6, write.snapshot().schemaVersion());
				statement.addBatch();
			}
			bounded(statement, deadline);
			int[] inserted = statement.executeBatch();
			if (inserted.length != write.snapshot().placeContexts().size()
					|| Arrays.stream(inserted).anyMatch(count -> count != 1)) {
				throw new IntegrityException();
			}
		}
	}

	private SourceContextCacheRecord select(
			Connection connection,
			SourceContextCacheKey key,
			byte[] expectedOutput,
			String exactCaption,
			long deadline) throws SQLException {
		Parent parent;
		try (PreparedStatement statement = connection.prepareStatement("""
				select id, source_content_sha256, extraction_contract_sha256,
				       extraction_output_sha256, schema_version, model_id, profile_version,
				       policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
				       context_extraction::text, collection_context::text,
				       source_presentation::text, shared_place_claims::text
				from pinpop.source_context_snapshots
				where source_content_sha256 = ? and extraction_contract_sha256 = ?
				""")) {
			statement.setBytes(1, key.sourceContentSha256());
			statement.setBytes(2, key.extractionContractSha256());
			bounded(statement, deadline);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) {
					return null;
				}
				parent = new Parent(
						rows.getObject(1, UUID.class), rows.getBytes(2), rows.getBytes(3),
						rows.getBytes(4), rows.getString(5), rows.getString(6),
						rows.getString(7), rows.getString(8), rows.getBytes(9),
						rows.getBytes(10), rows.getString(11), rows.getString(12),
						rows.getString(13), rows.getString(14), rows.getString(15));
				if (rows.next()) {
					throw new IntegrityException();
				}
			}
		}
		List<Child> children = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				select place_context_id, place_ordinal, identity_context::text,
				       place_context::text
				from pinpop.source_place_contexts
				where source_context_snapshot_id = ? order by place_ordinal
				""")) {
			statement.setObject(1, parent.id());
			bounded(statement, deadline);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					children.add(new Child(
							rows.getString(1), rows.getInt(2), rows.getString(3), rows.getString(4)));
				}
			}
		}
		return record(parent, children, key, expectedOutput, exactCaption);
	}

	private SourceContextCacheRecord record(
			Parent parent, List<Child> children, SourceContextCacheKey key,
			byte[] expectedOutput, String exactCaption) {
		try {
			Map<String, Object> extraction = linked();
			extraction.put("modelId", parent.modelId());
			extraction.put("profileVersion", parent.profileVersion());
			extraction.put("policyVersion", parent.policyVersion());
			extraction.put("promptSha256", HexFormat.of().formatHex(parent.promptSha256()));
			extraction.put("schemaSha256", HexFormat.of().formatHex(parent.schemaSha256()));
			extraction.put("mapperContractVersion", parent.mapperContractVersion());
			List<Object> places = new ArrayList<>();
			for (Child child : children) {
				Map<String, Object> place = linked();
				place.put("placeContextId", child.placeContextId());
				place.put("placeOrdinal", child.placeOrdinal());
				place.put("identityContext", readTree(child.identityContext()));
				place.put("placeContext", readTree(child.placeContext()));
				places.add(place);
			}
			Map<String, Object> root = linked();
			root.put("schemaVersion", parent.schemaVersion());
			root.put("extraction", extraction);
			root.put("contextExtraction", readTree(parent.contextExtraction()));
			root.put("collectionContext", readTree(parent.collectionContext()));
			root.put("sourcePresentation", readTree(parent.sourcePresentation()));
			root.put("sharedPlaceClaims", readTree(parent.sharedPlaceClaims()));
			root.put("placeContexts", places);
			JsonNode tree = readTree(this.mapper.writeValueAsString(root));
			SourceContextSnapshot snapshot = this.canonicalizer.readSnapshot(tree, this.mapper);
			String canonical = this.canonicalizer.canonicalJson(snapshot);
			byte[] output = outputDigest(canonical);
			byte[] contract = contractDigest(extraction);
			if (exactCaption != null) {
				SourceContextDigests requestDigests =
						this.canonicalizer.digests(exactCaption, snapshot);
				if (!Arrays.equals(requestDigests.sourceContentSha256(),
						parent.sourceContentSha256())
						|| !Arrays.equals(requestDigests.extractionContractSha256(), contract)
						|| !Arrays.equals(requestDigests.extractionOutputSha256(), output)) {
					throw new IntegrityException();
				}
			}
			if (!Arrays.equals(parent.sourceContentSha256(), key.sourceContentSha256())
					|| !Arrays.equals(parent.extractionContractSha256(),
							key.extractionContractSha256())
					|| !Arrays.equals(parent.extractionContractSha256(), contract)
					|| !Arrays.equals(parent.extractionOutputSha256(), output)
					|| expectedOutput != null && !Arrays.equals(expectedOutput, output)) {
				throw new IntegrityException();
			}
			return new SourceContextCacheRecord(parent.id(), snapshot,
					new SourceContextDigests(parent.sourceContentSha256(), contract, output, canonical));
		}
		catch (RuntimeException exception) {
			throw exception instanceof IntegrityException
					? exception : new IntegrityException(exception);
		}
	}

	private <T> T boundedOperation(
			long remainingBudgetMillis, T timedOut, CacheOperation<T> operation) {
		if (remainingBudgetMillis < 1) {
			return timedOut;
		}
		long deadline = deadline(remainingBudgetMillis);
		OperationLease lease = new OperationLease();
		Future<T> future = this.checkoutExecutor.submit(() -> operation.run(lease, deadline));
		try {
			return future.get(remainingMillis(deadline), TimeUnit.MILLISECONDS);
		}
		catch (BudgetTimeoutException exception) {
			lease.cancel(this.checkoutExecutor);
			future.cancel(true);
			return timedOut;
		}
		catch (TimeoutException exception) {
			lease.cancel(this.checkoutExecutor);
			future.cancel(true);
			return timedOut;
		}
		catch (InterruptedException exception) {
			lease.cancel(this.checkoutExecutor);
			future.cancel(true);
			Thread.currentThread().interrupt();
			return timedOut;
		}
		catch (ExecutionException exception) {
			if (exception.getCause() instanceof RuntimeException runtime) {
				throw runtime;
			}
			throw new IllegalStateException("source-context cache operation failed",
					exception.getCause());
		}
	}

	private Connection connection(long deadline, OperationLease lease) throws SQLException {
		long remaining = remainingMillis(deadline);
		AtomicInteger ownership = new AtomicInteger();
		AtomicReference<Connection> acquiredReference = new AtomicReference<>();
		Future<Connection> checkout = this.checkoutExecutor.submit((Callable<Connection>) () -> {
			Connection acquired = this.dataSource.getConnection();
			acquiredReference.set(acquired);
			if (ownership.get() == 2 && acquiredReference.compareAndSet(acquired, null)) {
				close(acquired);
			}
			return acquired;
		});
		try {
			Connection acquired = checkout.get(remaining, TimeUnit.MILLISECONDS);
			if (!ownership.compareAndSet(0, 1)) {
				close(acquiredReference.getAndSet(null));
				throw new BudgetTimeoutException();
			}
			acquiredReference.compareAndSet(acquired, null);
			if (!lease.claim(acquired)) {
				close(acquired);
				throw new BudgetTimeoutException();
			}
			return acquired;
		}
		catch (TimeoutException exception) {
			cancelCheckout(ownership, acquiredReference, checkout);
			throw new BudgetTimeoutException();
		}
		catch (InterruptedException exception) {
			cancelCheckout(ownership, acquiredReference, checkout);
			Thread.currentThread().interrupt();
			throw new BudgetTimeoutException();
		}
		catch (ExecutionException exception) {
			if (exception.getCause() instanceof SQLException sql) {
				throw sql;
			}
			throw new SQLException("source-context connection checkout failed", exception.getCause());
		}
	}

	private static void cancelCheckout(
			AtomicInteger ownership,
			AtomicReference<Connection> acquiredReference,
			Future<Connection> checkout) {
		if (ownership.compareAndSet(0, 2)) {
			close(acquiredReference.getAndSet(null));
		}
		checkout.cancel(true);
	}

	private static void configure(
			Connection connection, long deadline, boolean readOnly) throws SQLException {
		connection.setAutoCommit(false);
		connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
		connection.setReadOnly(readOnly);
		int remaining = remainingMillis(deadline);
		int lock = Math.max(1, Math.min(MAX_LOCK_TIMEOUT_MILLIS, remaining));
		int statement = Math.max(1, Math.min(MAX_STATEMENT_TIMEOUT_MILLIS, remaining));
		int transaction = Math.max(1, Math.min(MAX_TRANSACTION_TIMEOUT_MILLIS, remaining));
		try (Statement settings = connection.createStatement()) {
			settings.execute("set local lock_timeout = '" + lock + "ms'");
			settings.execute("set local statement_timeout = '" + statement + "ms'");
			settings.execute("set local transaction_timeout = '" + transaction + "ms'");
		}
	}

	private static void bounded(Statement statement, long deadline) throws SQLException {
		int remaining = remainingMillis(deadline);
		statement.setQueryTimeout(Math.max(1,
				(int) Math.ceil(Math.min(remaining, MAX_STATEMENT_TIMEOUT_MILLIS) / 1_000.0)));
	}

	private JsonNode readTree(String json) {
		try (var parser = this.mapper.createParser(json)) {
			JsonNode tree = this.mapper.readTree(parser);
			if (tree == null || parser.nextToken() != null) {
				throw new IntegrityException();
			}
			return tree;
		}
		catch (RuntimeException exception) {
			throw new IntegrityException(exception);
		}
	}

	private static byte[] contractDigest(Map<String, Object> extraction) {
		return sha256(framed(List.of(
				CONTRACT_CONTEXT,
				(String) extraction.get("modelId"),
				(String) extraction.get("profileVersion"),
				(String) extraction.get("policyVersion"),
				(String) extraction.get("promptSha256"),
				(String) extraction.get("schemaSha256"),
				(String) extraction.get("mapperContractVersion"))));
	}

	private static byte[] outputDigest(String canonical) {
		return sha256(framed(List.of(OUTPUT_CONTEXT, canonical)));
	}

	private static byte[] framed(List<String> values) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		for (String value : values) {
			if (value == null) {
				bytes.write(0);
			}
			else {
				byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
				bytes.write(1);
				bytes.writeBytes(ByteBuffer.allocate(4).putInt(encoded.length).array());
				bytes.writeBytes(encoded);
			}
		}
		return bytes.toByteArray();
	}

	private static byte[] sha256(byte[] value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value);
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private static int remainingMillis(long deadline) {
		long remainingNanos = deadline - System.nanoTime();
		if (remainingNanos <= 0) {
			throw new BudgetTimeoutException();
		}
		long roundedDown = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
		if (roundedDown < 1) {
			throw new BudgetTimeoutException();
		}
		return (int) Math.min(Integer.MAX_VALUE, roundedDown);
	}

	private static long deadline(long remainingBudgetMillis) {
		long nanos = TimeUnit.MILLISECONDS.toNanos(remainingBudgetMillis);
		long now = System.nanoTime();
		return Long.MAX_VALUE - now < nanos ? Long.MAX_VALUE : now + nanos;
	}

	private static SourceContextCacheResult failed(SourceContextCacheResult.Reason reason) {
		return new SourceContextCacheResult.Failed(reason);
	}

	private static ObservedCacheResult observed(
			SourceContextCacheResult.Reason reason, Diagnostic diagnostic) {
		return new ObservedCacheResult(failed(reason), diagnostic);
	}

	private static ObservedCacheResult observedSqlFailure(SQLException exception) {
		SourceContextCacheResult.Reason reason = sqlReason(exception);
		return observed(reason, reason == SourceContextCacheResult.Reason.TIMED_OUT
				? Diagnostic.SQL_TIMEOUT : Diagnostic.SQL_UNAVAILABLE);
	}

	private void observe(Stage stage, ObservedCacheResult observed) {
		try {
			this.logger.info(
					"pipeline stage={} event=OBSERVED outcome={} reason={} diagnostic={}",
					stage(stage, observed), outcome(observed), reason(observed.result()),
					observed.diagnostic());
		}
		catch (RuntimeException ignored) {
			// Logging must not change cache results, connection use, SQL or transaction cleanup.
		}
	}

	private static Outcome outcome(ObservedCacheResult observed) {
		return switch (observed.result()) {
			case SourceContextCacheResult.Found found -> switch (found.origin()) {
				case HIT -> Outcome.HIT;
				case MISS_WON -> Outcome.MISS_WON;
				case MISS_LOST -> Outcome.MISS_LOST;
			};
			case SourceContextCacheResult.NotFound ignored -> Outcome.INELIGIBLE;
			case SourceContextCacheResult.Failed ignored -> Outcome.INELIGIBLE;
		};
	}

	private static Stage stage(Stage operationStage, ObservedCacheResult observed) {
		return switch (observed.diagnostic()) {
			case PRE_SQL_INTEGRITY, STORED_INTEGRITY -> Stage.CACHE_INTEGRITY;
			default -> operationStage;
		};
	}

	private static Reason reason(SourceContextCacheResult result) {
		if (!(result instanceof SourceContextCacheResult.Failed failed)) {
			return Reason.NONE;
		}
		return switch (failed.reason()) {
			case TIMED_OUT -> Reason.TIMED_OUT;
			case INTEGRITY_FAILURE -> Reason.INTEGRITY_FAILURE;
			case UNAVAILABLE -> Reason.UNAVAILABLE;
		};
	}

	private static SourceContextReferenceResolution rejected(
			SourceContextReferenceResolution.Reason reason) {
		return new SourceContextReferenceResolution.Rejected(reason);
	}

	private static SourceContextCacheResult.Reason sqlReason(SQLException exception) {
		return "57014".equals(exception.getSQLState())
				|| "55P03".equals(exception.getSQLState())
				? SourceContextCacheResult.Reason.TIMED_OUT
				: SourceContextCacheResult.Reason.UNAVAILABLE;
	}

	private static void rollback(Connection connection) {
		if (connection != null) {
			try {
				connection.rollback();
			}
			catch (SQLException ignored) {
				// The closed result already hides transport detail.
			}
		}
	}

	private static void close(Connection connection) {
		if (connection != null) {
			try {
				connection.close();
			}
			catch (SQLException ignored) {
				// The operation result has already been closed.
			}
		}
	}

	private static void abortAndClose(Connection connection) {
		try {
			connection.abort(Runnable::run);
		}
		catch (SQLException | RuntimeException ignored) {
			// A best-effort close below still releases drivers that do not implement abort.
		}
		close(connection);
	}

	private static Map<String, Object> linked() {
		return new LinkedHashMap<>();
	}

	@Override
	public void close() {
		this.checkoutExecutor.shutdownNow();
	}

	@FunctionalInterface
	private interface CacheOperation<T> {

		T run(OperationLease lease, long deadline);
	}

	private static final class OperationLease {

		private static final int PENDING = 0;

		private static final int ACTIVE = 1;

		private static final int CANCELLED = 2;

		private static final int DONE = 3;

		private final AtomicInteger state = new AtomicInteger(PENDING);

		private final AtomicReference<Connection> connection = new AtomicReference<>();

		boolean claim(Connection acquired) {
			this.connection.set(acquired);
			if (this.state.compareAndSet(PENDING, ACTIVE)) {
				return true;
			}
			this.connection.compareAndSet(acquired, null);
			return false;
		}

		boolean release(Connection acquired) {
			if (acquired == null || !this.connection.compareAndSet(acquired, null)) {
				return false;
			}
			this.state.compareAndSet(ACTIVE, DONE);
			return true;
		}

		void cancel(ExecutorService executor) {
			int previous = this.state.getAndUpdate(state -> state == DONE ? DONE : CANCELLED);
			if (previous == DONE) {
				return;
			}
			Connection active = this.connection.getAndSet(null);
			if (active != null) {
				executor.submit(() -> abortAndClose(active));
			}
		}
	}

	private record Parent(
			UUID id,
			byte[] sourceContentSha256,
			byte[] extractionContractSha256,
			byte[] extractionOutputSha256,
			String schemaVersion,
			String modelId,
			String profileVersion,
			String policyVersion,
			byte[] promptSha256,
			byte[] schemaSha256,
			String mapperContractVersion,
			String contextExtraction,
			String collectionContext,
			String sourcePresentation,
			String sharedPlaceClaims) {
	}

	private record Child(String placeContextId, int placeOrdinal,
			String identityContext, String placeContext) {
	}

	private record ObservedCacheResult(SourceContextCacheResult result, Diagnostic diagnostic) {

		ObservedCacheResult {
			Objects.requireNonNull(result, "result");
			Objects.requireNonNull(diagnostic, "diagnostic");
		}
	}

	private enum Stage { CACHE_LOOKUP, CACHE_FILL, CACHE_INTEGRITY }

	private enum Outcome { HIT, MISS_WON, MISS_LOST, INELIGIBLE }

	private enum Reason { NONE, TIMED_OUT, INTEGRITY_FAILURE, UNAVAILABLE }

	private enum Diagnostic {
		NONE, BUDGET_EXHAUSTED, PRE_SQL_INTEGRITY, STORED_INTEGRITY,
		SQL_TIMEOUT, SQL_UNAVAILABLE, RUNTIME_UNAVAILABLE
	}

	private static final class BudgetTimeoutException extends RuntimeException {

		private static final long serialVersionUID = 1L;
	}

	private static final class IntegrityException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		IntegrityException() {
		}

		IntegrityException(Throwable cause) {
			super(cause);
		}
	}
}
