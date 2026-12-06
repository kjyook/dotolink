package com.pinpop.placeresolution.application.service.proof;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.pinpop.placeresolution.application.port.out.context.SourceContextDigests;

/** Strict, dependency-free canonical proof-v3 JSON. */
final class CanonicalPlaceSaveProofJsonV3 {

	private static final List<String> ROOT_FIELDS = List.of(
			"v", "purpose", "resolutionSchemaVersion", "requestId", "ownerId", "jobId",
			"resultRevision", "resultDigest", "resultExpiresAt", "issuedAt", "expiresAt",
			"providerSnapshotObservedAt", "snapshotRevision", "source",
			"sourceContentSha256", "extraction", "extractionOutputSha256",
			"contextExtraction", "collectionContext", "sourcePresentation",
			"sharedPlaceClaims", "placeContexts", "candidates");
	private static final List<String> SNAPSHOT_FIELDS = List.of(
			"schemaVersion", "extraction", "contextExtraction", "collectionContext",
			"sourcePresentation", "sharedPlaceClaims", "placeContexts");

	private CanonicalPlaceSaveProofJsonV3() { }

	static byte[] serialize(PlaceSaveProofClaimsV3 claims) {
		try {
			Map<String, String> snapshot = CanonicalPlaceSaveProofJsonV2.object(
					claims.canonicalOutputJson(), SNAPSHOT_FIELDS);
			validateSnapshot(claims, snapshot);
			StringBuilder json = new StringBuilder(4_096);
			json.append("{\"v\":").append(claims.v())
					.append(",\"purpose\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(claims.purpose()))
					.append(",\"resolutionSchemaVersion\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(
							claims.resolutionSchemaVersion()))
					.append(",\"requestId\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(claims.requestId()))
					.append(",\"ownerId\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(claims.ownerId().toString()))
					.append(",\"jobId\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(claims.jobId().toString()))
					.append(",\"resultRevision\":").append(claims.resultRevision())
					.append(",\"resultDigest\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(
							HexFormat.of().formatHex(claims.resultDigest())))
					.append(",\"resultExpiresAt\":").append(claims.resultExpiresAt())
					.append(",\"issuedAt\":").append(claims.issuedAt())
					.append(",\"expiresAt\":").append(claims.expiresAt())
					.append(",\"providerSnapshotObservedAt\":")
					.append(claims.providerSnapshotObservedAt())
					.append(",\"snapshotRevision\":").append(claims.snapshotRevision())
					.append(",\"source\":")
					.append(CanonicalPlaceSaveProofJsonV2.source(claims.source()))
					.append(",\"sourceContentSha256\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(
							HexFormat.of().formatHex(claims.sourceContentSha256())))
					.append(",\"extraction\":").append(snapshot.get("extraction"))
					.append(",\"extractionOutputSha256\":")
					.append(CanonicalPlaceSaveProofJsonV2.quote(
							HexFormat.of().formatHex(claims.extractionOutputSha256())))
					.append(",\"contextExtraction\":")
					.append(snapshot.get("contextExtraction"))
					.append(",\"collectionContext\":")
					.append(snapshot.get("collectionContext"))
					.append(",\"sourcePresentation\":")
					.append(snapshot.get("sourcePresentation"))
					.append(",\"sharedPlaceClaims\":")
					.append(snapshot.get("sharedPlaceClaims"))
					.append(",\"placeContexts\":")
					.append(snapshot.get("placeContexts"))
					.append(",\"candidates\":[");
			for (int index = 0; index < claims.candidates().size(); index++) {
				if (index > 0) json.append(',');
				json.append(CanonicalPlaceSaveProofJsonV2.candidate(
						claims.candidates().get(index)));
			}
			json.append("]}");
			byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
			if (bytes.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) throw new TooLarge();
			return bytes;
		}
		catch (TooLarge failure) {
			throw failure;
		}
		catch (RuntimeException failure) {
			throw new Invalid();
		}
	}

	static PlaceSaveProofClaimsV3 parse(byte[] bytes) {
		if (bytes == null || bytes.length > PlaceSaveProofContract.MAX_PLAINTEXT_BYTES) {
			throw new Invalid();
		}
		try {
			String json = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes)).toString();
			Map<String, String> root = CanonicalPlaceSaveProofJsonV2.object(json, ROOT_FIELDS);
			String canonicalOutput = canonicalSnapshot(root);
			var source = CanonicalPlaceSaveProofJsonV2.parseSource(root.get("source"));
			var candidates = CanonicalPlaceSaveProofJsonV2.parseCandidates(
					root.get("candidates"));
			byte[] sourceDigest = CanonicalPlaceSaveProofJsonV2.hex(
					root.get("sourceContentSha256"));
			byte[] outputDigest = CanonicalPlaceSaveProofJsonV2.hex(
					root.get("extractionOutputSha256"));
			byte[] contractDigest = CanonicalPlaceSaveProofJsonV2
					.contractDigestFromCanonical(canonicalOutput);
			PlaceSaveProofClaimsV2 checked = CanonicalPlaceSaveProofJsonV2.fromInput(
					new PlaceSaveProofClaimsV2.Input(
							CanonicalPlaceSaveProofJsonV2.string(root.get("requestId")), source,
							new SourceContextDigests(sourceDigest, contractDigest, outputDigest,
									canonicalOutput), candidates),
					0, PlaceSaveProofContract.TTL_SECONDS);
			PlaceSaveProofClaimsV3 parsed = new PlaceSaveProofClaimsV3(
					CanonicalPlaceSaveProofJsonV2.integer(root.get("v")),
					CanonicalPlaceSaveProofJsonV2.string(root.get("purpose")),
					CanonicalPlaceSaveProofJsonV2.string(root.get("resolutionSchemaVersion")),
					CanonicalPlaceSaveProofJsonV2.string(root.get("requestId")),
					UUID.fromString(CanonicalPlaceSaveProofJsonV2.string(root.get("ownerId"))),
					UUID.fromString(CanonicalPlaceSaveProofJsonV2.string(root.get("jobId"))),
					CanonicalPlaceSaveProofJsonV2.number(root.get("resultRevision")),
					CanonicalPlaceSaveProofJsonV2.hex(root.get("resultDigest")),
					CanonicalPlaceSaveProofJsonV2.number(root.get("resultExpiresAt")),
					CanonicalPlaceSaveProofJsonV2.number(root.get("issuedAt")),
					CanonicalPlaceSaveProofJsonV2.number(root.get("expiresAt")),
					CanonicalPlaceSaveProofJsonV2.number(
							root.get("providerSnapshotObservedAt")),
					CanonicalPlaceSaveProofJsonV2.integer(root.get("snapshotRevision")),
					source, sourceDigest, checked.extractionContractSha256(), outputDigest,
					canonicalOutput, checked.contextIdentities(), candidates);
			if (!Arrays.equals(bytes, serialize(parsed))) throw new Invalid();
			return parsed;
		}
		catch (Invalid failure) {
			throw failure;
		}
		catch (CharacterCodingException | RuntimeException failure) {
			throw new Invalid();
		}
	}

	private static void validateSnapshot(
			PlaceSaveProofClaimsV3 claims, Map<String, String> snapshot) {
		CanonicalPlaceSaveProofJsonV2.fromInput(new PlaceSaveProofClaimsV2.Input(
				claims.requestId(), claims.source(), new SourceContextDigests(
						claims.sourceContentSha256(), claims.extractionContractSha256(),
						claims.extractionOutputSha256(), claims.canonicalOutputJson()),
				claims.candidates()), 0, PlaceSaveProofContract.TTL_SECONDS);
		if (!"\"source-context-snapshot.v1\"".equals(snapshot.get("schemaVersion"))) {
			throw new Invalid();
		}
	}

	private static String canonicalSnapshot(Map<String, String> root) {
		return "{\"schemaVersion\":\"source-context-snapshot.v1\""
				+ ",\"extraction\":" + root.get("extraction")
				+ ",\"contextExtraction\":" + root.get("contextExtraction")
				+ ",\"collectionContext\":" + root.get("collectionContext")
				+ ",\"sourcePresentation\":" + root.get("sourcePresentation")
				+ ",\"sharedPlaceClaims\":" + root.get("sharedPlaceClaims")
				+ ",\"placeContexts\":" + root.get("placeContexts") + "}";
	}

	static final class TooLarge extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}

	static final class Invalid extends RuntimeException {
		private static final long serialVersionUID = 1L;
	}
}
