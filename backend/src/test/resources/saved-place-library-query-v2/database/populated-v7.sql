BEGIN;
SET CONSTRAINTS ALL DEFERRED;

INSERT INTO pinpop.source_context_snapshots (
	id, source_content_sha256, extraction_contract_sha256,
	extraction_output_sha256, schema_version, model_id, profile_version,
	policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
	context_extraction, collection_context, source_presentation,
	shared_place_claims, recorded_at
) VALUES (
	'19100000-0000-4000-8000-000000000001',
	decode(repeat('11', 32), 'hex'), decode(repeat('12', 32), 'hex'),
	decode(repeat('13', 32), 'hex'), 'source-context-snapshot.v1',
	'pp191-fixture', 'pp191-profile-v1', 'pp191-policy-v1',
	decode(repeat('14', 32), 'hex'), decode(repeat('15', 32), 'hex'),
	'pp191-mapper-v1',
	'{"status":"SUCCEEDED","reasonCode":null,"retryable":false,"warningCodes":[],"counts":{"rawPlaceItemCount":1,"namedPlaceCount":1,"duplicatePlaceCount":0,"evidenceMismatchFieldCount":0}}',
	'{"regionText":{"value":null,"evidenceRef":null,"warningCodes":[]},"declaredPlaceCount":{"value":null,"evidenceRef":null,"warningCodes":[]},"multiPlaceIntent":{"value":null,"evidenceRef":null,"warningCodes":[]}}',
	jsonb_build_object(
		'status', 'AVAILABLE',
		'title', jsonb_build_object(
			'value', U&'\FF21\FF22\FF23\3000카페',
			'evidenceRefs', jsonb_build_array(jsonb_build_object(
				'channel', 'CAPTION', 'startCodePoint', 0, 'endCodePoint', 1))),
		'tags', jsonb_build_array(
			jsonb_build_object('type', 'THEME', 'text', U&'\00A0',
				'evidenceRef', jsonb_build_object(
					'channel', 'CAPTION', 'startCodePoint', 1, 'endCodePoint', 2)),
			jsonb_build_object('type', 'THEME', 'text', 'Same',
				'evidenceRef', jsonb_build_object(
					'channel', 'CAPTION', 'startCodePoint', 2, 'endCodePoint', 3)),
			jsonb_build_object('type', 'THEME', 'text', 'Same',
				'evidenceRef', jsonb_build_object(
					'channel', 'CAPTION', 'startCodePoint', 3, 'endCodePoint', 4)))),
	'[]', timestamptz '2026-09-07 00:00:00+00'
);

INSERT INTO pinpop.source_place_contexts (
	source_context_snapshot_id, place_context_id, place_ordinal,
	identity_context, place_context
) VALUES (
	'19100000-0000-4000-8000-000000000001', 'pc-1', 1,
	jsonb_build_object(
		'placeName', jsonb_build_object(
			'value', U&'\001C\FEFF',
			'evidenceRef', jsonb_build_object(
				'channel', 'CAPTION', 'startCodePoint', 0, 'endCodePoint', 1),
			'warningCodes', jsonb_build_array()),
		'branchHint', jsonb_build_object(
			'value', null, 'evidenceRef', null, 'warningCodes', jsonb_build_array()),
		'regionHint', jsonb_build_object(
			'value', null, 'evidenceRef', null, 'warningCodes', jsonb_build_array()),
		'addressHint', jsonb_build_object(
			'value', null, 'evidenceRef', null, 'warningCodes', jsonb_build_array()),
		'contextHint', jsonb_build_object(
			'value', null, 'evidenceRef', null, 'warningCodes', jsonb_build_array())),
	jsonb_build_object(
		'status', 'AVAILABLE', 'summary', null,
		'keywords', jsonb_build_array(
			jsonb_build_object('text', U&'\00A0', 'evidenceRef', jsonb_build_object(
				'channel', 'CAPTION', 'startCodePoint', 1, 'endCodePoint', 2)),
			jsonb_build_object('text', 'Same', 'evidenceRef', jsonb_build_object(
				'channel', 'CAPTION', 'startCodePoint', 2, 'endCodePoint', 3))),
		'mentionedItems', jsonb_build_array(), 'businessHours', jsonb_build_array())
);

