package com.pinpop.clientreleasepolicy.application.port.in;

/** Immutable public policy, independent of database, authentication and providers. */
public record ClientReleasePolicy(boolean enabled, int revision,
        String minimumSupportedVersion, String recommendedVersion) {
    public static final String STORE_URL = "https://apps.apple.com/app/id6819843090";

    public ClientReleasePolicy {
        if (revision < 0 || (enabled && revision == 0)
                || compareVersions(minimumSupportedVersion, recommendedVersion) > 0) {
            throw new IllegalArgumentException("Invalid iOS release policy tuple");
        }
    }

    public static int compareVersions(String left, String right) {
        int[] a = version(left), b = version(right);
        for (int i = 0; i < 3; i++) {
            int result = Integer.compare(a[i], b[i]);
            if (result != 0) return result;
        }
        return 0;
    }

    private static int[] version(String value) {
        if (value == null || value.length() > 32
                || !value.matches("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")) {
            throw new IllegalArgumentException("Invalid iOS release policy version");
        }
        try {
            return java.util.Arrays.stream(value.split("\\.")).mapToInt(Integer::parseInt).toArray();
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("Invalid iOS release policy version");
        }
    }
}
