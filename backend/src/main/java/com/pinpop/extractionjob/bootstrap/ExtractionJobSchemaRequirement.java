package com.pinpop.extractionjob.bootstrap;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

public final class ExtractionJobSchemaRequirement implements AuthSchemaRequirement {
	private final java.util.function.Supplier<org.springframework.jdbc.core.simple.JdbcClient> progressJdbc;

	public ExtractionJobSchemaRequirement() { this.progressJdbc = null; }
	public ExtractionJobSchemaRequirement(java.util.function.Supplier<org.springframework.jdbc.core.simple.JdbcClient> progressJdbc) {
		this.progressJdbc = java.util.Objects.requireNonNull(progressJdbc);
	}

	/** SHA-256 of PostgreSQL 18.4 pg_get_constraintdef(..., true) UTF-8 output. */
	private static final Map<String, String> CHECK_DEFINITIONS = Map.ofEntries(
			Map.entry("saved_place_card_batch_requests_v3_replay_shape_check", "b9a38763509ca9f1116609f14da454a35d56f0b5e3eda1e34a5202f8b25cc6b2"),
			Map.entry("native_notification_devices_generation_check", "1339fc42eb6a5b5ad8ad027abeb98e15c7f761692a8fbc9a0499a2e2224a2796"),
			Map.entry("native_notification_devices_operation_check", "009aedf6e6ef08dd63bc14c48daf8cf7e94b10c0ce977849eb7ae5db5f813e88"),
			Map.entry("native_notification_devices_request_verifier_check", "6892192e5b640dda2e10f8255d6599ebedcc1ea93366f085d41961791cbcab36"),
			Map.entry("native_notification_devices_platform_check", "a9d2246ff335173cc75234980a97a683c30c1d17d9c408b872df3e9fe77c77a0"),
			Map.entry("native_notification_devices_permission_check", "e1634aac649221ee4849b4b455fa6689f35d952271dde844febbd180b15a8ba2"),
			Map.entry("native_notification_devices_status_check", "0699db86f119089ba66b4ff35265a6a8c8b9c20433a016a8142485ebba8a1bfa"),
			Map.entry("native_notification_devices_token_shape_check", "c4d8a4a102788815e430d3e8444ad1b26863fdf691a9ebdc18616fcf63072aa5"),
			Map.entry("native_notification_devices_time_check", "b9ca3713becca328f69d271249dce3237ef2d241dbead8f8aa6b66512ca69864"),
			Map.entry("native_share_ingestion_grants_generation_check", "388781e909c86c7f19ee202d06ea19c0b154340dd2ce0ea11232938672298702"),
			Map.entry("native_share_ingestion_grants_operation_check", "009aedf6e6ef08dd63bc14c48daf8cf7e94b10c0ce977849eb7ae5db5f813e88"),
			Map.entry("native_share_ingestion_grants_digest_check", "3611ec00f43a5918e9ae6d82b6ffe469d8d0d1df3762aee28c39754dad9c9dd7"),
			Map.entry("native_share_ingestion_grants_scope_check", "a32a6c4e59c587d5c00e2ac34695555ea24c54b499448122fc789f5bd4f25f71"),
			Map.entry("native_share_ingestion_grants_secret_shape_check", "df07fa70ae68efe7ccd177389cf6a827715da8a5d14e02c0373b4fb57e13cbd5"),
			Map.entry("native_share_ingestion_grants_device_shape_check", "0b93ebeb42b013dfa588503d14d4fbf1cba2bcaf2220d8d71ce9abd4a5e53692"),
			Map.entry("native_share_ingestion_grants_replay_shape_check", "65da8e44ca6ad62d0c0f6dd32738b4d77f13579d51f14704957d4bbfa843de35"),
			Map.entry("native_share_ingestion_grants_time_check", "52804c5f5360287480eb15993b147cbb7e86af363f09c0ec145729c81ec34a58"),
			Map.entry("extraction_jobs_operation_check", "0dfdbbd3dbdac5c51b3895043442a2b6a6eda20d45dc6d325fdcb59e198c76de"),
			Map.entry("extraction_jobs_hmac_check", "f29316d469b9556e25494da14e06fe121742ee6c92396d5f96c13d4c447e3500"),
			Map.entry("extraction_jobs_binding_shape_check", "7eb3563725f501ee367ace8a5c81a699354b5cc32a350c5d7d550800f4ba565b"),
			Map.entry("extraction_jobs_status_check", "cd6835b02499d7db31352420b979d66d5cc113fe7a2ed37903772c82dc7177dc"),
			Map.entry("extraction_jobs_failure_check", "04c6b1b983bfbd3d7d15d28474509c27c71d27632a9e3cbd451ab9ed469e0c10"),
			Map.entry("extraction_jobs_retryable_check", "8e5b95767c828dbc9b69a86ab1900076dd650fe322ccfc2402ca0a89d25d8e1a"),
			Map.entry("extraction_jobs_candidate_count_check", "072454429a45d06c3841a5a74ca9d8a04b53f11de6431dd9808342b9bdcab49d"),
			Map.entry("extraction_jobs_revision_check", "e9351ce7b6028cc480a17aded19cd6602a27ab55f1f5aefcb4c948931df4f9e2"),
			Map.entry("extraction_jobs_url_shape_check", "a1d194e8a1311b98810c6bad73ed03a357f7d5ae8da022a62b8a14bd7667184b"),
			Map.entry("extraction_jobs_terminal_shape_check", "68be9f761da30ba56dff7e2b518fc80b5ab6af03c01cc61478d4f8bd09f6be1c"),
			Map.entry("extraction_jobs_lease_shape_check", "026a87dc698b69bbd0c931a80840d97a17fd9317dadd50fbfd0b1a2865cc4ca2"),
			Map.entry("extraction_jobs_retention_overlay_check", "3de8a4ad51bce938a4e5785252a6d31e9b927ab06197712cfddadeff770956a1"),
			Map.entry("extraction_jobs_time_check", "ed0d38c6d746c5a667f7bb2cc6d43045e0edeee58643af306fd6a1196714aeca"),
			Map.entry("extraction_job_results_revision_check", "6e4a0e11cfc2e3a9349f78b9b8a98c038a6602007e723543288c482ef5c6a359"),
			Map.entry("extraction_job_results_digest_check", "b14f3ed13e9ae5a38b6ab7778a1cb1f764a7b64a7b953f4c17ba08cc22e72974"),
			Map.entry("extraction_job_results_envelope_check", "39f3c7304b284c9a8a7fa5b2b44016d35c7fb711efb61b55d5d38168f44a8b8a"),
			Map.entry("extraction_job_results_time_check", "cb8732bbe508a9af738721b65ad907513249f37aeae3e26f29d53fe4c80c7d48"),
			Map.entry("extraction_job_outbox_event_check", "83ff9048af1764ec7cafed0cdf408bf3845ce297ad74077291d38884728c33ca"),
			Map.entry("extraction_job_outbox_attempt_check", "8d0aec80cc4cedcf043fd1013badc130a552b7da12d4853ed67b04c0fc70f106"),
			Map.entry("extraction_job_outbox_lease_check", "a773499f736f975dd9ee548153f8a9d915c8eed945454efac42c31ef093f21e4"),
			Map.entry("extraction_job_outbox_resolution_check", "7c903f10133059a203b4fc604c107af91d5849a8181f35f8bac70d4bb2d0fd43"),
			Map.entry("extraction_job_outbox_time_check", "7157ac3e87adaba0ff9e95af41a96507518b505098dbdf798036a44ae22b007c"),
			Map.entry("extraction_job_quotas_count_check", "4d2aad5b2ad0106d928690d00aa3ca7e01afe39c79b22a82a501bc321b9439c6"),
			Map.entry("extraction_job_quotas_time_check", "f5a4b3a67445c98f21a1bd1f2a8fa701cee3a09fea79a7e6693741d5b19a08eb"),
			Map.entry("extraction_job_notifications_revision_check", "85d9613bb6e585667097d43c6a2e642d6e6c8ac40499b3c2845e9a076fc05cc9"),
			Map.entry("extraction_job_notifications_kind_check", "beab7cd081652dce2292c91a89f7e7ccca46426238ef3e2653359d810ac11fd3"),
			Map.entry("extraction_job_notifications_time_check", "a18daa43fecf18b29121ad1fc3536924c6506d1042b0607693c13a4f75e437a1"),
			Map.entry("extraction_job_push_deliveries_revision_check", "bf1dc9596b4c9e87e62cbdc4e48c9ddd1bf79be7555e2760a73ef1bc55c06f38"),
			Map.entry("extraction_job_push_deliveries_event_check", "43a272adef8a34bcdfc707e9674ed9a5e965727f6fe252200c490b94cf63d7ff"),
			Map.entry("extraction_job_push_deliveries_resume_check", "c0bfb35a41407ec4dd2e221c072bb8ced960fdd14c017f55358c96c3af5352a5"),
			Map.entry("extraction_job_push_deliveries_collapse_check", "ab522e21d863f949f5abe9105d160f21a52c217ae0843ea23e10d678f2afab45"),
			Map.entry("extraction_job_push_deliveries_status_check", "ccb40b599d24dd13415f4a57503e375d0be7bb49848c5c301251d4a2360ae9bc"),
			Map.entry("extraction_job_push_deliveries_attempt_check", "658e8ea2ab5fb0f9b6569cd093344e5a4159ee79224942c71bb3744294bc0eae"),
			Map.entry("extraction_job_push_deliveries_lease_check", "a773499f736f975dd9ee548153f8a9d915c8eed945454efac42c31ef093f21e4"),
			Map.entry("extraction_job_push_deliveries_time_check", "718928a006d085ea29a452645bbf6c1093c28e3412f1000c211496e547255ae1"));

