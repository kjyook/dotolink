package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.UUID;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class PaidPilotProofHandoffTest {
    @TempDir Path temporary;
    private static final String CAMPAIGN = "00000000-0000-4000-8000-000000000001";
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID JOB = UUID.fromString("00000000-0000-4000-8000-000000000003");

    @Test
    void digestMatchesNodeWireVectorAndSeparatesNullOwnerJobAndProfile() {
        String digest = PaidPilotProofHandoff.digest(CAMPAIGN, 7, "QUALITY_V2", OWNER.toString(), JOB.toString(),
                "synthetic-invalid-proof", "synthetic-candidate");
        assertThat(digest).isEqualTo("76113b9966afcc03362066a337ff6c04ea859dc427a592f1dc3c1161fc8de18c");
        assertThat(PaidPilotProofHandoff.digest(CAMPAIGN, 7, "QUALITY_V2", OWNER.toString(), JOB.toString(), null, ""))
                .isNotEqualTo(PaidPilotProofHandoff.digest(CAMPAIGN, 7, "QUALITY_V2", OWNER.toString(), JOB.toString(), "", null));
        assertThat(PaidPilotProofHandoff.digest(CAMPAIGN, 7, "LEGACY_V1", OWNER.toString(), JOB.toString(),
                "synthetic-invalid-proof", "synthetic-candidate")).isNotEqualTo(digest);
    }

    @Test
    void publishesOnlyPrivateBoundedDigestsAndNeverOverwritesFirstVerdict() throws Exception {
        Path directory = temporary.toRealPath();
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        var handoff = new PaidPilotProofHandoff(directory, CAMPAIGN);
        var identity = new PaidPilotResultSignals.Identity(7, OWNER, ExtractionResultProfile.QUALITY_V2, true);
        handoff.write(identity, JOB, "proof-failed", "synthetic-invalid-proof", "synthetic-candidate");
        Path path = directory.resolve("proof-7.json");
        String content = Files.readString(path);
        assertThat(content).doesNotContain("synthetic-invalid-proof", "synthetic-candidate", OWNER.toString(), JOB.toString());
        var value = new ObjectMapper().readTree(content);
        assertThat(value.path("proof").asText()).isEqualTo("proof-failed");
        assertThat(value.path("digest").asText()).isEqualTo("76113b9966afcc03362066a337ff6c04ea859dc427a592f1dc3c1161fc8de18c");
        assertThat(Files.getPosixFilePermissions(path)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThatThrownBy(() -> handoff.write(identity, JOB, "valid", "replacement", "replacement"))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(path)).isEqualTo(content);
        try (var files = Files.list(directory)) { assertThat(files.toList()).containsExactly(path); }
    }
}
