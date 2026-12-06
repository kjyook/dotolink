package com.pinpop.opsobservability.bootstrap;

import java.util.HashMap;
import java.util.Map;
import org.springframework.web.method.HandlerMethod;

/** Exact approved MVC selectors, not raw URI/method heuristics or metric labels. */
final class HttpSliHandlers {
    private static final Map<String, String> GROUPS = groups();
    private static final java.util.Set<String> ASYNC_ORIGINS = java.util.Set.of(
        "com.pinpop.extractionjob.api.ExtractionJobController#create",
        "com.pinpop.extractionjob.api.ExtractionJobController#retry",
        "com.pinpop.extractionjob.api.NativeShareIngestionController#create",
        "com.pinpop.savedplacecard.api.SavedPlaceCardBatchController#save",
        "com.pinpop.savedplacecard.api.MixedPlaceCardBatchController#save",
        "com.pinpop.savedplacecard.api.NaverPlaceBatchController#save",
        "com.pinpop.savedplacecard.api.MapPlaceSaveController#save",
        "com.pinpop.savedplacecard.api.NaverMapPlaceSaveController#save",
        "com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController#refresh");
    private static final java.util.Set<String> MANAGEMENT = java.util.Set.of(
        "com.pinpop.announcements.api.AnnouncementController#operatorList",
        "com.pinpop.announcements.api.AnnouncementController#create",
        "com.pinpop.announcements.api.AnnouncementController#update",
        "com.pinpop.support.api.SupportController#capabilities",
        "com.pinpop.support.api.SupportController#operatorTickets",
        "com.pinpop.support.api.SupportController#operatorTicket",
        "com.pinpop.support.api.SupportController#reply",
        "com.pinpop.support.api.SupportController#acknowledge",
        "com.pinpop.support.api.SupportController#retry");
    private HttpSliHandlers() { }

    static boolean asyncOrigin(HandlerMethod handler) {
        return handler != null && ASYNC_ORIGINS.contains(handler.getBeanType().getName() + "#" + handler.getMethod().getName());
    }

    static String group(HandlerMethod handler) {
        if (handler == null) return "unmatched";
        String type = handler.getBeanType().getName();
        if (!type.startsWith("com.pinpop.") || type.equals("com.pinpop.health.api.HealthCheckController")
                || type.equals("com.pinpop.auth.api.account.KakaoUnlinkWebhookController")) return "unmatched";
        String selector = type + "#" + handler.getMethod().getName();
        if (MANAGEMENT.contains(selector)) return "unmatched";
        return GROUPS.getOrDefault(selector, "other");
    }

    private static Map<String, String> groups() {
        Map<String, String> groups = new HashMap<>();
        add(groups, "auth_provider", "auth.api.login.AuthLoginController", "callback");
        add(groups, "auth_provider", "auth.api.login.AppleLoginController", "complete");
        add(groups, "auth_provider", "auth.api.session.AuthSessionController", "deleteAccount");
        add(groups, "auth_session", "auth.api.session.AuthBootstrapController", "bootstrap");
        add(groups, "auth_session", "auth.api.session.AuthSessionController", "me", "refresh", "csrf", "confirm", "policy", "logoutCurrent", "logoutAll");
        add(groups, "auth_session", "auth.api.login.AuthLoginController", "start");
        add(groups, "auth_session", "auth.api.login.AppleLoginController", "bootstrap", "start");
        add(groups, "auth_session", "auth.api.login.AuthLoginHandoffController", "current", "complete", "cancel", "exchange");
        add(groups, "async_admission", "extractionjob.api.ExtractionJobController", "create", "retry");
        add(groups, "async_admission", "extractionjob.api.NativeShareIngestionController", "create");
        add(groups, "sync_extract", "extraction.api.ExtractionPreviewController", "preview");
        for (String type : new String[]{"PlaceCandidateResolutionController", "PlaceCandidateResolutionV2Controller", "PlaceCandidateQualityController", "NaverPlaceCandidateResolutionController"})
            add(groups, "sync_extract", "placeresolution.api." + type, "resolve");
        for (String type : new String[]{"ManualPlaceSearchController", "PlaceAddressSearchController", "MapPlaceSearchController", "NaverMapPlaceSearchController", "NaverManualPlaceSearchController"})
            add(groups, "sync_extract", "placeresolution.api." + type, "search");
        add(groups, "sync_extract", "savedplacecard.api.route.walkingv1.SavedPlaceWalkingRouteController", "find");
        add(groups, "fast_read", "savedplacecard.api.query.SavedPlaceCardQueryController", "list", "detail");
        add(groups, "fast_read", "savedplacecard.api.query.SavedPlaceCardDetailV2Controller", "detail");
        add(groups, "fast_read", "savedplacecard.api.query.SavedPlaceCardDetailV3Controller", "detail");
        add(groups, "fast_read", "savedplacecard.api.query.libraryv2.SavedPlaceLibraryController", "list");
        add(groups, "fast_read", "savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewController", "list");
        add(groups, "fast_read", "savedplacecard.api.query.imagesv1.PlaceImageBatchController", "query");
        add(groups, "fast_read", "savedplacecard.api.libraryux.SavedPlaceLibraryController", "list", "keywords", "favoriteState");
        add(groups, "fast_read", "savedplacecard.api.libraryux.RecentVisitsController", "read");
        add(groups, "fast_read", "savedplacecard.api.visit.SavedPlaceVisitController", "state");
        add(groups, "fast_read", "savedplacecard.api.visit.LocationVisitController", "state");
        add(groups, "fast_read", "extractionjob.api.ExtractionJobController", "list", "get", "result");
        for (String type : new String[]{"ExtractionNotificationController", "NaverExtractionNotificationController"})
            add(groups, "fast_read", "extractionjob.api." + type, "list", "summary", "resolve");
        add(groups, "fast_read", "myhome.api.MyHomeController", "home", "catalog");
        add(groups, "fast_read", "savedplacecourse.api.SavedPlaceCourseController", "courses", "course", "calendar", "schedules", "schedule");
        for (String type : new String[]{"SavedPlaceCardBatchController", "MixedPlaceCardBatchController", "NaverPlaceBatchController", "MapPlaceSaveController", "NaverMapPlaceSaveController"})
            add(groups, "fast_write", "savedplacecard.api." + type, "save");
        add(groups, "fast_write", "savedplacecard.api.libraryux.SavedPlaceLibraryController", "favorite", "remove");
        add(groups, "fast_write", "savedplacecard.api.visit.SavedPlaceVisitController", "upsert", "cancel", "markVisited");
        add(groups, "fast_write", "savedplacecard.api.visit.LocationVisitController", "visit");
        add(groups, "fast_write", "extractionjob.api.ExtractionJobController", "dismiss");
        add(groups, "fast_write", "extractionjob.api.NativeExtractionAccessController", "issue", "revoke", "putDevice", "deleteDevice");
        for (String type : new String[]{"ExtractionNotificationController", "NaverExtractionNotificationController"})
            add(groups, "fast_write", "extractionjob.api." + type, "read");
        add(groups, "fast_write", "myhome.api.MyHomeController", "customize", "attendance", "purchase", "claim");
        add(groups, "fast_write", "savedplacecourse.api.SavedPlaceCourseController", "createCourse", "updateCourse", "deleteCourse", "createSchedule", "updateSchedule", "deleteSchedule");
        return Map.copyOf(groups);
    }

    private static void add(Map<String, String> groups, String group, String type, String... methods) {
        for (String method : methods) groups.put("com.pinpop." + type + "#" + method, group);
    }
}