	/** V12 changes only these three checks; V11 readers must remain ready during rollout. */
	private static final Map<String, String> V12_CHECK_DEFINITIONS = Map.of(
			"extraction_jobs_failure_check", "a576dbe5808d5cdeab164e055129abbf4f02fb4e900a230cb3d37df148846010",
			"extraction_jobs_retryable_check", "f82132463ca089bacc06c7c23fcf29ce2471363145c0dbb0b42c094bdd9cc14e",
			"extraction_job_quotas_count_check", "87a944017223a8a3c392e1d13ad0883672504819b1cf7906bf9766296104bc7a");

	/** V13 retains a zero-candidate quality result until its retention withdrawal. */
	private static final Map<String, String> V13_CHECK_DEFINITIONS = Map.of(
			"extraction_jobs_retention_overlay_check", "5ca63f2f26fbcf93be6a8b15431120cd6522871abbac48eb70d12c035bdfe585");

	private static final List<String> RELATIONS = List.of(
			"pinpop.native_notification_devices",
			"pinpop.native_share_ingestion_grants",
			"pinpop.extraction_jobs",
			"pinpop.extraction_job_results",
			"pinpop.extraction_job_outbox",
			"pinpop.extraction_job_quotas",
			"pinpop.extraction_job_notifications",
			"pinpop.extraction_job_push_deliveries");


