package com.pinpop.placeresolution.infrastructure.context;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus;

class SourceOwnedEvidenceCorpusTest {
	@ParameterizedTest
	@ValueSource(strings = { "nine-numbered-regions", "single-late-pin-address", "eight-numbered-three-branches",
			"eight-pin-addresses", "single-explicit-header-unicode" })
	void preservesEveryNormalPlaceAndCompleteAddressAcrossQuoteWidths(String id) {
		var fixture = SourceOwnedEvidenceCorpus.fixture(id);
		String caption = fixture.get("caption").stringValue();
		var mapper = new SourceContextMapperV2();
		var extraction = new SourceContextProfileV2().extraction();
		var narrow = mapper.validate(fixture.get("narrow").toString(), caption, extraction);
		var broad = mapper.validate(fixture.get("broad").toString(), caption, extraction);
		assertThat(narrow.outcome().status()).as(id + " narrow").isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(broad.outcome().status()).as(id + " broad").isEqualTo(ContextExtractionStatus.SUCCEEDED);
		assertThat(broad.snapshot()).isEqualTo(narrow.snapshot());
		assertThat(broad.digests().sourceContentHex()).isEqualTo(narrow.digests().sourceContentHex());
		assertThat(broad.digests().extractionContractHex()).isEqualTo(narrow.digests().extractionContractHex());
		assertThat(broad.digests().extractionOutputSha256()).isEqualTo(narrow.digests().extractionOutputSha256());
		assertThat(broad.digests().canonicalOutputJson()).isEqualTo(narrow.digests().canonicalOutputJson());
		assertThat(narrow.snapshot().placeContexts()).hasSize(fixture.get("expectedPlaces").intValue());
		assertThat(narrow.snapshot().placeContexts().stream().filter(p -> p.identityContext().addressHint().isPresent()).count())
				.isEqualTo(fixture.get("expectedAddresses").intValue());
		assertThat(narrow.snapshot().placeContexts().stream().filter(p -> p.identityContext().branchHint().isPresent()).count())
				.isEqualTo(fixture.get("expectedBranches").intValue());
		for (int index = 0; index < narrow.snapshot().placeContexts().size(); index++) {
			var place = narrow.snapshot().placeContexts().get(index);
			var expected = fixture.get("wire").get("places").get(index);
			var identity = place.identityContext();
			var fields = List.of(identity.placeName(), identity.branchHint(), identity.regionHint(), identity.addressHint(), identity.contextHint());
			var keys = List.of("placeName", "branchHint", "regionHint", "addressHint", "contextHint");
			for (int k = 0; k < keys.size(); k++) {
				var actual = fields.get(k);
				var wire = expected.get(keys.get(k));
				assertThat(actual.value()).isEqualTo(wire.get("value").isNull() ? null : wire.get("value").stringValue());
				if (actual.isPresent()) {
					assertThat(actual.evidenceRef().startCodePoint()).isEqualTo(wire.at("/evidence/startCodePoint").intValue());
					assertThat(actual.evidenceRef().endCodePoint()).isEqualTo(wire.at("/evidence/endCodePoint").intValue());
				}
			}
			for (var field : List.of(identity.placeName(), identity.branchHint(), identity.regionHint(),
					identity.addressHint(), identity.contextHint())) {
				if (field.isPresent()) assertThat(caption.substring(caption.offsetByCodePoints(0, field.evidenceRef().startCodePoint()),
						caption.offsetByCodePoints(0, field.evidenceRef().endCodePoint()))).isEqualTo(field.value());
			}
		}
	}
}
