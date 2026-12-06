package com.pinpop.placeresolution.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionV3Contract;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class PlaceCandidateResolutionResponseV3Test {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	// Kept byte-identical to Shared v3-evidence.test.ts; offsets count code points.
	private static final String CAPTION = "😀 2곳\n모모\n성수점\n모모\n합정점";

	@Test
	void realV3ConstructorAcceptsAssignedOccurrencesWhileGenuineV2KeepsFirstOccurrence() throws Exception {
		var response = JSON.treeToValue(v3(), PlaceCandidateResolutionResponseV3.class);
		assertThat(response.places()).extracting(place -> place.placeName().value())
				.containsExactly("모모", "모모");
		assertThat(response.places()).extracting(place -> place.placeName().evidence().startCodePoint())
				.containsExactly(5, 12);
		assertThat(response.places()).extracting(place -> place.branchHint().value())
				.containsExactly("성수점", "합정점");
		assertThatThrownBy(() -> JSON.treeToValue(assigned(), PlaceCandidateResolutionResponse.class))
				.isInstanceOf(RuntimeException.class);
		try (var input = getClass().getResourceAsStream(
				"/place-resolution/contract/place-resolution-no-candidate-unresolved-rows.json")) {
			assertThat(JSON.readValue(input, PlaceCandidateResolutionResponse.class).places()).hasSize(2);
		}
	}

	@Test
	void assignedEvidenceCannotBypassOwnershipEnvelopeLookupOrProofChecks() throws Exception {
		List<Consumer<ObjectNode>> hostile = List.of(
				root -> place(root, 1).set("placeName", place(root, 0).get("placeName").deepCopy()),
				root -> {
					var first = place(root, 0).deepCopy();
					((tools.jackson.databind.node.ArrayNode) root.get("places")).set(0, place(root, 1).deepCopy());
					((tools.jackson.databind.node.ArrayNode) root.get("places")).set(1, first);
				},
				root -> ((ObjectNode) place(root, 1).at("/placeName/evidence")).put("startCodePoint", 13).put("endCodePoint", 15),
				root -> place(root, 1).set("placeName", field("모", 6)),
				root -> place(root, 0).set("branchHint", field("합정점", 15)),
				root -> ((ObjectNode) root.get("input")).put("normalizedUrl", "https://evil.invalid/p/Abcde12345/"),
				root -> ((ObjectNode) root.get("document")).put("previewImageUrl", "https://evil.invalid/image.jpg"),
				root -> ((ObjectNode) place(root, 0).get("lookup")).put("retainedCount", 1),
				root -> root.put("saveProof", "forged"));
		for (int index = 0; index < hostile.size(); index++) {
			ObjectNode value = v3();
			hostile.get(index).accept(value);
			assertThatThrownBy(() -> JSON.treeToValue(value, PlaceCandidateResolutionResponseV3.class))
					.as("same Shared hostile fixture %s", index).isInstanceOf(RuntimeException.class);
		}
	}

	@Test
	void actualV3ConstructorAcceptsAllFiveOwnedEvidenceShapesAndRejectsCrossEntryValues() throws Exception {
		for (String id : com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.IDS) {
			var fixture = com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture(id);
			var wire = (ObjectNode) fixture.get("wire").deepCopy();
			var parsed = JSON.treeToValue(wire, PlaceCandidateResolutionResponseV3.class);
			assertThat(parsed.places()).hasSize(fixture.get("expectedPlaces").intValue());
			if (parsed.places().size() > 1 && parsed.places().get(1).addressHint().value() != null) {
				place(wire, 0).set("addressHint", place(wire, 1).get("addressHint").deepCopy());
				assertThatThrownBy(() -> JSON.treeToValue(wire, PlaceCandidateResolutionResponseV3.class))
						.isInstanceOf(RuntimeException.class);
			}
		}
	}

	@Test
	void boundaryWireUsesTheSameEarliestNameAndForeignEntryPolicyAsShared() {
		for (var fixture : com.pinpop.placeresolution.infrastructure.context.SourceOwnedEvidenceCorpus.fixture("ownership-boundaries")) {
			var wire = (ObjectNode) fixture.get("wire").deepCopy();
			assertThat(JSON.treeToValue(wire, PlaceCandidateResolutionResponseV3.class).places()).hasSize(wire.get("places").size());
			place(wire, 0).set(fixture.get("field").stringValue(), fixture.get("hostileField"));
			assertThatThrownBy(() -> JSON.treeToValue(wire, PlaceCandidateResolutionResponseV3.class)).isInstanceOf(RuntimeException.class);
		}
	}

	private static ObjectNode v3() throws Exception {
		ObjectNode root = assigned();
		root.put("schemaVersion", PlaceResolutionV3Contract.SCHEMA_VERSION);
		root.put("processingPolicy", PlaceResolutionV3Contract.PROCESSING_POLICY);
		((ObjectNode) root.get("contextExtraction")).put("origin", "GEMINI_CURRENT_REQUEST");
		((ObjectNode) root.at("/document/provenance")).put("profileVersion",
				PlaceResolutionV3Contract.SOURCE_PROFILE_VERSION);
		root.set("sourcePresentation", JSON.readTree("""
				{"status":"AVAILABLE","title":"두 지점 안내","tags":[]}
				"""));
		return root;
	}

	private static ObjectNode assigned() throws Exception {
		ObjectNode root;
		try (var input = PlaceCandidateResolutionResponseV3Test.class.getResourceAsStream(
				"/place-resolution/contract/place-resolution-no-candidate-unresolved-rows.json")) {
			root = (ObjectNode) JSON.readTree(input);
		}
		((ObjectNode) root.at("/document/caption")).put("text", CAPTION)
				.put("byteLength", CAPTION.getBytes(StandardCharsets.UTF_8).length);
		for (String name : List.of("declaredPlaceCount", "multiPlaceIntent")) {
			((ObjectNode) root.at("/collectionContext/" + name + "/evidence"))
					.put("startCodePoint", 2).put("endCodePoint", 4);
		}
		place(root, 0).set("placeName", field("모모", 5));
		place(root, 0).set("branchHint", field("성수점", 8));
		place(root, 1).set("placeName", field("모모", 12));
		place(root, 1).set("branchHint", field("합정점", 15));
		return root;
	}

	private static ObjectNode field(String value, int start) {
		ObjectNode field = JSON.createObjectNode().put("value", value);
		field.set("warningCodes", JSON.createArrayNode());
		field.set("evidence", JSON.createObjectNode().put("channel", "CAPTION").put("quote", value)
				.put("startCodePoint", start).put("endCodePoint", start + value.codePointCount(0, value.length())));
		return field;
	}

	private static ObjectNode place(ObjectNode root, int index) {
		return (ObjectNode) root.get("places").get(index);
	}
}
