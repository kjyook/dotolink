package com.pinpop.recommendation.application.port.in;
import java.util.UUID;
/** Composition maps the authenticated principal; request fields never establish ownership. */
@FunctionalInterface public interface RecommendationIdentity { UUID owner(Object principal); }
