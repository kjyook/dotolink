BEGIN;
SET CONSTRAINTS ALL DEFERRED;

WITH fixture(marker, place_id, snapshot_id) AS (
	SELECT marker,
		('19200000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
		('19300000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid
	FROM generate_series(1, 50000) marker
)
INSERT INTO pinpop.provider_places (
	id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
)
SELECT place_id, 'KAKAO', (19200000 + marker)::text, snapshot_id,
	timestamptz '2026-09-01 00:00:00+00' + marker * interval '1 second',
	timestamptz '2026-09-01 00:00:00+00' + marker * interval '1 second'
FROM fixture;

WITH fixture(marker, place_id, snapshot_id) AS (
	SELECT marker,
		('19200000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
		('19300000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid
	FROM generate_series(1, 50000) marker
)
INSERT INTO pinpop.provider_place_snapshots (
	id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
	observation_digest, recorded_at, place_name, longitude, latitude, place_url
)
SELECT snapshot_id, place_id,
	timestamptz '2026-09-01 00:00:00+00' + marker * interval '1 second', 1,
	decode(md5('provider-a-' || marker) || md5('provider-b-' || marker), 'hex'),
	timestamptz '2026-09-01 00:00:00+00' + marker * interval '1 second',
	CASE WHEN marker = 191 THEN 'rareproviderneedle' ELSE 'provider-noise-' || marker END,
	127.0, 37.0, 'https://place.map.kakao.com/' || (19200000 + marker)
FROM fixture;

WITH fixture(marker, place_id) AS (
	SELECT marker,
		('19200000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid
	FROM generate_series(1, 50000) marker
)
INSERT INTO pinpop.place_enrichment_jobs (
	id, provider_place_fk, enrichment_version, status, requested_at,
	attempt_count, processing_fence, terminal_at, created_at, updated_at
)
SELECT ('19400000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
	place_id, 1, 'READY',
	timestamptz '2026-09-01 01:00:00+00' + marker * interval '1 second',
	1, 1, timestamptz '2026-09-01 01:00:02+00' + marker * interval '1 second',
	timestamptz '2026-09-01 01:00:00+00' + marker * interval '1 second',
	timestamptz '2026-09-01 01:00:02+00' + marker * interval '1 second'
FROM fixture;

WITH fixture(marker, place_id) AS (
	SELECT marker,
		('19200000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid
	FROM generate_series(1, 50000) marker
)
INSERT INTO pinpop.place_enrichment_snapshots (
	id, job_id, provider_place_fk, enrichment_version, status,
	general_facts_status, business_hours_status, researched_at, created_at
)
SELECT ('19500000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
	('19400000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
	place_id, 1, 'READY', 'AVAILABLE', 'NOT_FOUND',
	timestamptz '2026-09-01 01:00:01+00' + marker * interval '1 second',
	timestamptz '2026-09-01 01:00:02+00' + marker * interval '1 second'
FROM fixture;

INSERT INTO pinpop.place_enrichment_summary_items (
	id, snapshot_id, item_ordinal, topic, template_key,
	summary_text, keyword_values, created_at
)
SELECT ('19600000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
	('19500000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
	0, 'SIGNATURE_FEATURE', 'place-summary.signature-features/v1',
	'검색 계획 fixture',
	ARRAY[CASE WHEN marker = 191 THEN 'rareenrichmentneedle'
		ELSE repeat('enrichment-noise-', 12) || marker END]::text[],
	timestamptz '2026-09-01 01:00:02+00' + marker * interval '1 second'
FROM generate_series(1, 50000) marker;

INSERT INTO pinpop.source_context_snapshots (
	id, source_content_sha256, extraction_contract_sha256,
	extraction_output_sha256, schema_version, model_id, profile_version,
	policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
	context_extraction, collection_context, source_presentation,
	shared_place_claims, recorded_at
)
SELECT ('19700000-0000-4000-8000-' || lpad(marker::text, 12, '0'))::uuid,
	decode(md5('source-a-' || marker) || md5('source-b-' || marker), 'hex'),
	decode(md5('contract-a-' || marker) || md5('contract-b-' || marker), 'hex'),
	decode(md5('output-a-' || marker) || md5('output-b-' || marker), 'hex'),
	'source-context-snapshot.v1', 'pp191-plan-fixture', 'pp191-profile-v1',
	'pp191-policy-v1',
	decode(md5('prompt-a-' || marker) || md5('prompt-b-' || marker), 'hex'),
	decode(md5('schema-a-' || marker) || md5('schema-b-' || marker), 'hex'),
	'pp191-mapper-v1',
	'{"status":"SUCCEEDED","reasonCode":null,"retryable":false,"warningCodes":[],"counts":{"rawPlaceItemCount":1,"namedPlaceCount":1,"duplicatePlaceCount":0,"evidenceMismatchFieldCount":0}}',
	'{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}',
	jsonb_build_object(
		'status', 'AVAILABLE',
		'title', jsonb_build_object(
			'value', CASE WHEN marker = 191 THEN 'raresource needle'
				ELSE repeat('source-noise-', 18) || marker END,
			'evidenceRefs', jsonb_build_array(jsonb_build_object(
				'channel', 'CAPTION', 'startCodePoint', 0, 'endCodePoint', 1))),
		'tags', jsonb_build_array()),
	'[]', timestamptz '2026-09-01 02:00:00+00' + marker * interval '1 second'
FROM generate_series(1, 50000) marker;

-- One owner-linked source proves that two-codepoint search stays behind the
-- owner/card boundary even when the derived term tables contain 50k rows.
INSERT INTO pinpop.source_place_contexts (
	source_context_snapshot_id, place_context_id, place_ordinal,
	identity_context, place_context
)
SELECT '19700000-0000-4000-8000-000000000191', 'pc-1', 1,
	jsonb_set(template.identity_context, '{placeName,value}', '"서울 장소"'),
	jsonb_set(template.place_context, '{keywords,1,text}', '"서울 주제"')
FROM pinpop.source_place_contexts template
WHERE template.source_context_snapshot_id =
	'19100000-0000-4000-8000-000000000001'
	AND template.place_context_id = 'pc-1';

INSERT INTO pinpop.auth_users (id, status, created_at, updated_at)
VALUES (
	'19800000-0000-4000-8000-000000000191', 'ACTIVE',
	timestamptz '2026-09-01 03:00:00+00', timestamptz '2026-09-01 03:00:00+00'
);

INSERT INTO pinpop.user_sources (
	id, user_id, platform, normalized_url, resolved_content_type,
	preview_url, preview_observed_at, retention_class
) VALUES (
	'19810000-0000-4000-8000-000000000191',
	'19800000-0000-4000-8000-000000000191', 'INSTAGRAM',
	'https://www.instagram.com/p/PP191OWNER/', 'POST', null, null, null
);

INSERT INTO pinpop.user_place_cards (
	id, user_id, provider_place_fk, storage_state, representative_source_id,
	saved_at, last_saved_at, updated_at, revision
) VALUES (
	'19820000-0000-4000-8000-000000000191',
	'19800000-0000-4000-8000-000000000191',
	'19200000-0000-4000-8000-000000000191', 'ACTIVE',
	'19810000-0000-4000-8000-000000000191',
	timestamptz '2026-09-01 03:00:00+00',
	timestamptz '2026-09-01 03:00:00+00',
	timestamptz '2026-09-01 03:00:00+00', 1
);

INSERT INTO pinpop.user_place_card_sources (
	card_id, source_id, user_id, provider_place_fk, provider_snapshot_id,
	linked_at, ai_annotation, source_context_snapshot_id, source_place_context_id
) VALUES (
	'19820000-0000-4000-8000-000000000191',
	'19810000-0000-4000-8000-000000000191',
	'19800000-0000-4000-8000-000000000191',
	'19200000-0000-4000-8000-000000000191',
	'19300000-0000-4000-8000-000000000191',
	timestamptz '2026-09-01 03:00:00+00', null,
	'19700000-0000-4000-8000-000000000191', 'pc-1'
);

ANALYZE pinpop.provider_place_snapshots;
ANALYZE pinpop.source_context_search_terms;
ANALYZE pinpop.place_enrichment_summary_search_terms;

COMMIT;
