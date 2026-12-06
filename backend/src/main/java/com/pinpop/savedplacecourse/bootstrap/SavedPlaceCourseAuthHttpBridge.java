package com.pinpop.savedplacecourse.bootstrap;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.savedplacecourse.api.SavedPlaceCourseOwnerFenceHttpWriter;
import com.pinpop.savedplacecourse.api.SavedPlaceCoursePrincipal;
import jakarta.servlet.http.HttpServletResponse;

final class SavedPlaceCourseAuthHttpBridge implements SavedPlaceCourseOwnerFenceHttpWriter {
    private final AuthCookieWriter cookies;
    private final AuthProblemWriter problems;
    SavedPlaceCourseAuthHttpBridge(AuthCookieWriter cookies,AuthProblemWriter problems) { this.cookies=cookies; this.problems=problems; }
    @Override public void write(HttpServletResponse response,SavedPlaceCoursePrincipal principal) throws java.io.IOException {
        write(null, response, principal);
    }
    @Override public void write(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response,
            SavedPlaceCoursePrincipal principal) throws java.io.IOException {
        if (principal.cookieChannel()) cookies.clearAll(response);
        problems.write(request,response,Code.AUTH_ACCOUNT_DISABLED);
    }
}
