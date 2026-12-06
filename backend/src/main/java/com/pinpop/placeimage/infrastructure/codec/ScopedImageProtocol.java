package com.pinpop.placeimage.infrastructure.codec;

import com.pinpop.placeimage.application.port.out.ScopedImageFetch;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import java.io.*;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

final class ScopedImageProtocol {
    static final int FAILURE = -480;
    static final int URI_LIMIT = 16_384;
    private static final long MAX_WAIT_NANOS = java.time.Duration.ofSeconds(60).toNanos();

    private ScopedImageProtocol() {}

    record Request(URI uri, Map<String, Long> hostWaits) {
        @Override public String toString() { return "ScopedImageRequest[redacted]"; }
    }

    static byte[] request(URI uri, Map<String, Long> hostWaits) throws IOException {
        return request(uri, hostWaits, 0);
    }

    static byte[] request(URI uri, Map<String, Long> hostWaits, long elapsed) throws IOException {
        String url = uri.toASCIIString();
        if (url.length() > URI_LIMIT || hostWaits.size() > ScopedImageFetch.MAX_HOSTS)
            throw new IOException();
        var remaining = new LinkedHashMap<String, Long>();
        for (var entry : hostWaits.entrySet()) {
            if (!ScopedImageFetch.validToken(entry.getKey()) || !validWait(entry.getValue())) throw new IOException();
            long wait = entry.getValue();
            if (wait == ScopedImageFetch.BLOCKED) remaining.put(entry.getKey(), wait);
            else if (wait > elapsed) remaining.put(entry.getKey(), wait - elapsed);
        }
        var buffer = new ByteArrayOutputStream();
        try (var wire = new DataOutputStream(buffer)) {
            wire.writeUTF(url);
            wire.writeByte(remaining.size());
            for (var entry : remaining.entrySet()) {
                wire.writeUTF(entry.getKey());
                wire.writeLong(entry.getValue());
            }
        }
        return buffer.toByteArray();
    }

    static Request request(InputStream input) throws IOException {
        var wire = new DataInputStream(input);
        String url = boundedUtf(wire, URI_LIMIT);
        int count = wire.readUnsignedByte();
        if (count > ScopedImageFetch.MAX_HOSTS) throw new IOException();
        var waits = new LinkedHashMap<String, Long>();
        for (int i = 0; i < count; i++) {
            String token = boundedUtf(wire, 64);
            long until = wire.readLong();
            if (!ScopedImageFetch.validToken(token) || !validWait(until) || waits.putIfAbsent(token, until) != null)
                throw new IOException();
        }
        if (wire.read() != -1) throw new IOException();
        return new Request(URI.create(url), Map.copyOf(waits));
    }

    static void failure(DataOutputStream wire, ImageFailure failure) throws IOException {
        wire.writeInt(FAILURE);
        wire.writeByte(failure.reason().ordinal());
        var outcome = failure.outcome();
        wire.writeBoolean(outcome != null);
        if (outcome != null) {
            wire.writeShort(outcome.status() == null ? 0 : outcome.status());
            wire.writeByte(outcome.retryAfter().kind().ordinal());
            wire.writeByte(outcome.retryAfter().seconds());
            wire.writeByte(outcome.requests());
            wire.writeUTF(outcome.hostToken());
        }
    }

    static ImageFailure failure(DataInputStream wire) throws IOException {
        int reasonCode = wire.readUnsignedByte();
        var reasons = ImageFailure.Reason.values();
        if (reasonCode >= reasons.length) throw new IOException();
        var reason = reasons[reasonCode];
        int hasOutcome = wire.readUnsignedByte();
        if (hasOutcome > 1) throw new IOException();
        ScopedImageFetch.Outcome outcome = null;
        if (hasOutcome == 1) {
            int status = wire.readUnsignedShort();
            int retry = wire.readUnsignedByte();
            var kinds = ScopedImageFetch.RetryKind.values();
            if (retry >= kinds.length) throw new IOException();
            var after = new ScopedImageFetch.RetryAfter(kinds[retry], wire.readUnsignedByte());
            int requests = wire.readUnsignedByte();
            outcome = new ScopedImageFetch.Outcome(status == 0 ? null : status, after,
                boundedUtf(wire, 64), requests, reason == ImageFailure.Reason.HOST_DEFERRED);
            if (status != 0 && SafeImageFetch.httpReason(status, true) != reason
                && !(reason == ImageFailure.Reason.POLICY_BLOCKED && (status == 401 || status == 403 || status == 429)))
                throw new IOException();
        } else if (reason == ImageFailure.Reason.HOST_DEFERRED || reason == ImageFailure.Reason.RATE_LIMITED
            || reason == ImageFailure.Reason.ACCESS_DENIED || reason == ImageFailure.Reason.UNAVAILABLE) {
            throw new IOException();
        }
        if (wire.read() != -1) throw new IOException();
        return new ImageFailure(reason, outcome == null ? 0 : outcome.retryAfter().seconds(), outcome);
    }

    private static boolean validWait(long remaining) {
        return remaining == ScopedImageFetch.BLOCKED || remaining > 0 && remaining <= MAX_WAIT_NANOS;
    }

    // Every accepted field is ASCII. Reject oversized fields before allocating or decoding.
    private static String boundedUtf(DataInputStream wire, int max) throws IOException {
        int length = wire.readUnsignedShort();
        if (length < 1 || length > max) throw new IOException();
        byte[] bytes = wire.readNBytes(length);
        if (bytes.length != length) throw new EOFException();
        for (byte value : bytes) if (value < 0x21 || value > 0x7e) throw new IOException();
        return new String(bytes, java.nio.charset.StandardCharsets.US_ASCII);
    }
}
