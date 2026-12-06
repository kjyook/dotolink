package com.pinpop.placeresolution.bootstrap;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.neutral.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.observability.*;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.infrastructure.neutral.*;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.math.BigDecimal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.beans.factory.ObjectProvider;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.placeresolution.application.port.out.observability.ProviderUsageObserver;
import java.net.http.HttpClient;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.in.NormalizeInstagramUrlUseCase;
import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase;
import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition;
import com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.placeresolution.application.port.in.CheckSourceContextCacheReadinessUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesUseCase;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesV2UseCase;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;
import com.pinpop.placeresolution.application.port.in.SourceContextCacheIdentityUseCase;
import com.pinpop.placeresolution.application.port.out.context.CollectionContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService;
import com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy;
import com.pinpop.placeresolution.application.service.asyncselection.AsyncPlaceResultProjectionService;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofService;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Issuer;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Service;
import com.pinpop.placeresolution.bootstrap.database.SourceContextCacheSchemaRequirement;
import com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV2;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBodyDeadline;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;

/** Owns every place-resolution binding without re-binding another feature's gate or credential. */
@Configuration(proxyBeanMethods = false)
@Conditional(ProviderPipelineRuntimeCondition.class)
public class PlaceResolutionBootstrapConfiguration {

	@Bean
    @ConditionalOnMissingBean(ProviderUsageObserver.class)
    ProviderUsageObserver placeresolutionProviderUsageObserver(ObjectProvider<ProviderTelemetry> telemetry, org.springframework.core.env.Environment environment) {
        ProviderTelemetry target=telemetry.getIfAvailable();
        if(target==null) return ProviderUsageObserver.noop();
        return ProviderUsageObserver.safe(new ProviderUsageObserver() {
            @Override public void activate(String operation,String model) { if (environment.getProperty("pinpop.placeresolution.kakao.enabled", Boolean.class, false)) target.activate("kakao",operation,model); }
            @Override public Call open(String operation,String model) {
                ProviderTelemetry.Call call=target.open("kakao",operation,model);
                return new Call() {
                    @Override public void dispatched() { call.dispatched(); }
                    @Override public void result(String outcome) { call.result(outcome); }
                    @Override public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd) {
                        call.usage(units,complete,state,usd);
                    }
                };
            }
        });
    }


	private static final Duration SOURCE_CONTEXT_CACHE_READINESS_BUDGET = Duration.ofSeconds(5);

	private static final String CACHE_MIGRATION_SQL =
			"select count(distinct version) filter (where version = any (?::text[]) and success) "
					+ "as successful, count(*) filter (where not success) as retained_failures, "
					+ "coalesce(array_agg(distinct version) filter "
					+ "(where success and version is not null), "
					+ "array[]::varchar[]) as successful_versions "
					+ "from public.flyway_schema_history";

	private static final String CACHE_RELATION_SQL =
			"select count(*) from unnest(?) as required(name) "
					+ "where to_regclass(required.name) is null";

	private static final String CACHE_INDEX_SQL = """
			select count(*)
			from unnest(?::text[]) as required(token)
			where not exists (
			  select 1
			  from pg_catalog.pg_index index_entry
			  where index_entry.indexrelid = to_regclass(split_part(required.token, '|', 1))
			    and index_entry.indrelid = to_regclass(split_part(required.token, '|', 2))
			    and index_entry.indisvalid
			    and index_entry.indisready
			)
			""";

	private static final String CACHE_PRIVILEGE_SQL = """
			with required_relation(name) as (
			  select unnest(?::text[])
			), expected_table(relation_name, privilege_type) as (
			  select split_part(token, '|', 1), split_part(token, '|', 2)
			  from unnest(?::text[]) as token
			), actual_table(relation_name, privilege_type) as (
			  select required_relation.name, privilege.privilege_type
			  from required_relation
			  cross join (values
			    ('SELECT'), ('INSERT'), ('UPDATE'), ('DELETE'), ('TRUNCATE'),
			    ('REFERENCES'), ('TRIGGER'), ('MAINTAIN')
			  ) as privilege(privilege_type)
			  where has_table_privilege(
			    current_user, to_regclass(required_relation.name), privilege.privilege_type)
			), expected_column(relation_name, column_name, privilege_type) as (
			  select split_part(token, '|', 1), split_part(token, '|', 2),
			    split_part(token, '|', 3)
			  from unnest(?::text[]) as token
			), actual_column(relation_name, column_name, privilege_type) as (
			  select required_relation.name, attribute_entry.attname, exploded_acl.privilege_type
			  from required_relation
			  join pg_catalog.pg_class relation_entry
			    on relation_entry.oid = to_regclass(required_relation.name)
			  join pg_catalog.pg_attribute attribute_entry
			    on attribute_entry.attrelid = relation_entry.oid
			      and attribute_entry.attnum > 0 and not attribute_entry.attisdropped
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid)
			), unexpected_grant_option(relation_name, column_name, privilege_type) as (
			  select required_relation.name, '', exploded_acl.privilege_type
			  from required_relation
			  join pg_catalog.pg_class relation_entry
			    on relation_entry.oid = to_regclass(required_relation.name)
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(relation_entry.relacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid) and exploded_acl.is_grantable
			  union all
			  select required_relation.name, attribute_entry.attname, exploded_acl.privilege_type
			  from required_relation
			  join pg_catalog.pg_class relation_entry
			    on relation_entry.oid = to_regclass(required_relation.name)
			  join pg_catalog.pg_attribute attribute_entry
			    on attribute_entry.attrelid = relation_entry.oid
			      and attribute_entry.attnum > 0 and not attribute_entry.attisdropped
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  cross join lateral pg_catalog.aclexplode(attribute_entry.attacl) exploded_acl
			  where exploded_acl.grantee in (0, runtime_role.oid) and exploded_acl.is_grantable
			), unexpected_role_membership(relation_name, column_name, privilege_type) as (
			  select '', '', 'MEMBERSHIP'
			  from pg_catalog.pg_auth_members membership
			  join pg_catalog.pg_roles runtime_role on runtime_role.rolname = current_user
			  where (membership.member = runtime_role.oid or membership.roleid = runtime_role.oid)
			    and not (runtime_role.rolname = 'pinpop_auth_runtime'
			      and membership.roleid = runtime_role.oid
			      and (select member_role.rolname from pg_catalog.pg_roles member_role
			        where member_role.oid = membership.member) = 'pinpop_migrator'
			      and membership.admin_option
			      and not membership.inherit_option and not membership.set_option)
			), difference(object_kind, relation_name, column_name, privilege_type) as (
			  (select 'table', relation_name, '', privilege_type from actual_table
			   except select 'table', relation_name, '', privilege_type from expected_table)
			  union all
			  (select 'table', relation_name, '', privilege_type from expected_table
			   except select 'table', relation_name, '', privilege_type from actual_table)
			  union all
			  (select 'column', relation_name, column_name, privilege_type from actual_column
			   except select 'column', relation_name, column_name, privilege_type from expected_column)
			  union all
			  (select 'column', relation_name, column_name, privilege_type from expected_column
			   except select 'column', relation_name, column_name, privilege_type from actual_column)
			  union all
			  select 'grant-option', relation_name, column_name, privilege_type
			  from unexpected_grant_option
			  union all
			  select 'role-membership', relation_name, column_name, privilege_type
			  from unexpected_role_membership
			)
			select count(*) from difference
			""";

	@Bean
	@ConfigurationProperties("pinpop.placeresolution")
	PlaceResolutionProperties placeResolutionProperties() {
		return new PlaceResolutionProperties();
	}

	@Bean
	PlaceResolutionRuntimePolicy placeResolutionRuntimePolicy(
			PlaceResolutionProperties properties,
			org.springframework.core.env.Environment environment,
			ObjectProvider<SourceContextCache> cache) {
		boolean cacheEnabled = properties.getSourceContextCache().isEnabled();
		return new PlaceResolutionRuntimePolicy(
				properties.isEnabled(),
				properties.getKakao().isEnabled(),
				properties.isKakaoConfigured(),
				cacheEnabled,
				cacheEnabled && cache.getIfAvailable() != null);
	}

	@Bean
	PlaceSaveProofService placeSaveProofService(PlaceResolutionProperties properties) {
		PlaceResolutionProperties.SaveProof proof = properties.getSaveProof();
		PlaceSaveProofKeyring keyring = PlaceSaveProofKeyring.parse(
				proof.getKeys(), proof.getActiveKid());
		return new PlaceSaveProofService(keyring, Clock.systemUTC(), new SecureRandom());
	}

	@Bean(destroyMethod = "close")
	@ConditionalOnBean(DataSource.class)
	@ConditionalOnProperty(prefix = "pinpop.placeresolution.source-context-cache",
			name = "enabled", havingValue = "true")
	JdbcSourceContextCacheAdapter sourceContextCache(DataSource dataSource) {
		return new JdbcSourceContextCacheAdapter(dataSource);
	}

    @Bean(destroyMethod="close")
    @ConditionalOnBean(DataSource.class)
    com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheFlightsAdapter sourceContextCacheFlights(
            DataSource dataSource,ObjectProvider<JdbcSourceContextCacheAdapter> cache) {
        return new com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheFlightsAdapter(dataSource,cache.getIfAvailable());
    }

	@Bean
	@ConditionalOnBean(JdbcSourceContextCacheAdapter.class)
	CheckSourceContextCacheReadinessUseCase sourceContextCacheReadiness(
			@Qualifier("postgresqlAuthHealthIndicator") HealthIndicator existingReadiness,
			DataSource dataSource,PlaceResolutionProperties properties,
            ObjectProvider<com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights> flights) {
		return () -> {
			try {
				return org.springframework.boot.health.contributor.Status.UP.equals(
						existingReadiness.health().getStatus())
						&& sourceContextCacheSchemaReady(dataSource)
                        && flights.getIfAvailable()!=null
                        && flights.getIfAvailable().ready(properties.getSourceContextCache().isFlightsEnabled(),1_500);
			}
			catch (RuntimeException unavailable) {
				return false;
			}
		};
	}

	static boolean sourceContextCacheSchemaReady(DataSource dataSource) {
		long deadline = System.nanoTime() + SOURCE_CONTEXT_CACHE_READINESS_BUDGET.toNanos();
		AuthSchemaRequirement requirement = new SourceContextCacheSchemaRequirement();
		try (Connection connection = dataSource.getConnection()) {
			CacheMigrationHistory migrations = cacheMigrationHistory(
					connection, requirement, deadline);
			return migrations.ready()
					&& cacheRelationsReady(connection, requirement, deadline)
					&& cacheIndexesReady(connection, requirement, deadline)
					&& cachePrivilegesReady(connection, requirement, deadline,
							migrations.successfulVersions());
		}
		catch (SQLException | CacheReadinessBudgetExhausted unavailable) {
			return false;
		}
	}

	private static CacheMigrationHistory cacheMigrationHistory(
			Connection connection,
			AuthSchemaRequirement requirement,
			long deadline) throws SQLException {
		Array versions = connection.createArrayOf(
				"text", requirement.requiredMigrationVersions().toArray(String[]::new));
		try (PreparedStatement statement = cacheReadinessStatement(
						connection, CACHE_MIGRATION_SQL, deadline)) {
			statement.setArray(1, versions);
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next() || rows.getLong("retained_failures") != 0
						|| rows.getLong("successful")
								!= requirement.requiredMigrationVersions().size()) {
					return CacheMigrationHistory.notReady();
				}
				Array successful = rows.getArray("successful_versions");
				if (successful == null || !(successful.getArray() instanceof Object[] values)) {
					return CacheMigrationHistory.notReady();
				}
				Set<String> successfulVersions = new LinkedHashSet<>();
				try {
					for (Object value : values) {
						if (!(value instanceof String version)
								|| !version.matches("[1-9][0-9]*")) {
							return CacheMigrationHistory.notReady();
						}
						successfulVersions.add(version);
					}
				}
				finally {
					successful.free();
				}
				return new CacheMigrationHistory(true, successfulVersions);
			}
		}
		finally {
			versions.free();
		}
	}

	private static boolean cacheRelationsReady(
			Connection connection,
			AuthSchemaRequirement requirement,
			long deadline) throws SQLException {
		Array relations = connection.createArrayOf(
				"text", requirement.requiredRelations().toArray(String[]::new));
		try (PreparedStatement statement = cacheReadinessStatement(
						connection, CACHE_RELATION_SQL, deadline)) {
			statement.setArray(1, relations);
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next() && rows.getLong(1) == 0;
			}
		}
		finally {
			relations.free();
		}
	}

	private static boolean cacheIndexesReady(
			Connection connection,
			AuthSchemaRequirement requirement,
			long deadline) throws SQLException {
		String[] required = requirement.requiredIndexes().stream()
				.map(index -> index.index() + "|" + index.relation())
				.toArray(String[]::new);
		Array indexes = connection.createArrayOf("text", required);
		try (PreparedStatement statement = cacheReadinessStatement(
						connection, CACHE_INDEX_SQL, deadline)) {
			statement.setArray(1, indexes);
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next() && rows.getLong(1) == 0;
			}
		}
		finally {
			indexes.free();
		}
	}

	private static boolean cachePrivilegesReady(
			Connection connection,
			AuthSchemaRequirement requirement,
			long deadline,
			Set<String> successfulMigrationVersions) throws SQLException {
		String[] tablePrivileges = requirement.requiredTablePrivileges().stream()
				.map(privilege -> privilege.relation() + "|" + privilege.privilege())
				.toArray(String[]::new);
		List<AuthSchemaRequirement.ColumnPrivilege> effectiveColumns = new ArrayList<>(
				requirement.requiredColumnPrivileges());
		for (AuthSchemaRequirement.MigrationVersionedColumnPrivilege versioned
				: requirement.requiredMigrationVersionedColumnPrivileges()) {
			if (successfulMigrationVersions.contains(versioned.activationMigrationVersion())) {
				effectiveColumns.add(versioned.columnPrivilege());
			}
		}
		String[] columnPrivileges = new LinkedHashSet<>(effectiveColumns).stream()
				.map(privilege -> privilege.relation() + "|" + privilege.column() + "|"
						+ privilege.privilege())
				.toArray(String[]::new);
		List<Array> arrays = new ArrayList<>();
		try {
			arrays.add(connection.createArrayOf(
					"text", requirement.requiredRelations().toArray(String[]::new)));
			arrays.add(connection.createArrayOf("text", tablePrivileges));
			arrays.add(connection.createArrayOf("text", columnPrivileges));
			try (PreparedStatement statement = cacheReadinessStatement(
						connection, CACHE_PRIVILEGE_SQL, deadline)) {
				statement.setArray(1, arrays.get(0));
				statement.setArray(2, arrays.get(1));
				statement.setArray(3, arrays.get(2));
				try (ResultSet rows = statement.executeQuery()) {
					return rows.next() && rows.getLong(1) == 0;
				}
			}
		}
		finally {
			for (Array array : arrays) {
				array.free();
			}
		}
	}

	private record CacheMigrationHistory(boolean ready, Set<String> successfulVersions) {
		private CacheMigrationHistory {
			successfulVersions = Set.copyOf(successfulVersions);
		}

		private static CacheMigrationHistory notReady() {
			return new CacheMigrationHistory(false, Set.of());
		}
	}

	private static PreparedStatement cacheReadinessStatement(
			Connection connection,
			String sql,
			long deadline) throws SQLException {
		long remainingNanos = deadline - System.nanoTime();
		long remainingMillis = remainingNanos / 1_000_000L;
		long remainingSeconds = remainingNanos / 1_000_000_000L;
		if (remainingSeconds < 1) {
			throw new CacheReadinessBudgetExhausted();
		}
		connection.setNetworkTimeout(Runnable::run, (int) remainingMillis);
		PreparedStatement statement = connection.prepareStatement(sql);
		statement.setQueryTimeout((int) Math.min(2, remainingSeconds));
		return statement;
	}

	private static final class CacheReadinessBudgetExhausted extends RuntimeException {

		private static final long serialVersionUID = 1L;

		CacheReadinessBudgetExhausted() {
			super(null, null, false, false);
		}

	}

	@Bean
	@ConditionalOnMissingBean(CheckSourceContextCacheReadinessUseCase.class)
	CheckSourceContextCacheReadinessUseCase disabledSourceContextCacheReadiness() {
		return () -> false;
	}

	@Bean
	@ConditionalOnBean(JdbcSourceContextCacheAdapter.class)
	PlaceSaveProofV2Service placeSaveProofV2Service(
			PlaceSaveProofService v1,
			PlaceResolutionProperties properties,
			JdbcSourceContextCacheAdapter cache) {
		PlaceResolutionProperties.SaveProof proof = properties.getSaveProof();
		PlaceSaveProofKeyring keyring = PlaceSaveProofKeyring.parse(
				proof.getKeys(), proof.getActiveKid());
		return new PlaceSaveProofV2Service(
				v1, keyring, Clock.systemUTC(), new SecureRandom(), cache);
	}

	@Bean
	@ConditionalOnBean(JdbcSourceContextCacheAdapter.class)
	ProjectAsyncPlaceResultUseCase projectAsyncPlaceResultUseCase(
			JdbcSourceContextCacheAdapter cache) {
		return new AsyncPlaceResultProjectionService(cache);
	}

	@Bean(destroyMethod = "close")
	KakaoBodyDeadline kakaoBodyDeadline() {
		return new KakaoBodyDeadline();
	}

	@Bean(destroyMethod = "close")
	@ConditionalOnMissingBean(KakaoHttpTransport.class)
	KakaoHttpTransport kakaoHttpTransport(KakaoBodyDeadline bodyDeadline) {
		return new JdkKakaoHttpTransport(kakaoHttpClient(), bodyDeadline);
	}

	/* Retained for the disabled live-calibration composition's no-argument reflection seam. */
	KakaoHttpTransport kakaoHttpTransport() {
		return new JdkKakaoHttpTransport(kakaoHttpClient());
	}

	private static HttpClient kakaoHttpClient() {
		HttpClient httpClient = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return httpClient;
	}

	@Bean
	@ConditionalOnMissingBean(PlaceLookup.class)
	PlaceLookup placeLookup(
			PlaceResolutionProperties properties,
			KakaoHttpTransport transport,
			ProviderUsageObserver observer) {
		return new ConfiguredKakaoPlaceLookup(properties, transport, observer);
	}

	@Bean
	@ConditionalOnMissingBean(CollectionContextExtraction.class)
	CollectionContextExtraction collectionContextExtraction(
			RunStructuredPromptUseCase runStructuredPrompt) {
		return new ModelInferenceCollectionContextBridge(runStructuredPrompt);
	}

	@Bean(destroyMethod = "close")
	com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics placeExtractionDiagnostics(
			org.springframework.core.env.Environment environment) {
		return new com.pinpop.placeresolution.infrastructure.diagnostics.PrivatePlaceExtractionDiagnostics(
				Boolean.parseBoolean(environment.getProperty("PINPOP_PLACE_EXTRACTION_DIAGNOSTICS_ENABLED", "false")),
				environment.getProperty("PINPOP_PLACE_EXTRACTION_DIAGNOSTICS_DIRECTORY", ""),
				environment.matchesProfiles("worker") ? "WORKER" : "API", java.time.Clock.systemUTC(),
                Boolean.parseBoolean(environment.getProperty("PINPOP_PLACE_EXTRACTION_CONTENT_LOGS_ENABLED", "false")));
	}

	@Bean
	SourceContextCacheIdentityUseCase sourceContextCacheIdentity() {
		SourceContextProfileV2 profile = new SourceContextProfileV2();
		var extraction = profile.extraction();
		byte[] extractionContractSha256 = sha256(List.of(
				"pinpop.source-context.extraction-contract.v1",
				extraction.modelId(),
				extraction.profileVersion(),
				extraction.policyVersion(),
				extraction.promptSha256(),
				extraction.schemaSha256(),
				extraction.mapperContractVersion()));
		return exactCaption -> {
			if (exactCaption == null || exactCaption.isEmpty()) {
				throw new IllegalArgumentException("exact Caption must be present");
			}
			return new SourceContextCacheIdentityUseCase.Identity(
					sha256(List.of("pinpop.source-caption.v1", exactCaption)),
					extractionContractSha256);
		};
	}

	@Bean(destroyMethod = "close")
	KakaoLookupDispatcher kakaoLookupDispatcher(
			PlaceLookup placeLookup,
			ProviderConcurrencyCoordinator concurrency, org.springframework.beans.factory.ObjectProvider<com.pinpop.opsobservability.application.port.in.RuntimeTelemetry> traces) {
		return new KakaoLookupDispatcher(placeLookup, concurrency, traces.getIfAvailable(com.pinpop.opsobservability.application.port.in.RuntimeTelemetry::none));
	}


	@Bean
	@ConditionalOnMissingBean(ResolvePlaceCandidatesUseCase.class)
	PlaceCandidateResolutionService resolvePlaceCandidatesUseCase(
			PlaceResolutionRuntimePolicy runtimePolicy,
			NormalizeInstagramUrlUseCase normalizeInstagramUrl,
			CheckModelInferenceReadinessUseCase modelInferenceReadiness,
			OpenCaptionAcquisitionUseCase captionAcquisition,
			CollectionContextExtraction contextExtraction,
			KakaoLookupDispatcher kakaoLookupDispatcher,
			ProviderConcurrencyCoordinator concurrency,
			PlaceSaveProofIssuer proofIssuer,
			AuthorizeDerivedPersistenceUseCase authorization,
			CheckSourceContextCacheReadinessUseCase cacheReadiness,
			SourceContextExtraction sourceContextExtraction,
			com.pinpop.placeresolution.application.port.in.SourceContextCacheIdentityUseCase cacheIdentity,
			ObjectProvider<SourceContextCache> cache,
			ObjectProvider<PlaceSaveProofV2Issuer> proofV2Issuer,
			com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics diagnostics,
            PlaceResolutionProperties properties,
            ObjectProvider<com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights> flights) {
		return new PlaceCandidateResolutionService(
				runtimePolicy,
				normalizeInstagramUrl,
				modelInferenceReadiness,
				captionAcquisition,
				contextExtraction,
				kakaoLookupDispatcher,
				concurrency,
				proofIssuer,
				authorization,
				cacheReadiness,
				sourceContextExtraction,
				cacheIdentity,
				cache.getIfAvailable(),
				proofV2Issuer.getIfAvailable()).withDiagnostics(diagnostics, new SourceContextProfileV2().extraction())
                .withCacheFlights(flights.getIfAvailable(),properties.getSourceContextCache().isFlightsEnabled(),
                        properties.getSourceContextCache().getFlightWaitMillis());
	}

    @Bean
    com.pinpop.placeresolution.application.port.in.CheckPlaceCandidateRecoveryReadinessUseCase placeCandidateRecoveryReadiness(
            ObjectProvider<org.springframework.jdbc.core.simple.JdbcClient> clients) {
        return () -> {
            var client = clients.getIfAvailable();
            if (client == null) return false;
            try {
                return client.sql("select count(*) from pg_catalog.pg_constraint where connamespace = 'pinpop'::regnamespace "
                        + "and conname in ('source_context_snapshots_quality_shape_check', 'source_place_contexts_quality_identity_check', 'extraction_jobs_result_profile_check', 'extraction_job_results_profile_check')")
                        .query(Integer.class).single() == 4;
            } catch (RuntimeException unavailable) { return false; }
        };
    }

    @Bean
    @ConditionalOnBean(PlaceCandidateResolutionService.class)
    com.pinpop.placeresolution.application.service.QualityPlaceCandidateResolutionService qualityPlaceCandidateResolutionService(
            PlaceCandidateResolutionService pipeline, RunStructuredPromptUseCase inference,
            PlaceResolutionProperties properties,
            com.pinpop.placeresolution.application.port.in.CheckPlaceCandidateRecoveryReadinessUseCase readiness,
            ObjectProvider<com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV4Service> proofs) {
        var profile = new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3();
        var extraction = profile.extraction();
        byte[] contract = sha256(List.of("pinpop.source-context.extraction-contract.v1", extraction.modelId(), extraction.profileVersion(),
                extraction.policyVersion(), extraction.promptSha256(), extraction.schemaSha256(), extraction.mapperContractVersion()));
        SourceContextCacheIdentityUseCase identity = caption -> new SourceContextCacheIdentityUseCase.Identity(
                sha256(List.of("pinpop.source-caption.v1", caption)), contract);
        return new com.pinpop.placeresolution.application.service.QualityPlaceCandidateResolutionService(pipeline,
                new ModelInferenceSourceEntryBridge(inference), extraction, identity, properties::isQualityEnabled,
                readiness::ready, proofs::getIfAvailable, java.time.Clock.systemUTC());
    }

	private static byte[] sha256(List<String> slots) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(
					SourceContextCanonicalizer.framedBytes(slots));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

    private static final org.slf4j.Logger LOGGER=org.slf4j.LoggerFactory.getLogger(PlaceResolutionBootstrapConfiguration.class);
    @Bean @ConfigurationProperties("pinpop.placeresolution.naver") NaverPlaceProperties naverPlaceProperties(){return new NaverPlaceProperties();}
    @Bean NeutralPlaceAccessUseCase neutralPlaceAccessUseCase(NaverPlaceProperties properties,ObjectProvider<DataSource> sources,org.springframework.core.env.Environment environment){
        var rights = new com.pinpop.placeresolution.infrastructure.bookmarkimport.JdbcNaverBookmarkRights(
                () -> sources.getIfAvailable() == null ? null : org.springframework.jdbc.core.simple.JdbcClient.create(jdbc(sources)),
                environment.getProperty("pinpop.naver-bookmark-import.policy-revision", ""));
        return new NeutralPlaceAccessService(owner->new JdbcNeutralPlaceAuthorityStore(jdbc(sources)).current(owner),properties::isEnabled,Clock.systemUTC())
                .withBookmarkRights(revision -> rights.state(revision).readable());
    }
    @Bean NaverCandidateAuthorityUseCase naverCandidateAuthorityUseCase(ObjectProvider<DataSource> sources,NeutralPlaceAccessUseCase access){
        return new NaverCandidateAuthorityService((owner,epoch,tuple,deadline)->new JdbcNeutralIdentityLookupStore(jdbc(sources)).find(owner,epoch,tuple,deadline),access);
    }
    @Bean NaverDiscoveryDispatcher naverDiscoveryDispatcher(KakaoHttpTransport transport,NaverPlaceProperties properties,ProviderConcurrencyCoordinator concurrency,ObjectProvider<ProviderTelemetry> telemetry){
        var observers=new EnumMap<PlaceDiscovery.Kind,ProviderUsageObserver>(PlaceDiscovery.Kind.class);
        for(var kind:PlaceDiscovery.Kind.values())observers.put(kind,observer(kind,telemetry));
        return new NaverDiscoveryDispatcher(new NaverDiscoveryAdapter(transport,NaverDiscoveryAdapter.Endpoints.production(),new NaverDiscoveryAdapter.Credentials(properties.getLocalClientId(),properties.getLocalClientSecret(),properties.getGeocodeClientId(),properties.getGeocodeClientSecret(),properties.getTavilyApiKey()),observers),concurrency);
    }
    @Bean com.pinpop.placeresolution.application.port.in.LookupBookmarkLocalPlace lookupBookmarkLocalPlace(
            NaverDiscoveryDispatcher discovery, ProviderConcurrencyCoordinator concurrency) {
        return new com.pinpop.placeresolution.application.service.BookmarkLocalLookupService(concurrency, discovery, Clock.systemUTC());
    }
    @Bean NaverDurableSourceUseCase naverDurableSourceUseCase(NeutralPlaceAccessUseCase access,ObjectProvider<NaverSelectionProofUseCase> proofs,PlaceResolutionProperties properties){
        return new NaverDurableSourceService(access,proofs::getIfAvailable,Clock.systemUTC(),()->{
            var keys=properties.getSaveProof();return PlaceSaveProofKeyring.parse(keys.getKeys(),keys.getActiveKid());
        },new SecureRandom());
    }
    @Bean @ConditionalOnBean(PlaceCandidateResolutionService.class) NaverSourceResolutionService naverSourceResolutionService(PlaceCandidateResolutionService pipeline,RunStructuredPromptUseCase inference,NaverPlaceProperties properties,
            CheckPlaceCandidateRecoveryReadinessUseCase ready,ProviderConcurrencyCoordinator concurrency,NaverDiscoveryDispatcher discovery,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,
            com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics diagnostics,
            ObjectProvider<com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase> direct,
            ObjectProvider<InstagramOcrMediaUseCase> ocrMedia,
            ObjectProvider<RecognizeImageText> ocrRecognition,
            org.springframework.core.env.Environment environment){
        var profile=new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3();var extraction=profile.extraction();
        byte[] contract=hash(List.of("pinpop.source-context.extraction-contract.v1",extraction.modelId(),extraction.profileVersion(),extraction.policyVersion(),extraction.promptSha256(),extraction.schemaSha256(),extraction.mapperContractVersion()));
        SourceContextCacheIdentityUseCase identity=caption->new SourceContextCacheIdentityUseCase.Identity(hash(List.of("pinpop.source-caption.v1",caption)),contract);
        var service=new NaverSourceResolutionService(pipeline,new ModelInferenceSourceEntryBridge(inference,
                com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY),extraction,identity,properties::isEnabled,
                ()->discovery.configured(PlaceDiscovery.Kind.NAMED_SEARCH)&&ready.ready(),concurrency,new NaverEntryDiscoveryService(discovery,diagnostics),access,identities,Clock.systemUTC());
        var acquisition=direct.getIfAvailable();
        boolean on=environment.matchesProfiles("worker")&&environment.getProperty("pinpop.extraction.direct-acquisition-enabled",Boolean.class,false)
                &&environment.getProperty("pinpop.extraction.providers-enabled",Boolean.class,false);
        if(on&&acquisition==null)throw new IllegalStateException("direct acquisition runtime unavailable");
        boolean instagramOcr = on && environment.getProperty("pinpop.extraction-job.instagram-share-ocr.enabled", Boolean.class, false);
        boolean tiktokOcr = environment.matchesProfiles("worker")
                && environment.getProperty("pinpop.extraction-job.tiktok-carousel-ocr.enabled", Boolean.class, false);
        if (instagramOcr || tiktokOcr)
            service.withInstagramOcr(new InstagramOcrSupplement(
                    ocrMedia::getIfAvailable, () -> {
                        var engine = ocrRecognition.getIfAvailable();
                        if (engine == null) return null;
                        return ocrRecognition(engine);
                    },
                    new ModelInferenceInstagramOcrBridge(inference), concurrency, Clock.systemUTC()));
        return acquisition==null?service:service.withDirectAcquisition(acquisition,on);
    }
    static InstagramOcrRecognition ocrRecognition(RecognizeImageText engine) {
        return new InstagramOcrRecognition() {
            public Result recognize(byte[] bytes,java.time.Instant deadline,java.util.function.BooleanSupplier permitted) {
                return mapped(engine.recognize(bytes,deadline,permitted));
            }
            public Result recognize(byte[] bytes,java.time.Instant deadline,java.util.function.BooleanSupplier permitted,java.util.function.BooleanSupplier authority) {
                return mapped(engine.recognize(bytes,deadline,permitted,authority));
            }
            private Result mapped(RecognizeImageText.Result result) {
                var lines=result.lines().stream().filter(RecognizeImageText.Line::complete).map(line->new Line(line.text(),
                        line.polygon().stream().map(point->new Point(point.x(),point.y())).toList())).toList();
                return new Result(result.status()==RecognizeImageText.Status.SUCCESS,result.conflicts(),lines);
            }
        };
    }
    private static JdbcTemplate jdbc(ObjectProvider<DataSource> sources){var source=sources.getIfAvailable();if(source==null)throw new IllegalStateException("neutral persistence unavailable");return new JdbcTemplate(source);}
    private static byte[] hash(List<String> fields){try{return MessageDigest.getInstance("SHA-256").digest(com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer.framedBytes(fields));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    private static ProviderUsageObserver observer(PlaceDiscovery.Kind kind,ObjectProvider<ProviderTelemetry> targets){
        String provider=switch(kind){case NAMED_SEARCH->"naver_local";case ADDRESS_LOCATION->"naver_geocode";case ADDRESS_CANDIDATES->"tavily";};
        return ProviderUsageObserver.safe(new ProviderUsageObserver(){
            public void activate(String operation,String model){var target=targets.getIfAvailable();if(target!=null)target.activate(provider,operation,model);}
            public Call open(String operation,String model){var target=targets.getIfAvailable();var call=target==null?null:target.open(provider,operation,model);
                return new Call(){public void dispatched(){if(call!=null)call.dispatched();}public void result(String outcome){if(call!=null)call.result(outcome);}public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd){if(call!=null)call.usage(units,complete,state,usd);}
                    public void extractDetail(com.pinpop.placeresolution.application.port.out.observability.TavilyExtractDiagnostic detail){LOGGER.info("place_discovery_extract provider=tavily request_id={} result_count={} failed_count={} failure_reason={} error_message={}",detail.requestId(),detail.resultCount(),detail.failedCount(),detail.reason(),detail.message());}
                    public void discovery(DiscoveryObservation event){LOGGER.info("place_discovery provider={} operation={} envelope={} http_status={} upstream_code={} outcome={} diagnostic_code={} retryable={} elapsed_ms={}",provider,operation,event.envelope(),event.httpStatus(),event.upstreamCode(),event.outcome(),event.diagnostic()==null?null:event.diagnostic().code(),event.diagnostic()==null?null:event.diagnostic().retryable(),event.elapsedMillis());}};}
        });
    }

}