    @Override public Snapshot snapshot(ReadinessContext context)throws java.sql.SQLException {
        var progress=context.probe(new CatalogProbeRequest(List.of(),List.of(new ColumnKey("pinpop.extraction_jobs","progress_stage")),List.of()));
        var grants=new ArrayList<MigrationVersionedColumnPrivilege>();
        if(progress.column("pinpop.extraction_jobs","progress_stage").map(ColumnMetadata::updateGranted).orElse(false))
            grants.add(new MigrationVersionedColumnPrivilege(new ColumnPrivilege("pinpop.extraction_jobs","progress_stage","UPDATE"),"21"));
        var diagnosticColumns=List.of("failure_diagnostic_stage","failure_diagnostic_code","failure_diagnostic_retryable");
        var observed=context.probe(new CatalogProbeRequest(List.of(),diagnosticColumns.stream().map(c->new ColumnKey("pinpop.extraction_jobs",c)).toList(),List.of(new CheckKey("pinpop.extraction_jobs","extraction_jobs_failure_diagnostic_check"))));
        boolean migrated=context.migrationSucceeded("26");
        if(!migrated&&!observed.isEmpty())throw new SchemaProbeException();
        var columns=new ArrayList<ColumnRequirement>();var checks=new ArrayList<>(requiredCheckConstraints());var versions=new ArrayList<>(requiredMigrationVersions());
        if(migrated){versions.add("26");for(String column:diagnosticColumns){
            columns.add(new ColumnRequirement("pinpop.extraction_jobs",column,column.endsWith("retryable")?"boolean":"text",false,null));
            grants.add(new MigrationVersionedColumnPrivilege(new ColumnPrivilege("pinpop.extraction_jobs",column,"UPDATE"),"26"));}
            checks.add(new CheckConstraintRequirement("extraction_jobs_failure_diagnostic_check","pinpop.extraction_jobs","e426a01fa09fae809ca255d34bcd41b2745e8f5d7b43421b71147f35c6ee2730"));}
        var trace=context.probe(new CatalogProbeRequest(List.of(),List.of(new ColumnKey("pinpop.extraction_jobs","origin_traceparent")),List.of()));
        boolean traceMigrated=context.migrationSucceeded("41");
        if(!traceMigrated&&!trace.isEmpty())throw new SchemaProbeException();
        if(traceMigrated){
            var column=trace.column("pinpop.extraction_jobs","origin_traceparent").orElseThrow(SchemaProbeException::new);
            if(!"character varying(55)".equals(column.formattedType())||column.notNull()
                    ||!"NULL::character varying".equals(column.defaultExpression())||column.updateGranted())
                throw new SchemaProbeException();
            versions.add("41");
        }
        if(context.migrationSucceeded("44")) {
            versions.add("44");
            checks.removeIf(c->c.constraint().equals("extraction_job_push_deliveries_event_check"));
            checks.add(new CheckConstraintRequirement("extraction_job_push_deliveries_event_check","pinpop.extraction_job_push_deliveries",
                context.migrationSucceeded("49")?com.pinpop.extractionjob.infrastructure.persistence.ExtractionCompletionReadiness.PUSH_CHECK_SHA256:com.pinpop.extractionjob.infrastructure.persistence.ExtractionFailurePushReadiness.CHECK_SHA256));
        }
        var relations=new ArrayList<>(requiredRelations());var tableGrants=new ArrayList<>(requiredTablePrivileges());
        var completion=context.probe(new CatalogProbeRequest(List.of("pinpop.extraction_job_completions"),List.of(new ColumnKey("pinpop.native_notification_devices","hybrid_completion")),List.of()));
        if(!context.migrationSucceeded("49")&&!completion.isEmpty())throw new SchemaProbeException();
        if(context.migrationSucceeded("49")){
            versions.add("49");relations.add("pinpop.extraction_job_completions");
            tableGrants.add(new TablePrivilege("pinpop.extraction_job_completions","SELECT"));tableGrants.add(new TablePrivilege("pinpop.extraction_job_completions","INSERT"));
            var capability=completion.column("pinpop.native_notification_devices","hybrid_completion").orElseThrow(SchemaProbeException::new);
            if(!"boolean".equals(capability.formattedType())||!capability.notNull()||!"false".equals(capability.defaultExpression()))throw new SchemaProbeException();
            grants.add(new MigrationVersionedColumnPrivilege(new ColumnPrivilege("pinpop.native_notification_devices","hybrid_completion","UPDATE"),"49"));
            for(String column:List.of("outcome","reason","saved_place_count","created_place_count","newly_linked_place_count","result_revision","result_digest","eligibility","selection_digest","receipt_key","completed_at"))
                grants.add(new MigrationVersionedColumnPrivilege(new ColumnPrivilege("pinpop.extraction_job_completions",column,"UPDATE"),"49"));
        }
        var tiktok = context.probe(new CatalogProbeRequest(
                List.of("pinpop.tiktok_admission_state"),
                List.of(new ColumnKey("pinpop.extraction_jobs", "source_platform")),
                List.of(new CheckKey("pinpop.extraction_jobs", "extraction_jobs_source_platform_check"))));
        boolean youtube = context.migrationSucceeded("63");
        if (context.migrationSucceeded("55")) {
            var platform = tiktok.column("pinpop.extraction_jobs", "source_platform").orElseThrow(SchemaProbeException::new);
            if (platform.updateGranted()) throw new SchemaProbeException();
            versions.add("55");
            relations.add("pinpop.tiktok_admission_state");
            columns.add(new ColumnRequirement("pinpop.extraction_jobs", "source_platform", "text", true, "'INSTAGRAM'::text"));
            columns.add(new ColumnRequirement("pinpop.tiktok_admission_state", "singleton", "boolean", true, null));
            columns.add(new ColumnRequirement("pinpop.tiktok_admission_state", "enabled", "boolean", true, "false"));
            tableGrants.add(new TablePrivilege("pinpop.tiktok_admission_state", "SELECT"));
            checks.add(new CheckConstraintRequirement("extraction_jobs_source_platform_check", "pinpop.extraction_jobs",
                    youtube ? "bdd19cad767f44e3097d1e84d3115a86451dcca43f2519172c0eb2e7247f4f87"
                            : "c9be398770c11997dbb193b31b60406dce960ce99473d787789d6073afb346d8"));
            checks.add(new CheckConstraintRequirement("tiktok_admission_state_singleton_check", "pinpop.tiktok_admission_state",
                    "0a780c77dfabbc15def3d17957997d352de196c1233a0d25fccc97a40d2d6f41"));
        } else if (youtube || !tiktok.isEmpty()) {
            throw new SchemaProbeException();
        }
        String youtubeGate = "pinpop.youtube_admission_state";
        var youtubeColumns = List.of(new ColumnKey(youtubeGate, "singleton"), new ColumnKey(youtubeGate, "enabled"));
        var youtubeCatalog = context.probe(new CatalogProbeRequest(List.of(youtubeGate), youtubeColumns, List.of()));
        if (youtube) {
            if (youtubeCatalog.columns().size() != youtubeColumns.size()
                    || youtubeCatalog.columns().stream().anyMatch(ColumnMetadata::updateGranted)) {
                throw new SchemaProbeException();
            }
            versions.add("63");
            relations.add(youtubeGate);
            columns.add(new ColumnRequirement(youtubeGate, "singleton", "boolean", true, null));
            columns.add(new ColumnRequirement(youtubeGate, "enabled", "boolean", true, "false"));
            tableGrants.add(new TablePrivilege(youtubeGate, "SELECT"));
            checks.add(new CheckConstraintRequirement("youtube_admission_state_singleton_check", youtubeGate,
                    "0a780c77dfabbc15def3d17957997d352de196c1233a0d25fccc97a40d2d6f41"));
        } else if (!youtubeCatalog.isEmpty()) {
            throw new SchemaProbeException();
        }
        return new Snapshot(relations,versions,columns,requiredRelationalConstraints(),tableGrants,requiredColumnPrivileges(),grants,requiredIndexes(),checks);
    }