INSERT INTO pinpop.provider_places (
	id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
) VALUES (
	'19100000-0000-4000-8000-000000000010', 'KAKAO', '19110',
	'19100000-0000-4000-8000-000000000011',
	timestamptz '2026-09-07 00:00:00+00', timestamptz '2026-09-07 00:00:00+00'
);

INSERT INTO pinpop.provider_place_snapshots (
	id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
	observation_digest, recorded_at, place_name, longitude, latitude, place_url
) VALUES (
	'19100000-0000-4000-8000-000000000011',
	'19100000-0000-4000-8000-000000000010',
	timestamptz '2026-09-07 00:00:00+00', 1,
	decode(repeat('21', 32), 'hex'), timestamptz '2026-09-07 00:00:00+00',
	'PP191 Fixture', 127.0, 37.0, 'https://place.map.kakao.com/19110'
);

INSERT INTO pinpop.place_enrichment_jobs (
	id, provider_place_fk, enrichment_version, status, requested_at,
	attempt_count, processing_fence, terminal_at, created_at, updated_at
) VALUES (
	'19100000-0000-4000-8000-000000000012',
	'19100000-0000-4000-8000-000000000010', 1, 'READY',
	timestamptz '2026-09-07 00:00:01+00', 1, 1,
	timestamptz '2026-09-07 00:00:03+00',
	timestamptz '2026-09-07 00:00:01+00',
	timestamptz '2026-09-07 00:00:03+00'
);

INSERT INTO pinpop.place_enrichment_snapshots (
	id, job_id, provider_place_fk, enrichment_version, status,
	general_facts_status, business_hours_status, researched_at, created_at
) VALUES (
	'19100000-0000-4000-8000-000000000013',
	'19100000-0000-4000-8000-000000000012',
	'19100000-0000-4000-8000-000000000010', 1, 'READY',
	'AVAILABLE', 'NOT_FOUND', timestamptz '2026-09-07 00:00:02+00',
	timestamptz '2026-09-07 00:00:03+00'
);

INSERT INTO pinpop.place_enrichment_summary_items (
	id, snapshot_id, item_ordinal, topic, template_key,
	summary_text, keyword_values, created_at
) VALUES (
	'19100000-0000-4000-8000-000000000014',
	'19100000-0000-4000-8000-000000000013', 0,
	'REPRESENTATIVE_MENU', 'place-summary.representative-menu/v1',
	'대표 메뉴가 있어요.', ARRAY[U&'\00A0', 'Menu', 'Menu']::text[],
	timestamptz '2026-09-07 00:00:03+00'
);

-- One fully populated V5 snapshot proves the exact 1+4+(10*(1+5)) = 65 bound.
INSERT INTO pinpop.source_context_snapshots (
	id, source_content_sha256, extraction_contract_sha256,
	extraction_output_sha256, schema_version, model_id, profile_version,
	policy_version, prompt_sha256, schema_sha256, mapper_contract_version,
	context_extraction, collection_context, source_presentation,
	shared_place_claims, recorded_at
)
SELECT '19100000-0000-4000-8000-000000000050',
	decode(repeat('51', 32), 'hex'), decode(repeat('52', 32), 'hex'),
	decode(repeat('53', 32), 'hex'), schema_version, model_id, profile_version,
	policy_version, decode(repeat('54', 32), 'hex'), decode(repeat('55', 32), 'hex'),
	mapper_contract_version,
	jsonb_set(jsonb_set(context_extraction, '{counts,rawPlaceItemCount}', '10'),
		'{counts,namedPlaceCount}', '10'),
	collection_context,
	jsonb_build_object(
		'status', 'AVAILABLE',
		'title', jsonb_set(source_presentation -> 'title', '{value}', '"max title"'),
		'tags', (
			SELECT jsonb_agg(jsonb_set(source_presentation #> '{tags,1}', '{text}',
				to_jsonb('max tag ' || tag_ordinal)) ORDER BY tag_ordinal)
			FROM generate_series(1, 4) tag_ordinal)),
	shared_place_claims, recorded_at
