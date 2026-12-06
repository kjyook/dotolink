package com.pinpop.support.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;

/** Allowlisted notification data; owner identity, credentials and replies are never exposed. */
public interface SupportNotificationPort {
    record Metadata(String number, String category, String platform, String appVersion,
                    String buildVersion, Instant receivedAt, String title, String body) {
        public Metadata {
            if (number == null || !number.matches("SUP-[A-Z2-7]{12}") || category == null
                    || !java.util.Set.of("BUG", "USABILITY", "SUGGESTION", "OTHER").contains(category)
                    || platform != null && !java.util.Set.of("WEB", "IOS", "ANDROID").contains(platform)
                    || appVersion != null && !appVersion.matches("[A-Za-z0-9._+-]{1,40}")
                    || buildVersion != null && !buildVersion.matches("[A-Za-z0-9._+-]{1,40}")
                    || platform == null && (appVersion != null || buildVersion != null) || receivedAt == null
                    || !validText(title, 80) || !validText(body, 5000))
                throw new IllegalArgumentException("invalid notification metadata");
        }
        private static boolean validText(String value, int limit) {
            if (value == null || value.isEmpty() || value.codePointCount(0, value.length()) > limit) return false;
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) return false;
                } else if (Character.isLowSurrogate(c)) return false;
            }
            return true;
        }
        @Override public String toString() { return "SupportNotificationMetadata[redacted]"; }
    }
    enum Failure { NETWORK, TIMEOUT, RATE_LIMITED, PROVIDER_5XX, PROVIDER_REJECTED,
                   INVALID_RESPONSE, LEASE_EXPIRED, RETRY_EXHAUSTED }
    record Result(String messageId, Failure failure, BigDecimal retryAfterSeconds) {
        public Result {
            if (messageId != null ? !messageId.matches("[1-9][0-9]{0,19}") || failure != null || retryAfterSeconds != null
                    : failure == null || failure == Failure.RATE_LIMITED && (retryAfterSeconds == null || retryAfterSeconds.signum() < 0)
                      || failure != Failure.RATE_LIMITED && retryAfterSeconds != null)
                throw new IllegalArgumentException("invalid notification result");
        }
        public static Result sent(String id) { return new Result(id, null, null); }
        public static Result failed(Failure code) { return new Result(null, code, null); }
        public static Result limited(BigDecimal seconds) { return new Result(null, Failure.RATE_LIMITED, seconds); }
    }
    Result send(Metadata metadata);
}
