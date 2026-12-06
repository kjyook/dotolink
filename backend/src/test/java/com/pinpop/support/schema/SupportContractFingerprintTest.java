package com.pinpop.support.schema;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SupportContractFingerprintTest {
    private static final Pattern TRIM = Pattern.compile("^[\\x{0009}-\\x{000D}\\x{0020}\\x{00A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]+|[\\x{0009}-\\x{000D}\\x{0020}\\x{00A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}\\x{FEFF}]+$");
    @Test void canonicalUtf8AndSha256AgreeWithTheSharedLanguageNeutralFixtures() throws Exception {
        var mapper = new ObjectMapper();
        var fixtures = mapper.readTree(Files.readString(Path.of("../frontend/packages/shared/src/support/fixtures/fingerprint-v1.json")));
        assertThat(fixtures.size()).isEqualTo(3);
        for (var fixture : fixtures) {
            var input = fixture.get("request");
            var canonical = new LinkedHashMap<String, Object>();
            canonical.put("schemaVersion", 1);
            canonical.put("category", input.get("category").asString());
            canonical.put("title", normalize(input.get("title").asString()));
            canonical.put("body", normalize(input.get("body").asString()));
            var diagnostics = input.get("diagnostics");
            if (diagnostics.isNull()) canonical.put("diagnostics", null);
            else {
                var ordered = new LinkedHashMap<String,Object>();
                for (String key : new String[]{"platform","appVersion","buildVersion","osMajor","screen"}) ordered.put(key, diagnostics.get(key));
                canonical.put("diagnostics", ordered);
            }
            String json = mapper.writeValueAsString(canonical);
            assertThat(json).isEqualTo(fixture.get("canonical").asString());
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8))))
                .isEqualTo(fixture.get("sha256").asString());
        }
    }
    private static String normalize(String value) {
        return TRIM.matcher(value.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("");
    }
}
