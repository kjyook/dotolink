package com.pinpop.community.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** R6/R7: the Backend closed error union and the Shared {@code COMMUNITY_ERROR_POLICY} list the same codes, statuses and retry flags. */
class CommunityFailureContractTest {
    static final Path SHARED = Path.of("..", "frontend", "packages", "shared", "src", "community-board", "contract.ts");

    @Test void backendCodesMatchTheSharedErrorPolicy() throws Exception {
        String source = Files.readString(SHARED);
        int start = source.indexOf("export const COMMUNITY_ERROR_POLICY = Object.freeze({");
        int end = source.indexOf("} as const);", start);
        assertThat(start).isNotNegative();
        var shared = new LinkedHashMap<String, String>();
        var entry = Pattern.compile("^\\s+([A-Z_]+): \\{ status: (\\d{3}), retryable: (true|false) \\},$", Pattern.MULTILINE).matcher(source.substring(start, end));
        while (entry.find()) shared.put(entry.group(1), entry.group(2) + "/" + entry.group(3));
        var backend = new LinkedHashMap<String, String>();
        for (var code : CommunityFailure.Code.values()) backend.put(code.name(), code.status() + "/" + code.retryable());
        assertThat(shared).containsExactlyEntriesOf(backend);
        assertThat(backend).containsEntry("TEMPORARILY_UNAVAILABLE", "503/true").containsEntry("COMMUNITY_UNAVAILABLE", "503/true");
    }
}