	@Override public List<String> requiredRelations() { return RELATIONS; }
	@Override public List<String> requiredMigrationVersions() { return List.of("11"); }

	@Override
	public List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
		// The optional checkpoint ACL may be absent during rollout. Admit precisely
		// this grant when present; its absence must not disable the legacy Job API.
		if (this.progressJdbc != null) {
			var jdbc = this.progressJdbc.get();
			if (jdbc == null || !Boolean.TRUE.equals(jdbc.sql("""
					select exists (select 1 from pg_attribute a
					where a.attrelid = to_regclass('pinpop.extraction_jobs')
					and a.attname = 'progress_stage' and not a.attisdropped
					and has_column_privilege(a.attrelid, a.attnum, 'UPDATE'))
					""").query(Boolean.class).single())) return List.of();
		}
		return List.of(new MigrationVersionedColumnPrivilege(
				new ColumnPrivilege("pinpop.extraction_jobs", "progress_stage", "UPDATE"), "21"));
	}

	@Override
	public List<TablePrivilege> requiredTablePrivileges() {
		List<TablePrivilege> result = new ArrayList<>();
		for (String relation : RELATIONS) {
			result.add(new TablePrivilege(relation, "SELECT"));
			result.add(new TablePrivilege(relation, "INSERT"));
		}
		for (String relation : List.of(
				"pinpop.native_notification_devices",
				"pinpop.native_share_ingestion_grants",
				"pinpop.extraction_jobs",
				"pinpop.extraction_job_results",
				"pinpop.extraction_job_outbox",
				"pinpop.extraction_job_quotas",
				"pinpop.extraction_job_notifications",
				"pinpop.extraction_job_push_deliveries")) {
			result.add(new TablePrivilege(relation, "DELETE"));
		}
		return List.copyOf(result);
	}

	@Override
	public List<ColumnPrivilege> requiredColumnPrivileges() {
		List<ColumnPrivilege> result = new ArrayList<>();
		add(result, "pinpop.extraction_jobs", "status", "failure_code", "retryable",
				"operation", "parent_job_id", "frozen_device_id", "frozen_device_generation",
				"frozen_grant_id", "frozen_grant_generation", "tombstoned_at",
				"candidate_count", "revision", "notification_revision", "attempt_count",
				"processing_fence", "lease_token", "lease_until",
				"provider_dispatch_started_at", "completed_at", "dismissed_at",
				"retention_revoked_at", "updated_at", "url_key_id", "url_nonce",
				"url_ciphertext");
		add(result, "pinpop.extraction_job_results", "result_key_id", "result_nonce",
				"result_ciphertext");
		add(result, "pinpop.extraction_job_outbox", "due_at", "lease_token", "lease_until",
				"attempt_count", "published_at", "cancelled_at", "updated_at");
		add(result, "pinpop.extraction_job_quotas", "accepted_count", "grant_issued_count",
				"updated_at");
		add(result, "pinpop.extraction_job_notifications", "notification_revision", "kind",
				"read_revision", "occurred_at", "expires_at");
		add(result, "pinpop.native_share_ingestion_grants", "installation_generation",
				"grant_generation", "client_request_id", "last_operation",
				"request_digest_key_id", "request_digest",
				"grant_verifier_key_id", "grant_verifier", "bound_device_id",
				"bound_device_generation", "replay_key_id", "replay_nonce", "replay_ciphertext",
				"replay_expires_at", "expires_at", "revoked_at", "updated_at");
		add(result, "pinpop.native_notification_devices", "session_id", "installation_generation",
				"client_generation", "last_operation", "last_request_key_id",
				"last_request_verifier", "token_digest_key_id",
				"token_digest", "token_key_id", "token_nonce", "token_ciphertext", "environment",
				"bundle_id", "permission", "status", "last_seen_at", "expires_at", "revoked_at",
				"updated_at");
		add(result, "pinpop.extraction_job_push_deliveries", "resume_key_id", "resume_nonce",
				"resume_ciphertext", "status", "attempt_count", "due_at", "lease_token",
				"lease_until", "apns_accepted_at", "cancelled_at", "updated_at");
		return List.copyOf(result);
	}

	@Override
	public List<IndexRequirement> requiredIndexes() {
		return List.of(
				new IndexRequirement("pinpop.native_notification_devices_active_token_idx", "pinpop.native_notification_devices"),
				new IndexRequirement("pinpop.native_notification_devices_expiry_idx", "pinpop.native_notification_devices"),
				new IndexRequirement("pinpop.native_share_ingestion_grants_one_active_idx", "pinpop.native_share_ingestion_grants"),
				new IndexRequirement("pinpop.native_share_ingestion_grants_verifier_idx", "pinpop.native_share_ingestion_grants"),
				new IndexRequirement("pinpop.extraction_jobs_owner_queue_idx", "pinpop.extraction_jobs"),
				new IndexRequirement("pinpop.extraction_jobs_nonterminal_idx", "pinpop.extraction_jobs"),
				new IndexRequirement("pinpop.extraction_jobs_retention_idx", "pinpop.extraction_jobs"),
				new IndexRequirement("pinpop.extraction_job_outbox_job_run_uq", "pinpop.extraction_job_outbox"),
				new IndexRequirement("pinpop.extraction_job_outbox_due_idx", "pinpop.extraction_job_outbox"),
				new IndexRequirement("pinpop.extraction_job_notifications_owner_latest_idx", "pinpop.extraction_job_notifications"),
				new IndexRequirement("pinpop.extraction_job_push_deliveries_due_idx", "pinpop.extraction_job_push_deliveries"),
				new IndexRequirement("pinpop.extraction_job_push_deliveries_resume_idx", "pinpop.extraction_job_push_deliveries"));
	}

	@Override
	public List<CheckConstraintRequirement> requiredCheckConstraints() {
		List<CheckConstraintRequirement> result = new ArrayList<>();
		checks(result, "pinpop.saved_place_card_batch_requests",
				"saved_place_card_batch_requests_v3_replay_shape_check");
		checks(result, "pinpop.native_notification_devices",
				"native_notification_devices_generation_check",
				"native_notification_devices_operation_check",
				"native_notification_devices_request_verifier_check",
				"native_notification_devices_platform_check",
				"native_notification_devices_permission_check",
				"native_notification_devices_status_check",
				"native_notification_devices_token_shape_check",
				"native_notification_devices_time_check");
		checks(result, "pinpop.native_share_ingestion_grants",
				"native_share_ingestion_grants_generation_check",
				"native_share_ingestion_grants_operation_check",
				"native_share_ingestion_grants_digest_check",
				"native_share_ingestion_grants_scope_check",
				"native_share_ingestion_grants_secret_shape_check",
				"native_share_ingestion_grants_device_shape_check",
				"native_share_ingestion_grants_replay_shape_check",
				"native_share_ingestion_grants_time_check");
		checks(result, "pinpop.extraction_jobs",
				"extraction_jobs_operation_check", "extraction_jobs_hmac_check",
				"extraction_jobs_binding_shape_check", "extraction_jobs_status_check",
				"extraction_jobs_failure_check", "extraction_jobs_retryable_check",
				"extraction_jobs_candidate_count_check", "extraction_jobs_revision_check",
				"extraction_jobs_url_shape_check", "extraction_jobs_terminal_shape_check",
				"extraction_jobs_lease_shape_check", "extraction_jobs_retention_overlay_check",
				"extraction_jobs_time_check");
		checks(result, "pinpop.extraction_job_results",
				"extraction_job_results_revision_check",
				"extraction_job_results_digest_check",
				"extraction_job_results_envelope_check",
				"extraction_job_results_time_check");
		checks(result, "pinpop.extraction_job_outbox",
				"extraction_job_outbox_event_check", "extraction_job_outbox_attempt_check",
				"extraction_job_outbox_lease_check", "extraction_job_outbox_resolution_check",
				"extraction_job_outbox_time_check");
		checks(result, "pinpop.extraction_job_quotas",
				"extraction_job_quotas_count_check", "extraction_job_quotas_time_check");
		checks(result, "pinpop.extraction_job_notifications",
				"extraction_job_notifications_revision_check",
				"extraction_job_notifications_kind_check",
				"extraction_job_notifications_time_check");
		checks(result, "pinpop.extraction_job_push_deliveries",
				"extraction_job_push_deliveries_revision_check",
				"extraction_job_push_deliveries_event_check",
				"extraction_job_push_deliveries_resume_check",
				"extraction_job_push_deliveries_collapse_check",
				"extraction_job_push_deliveries_status_check",
				"extraction_job_push_deliveries_attempt_check",
				"extraction_job_push_deliveries_lease_check",
				"extraction_job_push_deliveries_time_check");
		return List.copyOf(result);
	}

	private static void add(List<ColumnPrivilege> target, String relation, String... columns) {
		for (String column : columns) target.add(new ColumnPrivilege(relation, column, "UPDATE"));
	}

	private static void checks(List<CheckConstraintRequirement> target,
			String relation, String... constraints) {
		for (String constraint : constraints) {
			String definition = CHECK_DEFINITIONS.get(constraint);
			if (definition == null) {
				throw new IllegalStateException("missing CHECK definition fingerprint");
			}
			List<String> alternatives = new ArrayList<>();
			String v12Definition = V12_CHECK_DEFINITIONS.get(constraint);
			String v13Definition = V13_CHECK_DEFINITIONS.get(constraint);
			if (v12Definition != null) alternatives.add(v12Definition);
			if (v13Definition != null) alternatives.add(v13Definition);
			target.add(new CheckConstraintRequirement(constraint, relation, definition,
					alternatives));
		}
	}
}
