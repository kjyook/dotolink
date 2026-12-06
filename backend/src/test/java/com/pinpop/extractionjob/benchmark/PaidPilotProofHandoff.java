package com.pinpop.extractionjob.benchmark;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import tools.jackson.databind.ObjectMapper;

/** Transient test-runtime verdict tied to the exact authenticated HTTP proof material. */
final class PaidPilotProofHandoff implements PaidPilotResultSignals.Evidence {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path directory;
    private final String campaign;

    PaidPilotProofHandoff(Path directory, String campaign) throws IOException {
        if (!UUID.fromString(campaign).toString().equals(campaign)) throw new IOException("invalid pilot campaign");
        this.directory = privateDirectory(directory); this.campaign = campaign;
    }

    static Path privateDirectory(Path directory) throws IOException {
        if (!directory.isAbsolute() || !directory.toRealPath().equals(directory)) throw new IOException("invalid pilot private directory");
        var attributes = Files.readAttributes(directory, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var owner = directory.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
        if (!attributes.isDirectory() || !attributes.owner().equals(owner)
                || !attributes.permissions().equals(PosixFilePermissions.fromString("rwx------")))
            throw new IOException("invalid pilot private directory");
        return directory;
    }

    @Override public void write(PaidPilotResultSignals.Identity identity, UUID jobId,
            String verdict, String proof, String candidate) throws IOException {
        privateDirectory(directory);
        if (identity.sequence() < 0 || identity.sequence() >= 500
                || !Set.of("valid", "not-eligible", "proof-failed").contains(verdict)
                || (!identity.selectableReady() && !verdict.equals("not-eligible")))
            throw new IOException("invalid pilot proof observation");
        byte[] bytes = JSON.writeValueAsBytes(Map.of("version", 1, "campaign", campaign,
                "jobSeq", identity.sequence(), "profile", identity.profile().name(), "eligible", identity.selectableReady(),
                "proof", verdict, "digest", digest(campaign, identity.sequence(), identity.profile().name(),
                        identity.owner().toString(), jobId.toString(), proof, candidate)));
        if (bytes.length > 2048) throw new IOException("pilot proof observation too large");
        Path target = directory.resolve("proof-" + identity.sequence() + ".json");
        Path temporary = Files.createTempFile(directory, ".proof-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) file.write(buffer); file.force(true);
            }
            // Publish complete bytes without replacing an existing verdict. A second
            // result read is an error; it cannot overwrite the first observation.
            Files.createLink(target, temporary);
            Files.delete(temporary);
            try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) { parent.force(true); }
        } finally { Files.deleteIfExists(temporary); }
    }

    static String digest(String campaign, int sequence, String profile, String owner, String job, String proof, String candidate) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : new String[] { "pinpop-w1-result-proof-v1", campaign, Integer.toString(sequence), profile,
                    owner, job, proof, candidate }) {
                byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
                if (bytes != null) digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    @Override public String toString() { return "PaidPilotProofHandoff[redacted]"; }
}
