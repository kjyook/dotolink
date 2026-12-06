package com.pinpop.auth.bootstrap.persistence;

import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** Exact V2/V22 readiness inventory contributed to the PP-135 additive seam. */
final class AuthPersistenceSchemaRequirement implements AuthSchemaRequirement {

	private static final List<String> RELATIONS = List.of(
			"pinpop.auth_users",
			"pinpop.auth_user_profiles",
			"pinpop.auth_oauth_identities",
			"pinpop.auth_policy_acceptances",
			"pinpop.auth_login_attempts",
			"pinpop.auth_sessions",
			"pinpop.auth_access_credentials",
			"pinpop.auth_refresh_credentials",
			"pinpop.auth_native_tickets",
			"pinpop.auth_signup_continuations",
			"pinpop.auth_withdrawal_tombstones",
			"pinpop.auth_unlink_events",
			"pinpop.auth_crypto_metadata",
			"pinpop.auth_security_order_seq");

	@Override
	public List<String> requiredRelations() {
		return RELATIONS;
	}

    @Override public List<String> requiredMigrationVersions() { return List.of("22"); }
    @Override public List<ColumnRequirement> requiredColumns() { return List.of(
        new ColumnRequirement("pinpop.auth_login_attempts", "provider", "text", true, "'kakao'::text"),
        new ColumnRequirement("pinpop.auth_login_attempts", "apple_nonce_digest", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_login_attempts", "apple_client_id", "text", false, null),
        new ColumnRequirement("pinpop.auth_native_tickets", "provider", "text", true, "'kakao'::text"),
        new ColumnRequirement("pinpop.auth_oauth_identities", "apple_refresh_ciphertext", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_oauth_identities", "apple_refresh_key_id", "text", false, null),
        new ColumnRequirement("pinpop.auth_oauth_identities", "apple_refresh_nonce", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_signup_continuations", "apple_refresh_ciphertext", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_signup_continuations", "apple_refresh_key_id", "text", false, null),
        new ColumnRequirement("pinpop.auth_signup_continuations", "apple_refresh_nonce", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_withdrawal_tombstones", "apple_refresh_ciphertext", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_withdrawal_tombstones", "apple_refresh_key_id", "text", false, null),
        new ColumnRequirement("pinpop.auth_withdrawal_tombstones", "apple_refresh_nonce", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_oauth_identities", "apple_grant_generation", "uuid", false, null),
        new ColumnRequirement("pinpop.auth_oauth_identities", "apple_grant_last_check_at", "timestamp with time zone", false, null),
        new ColumnRequirement("pinpop.auth_user_profiles", "email_ciphertext", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_user_profiles", "email_key_id", "text", false, null),
        new ColumnRequirement("pinpop.auth_user_profiles", "email_nonce", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_user_profiles", "name_ciphertext", "bytea", false, null),
        new ColumnRequirement("pinpop.auth_user_profiles", "name_key_id", "text", false, null),
        new ColumnRequirement("pinpop.auth_user_profiles", "name_nonce", "bytea", false, null)
    ); }
    @Override public List<CheckConstraintRequirement> requiredCheckConstraints() { return List.of(
        new CheckConstraintRequirement("auth_login_attempts_apple_material_check", "pinpop.auth_login_attempts", "bbfb4e474daf2fe4fd9a9c0340e141ce3f2a0bbaa68dffe8f6d37fb4116a4778"),
        new CheckConstraintRequirement("auth_login_attempts_provider_check", "pinpop.auth_login_attempts", "d515127ce400170d3fda10a7bcee61e76a939be20027688487833fd3a338757a"),
        new CheckConstraintRequirement("auth_login_attempts_secret_lifecycle_check", "pinpop.auth_login_attempts", "a2a8cfbb4c3e64322b1b2e50b4743fb9ad160afc530f0a56b4e162ce20b2b3d2"),
        new CheckConstraintRequirement("auth_native_tickets_provider_check", "pinpop.auth_native_tickets", "d515127ce400170d3fda10a7bcee61e76a939be20027688487833fd3a338757a"),
        new CheckConstraintRequirement("auth_native_tickets_state_shape_check", "pinpop.auth_native_tickets", "e42ed39b7cf5f18c5a35075d7d34e5ea87cc1cfb5752da49634a6b9e59bfdca1"),
        new CheckConstraintRequirement("auth_oauth_identities_apple_grant_check", "pinpop.auth_oauth_identities", "b09bed0e79670c6d7ee4e61ebb224b24eac9d9ed4244a648ed8efed06bddc627"),
        new CheckConstraintRequirement("auth_oauth_identities_apple_token_check", "pinpop.auth_oauth_identities", "39dcfc1235da2c3e180540e26a24b00de14d7fe57d7e7e69c5313c995c9411a6"),
        new CheckConstraintRequirement("auth_oauth_identities_provider_check", "pinpop.auth_oauth_identities", "d515127ce400170d3fda10a7bcee61e76a939be20027688487833fd3a338757a"),
        new CheckConstraintRequirement("auth_sessions_closed_reason_check", "pinpop.auth_sessions", "f4f6417bb5a2eccb824c9df6273c45e4aae0e00fd70fba3e8c31bd0e91a3833c"),
        new CheckConstraintRequirement("auth_signup_continuations_apple_channel_check", "pinpop.auth_signup_continuations", "732808cdf5fa576a01d4925c1ad63dbab167fe6a7cc3a95b2d1e768b39514602"),
        new CheckConstraintRequirement("auth_signup_continuations_apple_token_check", "pinpop.auth_signup_continuations", "39dcfc1235da2c3e180540e26a24b00de14d7fe57d7e7e69c5313c995c9411a6"),
        new CheckConstraintRequirement("auth_signup_continuations_provider_check", "pinpop.auth_signup_continuations", "d515127ce400170d3fda10a7bcee61e76a939be20027688487833fd3a338757a"),
        new CheckConstraintRequirement("auth_signup_continuations_state_shape_check", "pinpop.auth_signup_continuations", "44757cb5b2e40816d1b7d15c445877bc9e7a62d8082939e24121e3aa95777af9"),
        new CheckConstraintRequirement("auth_signup_continuations_token_lifecycle_check", "pinpop.auth_signup_continuations", "6651bee968fa8a4cb688181d233fa16caea14a364e4a66b6e80e7d65fa4f8120"),
        new CheckConstraintRequirement("auth_user_profiles_email_material_check", "pinpop.auth_user_profiles", "107a36915fdd45a38993fba6fdb5b3880870760fa901c3cc519bc818a7544826"),
        new CheckConstraintRequirement("auth_user_profiles_name_material_check", "pinpop.auth_user_profiles", "3841af634b98baa7c5a0ff4d75dc6447f4f5f97a48122f40e9ffb380c611e60c"),
        new CheckConstraintRequirement("auth_user_profiles_provider_profile_check", "pinpop.auth_user_profiles", "00f9ddfef6952276d3e00ffe94b06f469637f52707d4f16f6ca9c6e0a5b2f129"),
        new CheckConstraintRequirement("auth_user_profiles_source_check", "pinpop.auth_user_profiles", "ba962069719df4e5f4a14b3f773952dfb8e94634ed166720f604ec145394fe9b"),
        new CheckConstraintRequirement("auth_withdrawal_tombstones_apple_token_check", "pinpop.auth_withdrawal_tombstones", "39dcfc1235da2c3e180540e26a24b00de14d7fe57d7e7e69c5313c995c9411a6"),
        new CheckConstraintRequirement("auth_withdrawal_tombstones_lookup_shape_check", "pinpop.auth_withdrawal_tombstones", "e31e987cb0e9811489b7695a47a4bae75cac0e41647d83c7d1303671f7e22810"),
        new CheckConstraintRequirement("auth_withdrawal_tombstones_provider_check", "pinpop.auth_withdrawal_tombstones", "79a8007ba2caf7c2358281648b93170991caff69a0e6933fea24c1162365b58b"),
        new CheckConstraintRequirement("auth_withdrawal_tombstones_token_lifecycle_check", "pinpop.auth_withdrawal_tombstones", "f791ffb929681c4bbb9bbe5fd22fa268da7878463d834b71b24727b54790fe0b")
    ); }
    @Override public List<RelationalConstraintRequirement> requiredRelationalConstraints() { return List.of(
        new RelationalConstraintRequirement("pinpop.auth_login_attempts", "auth_login_attempts_provider_identity_unique", "u", "883196936b10b3e811798e035160420f381d15c865d90cc2cf39c9d9c1521648"),
        new RelationalConstraintRequirement("pinpop.auth_native_tickets", "auth_native_tickets_attempt_provider_fk", "f", "f55bde2488f8fff8073bc66efadbc84b59cd8c0b8f828d837f448df3b91e4852", "8c9dc7df65f52622d1df610410a916f632f4c30157cd8fb70a74dc8a3594e65d"),
        new RelationalConstraintRequirement("pinpop.auth_signup_continuations", "auth_signup_continuations_attempt_provider_fk", "f", "f55bde2488f8fff8073bc66efadbc84b59cd8c0b8f828d837f448df3b91e4852", "8c9dc7df65f52622d1df610410a916f632f4c30157cd8fb70a74dc8a3594e65d")
    ); }
}