FROM pinpop.source_context_snapshots
WHERE id = '19100000-0000-4000-8000-000000000001';

INSERT INTO pinpop.source_place_contexts (
	source_context_snapshot_id, place_context_id, place_ordinal,
	identity_context, place_context
)
SELECT '19100000-0000-4000-8000-000000000050',
	'pc-' || generated_place.place_ordinal, generated_place.place_ordinal,
	jsonb_set(template.identity_context, '{placeName,value}',
		to_jsonb('max place ' || generated_place.place_ordinal)),
	jsonb_set(template.place_context, '{keywords}', (
		SELECT jsonb_agg(jsonb_set(template.place_context #> '{keywords,1}', '{text}',
			to_jsonb('max keyword ' || generated_place.place_ordinal || '-'
				|| generated_keyword.keyword_ordinal))
			ORDER BY generated_keyword.keyword_ordinal)
		FROM generate_series(1, 5) generated_keyword(keyword_ordinal)))
FROM pinpop.source_place_contexts template
CROSS JOIN generate_series(1, 10) generated_place(place_ordinal)
WHERE template.source_context_snapshot_id =
	'19100000-0000-4000-8000-000000000001';

-- One fully populated V6 snapshot proves the exact 15*3 = 45 bound.
INSERT INTO pinpop.provider_places (
	id, provider, provider_place_id, current_snapshot_id, created_at, updated_at
) VALUES (
	'19100000-0000-4000-8000-000000000060', 'KAKAO', '19160',
	'19100000-0000-4000-8000-000000000061',
	timestamptz '2026-09-07 00:01:00+00', timestamptz '2026-09-07 00:01:00+00'
);

INSERT INTO pinpop.provider_place_snapshots (
	id, provider_place_fk, provider_observed_at, handoff_snapshot_revision,
	observation_digest, recorded_at, place_name, longitude, latitude, place_url
) VALUES (
	'19100000-0000-4000-8000-000000000061',
	'19100000-0000-4000-8000-000000000060',
	timestamptz '2026-09-07 00:01:00+00', 1, decode(repeat('61', 32), 'hex'),
	timestamptz '2026-09-07 00:01:00+00', 'PP191 Max Fixture', 127.1, 37.1,
	'https://place.map.kakao.com/19160'
);

INSERT INTO pinpop.place_enrichment_jobs (
	id, provider_place_fk, enrichment_version, status, requested_at,
	attempt_count, processing_fence, terminal_at, created_at, updated_at
) VALUES (
	'19100000-0000-4000-8000-000000000062',
	'19100000-0000-4000-8000-000000000060', 1, 'READY',
	timestamptz '2026-09-07 00:01:01+00', 1, 1,
	timestamptz '2026-09-07 00:01:03+00',
	timestamptz '2026-09-07 00:01:01+00',
	timestamptz '2026-09-07 00:01:03+00'
);

INSERT INTO pinpop.place_enrichment_snapshots (
	id, job_id, provider_place_fk, enrichment_version, status,
	general_facts_status, business_hours_status, researched_at, created_at
) VALUES (
	'19100000-0000-4000-8000-000000000063',
	'19100000-0000-4000-8000-000000000062',
	'19100000-0000-4000-8000-000000000060', 1, 'READY',
	'AVAILABLE', 'NOT_FOUND', timestamptz '2026-09-07 00:01:02+00',
	timestamptz '2026-09-07 00:01:03+00'
);

INSERT INTO pinpop.place_enrichment_summary_items (
	id, snapshot_id, item_ordinal, topic, template_key,
	summary_text, keyword_values, created_at
)
SELECT ('19100000-0000-4000-8000-' || lpad((70 + item_ordinal)::text, 12, '0'))::uuid,
	'19100000-0000-4000-8000-000000000063', item_ordinal,
	'SIGNATURE_FEATURE', 'place-summary.signature-features/v1',
	'max summary ' || item_ordinal,
	ARRAY[
		'max enrichment ' || item_ordinal || '-1',
		'max enrichment ' || item_ordinal || '-2',
		'max enrichment ' || item_ordinal || '-3'],
	timestamptz '2026-09-07 00:01:03+00'
FROM generate_series(0, 14) item_ordinal;

COMMIT;
