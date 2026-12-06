package com.pinpop.placeresolution.application.port.out.bookmarkimport;

/** Current Bookmark rights for new item tokens and direct save proofs. */
@FunctionalInterface
public interface BookmarkDirectSaveAdmission {
    boolean active(String policyRevision, long deadlineNanos);

    default void lockCurrentRevision() {}

    default java.util.Optional<java.util.UUID> localApproval(String policyRevision) { return java.util.Optional.empty(); }
}
