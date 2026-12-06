package com.pinpop.savedplacecourse.api;

import jakarta.servlet.http.HttpServletResponse;

/** Servlet-only seam: bootstrap owns Auth encoding and channel-specific cookie clearing. */
public interface SavedPlaceCourseOwnerFenceHttpWriter {
    default void write(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response,
            SavedPlaceCoursePrincipal principal) throws java.io.IOException {
        write(response, principal);
    }
    void write(HttpServletResponse response, SavedPlaceCoursePrincipal principal) throws java.io.IOException;
}
