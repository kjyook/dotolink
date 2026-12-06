package com.pinpop.placeenrichment.domain.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class CitationUrlCanonicalizerTest {

	@Test
	void canonicalizesIdnCasePortFragmentPercentAndDotSegments() {
		var result = CitationUrlCanonicalizer.canonicalize(
				"HTTPS://BÜCHER.de.:443/a/../b/%7e?q=한글#section");

		assertThat(result.value()).isEqualTo(
				"https://xn--bcher-kva.de/b/~?q=%ED%95%9C%EA%B8%80");
		assertThat(result.host()).isEqualTo("xn--bcher-kva.de");
	}

	@Test
	void preservesRepeatedSlashesAndCanonicalizesGlobalIpv6() {
		assertThat(CitationUrlCanonicalizer.canonicalize(
				"http://[2001:4860:4860:0:0:0:0:8888]//a").value())
			.isEqualTo("http://[2001:4860:4860::8888]//a");
		assertThat(CitationUrlCanonicalizer.canonicalize(
				"https://example.org/a//../b").value())
			.isEqualTo("https://example.org/a/b");
	}

	@Test
	void deniesPrivateLocalDocumentationAndAmbiguousNumericTargets() {
		for (String value : new String[] {
				"http://localhost/a",
				"https://10.0.0.1/a",
				"https://127.0.0.1/a",
				"https://192.0.2.1/a",
				"https://0x7f.0.0.1/a",
				"https://2130706433/a",
				"https://127。0。0。1/a",
				"https://localhost。/a",
				"https://[::1]/a",
				"https://[2001:db8::1]/a"}) {
			assertThatIllegalArgumentException()
				.as(value)
				.isThrownBy(() -> CitationUrlCanonicalizer.canonicalize(value));
		}
	}

	@Test
	void rejectsUserinfoBackslashBadPercentAndNoncanonicalIpv4() {
		for (String value : new String[] {
				"https://user@example.org/a",
				"https://example.org/a\\b",
				"https://example.org/%zz",
				"https://001.2.3.4/a"}) {
			assertThatIllegalArgumentException()
				.as(value)
				.isThrownBy(() -> CitationUrlCanonicalizer.canonicalize(value));
		}
	}
}
