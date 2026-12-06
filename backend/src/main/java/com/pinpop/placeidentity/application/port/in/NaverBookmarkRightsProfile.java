package com.pinpop.placeidentity.application.port.in;

import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/** The durable field allowlist is separate from current revision authorization. */
public final class NaverBookmarkRightsProfile {
    private NaverBookmarkRightsProfile() { }

    public static RightsBinding bind(String revision, NaverPublicPlaceIdentity.AddressKind addressKind) {
        if (!validRevision(revision)) throw new IllegalArgumentException("invalid Bookmark rights revision");
        var fields = addressKind == NaverPublicPlaceIdentity.AddressKind.ROAD
                ? List.of("categoryPolicyVersion", "externalAlias", "identityKey", "libraryCategory", "name",
                        "observationDigest", "roadAddress", "selectionBinding")
                : List.of("categoryPolicyVersion", "externalAlias", "identityKey", "libraryCategory", "lotAddress",
                        "name", "observationDigest", "selectionBinding");
        return new RightsBinding(Source.NAVER_BOOKMARK, revision, digest(revision), fields, Instant.EPOCH, Instant.EPOCH);
    }

    public static boolean matches(RightsBinding binding) {
        if (binding.source() != Source.NAVER_BOOKMARK || !validRevision(binding.rightsProfileId())) return false;
        var kind = binding.effectiveFieldAllowlist().contains("roadAddress")
                ? NaverPublicPlaceIdentity.AddressKind.ROAD : NaverPublicPlaceIdentity.AddressKind.LOT;
        var expected = bind(binding.rightsProfileId(), kind);
        var fields = binding.effectiveFieldAllowlist();
        if (binding.equals(expected)) return true;
        // Library scopes combine the two exact address allowlists of the same profile.
        return kind == NaverPublicPlaceIdentity.AddressKind.ROAD && fields.size() == expected.effectiveFieldAllowlist().size() + 1
                && fields.containsAll(expected.effectiveFieldAllowlist()) && fields.contains("lotAddress")
                && binding.rightsProfileDigest().equals(expected.rightsProfileDigest())
                && Instant.EPOCH.equals(binding.validUntil()) && Instant.EPOCH.equals(binding.retentionDeadline());
    }

    public static boolean validRevision(String revision) {
        return revision != null && revision.matches("[A-Za-z0-9._-]{1,128}");
    }

    private static String digest(String revision) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(("pinpop.naver-bookmark-rights.v1:" + revision).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
